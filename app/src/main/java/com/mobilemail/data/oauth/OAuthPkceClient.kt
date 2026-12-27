package com.mobilemail.data.oauth

import android.util.Log
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.normalizeServerUrl
import com.mobilemail.util.optStringOrNull
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Сессия незавершённого OAuth 2.0 Authorization Code + PKCE входа.
 * Сохраняется в защищённом хранилище перед переходом в браузер, чтобы пережить
 * переключение задач и пересоздание процесса Android.
 */
data class PendingPkceSession(
    val serverUrl: String,
    val codeVerifier: String,
    val state: String,
    val redirectUri: String,
    val clientId: String,
    val createdAtMillis: Long = System.currentTimeMillis()
) {
    fun isExpired(
        nowMillis: Long = System.currentTimeMillis(),
        maxAgeMillis: Long = OAuthPkceClient.MAX_SESSION_AGE_MILLIS
    ): Boolean = createdAtMillis <= 0L || nowMillis - createdAtMillis > maxAgeMillis
}

data class AuthorizationRequest(
    val authorizationUrl: String,
    val session: PendingPkceSession
)

sealed class OAuthCallbackResult {
    data class Code(val code: String, val state: String) : OAuthCallbackResult()
    data class Error(
        val error: String,
        val description: String?,
        val state: String?
    ) : OAuthCallbackResult()
    data class Invalid(val reason: String) : OAuthCallbackResult()
}

/**
 * Клиент OAuth 2.0 Authorization Code + PKCE (RFC 7636, метод `S256`).
 * Все запросы к OAuth endpoint'ам выполняются без автоматических редиректов
 * и без повторной отправки одноразового authorization code.
 */
class OAuthPkceClient(
    client: OkHttpClient = createClient(),
    private val secureRandom: SecureRandom = SecureRandom(),
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val httpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun buildAuthorizationRequest(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        clientId: String,
        redirectUri: String = DEFAULT_REDIRECT_URI,
        scopes: List<String> = OAuthScopeResolver.resolve(metadata.scopesSupported)
    ): AuthorizationRequest {
        val trimmedClientId = clientId.trim()
        require(trimmedClientId.isNotBlank()) { "client_id не должен быть пустым" }
        require(redirectUri.isNotBlank()) { "redirect_uri не должен быть пустым" }

        val normalizedServer = serverUrl.normalizeServerUrl()
        val authUrlBase = resolveValidatedAuthorizationEndpoint(normalizedServer, metadata)

        val codeVerifier = generateRandomToken(PKCE_ENTROPY_BYTES)
        val state = generateRandomToken(STATE_ENTROPY_BYTES)
        val codeChallenge = computeS256Challenge(codeVerifier)

        val authUrl = authUrlBase.newBuilder()
            .addQueryParameter("response_type", OAuthServerMetadata.RESPONSE_CODE)
            .addQueryParameter("client_id", trimmedClientId)
            .addQueryParameter("redirect_uri", redirectUri)
            .apply {
                if (scopes.isNotEmpty()) {
                    addQueryParameter("scope", scopes.joinToString(" "))
                }
            }
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", OAuthServerMetadata.PKCE_METHOD_S256)
            .build()
            .toString()

        val session = PendingPkceSession(
            serverUrl = normalizedServer,
            codeVerifier = codeVerifier,
            state = state,
            redirectUri = redirectUri,
            clientId = trimmedClientId,
            createdAtMillis = nowMillis()
        )
        return AuthorizationRequest(authorizationUrl = authUrl, session = session)
    }

    private fun resolveValidatedAuthorizationEndpoint(
        normalizedServer: String,
        metadata: OAuthServerMetadata
    ): okhttp3.HttpUrl = try {
        val expectedOrigin = OAuthOriginValidator.requireHttpsOrigin(normalizedServer, "serverUrl")
        val authEndpoint = metadata.authorizationEndpoint?.takeIf { it.isNotBlank() }
            ?: throw OAuthException("Сервер не поддерживает Authorization Code flow")
        val validatedAuthEndpoint = OAuthOriginValidator.requireSameOriginHttps(
            authEndpoint,
            expectedOrigin,
            "authorization_endpoint"
        )
        validatedAuthEndpoint.toHttpUrlOrNull()
            ?: throw OAuthException("Некорректный URL authorization_endpoint")
    } catch (e: OAuthException) {
        throw e
    } catch (e: IllegalArgumentException) {
        throw OAuthException("Недопустимый authorization_endpoint для PKCE: ${e.message}", cause = e)
    }

    suspend fun exchangeCodeForToken(
        session: PendingPkceSession,
        code: String,
        receivedState: String,
        metadata: OAuthServerMetadata
    ): TokenResponse = withContext(Dispatchers.IO) {
        if (session.isExpired(nowMillis = nowMillis())) {
            throw OAuthException("Сессия авторизации истекла. Начните вход заново.")
        }
        if (code.isBlank()) {
            throw OAuthException("Отсутствует authorization code в ответе сервера.")
        }
        if (!validateCallbackState(session.state, receivedState)) {
            throw OAuthException("Ошибка безопасности OAuth: несовпадение параметра state.")
        }

        val expectedOrigin = try {
            OAuthOriginValidator.requireHttpsOrigin(session.serverUrl, "serverUrl")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимый URL сервера при обмене кода: ${e.message}", cause = e)
        }
        try {
            OAuthOriginValidator.requireMatchingIssuer(metadata.issuer, expectedOrigin)
            OAuthOriginValidator.requireSameOriginHttps(metadata.tokenEndpoint, expectedOrigin, "token_endpoint")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимые OAuth endpoint'ы при обмене кода: ${e.message}", cause = e)
        }

        val formBody = FormBody.Builder()
            .add("grant_type", OAuthServerMetadata.GRANT_AUTHORIZATION_CODE)
            .add("code", code)
            .add("redirect_uri", session.redirectUri)
            .add("client_id", session.clientId)
            .add("code_verifier", session.codeVerifier)
            .build()

        val request = Request.Builder()
            .url(metadata.tokenEndpoint)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .post(formBody.asOneShot())
            .build()

        Log.d("OAuthPkceClient", "Exchanging authorization code at ${LogRedactor.redact(metadata.tokenEndpoint)}")
        val (statusCode, isSuccessful, body) = httpClient.newCall(request).execute().use { response ->
            Triple(response.code, response.isSuccessful, response.body?.string().orEmpty())
        }

        if (!isSuccessful) {
            val message = parseOAuthError(body, statusCode)
            throw OAuthException("Ошибка обмена authorization code: $message", statusCode, body)
        }

        parseTokenResponse(body, statusCode)
    }

    private fun generateRandomToken(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun parseOAuthError(body: String, statusCode: Int): String = try {
        val json = JSONObject(body)
        val desc = json.optString("error_description", "")
        val err = json.optString("error", "")
        LogRedactor.redact(desc.ifBlank { err.ifBlank { "HTTP $statusCode" } })
    } catch (_: Exception) {
        "HTTP $statusCode"
    }

    private fun parseTokenResponse(body: String, statusCode: Int): TokenResponse = try {
        val json = JSONObject(body)
        if (json.has("error")) {
            val message = parseOAuthError(body, statusCode)
            throw OAuthException("Ошибка обмена authorization code: $message", statusCode, body)
        }
        val accessToken = json.getString("access_token")
        val tokenType = json.getString("token_type")
        val expiresIn = json.optInt("expires_in", -1).takeIf { it > 0 }
        val refreshToken = json.optStringOrNull("refresh_token")
        TokenResponse(
            accessToken = accessToken,
            tokenType = tokenType,
            expiresIn = expiresIn,
            refreshToken = refreshToken
        )
    } catch (e: OAuthException) {
        throw e
    } catch (e: Exception) {
        throw OAuthException("Ошибка парсинга ответа token endpoint: ${e.message}", cause = e)
    }

    companion object {
        const val DEFAULT_REDIRECT_SCHEME = "app.turtleold.mobilemail"
        const val DEFAULT_REDIRECT_HOST = "oauth"
        const val DEFAULT_REDIRECT_PATH = "/callback"
        const val DEFAULT_REDIRECT_URI = "$DEFAULT_REDIRECT_SCHEME://$DEFAULT_REDIRECT_HOST$DEFAULT_REDIRECT_PATH"
        const val MAX_SESSION_AGE_MILLIS = 15 * 60 * 1_000L
        private const val PKCE_ENTROPY_BYTES = 32
        private const val STATE_ENTROPY_BYTES = 32

        fun createClient(): OkHttpClient = OAuthHttpClientFactory.forTokenRefresh()

        fun computeS256Challenge(codeVerifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        fun validateCallbackState(expectedState: String, receivedState: String): Boolean {
            if (expectedState.isBlank() || receivedState.isBlank()) return false
            return MessageDigest.isEqual(
                expectedState.toByteArray(Charsets.UTF_8),
                receivedState.toByteArray(Charsets.UTF_8)
            )
        }

        fun isMatchingRedirectUri(
            rawUri: String,
            expectedRedirectUri: String = DEFAULT_REDIRECT_URI
        ): Boolean = runCatching {
            val actual = URI(rawUri.trim())
            val expected = URI(expectedRedirectUri.trim())
            actual.scheme.equals(expected.scheme, ignoreCase = true) &&
                actual.host.equals(expected.host, ignoreCase = true) &&
                actual.rawPath == expected.rawPath &&
                actual.port == expected.port
        }.getOrDefault(false)

        fun parseCallbackUri(
            rawUri: String,
            expectedRedirectUri: String = DEFAULT_REDIRECT_URI
        ): OAuthCallbackResult {
            val parsed = runCatching { URI(rawUri.trim()) }.getOrNull()
            if (parsed == null || !isMatchingRedirectUri(rawUri, expectedRedirectUri)) {
                return OAuthCallbackResult.Invalid("Неверный redirect URI в ответе авторизации")
            }
            val params = parseQueryParams(parsed.rawQuery)
            val error = params["error"]?.takeIf { it.isNotBlank() }
            val code = params["code"]?.takeIf { it.isNotBlank() }
            val state = params["state"]?.takeIf { it.isNotBlank() }

            return when {
                error != null -> OAuthCallbackResult.Error(
                    error = error,
                    description = params["error_description"]?.takeIf { it.isNotBlank() },
                    state = state
                )
                code == null -> OAuthCallbackResult.Invalid("Отсутствует параметр code")
                state == null -> OAuthCallbackResult.Invalid("Отсутствует параметр state")
                else -> OAuthCallbackResult.Code(code = code, state = state)
            }
        }

        private fun parseQueryParams(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            return rawQuery.split("&")
                .mapNotNull { pair ->
                    val index = pair.indexOf('=')
                    if (index <= 0) return@mapNotNull null
                    val key = java.net.URLDecoder.decode(pair.substring(0, index), Charsets.UTF_8.name())
                    val value = java.net.URLDecoder.decode(pair.substring(index + 1), Charsets.UTF_8.name())
                    key to value
                }
                .toMap()
        }
    }
}

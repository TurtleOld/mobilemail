package com.mobilemail.data.oauth

import android.util.Log
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.normalizeServerUrl
import com.mobilemail.util.optStringOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class RegisteredOAuthClient(
    val clientId: String,
    val registrationClientUri: String? = null
)

/**
 * Клиент RFC 7591 OAuth 2.0 Dynamic Client Registration.
 * Регистрирует публичный native-клиент (token_endpoint_auth_method = "none")
 * для работы с Authorization Code + PKCE без преднастроенного client_id.
 */
class OAuthDynamicClientRegistration(
    client: OkHttpClient = createClient()
) {
    private val httpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun registerClient(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        redirectUri: String = OAuthPkceClient.DEFAULT_REDIRECT_URI,
        clientName: String = DEFAULT_CLIENT_NAME,
        scopes: List<String> = OAuthScopeResolver.resolve(metadata.scopesSupported)
    ): RegisteredOAuthClient = withContext(Dispatchers.IO) {
        val normalizedServer = serverUrl.normalizeServerUrl()
        val expectedOrigin = try {
            OAuthOriginValidator.requireHttpsOrigin(normalizedServer, "serverUrl")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимый URL сервера для DCR: ${e.message}", cause = e)
        }
        val registrationEndpoint = metadata.registrationEndpoint?.takeIf { it.isNotBlank() }
            ?: throw OAuthException("Сервер не публикует registration_endpoint для DCR")
        val validatedEndpoint = try {
            OAuthOriginValidator.requireSameOriginHttps(registrationEndpoint, expectedOrigin, "registration_endpoint")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимый registration_endpoint: ${e.message}", cause = e)
        }

        val grantTypes = JSONArray().apply {
            put(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE)
            put("refresh_token")
            if (metadata.supportsDeviceCode) {
                put(OAuthServerMetadata.GRANT_DEVICE_CODE)
            }
        }
        val payload = JSONObject().apply {
            put("client_name", clientName)
            put("redirect_uris", JSONArray().put(redirectUri))
            put("grant_types", grantTypes)
            put("response_types", JSONArray().put(OAuthServerMetadata.RESPONSE_CODE))
            put("token_endpoint_auth_method", "none")
            if (scopes.isNotEmpty()) {
                put("scope", scopes.joinToString(" "))
            }
        }

        val request = Request.Builder()
            .url(validatedEndpoint)
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        Log.d("OAuthDCR", "Registering dynamic client at ${LogRedactor.redact(validatedEndpoint)}")
        val (statusCode, isSuccessful, body) = httpClient.newCall(request).execute().use { response ->
            Triple(response.code, response.isSuccessful, response.body?.string().orEmpty())
        }

        if (!isSuccessful) {
            val detail = parseErrorMessage(body, statusCode)
            throw OAuthException("Ошибка динамической регистрации клиента (DCR): $detail", statusCode, body)
        }

        try {
            val json = JSONObject(body)
            val clientId = json.optString("client_id", "").trim()
            if (clientId.isBlank()) {
                throw OAuthException("DCR ответ не содержит client_id", statusCode, body)
            }
            val registrationClientUri = json.optStringOrNull("registration_client_uri")
            Log.d("OAuthDCR", "Dynamic client registered successfully")
            RegisteredOAuthClient(
                clientId = clientId,
                registrationClientUri = registrationClientUri
            )
        } catch (e: OAuthException) {
            throw e
        } catch (e: Exception) {
            throw OAuthException("Ошибка парсинга ответа DCR: ${e.message}", cause = e)
        }
    }

    private fun parseErrorMessage(body: String, statusCode: Int): String = try {
        val json = JSONObject(body)
        val desc = json.optString("error_description", "")
        val err = json.optString("error", "")
        LogRedactor.redact(desc.ifBlank { err.ifBlank { "HTTP $statusCode" } })
    } catch (_: Exception) {
        "HTTP $statusCode"
    }

    companion object {
        const val DEFAULT_CLIENT_NAME = "MobileMail"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun createClient(): OkHttpClient = OAuthHttpClientFactory.forRevocation()
    }
}

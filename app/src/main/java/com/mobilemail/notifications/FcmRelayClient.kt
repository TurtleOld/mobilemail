package com.mobilemail.notifications

import com.mobilemail.data.oauth.OAuthHttpClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class FcmRelayRegistration(
    val channelId: String,
    val hookUrl: String
)

/**
 * HTTP-клиент для регистрации, ротации FCM-токена и удаления push-канала
 * через FCM Relay в `mailclient`.
 */
class FcmRelayClient(
    httpClient: OkHttpClient = OAuthHttpClientFactory.sharedClient
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun register(
        relayBaseUrl: String,
        accessToken: String,
        fcmToken: String,
        channelId: String? = null
    ): Result<FcmRelayRegistration> = withContext(Dispatchers.IO) {
        runCatching {
            val base = OAuthOriginValidator.requireHttpsOrigin(relayBaseUrl, "fcmRelayUrl")
            val token = accessToken.trim().also { require(it.isNotEmpty()) { "accessToken must not be blank" } }
            val cleanFcmToken = fcmToken.trim().also { require(it.isNotEmpty()) { "fcmToken must not be blank" } }
            val payload = JSONObject().apply {
                put("fcmToken", cleanFcmToken)
                channelId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("channelId", it) }
            }
            val request = Request.Builder()
                .url(buildRegisterUrl(base))
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeRegistrationRequest(request, "POST")
        }
    }

    suspend fun updateToken(
        relayBaseUrl: String,
        accessToken: String,
        channelId: String,
        fcmToken: String
    ): Result<FcmRelayRegistration> = withContext(Dispatchers.IO) {
        runCatching {
            val base = OAuthOriginValidator.requireHttpsOrigin(relayBaseUrl, "fcmRelayUrl")
            val token = accessToken.trim().also { require(it.isNotEmpty()) { "accessToken must not be blank" } }
            val cleanChannelId = channelId.trim().also { require(it.isNotEmpty()) { "channelId must not be blank" } }
            val cleanFcmToken = fcmToken.trim().also { require(it.isNotEmpty()) { "fcmToken must not be blank" } }
            val payload = JSONObject().apply {
                put("channelId", cleanChannelId)
                put("fcmToken", cleanFcmToken)
            }
            val request = Request.Builder()
                .url(buildRegisterUrl(base))
                .header("Authorization", "Bearer $token")
                .put(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeRegistrationRequest(request, "PUT")
        }
    }

    suspend fun unregister(
        relayBaseUrl: String,
        accessToken: String,
        channelId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = OAuthOriginValidator.requireHttpsOrigin(relayBaseUrl, "fcmRelayUrl")
            val token = accessToken.trim().also { require(it.isNotEmpty()) { "accessToken must not be blank" } }
            val cleanChannelId = channelId.trim().also { require(it.isNotEmpty()) { "channelId must not be blank" } }
            val url = buildRegisterUrl(base).newBuilder()
                .addPathSegment(cleanChannelId)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("FCM relay DELETE failed: ${response.code}")
                }
            }
        }
    }

    private fun executeRegistrationRequest(request: Request, method: String): FcmRelayRegistration {
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("FCM relay $method failed: ${response.code}")
            }
            val body = response.body.string()
            val json = JSONObject(body)
            val channelId = json.optString("channelId", "").trim()
            val hookUrl = json.optString("hookUrl", "").trim()
            require(channelId.isNotEmpty()) { "FCM relay $method returned empty channelId" }
            val validatedHookUrl = OAuthOriginValidator.requireHttpsOrigin(hookUrl, "hookUrl").toString()
            FcmRelayRegistration(
                channelId = channelId,
                hookUrl = validatedHookUrl
            )
        }
    }

    private fun buildRegisterUrl(base: HttpUrl): HttpUrl {
        val builder = base.newBuilder()
            .query(null)
            .fragment(null)
        val trimmedPath = base.encodedPath.trimEnd('/')
        if (base.encodedPath != trimmedPath) {
            builder.encodedPath(trimmedPath.ifEmpty { "/" })
        }
        return builder
            .addPathSegment("api")
            .addPathSegment("push")
            .addPathSegment("fcm")
            .addPathSegment("register")
            .build()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

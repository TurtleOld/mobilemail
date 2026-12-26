package com.mobilemail.data.oauth

import android.util.Log
import com.mobilemail.util.LogRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

class OAuthTokenRevocation(
    private val revocationEndpoint: String,
    private val clientId: String,
    client: OkHttpClient,
    private val expectedServerUrl: String? = null
) {
    private val httpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // RFC 7009: revoke a single token (access or refresh).
    // Returns true on success, false if the server returned an error.
    // Network failures are caught and logged — callers should always clear tokens locally regardless.
    suspend fun revokeToken(token: String, tokenTypeHint: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (expectedServerUrl != null) {
                val expectedOrigin = OAuthOriginValidator.requireHttpsOrigin(expectedServerUrl, "serverUrl")
                OAuthOriginValidator.requireSameOriginHttps(revocationEndpoint, expectedOrigin, "revocationEndpoint")
            } else {
                OAuthOriginValidator.requireHttpsOrigin(revocationEndpoint, "revocationEndpoint")
            }
            val formBody = FormBody.Builder()
                .add("token", token)
                .add("token_type_hint", tokenTypeHint)
                .add("client_id", clientId)
                .build()

            val request = Request.Builder()
                .url(revocationEndpoint)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .post(formBody)
                .build()

            val response = httpClient.newCall(request).execute()
            response.body?.close()
            if (response.isSuccessful) {
                Log.d("OAuthTokenRevocation", "Token revoked ($tokenTypeHint), code=${response.code}")
                true
            } else {
                Log.w("OAuthTokenRevocation", "Revocation returned ${response.code} for $tokenTypeHint")
                false
            }
        } catch (e: Exception) {
            Log.w("OAuthTokenRevocation", "Revocation request failed ($tokenTypeHint): ${LogRedactor.redact(e.message)}")
            false
        }
    }

    companion object {
        fun createClient(): OkHttpClient = OAuthHttpClientFactory.forRevocation()
    }
}

package com.mobilemail.data.oauth

import android.util.Log
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.optStringOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class OAuthTokenRefresh(
    private val metadata: OAuthServerMetadata,
    private val clientId: String,
    client: OkHttpClient
) {
    private val httpClient = client.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun refreshToken(refreshToken: String): TokenResponse = withContext(Dispatchers.IO) {
        val expectedOrigin = try {
            OAuthOriginValidator.requireHttpsOrigin(metadata.issuer, "issuer")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимый issuer для обновления токена: ${e.message}", statusCode = null, cause = e)
        }
        try {
            OAuthOriginValidator.requireSameOriginHttps(metadata.tokenEndpoint, expectedOrigin, "token_endpoint")
        } catch (e: IllegalArgumentException) {
            throw OAuthException("Недопустимый token_endpoint: ${e.message}", statusCode = null, cause = e)
        }

        val formBody = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId)
            .build()
        
        val request = Request.Builder()
            .url(metadata.tokenEndpoint)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .post(formBody.asOneShot())
            .build()
        
        Log.d("OAuthTokenRefresh", "Обновление токена: ${LogRedactor.redact(metadata.tokenEndpoint)}")
        
        val response = httpClient.newCall(request).execute()
        val body = response.body?.string() ?: ""
        
        if (!response.isSuccessful) {
            val error = try {
                val json = JSONObject(body)
                json.optString("error_description", json.optString("error", "Unknown error"))
            } catch (e: Exception) {
                LogRedactor.redact(body.take(200))
            }
            throw OAuthException("Ошибка обновления токена: ${LogRedactor.redact(error)}", response.code, body)
        }
        
        try {
            val json = JSONObject(body)
            val accessToken = json.getString("access_token")
            val tokenType = json.getString("token_type")
            val expiresIn = json.optInt("expires_in", -1).takeIf { it > 0 }
            val newRefreshToken = json.optStringOrNull("refresh_token") ?: refreshToken
            
            Log.d("OAuthTokenRefresh", "Токен обновлён: token_type=$tokenType, expires_in=$expiresIn")
            
            TokenResponse(
                accessToken = accessToken,
                tokenType = tokenType,
                expiresIn = expiresIn,
                refreshToken = newRefreshToken
            )
        } catch (e: Exception) {
            Log.e("OAuthTokenRefresh", "Ошибка парсинга refresh token ответа", e)
            throw OAuthException(
                "Ошибка парсинга refresh token: ${e.message}",
                statusCode = null,
                errorBody = null,
                cause = e
            )
        }
    }
    
    companion object {
        fun createClient(): OkHttpClient = OAuthHttpClientFactory.forTokenRefresh()
    }
}

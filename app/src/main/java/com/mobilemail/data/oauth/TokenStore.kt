package com.mobilemail.data.oauth

import android.content.Context
import android.util.Log
import com.mobilemail.data.security.KeystoreSecureStore
import com.mobilemail.data.security.SecureKeyValueStore
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.normalizeServerUrl

data class StoredToken(
    val accessToken: String,
    val tokenType: String,
    val expiresAt: Long?,
    val refreshToken: String?,
    val refreshOutcomeUnknown: Boolean = false
) {
    fun isExpired(
        nowMillis: Long = System.currentTimeMillis(),
        clockSkewMillis: Long = DEFAULT_CLOCK_SKEW_MILLIS
    ): Boolean {
        return expiresAt != null && nowMillis + clockSkewMillis >= expiresAt
    }

    fun isValid(
        nowMillis: Long = System.currentTimeMillis(),
        clockSkewMillis: Long = DEFAULT_CLOCK_SKEW_MILLIS
    ): Boolean {
        return !isExpired(nowMillis = nowMillis, clockSkewMillis = clockSkewMillis)
    }

    fun canRestoreSession(): Boolean = isValid() || !refreshToken.isNullOrBlank()

    companion object {
        const val DEFAULT_CLOCK_SKEW_MILLIS = 30_000L
    }
}

class TokenStore(private val secureStore: SecureKeyValueStore) {
    constructor(context: Context) : this(
        KeystoreSecureStore(
            context = context,
            prefsName = "oauth_tokens_v2",
            keyAlias = "mobilemail_oauth_tokens_key"
        )
    )
    
    fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = synchronized(lock) {
        val normalizedServer = server.normalizeServerUrl()
        val expiresAt = tokenResponse.expiresIn?.let {
            System.currentTimeMillis() + (it * 1000L)
        }
        
        val expiresAtDays = expiresAt?.let { (it - System.currentTimeMillis()) / (1000L * 60 * 60 * 24) }
        
        secureStore.putString("access_token_${normalizedServer}_$email", tokenResponse.accessToken)
        secureStore.putString("token_type_${normalizedServer}_$email", tokenResponse.tokenType)
        secureStore.putLong("expires_at_${normalizedServer}_$email", expiresAt)
        secureStore.putString("refresh_token_${normalizedServer}_$email", tokenResponse.refreshToken)
        secureStore.putBoolean("refresh_outcome_unknown_${normalizedServer}_$email", false)
        
        Log.d("TokenStore", LogRedactor.redact(
            "Токены сохранены для $email на $normalizedServer: expires_in=${tokenResponse.expiresIn}s " +
                "(${expiresAtDays} дней), has_refresh=${tokenResponse.refreshToken != null}"
        ))
    }
    
    fun getTokens(server: String, email: String): StoredToken? {
        val normalizedServer = server.normalizeServerUrl()
        val keys = tokenKeyCandidates(server, normalizedServer)
        val storedServer = keys.firstOrNull { candidate ->
            secureStore.getString("access_token_${candidate}_$email") != null
        }
        val accessToken = storedServer?.let { secureStore.getString("access_token_${it}_$email") }
        val tokenType = storedServer?.let { secureStore.getString("token_type_${it}_$email") } ?: "Bearer"
        val expiresAt = storedServer?.let { secureStore.getLong("expires_at_${it}_$email") }
        val refreshToken = storedServer?.let { secureStore.getString("refresh_token_${it}_$email") }
        val refreshOutcomeUnknown = storedServer?.let {
            secureStore.getBoolean("refresh_outcome_unknown_${it}_$email")
        } ?: false
        
        return if (accessToken != null) {
            val token = StoredToken(
                accessToken = accessToken,
                tokenType = tokenType,
                expiresAt = expiresAt,
                refreshToken = refreshToken,
                refreshOutcomeUnknown = refreshOutcomeUnknown
            )
            
            val expiresAtDays = expiresAt?.let { (it - System.currentTimeMillis()) / (1000L * 60 * 60 * 24) }
            val isExpired = token.isExpired()
            Log.d("TokenStore", LogRedactor.redact(
                "Токены загружены для $email на $normalizedServer: expired=$isExpired, " +
                    "expires_in_days=$expiresAtDays, has_refresh=${refreshToken != null}"
            ))
            
            token
        } else {
            Log.d("TokenStore", LogRedactor.redact("Токены не найдены для $email на $normalizedServer"))
            null
        }
    }
    
    fun markRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean = setRefreshOutcomeUnknown(server, email, refreshToken, unknown = true)

    fun clearRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean = setRefreshOutcomeUnknown(server, email, refreshToken, unknown = false)

    private fun setRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String,
        unknown: Boolean
    ): Boolean = synchronized(lock) {
        val normalizedServer = server.normalizeServerUrl()
        val storedServer = tokenKeyCandidates(server, normalizedServer).firstOrNull { candidate ->
            secureStore.getString("access_token_${candidate}_$email") != null
        } ?: return@synchronized false
        val currentRefresh = secureStore.getString("refresh_token_${storedServer}_$email")
        if (currentRefresh != refreshToken) return@synchronized false
        secureStore.putBooleanSync("refresh_outcome_unknown_${storedServer}_$email", unknown)
    }

    fun clearTokensIfRefreshTokenMatches(
        server: String,
        email: String,
        rejectedRefreshToken: String
    ): Boolean = synchronized(lock) {
        val current = getTokens(server, email) ?: return@synchronized false
        if (current.refreshToken != rejectedRefreshToken) return@synchronized false
        clearTokens(server, email)
        true
    }

    fun clearTokens(server: String, email: String) = synchronized(lock) {
        val normalizedServer = server.normalizeServerUrl()
        val candidates = tokenKeyCandidates(server, normalizedServer)
        val hadAccessToken = candidates.any { secureStore.contains("access_token_${it}_$email") }
        val hadRefreshToken = candidates.any { secureStore.contains("refresh_token_${it}_$email") }
        candidates.forEach { candidate ->
            secureStore.remove(
                "access_token_${candidate}_$email",
                "token_type_${candidate}_$email",
                "expires_at_${candidate}_$email",
                "refresh_token_${candidate}_$email",
                "refresh_outcome_unknown_${candidate}_$email"
            )
        }
        
        Log.d("TokenStore", LogRedactor.redact(
            "Токены удалены для $email на $normalizedServer: had_access=$hadAccessToken, had_refresh=$hadRefreshToken"
        ))
    }

    private fun tokenKeyCandidates(server: String, normalizedServer: String): List<String> {
        val legacyWithScheme = normalizedServer
        val legacyWithoutScheme = normalizedServer.removePrefix("https://").removePrefix("http://")
        return listOf(
            legacyWithScheme,
            "$legacyWithScheme/",
            legacyWithoutScheme,
            "$legacyWithoutScheme/",
            server.trim().trimEnd('/'),
            server.trim(),
        ).filter { it.isNotBlank() }.distinct()
    }
    
    fun clearAllTokens(): Boolean = synchronized(lock) {
        val cleared = secureStore.clear()
        Log.d("TokenStore", "Все токены удалены: success=$cleared")
        cleared
    }

    fun hasValidTokens(server: String, email: String): Boolean {
        val tokens = getTokens(server, email)
        return tokens != null && tokens.isValid()
    }

    companion object {
        private val lock = Any()
    }
}

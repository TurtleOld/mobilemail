package com.mobilemail.data.oauth

import android.content.Context
import com.mobilemail.data.security.KeystoreSecureStore
import com.mobilemail.data.security.SecureKeyValueStore
import org.json.JSONObject

interface PendingPkceStore {
    fun save(session: PendingPkceSession): Boolean
    fun load(): PendingPkceSession?
    fun clear()
}

/**
 * Шифрованное хранилище состояния незавершённого PKCE-входа (code_verifier, state,
 * serverUrl, redirectUri, clientId) поверх Android Keystore.
 * Использует синхронный commit(), чтобы состояние гарантированно сохранилось на диск
 * до перехода в браузер / Custom Tabs и пережило пересоздание процесса.
 */
class SecurePendingPkceStore(
    private val secureStore: SecureKeyValueStore
) : PendingPkceStore {
    constructor(context: Context) : this(
        KeystoreSecureStore(
            context = context,
            prefsName = PREFS_NAME,
            keyAlias = KEY_ALIAS
        )
    )

    override fun save(session: PendingPkceSession): Boolean = synchronized(lock) {
        val json = JSONObject().apply {
            put("serverUrl", session.serverUrl)
            put("codeVerifier", session.codeVerifier)
            put("state", session.state)
            put("redirectUri", session.redirectUri)
            put("clientId", session.clientId)
            put("createdAtMillis", session.createdAtMillis)
        }.toString()
        secureStore.putStringSync(KEY_SESSION, json)
    }

    override fun load(): PendingPkceSession? = synchronized(lock) {
        val raw = secureStore.getString(KEY_SESSION) ?: return@synchronized null
        return@synchronized runCatching {
            val json = JSONObject(raw)
            val serverUrl = json.getString("serverUrl")
            val codeVerifier = json.getString("codeVerifier")
            val state = json.getString("state")
            val redirectUri = json.getString("redirectUri")
            val clientId = json.getString("clientId")
            val createdAtMillis = json.getLong("createdAtMillis")
            val requiredFields = listOf(serverUrl, codeVerifier, state, redirectUri, clientId)
            if (requiredFields.any { it.isBlank() } || createdAtMillis <= 0L) {
                return@synchronized null
            }
            PendingPkceSession(
                serverUrl = serverUrl,
                codeVerifier = codeVerifier,
                state = state,
                redirectUri = redirectUri,
                clientId = clientId,
                createdAtMillis = createdAtMillis
            )
        }.getOrNull()
    }

    override fun clear() = synchronized(lock) {
        secureStore.remove(KEY_SESSION)
    }

    private companion object {
        const val PREFS_NAME = "oauth_pkce_state_v1"
        const val KEY_ALIAS = "mobilemail_oauth_pkce_key"
        const val KEY_SESSION = "pending_pkce_session"
        val lock = Any()
    }
}

package com.mobilemail.notifications

import android.content.Context
import com.mobilemail.data.security.KeystoreSecureStore
import com.mobilemail.data.security.SecureKeyValueStore

/**
 * Хранит отдельный токен аутентификации для пользовательского ntfy / push-сервера
 * в зашифрованном хранилище Keystore. Основной OAuth access token почтового сервера
 * никогда не сохраняется здесь и не отправляется на сторонние push-серверы.
 */
class PushCredentialsStore(
    private val store: SecureKeyValueStore
) {
    constructor(context: Context) : this(
        KeystoreSecureStore(
            context = context.applicationContext,
            prefsName = PREFS_NAME,
            keyAlias = KEY_ALIAS
        )
    )

    fun saveNtfyToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            store.remove(KEY_NTFY_TOKEN)
        } else {
            store.putString(KEY_NTFY_TOKEN, trimmed)
        }
    }

    fun getNtfyToken(): String? = store.getString(KEY_NTFY_TOKEN)?.takeIf { it.isNotBlank() }

    fun clear() {
        store.remove(KEY_NTFY_TOKEN)
    }

    companion object {
        private const val PREFS_NAME = "push_credentials"
        private const val KEY_ALIAS = "mobilemail_push_credentials_key"
        private const val KEY_NTFY_TOKEN = "ntfy_push_token"
    }
}

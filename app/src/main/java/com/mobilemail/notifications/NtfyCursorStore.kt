package com.mobilemail.notifications

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

internal interface NtfyCursorPreferences {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

internal class SharedPreferencesNtfyCursorPreferences(
    private val preferences: SharedPreferences
) : NtfyCursorPreferences {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit { putString(key, value) }
    }

    override fun remove(key: String) {
        preferences.edit { remove(key) }
    }

    override fun clear() {
        preferences.edit { clear() }
    }

    companion object {
        private const val PREFERENCES_NAME = "ntfy_cursor"

        fun forContext(context: Context): SharedPreferencesNtfyCursorPreferences {
            return SharedPreferencesNtfyCursorPreferences(
                context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            )
        }
    }
}

internal class NtfyCursorStore(
    private val preferences: NtfyCursorPreferences
) {
    fun get(topic: String): String? = preferences.getString(cursorKey(topic))

    fun save(topic: String, messageId: String) {
        val trimmed = messageId.trim()
        if (trimmed.isNotEmpty()) {
            preferences.putString(cursorKey(topic), trimmed)
        }
    }

    fun clear(topic: String) {
        preferences.remove(cursorKey(topic))
    }

    fun clearAll() {
        preferences.clear()
    }

    private fun cursorKey(topic: String): String = "cursor_$topic"
}

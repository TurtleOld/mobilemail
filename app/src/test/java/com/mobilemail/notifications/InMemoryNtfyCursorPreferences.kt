package com.mobilemail.notifications

internal class InMemoryNtfyCursorPreferences : NtfyCursorPreferences {
    private val values = mutableMapOf<String, String>()

    val snapshot: Map<String, String>
        get() = values.toMap()

    override fun getString(key: String): String? = values[key]

    override fun putString(key: String, value: String) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }

    override fun clear() {
        values.clear()
    }
}

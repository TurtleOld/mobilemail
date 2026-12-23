package com.mobilemail.data.security

internal class InMemorySecureKeyValueStore(
    private val failClear: Boolean = false
) : SecureKeyValueStore {
    private val values = mutableMapOf<String, String>()
    private val failures = mutableMapOf<String, SecureReadResult.Failure>()

    fun putFailure(key: String, reason: String, error: Throwable? = null) {
        failures[key] = SecureReadResult.Failure(reason = reason, error = error)
        values[key] = "<unreadable>"
    }

    override fun putString(key: String, value: String?) {
        failures.remove(key)
        if (value == null) {
            values.remove(key)
        } else {
            values[key] = value
        }
    }

    override fun readString(key: String): SecureReadResult<String> {
        failures[key]?.let { return it }
        val value = values[key] ?: return SecureReadResult.Missing
        return SecureReadResult.Value(value)
    }

    override fun putLong(key: String, value: Long?) {
        putString(key, value?.toString())
    }

    override fun readLong(key: String): SecureReadResult<Long> = when (val result = readString(key)) {
        is SecureReadResult.Missing -> SecureReadResult.Missing
        is SecureReadResult.Failure -> result
        is SecureReadResult.Value -> result.value.toLongOrNull()?.let { SecureReadResult.Value(it) }
            ?: SecureReadResult.Failure(reason = "Invalid long value")
    }

    override fun putInt(key: String, value: Int?) {
        putString(key, value?.toString())
    }

    override fun readInt(key: String): SecureReadResult<Int> = when (val result = readString(key)) {
        is SecureReadResult.Missing -> SecureReadResult.Missing
        is SecureReadResult.Failure -> result
        is SecureReadResult.Value -> result.value.toIntOrNull()?.let { SecureReadResult.Value(it) }
            ?: SecureReadResult.Failure(reason = "Invalid integer value")
    }

    override fun putBoolean(key: String, value: Boolean?) {
        putString(key, value?.toString())
    }

    override fun readBoolean(key: String): SecureReadResult<Boolean> = when (val result = readString(key)) {
        is SecureReadResult.Missing -> SecureReadResult.Missing
        is SecureReadResult.Failure -> result
        is SecureReadResult.Value -> result.value.toBooleanStrictOrNull()?.let { SecureReadResult.Value(it) }
            ?: SecureReadResult.Failure(reason = "Invalid boolean value")
    }

    override fun contains(key: String): Boolean = values.containsKey(key) || failures.containsKey(key)

    override fun remove(vararg keys: String) {
        keys.forEach {
            values.remove(it)
            failures.remove(it)
        }
    }

    override fun clear(): Boolean {
        if (failClear) return false
        values.clear()
        failures.clear()
        return true
    }
}

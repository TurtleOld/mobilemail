package com.mobilemail.data.security

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

sealed interface PinConfigState {
    data object Disabled : PinConfigState
    data object Enabled : PinConfigState
    data class Unreadable(val reason: String, val error: Throwable? = null) : PinConfigState
}

sealed interface PinVerificationResult {
    data object Valid : PinVerificationResult
    data object Invalid : PinVerificationResult
    data class Unreadable(val reason: String, val error: Throwable? = null) : PinVerificationResult
}

class PinManager(
    private val secureStore: SecureKeyValueStore
) {

    constructor(context: Context) : this(
        KeystoreSecureStore(
            context = context,
            prefsName = "${PREFS_NAME}_v2",
            keyAlias = "mobilemail_pin_key"
        )
    )

    companion object {
        private const val PREFS_NAME = "pin_preferences"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_VERSION = "pin_version"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LAST_FAILED_ATTEMPT_AT_MILLIS = "last_failed_attempt_at_millis"
        private const val PIN_VERSION_PBKDF2 = 2
        private const val PBKDF2_ITERATIONS = 120_000
        private const val PBKDF2_KEY_LENGTH = 256
        private const val SALT_LENGTH = 16
        const val PIN_LENGTH = 6
        const val MAX_FAILED_ATTEMPTS = 10
    }

    fun savePin(pin: String) {
        val salt = ByteArray(SALT_LENGTH).also { SecureRandom().nextBytes(it) }
        val hash = hashPinPbkdf2(pin, salt)
        secureStore.putString(KEY_PIN_HASH, hash)
        secureStore.putString(KEY_PIN_SALT, Base64.getEncoder().encodeToString(salt))
        secureStore.putInt(KEY_PIN_VERSION, PIN_VERSION_PBKDF2)
        secureStore.putInt(KEY_FAILED_ATTEMPTS, 0)
        secureStore.remove(KEY_LAST_FAILED_ATTEMPT_AT_MILLIS)
    }

    fun readConfigState(): PinConfigState {
        return when (val hashResult = secureStore.readString(KEY_PIN_HASH)) {
            is SecureReadResult.Missing -> PinConfigState.Disabled
            is SecureReadResult.Failure -> PinConfigState.Unreadable(reason = hashResult.reason, error = hashResult.error)
            is SecureReadResult.Value -> readRequiredFormatState()
        }
    }

    private fun readRequiredFormatState(): PinConfigState =
        when (val versionResult = secureStore.readInt(KEY_PIN_VERSION)) {
            is SecureReadResult.Failure -> PinConfigState.Unreadable(
                reason = versionResult.reason,
                error = versionResult.error
            )
            is SecureReadResult.Value -> if (versionResult.value == PIN_VERSION_PBKDF2) {
                readSaltState()
            } else {
                PinConfigState.Enabled
            }
            is SecureReadResult.Missing -> PinConfigState.Enabled
        }

    private fun readSaltState(): PinConfigState = when (val saltResult = readDecodedSalt()) {
        is SecureReadResult.Value -> PinConfigState.Enabled
        is SecureReadResult.Missing -> PinConfigState.Unreadable(reason = "PIN salt is missing")
        is SecureReadResult.Failure -> PinConfigState.Unreadable(
            reason = saltResult.reason,
            error = saltResult.error
        )
    }

    private fun readDecodedSalt(): SecureReadResult<ByteArray> =
        when (val saltResult = secureStore.readString(KEY_PIN_SALT)) {
            is SecureReadResult.Value -> try {
                val decoded = Base64.getMimeDecoder().decode(saltResult.value)
                if (decoded.size == SALT_LENGTH) {
                    SecureReadResult.Value(decoded)
                } else {
                    SecureReadResult.Failure(reason = "Invalid PIN salt length")
                }
            } catch (e: Exception) {
                SecureReadResult.Failure(reason = "Malformed PIN salt", error = e)
            }
            is SecureReadResult.Missing -> SecureReadResult.Failure(reason = "PIN salt is missing")
            is SecureReadResult.Failure -> saltResult
        }

    fun verifyPinResult(pin: String): PinVerificationResult {
        val storedHash = when (val hashResult = secureStore.readString(KEY_PIN_HASH)) {
            is SecureReadResult.Value -> hashResult.value
            is SecureReadResult.Missing -> return PinVerificationResult.Unreadable(reason = "PIN hash is missing")
            is SecureReadResult.Failure -> return PinVerificationResult.Unreadable(
                reason = hashResult.reason,
                error = hashResult.error
            )
        }
        val version = when (val versionResult = secureStore.readInt(KEY_PIN_VERSION)) {
            is SecureReadResult.Value -> versionResult.value
            is SecureReadResult.Missing -> 1
            is SecureReadResult.Failure -> return PinVerificationResult.Unreadable(
                reason = versionResult.reason,
                error = versionResult.error
            )
        }
        return when (version) {
            PIN_VERSION_PBKDF2 -> verifyPbkdf2Result(pin, storedHash)
            else -> if (verifyLegacy(pin, storedHash)) {
                PinVerificationResult.Valid
            } else {
                PinVerificationResult.Invalid
            }
        }
    }

    fun verifyPin(pin: String): Boolean = verifyPinResult(pin) is PinVerificationResult.Valid

    fun isPinEnabled(): Boolean {
        return readConfigState() !is PinConfigState.Disabled
    }

    fun clearPin(): Boolean {
        val wasUnreadable = readConfigState() is PinConfigState.Unreadable
        secureStore.remove(
            KEY_PIN_HASH,
            KEY_PIN_SALT,
            KEY_PIN_VERSION,
            KEY_BIOMETRIC_ENABLED,
            KEY_FAILED_ATTEMPTS,
            KEY_LAST_FAILED_ATTEMPT_AT_MILLIS
        )
        if (wasUnreadable) {
            return secureStore.clear()
        }
        return readConfigState() is PinConfigState.Disabled
    }

    fun isBiometricEnabled(): Boolean {
        return (secureStore.readBoolean(KEY_BIOMETRIC_ENABLED) as? SecureReadResult.Value)?.value ?: false
    }

    fun setBiometricEnabled(enabled: Boolean) {
        secureStore.putBoolean(KEY_BIOMETRIC_ENABLED, enabled)
    }

    fun getFailedAttempts(): Int {
        return (secureStore.readInt(KEY_FAILED_ATTEMPTS) as? SecureReadResult.Value)?.value ?: 0
    }

    fun incrementFailedAttempts(nowMillis: Long = System.currentTimeMillis()): Int {
        val attempts = getFailedAttempts() + 1
        secureStore.putInt(KEY_FAILED_ATTEMPTS, attempts)
        secureStore.putLong(KEY_LAST_FAILED_ATTEMPT_AT_MILLIS, nowMillis)
        return attempts
    }

    fun resetFailedAttempts() {
        secureStore.putInt(KEY_FAILED_ATTEMPTS, 0)
        secureStore.remove(KEY_LAST_FAILED_ATTEMPT_AT_MILLIS)
    }

    fun hasExceededMaxAttempts(): Boolean {
        return getFailedAttempts() >= MAX_FAILED_ATTEMPTS
    }

    fun getRemainingLockoutMillis(nowMillis: Long = System.currentTimeMillis()): Long {
        val lastFailedAt = (secureStore.readLong(KEY_LAST_FAILED_ATTEMPT_AT_MILLIS) as? SecureReadResult.Value)?.value
        return PinLockoutPolicy.remainingDelayMillis(
            attempts = getFailedAttempts(),
            lastFailedAttemptAtMillis = lastFailedAt,
            nowMillis = nowMillis,
        )
    }

    private fun verifyPbkdf2Result(pin: String, storedHash: String): PinVerificationResult {
        val salt = when (val saltResult = readDecodedSalt()) {
            is SecureReadResult.Value -> saltResult.value
            is SecureReadResult.Missing -> return PinVerificationResult.Unreadable(reason = "PIN salt is missing")
            is SecureReadResult.Failure -> return PinVerificationResult.Unreadable(
                reason = saltResult.reason,
                error = saltResult.error
            )
        }
        val inputHash = hashPinPbkdf2(pin, salt)
        return if (MessageDigest.isEqual(storedHash.toByteArray(), inputHash.toByteArray())) {
            PinVerificationResult.Valid
        } else {
            PinVerificationResult.Invalid
        }
    }

    private fun verifyLegacy(pin: String, storedHash: String): Boolean {
        val inputHash = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val matches = MessageDigest.isEqual(storedHash.toByteArray(), inputHash.toByteArray())
        if (matches) {
            savePin(pin)
        }
        return matches
    }

    private fun hashPinPbkdf2(pin: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_LENGTH)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return Base64.getEncoder().encodeToString(factory.generateSecret(spec).encoded)
    }
}

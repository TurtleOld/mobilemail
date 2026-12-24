package com.mobilemail.ui.security

import android.app.Application
import androidx.biometric.BiometricManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinManager
import com.mobilemail.data.security.PinVerificationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PinLockUiState(
    val pin: String = "",
    val error: String? = null,
    val failedAttempts: Int = 0,
    val remainingLockoutMillis: Long = 0L,
    val isUnlocked: Boolean = false,
    val shouldLogout: Boolean = false,
    val isMaxAttemptsExceeded: Boolean = false,
    val isWiping: Boolean = false,
    val hasWipeFailed: Boolean = false,
    val isBiometricEnabled: Boolean = false,
    val isBiometricAvailable: Boolean = false,
    val showBiometricPrompt: Boolean = false,
    val isRecoveryRequired: Boolean = false,
    val recoveryError: String? = null,
    val showResetConfirmation: Boolean = false
)

class PinLockViewModel(
    application: Application,
    private val pinManager: PinManager = PinManager(application),
    private val canUseBiometric: () -> Boolean = {
        BiometricManager.from(application).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS
    },
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(PinLockUiState())
    val uiState: StateFlow<PinLockUiState> = _uiState.asStateFlow()

    init {
        loadPinState()
    }

    private fun loadPinState() {
        when (val configState = pinManager.readConfigState()) {
            is PinConfigState.Unreadable -> {
                _uiState.update {
                    it.copy(
                        pin = "",
                        error = null,
                        isBiometricEnabled = false,
                        isBiometricAvailable = false,
                        showBiometricPrompt = false,
                        isRecoveryRequired = true,
                        recoveryError = configState.reason,
                        showResetConfirmation = false
                    )
                }
            }
            PinConfigState.Disabled -> {
                // Keep lock state closed on recovery screen until user explicitly retries or resets.
                _uiState.update {
                    it.copy(
                        pin = "",
                        error = null,
                        isBiometricEnabled = false,
                        isBiometricAvailable = false,
                        showBiometricPrompt = false,
                        isRecoveryRequired = true,
                        recoveryError = "PIN configuration is no longer present",
                        showResetConfirmation = false
                    )
                }
            }
            PinConfigState.Enabled -> {
                if (pinManager.hasExceededMaxAttempts()) {
                    handleMaxAttemptsExceeded()
                    return
                }
                val canAuthenticate = canUseBiometric()

                // Отпечаток — основной способ входа: запрашиваем его сразу,
                // если устройство поддерживает биометрию. PIN остаётся как fallback.
                _uiState.update {
                    it.copy(
                        pin = "",
                        error = null,
                        failedAttempts = pinManager.getFailedAttempts(),
                        remainingLockoutMillis = pinManager.getRemainingLockoutMillis(),
                        isBiometricEnabled = canAuthenticate,
                        isBiometricAvailable = canAuthenticate,
                        showBiometricPrompt = canAuthenticate,
                        isRecoveryRequired = false,
                        recoveryError = null,
                        showResetConfirmation = false,
                        isMaxAttemptsExceeded = false
                    )
                }
            }
        }
    }

    fun retryReadPinConfig() {
        loadPinState()
    }

    fun requestResetAndLogout() {
        _uiState.update { it.copy(showResetConfirmation = true) }
    }

    fun dismissResetConfirmation() {
        _uiState.update { it.copy(showResetConfirmation = false) }
    }

    fun confirmResetAndLogout() {
        _uiState.update {
            it.copy(
                showResetConfirmation = false,
                error = null,
                shouldLogout = true,
                isMaxAttemptsExceeded = false
            )
        }
    }

    fun onWipeStarted(): Boolean {
        if (_uiState.value.isWiping) return false
        _uiState.update {
            it.copy(
                isWiping = true,
                hasWipeFailed = false,
                shouldLogout = false,
            )
        }
        return true
    }

    fun onLogoutResetFailed() {
        _uiState.update {
            it.copy(
                showResetConfirmation = false,
                shouldLogout = false,
                isWiping = false,
                hasWipeFailed = true,
                error = "Не удалось сбросить настройки PIN. Повторите попытку."
            )
        }
    }

    fun onPinChanged(pin: String) {
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded) return
        if (!canAttemptPin()) return
        if (pin.length <= PinManager.PIN_LENGTH && pin.all { it.isDigit() }) {
            _uiState.update {
                it.copy(pin = pin, error = null)
            }

            if (pin.length == PinManager.PIN_LENGTH) {
                verifyPin(pin)
            }
        }
    }

    fun onPinDigitEntered(digit: String) {
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded) return
        if (!canAttemptPin()) return
        val currentPin = _uiState.value.pin
        if (currentPin.length < PinManager.PIN_LENGTH) {
            val newPin = currentPin + digit
            _uiState.update {
                it.copy(pin = newPin, error = null)
            }

            if (newPin.length == PinManager.PIN_LENGTH) {
                verifyPin(newPin)
            }
        }
    }

    fun onPinDigitDeleted() {
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded) return
        val currentPin = _uiState.value.pin
        if (currentPin.isNotEmpty()) {
            _uiState.update {
                it.copy(pin = currentPin.dropLast(1), error = null)
            }
        }
    }

    private fun verifyPin(pin: String) {
        if (!canAttemptPin()) return
        when (val result = pinManager.verifyPinResult(pin)) {
            PinVerificationResult.Valid -> {
                pinManager.resetFailedAttempts()
                _uiState.update {
                    it.copy(isUnlocked = true, error = null)
                }
            }
            is PinVerificationResult.Unreadable -> {
                _uiState.update {
                    it.copy(
                        pin = "",
                        error = null,
                        isBiometricEnabled = false,
                        isBiometricAvailable = false,
                        showBiometricPrompt = false,
                        isRecoveryRequired = true,
                        recoveryError = result.reason,
                        showResetConfirmation = false
                    )
                }
            }
            PinVerificationResult.Invalid -> {
                val attempts = pinManager.incrementFailedAttempts()
                val remainingAttempts = PinManager.MAX_FAILED_ATTEMPTS - attempts
                val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()

                if (pinManager.hasExceededMaxAttempts()) {
                    handleMaxAttemptsExceeded()
                } else {
                    val delayText = formatDelay(remainingLockoutMillis)
                    _uiState.update {
                        it.copy(
                            pin = "",
                            error = "Неверный PIN-код. Повторите через $delayText. Осталось попыток: $remainingAttempts",
                            failedAttempts = attempts,
                            remainingLockoutMillis = remainingLockoutMillis
                        )
                    }
                }
            }
        }
    }

    private fun canAttemptPin(): Boolean {
        if (_uiState.value.isRecoveryRequired) return false
        val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()
        if (remainingLockoutMillis <= 0L) {
            _uiState.update { it.copy(remainingLockoutMillis = 0L) }
            return true
        }

        _uiState.update {
            it.copy(
                pin = "",
                remainingLockoutMillis = remainingLockoutMillis,
                error = "Слишком много быстрых попыток. Повторите через ${formatDelay(remainingLockoutMillis)}."
            )
        }
        return false
    }

    private fun handleMaxAttemptsExceeded() {
        _uiState.update {
            it.copy(
                pin = "",
                shouldLogout = true,
                isMaxAttemptsExceeded = true,
                isWiping = false,
                hasWipeFailed = false,
                isBiometricEnabled = false,
                isBiometricAvailable = false,
                showBiometricPrompt = false,
                error = "Превышено количество попыток. Выполняется очистка данных и выход."
            )
        }
    }

    fun onBiometricSuccess() {
        if (
            _uiState.value.isRecoveryRequired ||
            _uiState.value.isMaxAttemptsExceeded ||
            pinManager.hasExceededMaxAttempts()
        ) {
            return
        }
        pinManager.resetFailedAttempts()
        _uiState.update {
            it.copy(
                isUnlocked = true,
                showBiometricPrompt = false,
                remainingLockoutMillis = 0L
            )
        }
    }

    fun onBiometricError(errorMessage: String?) {
        _uiState.update {
            it.copy(
                showBiometricPrompt = false,
                error = errorMessage
            )
        }
    }

    fun onBiometricDismissed() {
        _uiState.update {
            it.copy(showBiometricPrompt = false)
        }
    }

    fun requestBiometric() {
        if (
            !_uiState.value.isRecoveryRequired &&
            !_uiState.value.isMaxAttemptsExceeded &&
            _uiState.value.isBiometricEnabled
        ) {
            _uiState.update {
                it.copy(showBiometricPrompt = true)
            }
        }
    }

    fun clearError() {
        _uiState.update {
            it.copy(error = null)
        }
    }

    private fun formatDelay(delayMillis: Long): String {
        val seconds = ((delayMillis + 999L) / 1_000L).coerceAtLeast(1L)
        return if (seconds < 60L) {
            "$seconds сек."
        } else {
            val minutes = (seconds + 59L) / 60L
            "$minutes мин."
        }
    }
}

class PinLockViewModelFactory(
    private val application: Application
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return PinLockViewModel(application) as T
    }
}

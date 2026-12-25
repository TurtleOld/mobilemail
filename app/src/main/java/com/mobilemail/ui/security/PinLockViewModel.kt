package com.mobilemail.ui.security

import android.app.Application
import androidx.biometric.BiometricManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinManager
import com.mobilemail.data.security.PinVerificationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val isVerifying: Boolean = false,
    val isRecoveryRequired: Boolean = false,
    val recoveryError: String? = null,
    val showResetConfirmation: Boolean = false
)

class PinLockViewModel(
    application: Application,
    private val pinManager: PinManager = PinManager(application),
    private val canUseBiometric: () -> Boolean = {
        BiometricManager.from(application).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        ) == BiometricManager.BIOMETRIC_SUCCESS
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
                val isBiometricAvailable = canUseBiometric()
                val isBiometricEnabled = pinManager.isBiometricEnabled() && isBiometricAvailable
                val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()
                val showBiometricPrompt = isBiometricEnabled && remainingLockoutMillis <= 0L

                _uiState.update {
                    it.copy(
                        pin = "",
                        error = null,
                        failedAttempts = pinManager.getFailedAttempts(),
                        remainingLockoutMillis = remainingLockoutMillis,
                        isBiometricEnabled = isBiometricEnabled,
                        isBiometricAvailable = isBiometricAvailable,
                        showBiometricPrompt = showBiometricPrompt,
                        isVerifying = false,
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
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded || _uiState.value.isVerifying) return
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
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded || _uiState.value.isVerifying) return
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
        if (_uiState.value.isRecoveryRequired || _uiState.value.isMaxAttemptsExceeded || _uiState.value.isVerifying) return
        val currentPin = _uiState.value.pin
        if (currentPin.isNotEmpty()) {
            _uiState.update {
                it.copy(pin = currentPin.dropLast(1), error = null)
            }
        }
    }

    private data class PinCheckOutcome(
        val result: PinVerificationResult,
        val attempts: Int = 0,
        val remainingLockoutMillis: Long = 0L,
    )

    private fun verifyPin(pin: String) {
        if (!canAttemptPin() || _uiState.value.isVerifying) return
        _uiState.update { it.copy(isVerifying = true, showBiometricPrompt = false) }
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                if (pinManager.hasExceededMaxAttempts()) {
                    return@withContext PinCheckOutcome(
                        result = PinVerificationResult.Invalid,
                        attempts = pinManager.getFailedAttempts(),
                    )
                }
                val verificationResult = pinManager.verifyPinResult(pin)
                withContext(NonCancellable) {
                    when (verificationResult) {
                        PinVerificationResult.Valid -> {
                            pinManager.resetFailedAttempts()
                            PinCheckOutcome(result = verificationResult)
                        }
                        PinVerificationResult.Invalid -> {
                            val attempts = pinManager.incrementFailedAttempts()
                            PinCheckOutcome(
                                result = verificationResult,
                                attempts = attempts,
                                remainingLockoutMillis = pinManager.getRemainingLockoutMillis(),
                            )
                        }
                        is PinVerificationResult.Unreadable -> PinCheckOutcome(result = verificationResult)
                    }
                }
            }
            when (val result = outcome.result) {
                PinVerificationResult.Valid -> {
                    _uiState.update {
                        it.copy(
                            pin = "",
                            isUnlocked = true,
                            isVerifying = false,
                            remainingLockoutMillis = 0L,
                            error = null
                        )
                    }
                }
                is PinVerificationResult.Unreadable -> {
                    _uiState.update {
                        it.copy(
                            pin = "",
                            error = null,
                            isVerifying = false,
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
                    if (outcome.attempts >= PinManager.MAX_FAILED_ATTEMPTS) {
                        handleMaxAttemptsExceeded()
                    } else {
                        val remainingAttempts = PinManager.MAX_FAILED_ATTEMPTS - outcome.attempts
                        val delayText = formatDelay(outcome.remainingLockoutMillis)
                        _uiState.update {
                            it.copy(
                                pin = "",
                                isVerifying = false,
                                showBiometricPrompt = false,
                                error = "Неверный PIN-код. Повторите через $delayText. Осталось попыток: $remainingAttempts",
                                failedAttempts = outcome.attempts,
                                remainingLockoutMillis = outcome.remainingLockoutMillis
                            )
                        }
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
                showBiometricPrompt = false,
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
                isVerifying = false,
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

    private fun isBiometricDisallowed(): Boolean {
        val state = _uiState.value
        val blockedByState = state.isRecoveryRequired || state.isMaxAttemptsExceeded || !state.isBiometricEnabled
        return blockedByState || pinManager.hasExceededMaxAttempts() || !pinManager.isBiometricEnabled()
    }

    fun onBiometricSuccess() {
        if (isBiometricDisallowed()) {
            _uiState.update { it.copy(showBiometricPrompt = false) }
            return
        }
        val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()
        if (remainingLockoutMillis > 0L) {
            _uiState.update {
                it.copy(
                    showBiometricPrompt = false,
                    remainingLockoutMillis = remainingLockoutMillis,
                    error = "Слишком много быстрых попыток. Повторите через ${formatDelay(remainingLockoutMillis)}."
                )
            }
            return
        }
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
        if (_uiState.value.isVerifying || isBiometricDisallowed()) {
            _uiState.update { it.copy(showBiometricPrompt = false) }
            return
        }
        val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()
        if (remainingLockoutMillis > 0L) {
            _uiState.update {
                it.copy(
                    showBiometricPrompt = false,
                    remainingLockoutMillis = remainingLockoutMillis,
                    error = "Слишком много быстрых попыток. Повторите через ${formatDelay(remainingLockoutMillis)}."
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                remainingLockoutMillis = 0L,
                showBiometricPrompt = true
            )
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

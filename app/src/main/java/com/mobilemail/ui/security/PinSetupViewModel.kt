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

data class PinSetupUiState(
    val isPinEnabled: Boolean = false,
    val isPinSaved: Boolean = false, // PIN уже сохранён в хранилище
    val isBiometricEnabled: Boolean = false,
    val isBiometricAvailable: Boolean = false,
    val pin: String = "",
    val confirmPin: String = "",
    val isConfirmStep: Boolean = false,
    val isConfirmingDisable: Boolean = false,
    val disablePin: String = "",
    val disablePinError: String? = null,
    val isProcessing: Boolean = false,
    val error: String? = null,
    val showSavedMessage: Boolean = false, // Для показа snackbar
    val showBiometricPrompt: Boolean = false
)

class PinSetupViewModel(
    application: Application,
    private val pinManager: PinManager = PinManager(application),
    private val canUseBiometric: () -> Boolean = {
        BiometricManager.from(application).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        ) == BiometricManager.BIOMETRIC_SUCCESS
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(PinSetupUiState())
    val uiState: StateFlow<PinSetupUiState> = _uiState.asStateFlow()

    init {
        val canAuthenticate = canUseBiometric()

        val configState = pinManager.readConfigState()
        val pinEnabled = configState !is PinConfigState.Disabled
        val readError = if (configState is PinConfigState.Unreadable) {
            "Не удалось прочитать настройки PIN. Данные сохранены; повторите попытку или сбросьте PIN."
        } else {
            null
        }
        _uiState.update {
            it.copy(
                isPinEnabled = pinEnabled,
                isPinSaved = pinEnabled, // Если PIN включён или нечитаем, не показываем форму создания
                isBiometricEnabled = pinManager.isBiometricEnabled(),
                isBiometricAvailable = canAuthenticate,
                error = readError
            )
        }
    }

    fun onPinEnabledChanged(enabled: Boolean) {
        if (!enabled) {
            if (_uiState.value.isPinSaved) {
                if (pinManager.hasExceededMaxAttempts()) {
                    _uiState.update {
                        it.copy(
                            isConfirmingDisable = false,
                            disablePin = "",
                            disablePinError = null,
                            error = MAX_ATTEMPTS_ERROR
                        )
                    }
                    return
                }
                _uiState.update {
                    it.copy(
                        isConfirmingDisable = true,
                        disablePin = "",
                        disablePinError = null,
                        error = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isPinEnabled = false,
                        isPinSaved = false,
                        isBiometricEnabled = false,
                        pin = "",
                        confirmPin = "",
                        isConfirmStep = false,
                        error = null
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    isPinEnabled = true,
                    pin = "",
                    confirmPin = "",
                    isConfirmStep = false,
                    isConfirmingDisable = false,
                    disablePin = "",
                    disablePinError = null,
                    error = null
                )
            }
        }
    }

    fun onDisablePinChanged(pin: String) {
        if (pinManager.hasExceededMaxAttempts()) {
            _uiState.update {
                it.copy(disablePin = "", disablePinError = MAX_ATTEMPTS_ERROR)
            }
            return
        }
        if (pin.length <= PinManager.PIN_LENGTH && pin.all { it.isDigit() }) {
            _uiState.update {
                it.copy(disablePin = pin, disablePinError = null)
            }
        }
    }

    fun cancelDisablePin() {
        _uiState.update {
            it.copy(
                isConfirmingDisable = false,
                disablePin = "",
                disablePinError = null
            )
        }
    }

    private data class DisablePinOutcome(
        val result: PinVerificationResult,
        val cleared: Boolean = false,
        val attempts: Int = 0,
        val remainingLockoutMillis: Long = 0L,
    )

    fun confirmDisablePin() {
        val state = _uiState.value
        if (state.isProcessing || !state.isConfirmingDisable) return
        if (pinManager.hasExceededMaxAttempts()) {
            _uiState.update {
                it.copy(
                    disablePin = "",
                    disablePinError = MAX_ATTEMPTS_ERROR
                )
            }
            return
        }
        if (state.disablePin.length != PinManager.PIN_LENGTH) {
            _uiState.update {
                it.copy(disablePinError = "PIN-код должен содержать ${PinManager.PIN_LENGTH} цифр")
            }
            return
        }
        val remainingLockoutMillis = pinManager.getRemainingLockoutMillis()
        if (remainingLockoutMillis > 0L) {
            _uiState.update {
                it.copy(
                    disablePin = "",
                    disablePinError = "Слишком много быстрых попыток. Повторите через ${formatDelay(remainingLockoutMillis)}."
                )
            }
            return
        }
        val pinToVerify = state.disablePin
        _uiState.update { it.copy(isProcessing = true, disablePinError = null) }
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                if (pinManager.hasExceededMaxAttempts()) {
                    return@withContext DisablePinOutcome(
                        result = PinVerificationResult.Invalid,
                        attempts = pinManager.getFailedAttempts(),
                    )
                }
                val verificationResult = pinManager.verifyPinResult(pinToVerify)
                withContext(NonCancellable) {
                    when (verificationResult) {
                        PinVerificationResult.Valid -> {
                            pinManager.resetFailedAttempts()
                            val cleared = pinManager.clearPin()
                            DisablePinOutcome(result = verificationResult, cleared = cleared)
                        }
                        PinVerificationResult.Invalid -> {
                            val attempts = pinManager.incrementFailedAttempts()
                            DisablePinOutcome(
                                result = verificationResult,
                                attempts = attempts,
                                remainingLockoutMillis = pinManager.getRemainingLockoutMillis(),
                            )
                        }
                        is PinVerificationResult.Unreadable -> DisablePinOutcome(result = verificationResult)
                    }
                }
            }
            handleDisablePinOutcome(outcome)
        }
    }

    private fun handleDisablePinOutcome(outcome: DisablePinOutcome) {
        when (outcome.result) {
            PinVerificationResult.Valid -> {
                if (outcome.cleared) {
                    _uiState.update {
                        it.copy(
                            isPinEnabled = false,
                            isPinSaved = false,
                            isBiometricEnabled = false,
                            isConfirmingDisable = false,
                            disablePin = "",
                            disablePinError = null,
                            isProcessing = false,
                            pin = "",
                            confirmPin = "",
                            isConfirmStep = false,
                            error = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            disablePin = "",
                            disablePinError = "Не удалось отключить PIN-код. Повторите попытку."
                        )
                    }
                }
            }
            PinVerificationResult.Invalid -> {
                val message = if (outcome.attempts >= PinManager.MAX_FAILED_ATTEMPTS) {
                    MAX_ATTEMPTS_ERROR
                } else {
                    val remainingAttempts = PinManager.MAX_FAILED_ATTEMPTS - outcome.attempts
                    "Неверный PIN-код. Повторите через ${formatDelay(outcome.remainingLockoutMillis)}. " +
                        "Осталось попыток: $remainingAttempts"
                }
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        disablePin = "",
                        disablePinError = message
                    )
                }
            }
            is PinVerificationResult.Unreadable -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        disablePin = "",
                        disablePinError = "Не удалось прочитать настройки PIN. Данные сохранены."
                    )
                }
            }
        }
    }

    fun onPinChanged(pin: String) {
        if (pin.length <= PinManager.PIN_LENGTH && pin.all { it.isDigit() }) {
            _uiState.update {
                it.copy(pin = pin, error = null)
            }
        }
    }

    fun onConfirmPinChanged(confirmPin: String) {
        if (confirmPin.length <= PinManager.PIN_LENGTH && confirmPin.all { it.isDigit() }) {
            _uiState.update {
                it.copy(confirmPin = confirmPin, error = null)
            }
        }
    }

    fun onPinEntered() {
        val state = _uiState.value
        if (state.pin.length != PinManager.PIN_LENGTH) {
            _uiState.update {
                it.copy(error = "PIN-код должен содержать ${PinManager.PIN_LENGTH} цифр")
            }
            return
        }
        _uiState.update {
            it.copy(isConfirmStep = true, error = null)
        }
    }

    fun onConfirmPinEntered() {
        val state = _uiState.value
        if (state.isProcessing) return
        if (state.confirmPin != state.pin) {
            _uiState.update {
                it.copy(
                    error = "PIN-коды не совпадают",
                    confirmPin = "",
                    isConfirmStep = false,
                    pin = ""
                )
            }
            return
        }
        val pinToSave = state.pin
        _uiState.update { it.copy(isProcessing = true, error = null) }
        viewModelScope.launch {
            withContext(ioDispatcher) {
                pinManager.savePin(pinToSave)
            }
            _uiState.update {
                it.copy(
                    isPinSaved = true,
                    isProcessing = false,
                    showSavedMessage = true,
                    error = null,
                    pin = "",
                    confirmPin = "",
                    isConfirmStep = false
                )
            }
        }
    }

    fun onBiometricToggleRequested(enabled: Boolean) {
        if (enabled) {
            _uiState.update {
                it.copy(showBiometricPrompt = true)
            }
        } else {
            pinManager.setBiometricEnabled(false)
            _uiState.update {
                it.copy(isBiometricEnabled = false)
            }
        }
    }

    fun onBiometricSuccess() {
        pinManager.setBiometricEnabled(true)
        _uiState.update {
            it.copy(
                isBiometricEnabled = true,
                showBiometricPrompt = false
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

    fun resetSavedMessage() {
        _uiState.update {
            it.copy(showSavedMessage = false)
        }
    }

    fun clearError() {
        _uiState.update {
            it.copy(error = null)
        }
    }

    fun goBackToPin() {
        _uiState.update {
            it.copy(
                isConfirmStep = false,
                confirmPin = "",
                pin = ""
            )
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

    private companion object {
        const val MAX_ATTEMPTS_ERROR = "Превышено количество попыток. Доступ к отключению PIN заблокирован."
    }
}

class PinSetupViewModelFactory(
    private val application: Application
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return PinSetupViewModel(application) as T
    }
}

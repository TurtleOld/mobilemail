package com.mobilemail.data.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object PinLockState {
    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked

    private val _isPinEnabled = MutableStateFlow(false)
    val isPinEnabled: StateFlow<Boolean> = _isPinEnabled

    fun update(locked: Boolean) {
        _isLocked.value = locked
    }

    fun updatePinEnabled(enabled: Boolean) {
        _isPinEnabled.value = enabled
    }
}

object PinLockPolicy {
    fun shouldActivatePinGate(
        pinConfigState: PinConfigState,
        hasRestorableSession: Boolean,
    ): Boolean = hasRestorableSession && pinConfigState !is PinConfigState.Disabled

    fun shouldLockOnBackground(
        isChangingConfigurations: Boolean,
        pinConfigState: PinConfigState,
        isOAuthBrowserSessionActive: Boolean,
    ): Boolean {
        if (isChangingConfigurations) return false
        return when (pinConfigState) {
            PinConfigState.Disabled -> false
            is PinConfigState.Unreadable -> true
            PinConfigState.Enabled -> !isOAuthBrowserSessionActive
        }
    }

    fun shouldRedirectToPinLock(
        isPinLocked: Boolean,
        isLockStateActive: Boolean,
        currentRoute: String?,
        pinLockRoute: String,
    ): Boolean = isPinLocked && isLockStateActive && currentRoute != pinLockRoute
}

package com.mobilemail.data.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object PinLockState {
    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked

    fun update(locked: Boolean) {
        _isLocked.value = locked
    }
}

object PinLockPolicy {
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

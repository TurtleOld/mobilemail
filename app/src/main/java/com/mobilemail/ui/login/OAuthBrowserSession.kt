package com.mobilemail.ui.login

import java.util.concurrent.atomic.AtomicBoolean

object OAuthBrowserSession {
    private val active = AtomicBoolean(false)

    fun markActive() {
        active.set(true)
    }

    fun clear() {
        active.set(false)
    }

    fun onAppResumed() {
        clear()
    }

    fun onLoginDisposed(isChangingConfigurations: Boolean) {
        if (!isChangingConfigurations) {
            clear()
        }
    }

    fun onLoginCleared() {
        clear()
    }

    fun isActive(): Boolean = active.get()
}

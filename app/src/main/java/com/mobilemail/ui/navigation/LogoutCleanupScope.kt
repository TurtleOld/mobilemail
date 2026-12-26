package com.mobilemail.ui.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

internal object LogoutCleanupScope {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val activeCleanups = AtomicInteger(0)
    private val _isCleaning = MutableStateFlow(false)
    val isCleaning: StateFlow<Boolean> = _isCleaning.asStateFlow()

    fun launchCleanup(block: suspend () -> Unit): Job {
        if (activeCleanups.incrementAndGet() == 1) {
            _isCleaning.value = true
        }
        return scope.launch {
            try {
                block()
            } finally {
                if (activeCleanups.decrementAndGet() == 0) {
                    _isCleaning.value = false
                }
            }
        }
    }
}

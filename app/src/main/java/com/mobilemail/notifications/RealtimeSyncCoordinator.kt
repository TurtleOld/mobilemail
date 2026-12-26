package com.mobilemail.notifications

import android.util.Log
import com.mobilemail.data.jmap.JmapStateChange
import com.mobilemail.util.LogRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Управляет жизненным циклом единственной активной SSE-подписки JMAP `eventSourceUrl`
 * (single-account). Отменяет соединение при уходе в фон, блокировке PIN или выходе.
 */
class RealtimeSyncCoordinator(
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS
) {
    private var connectionJob: Job? = null
    private var debounceJob: Job? = null
    private var activeAccountKey: String? = null

    fun start(
        scope: CoroutineScope,
        accountKey: String,
        accountId: String,
        listen: suspend (onStateChange: suspend (JmapStateChange) -> Unit) -> Unit,
        triggerDeltaSync: suspend () -> Unit
    ) {
        if (activeAccountKey == accountKey && connectionJob?.isActive == true) {
            return
        }
        stop()
        activeAccountKey = accountKey
        connectionJob = scope.launch {
            try {
                listen { stateChange ->
                    if (stateChange.hasChangesForAccount(accountId)) {
                        scheduleDebouncedSync(scope, triggerDeltaSync)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Realtime sync stopped: ${LogRedactor.redact(e.message)}")
            }
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        connectionJob?.cancel()
        connectionJob = null
        activeAccountKey = null
    }

    fun isRunning(): Boolean = connectionJob?.isActive == true

    private fun scheduleDebouncedSync(
        scope: CoroutineScope,
        triggerDeltaSync: suspend () -> Unit
    ) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            if (debounceMillis > 0L) {
                delay(debounceMillis)
            }
            try {
                triggerDeltaSync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Delta sync after StateChange failed: ${LogRedactor.redact(e.message)}")
            }
        }
    }

    companion object {
        private const val TAG = "RealtimeSyncCoord"
        const val DEFAULT_DEBOUNCE_MILLIS = 500L
    }
}

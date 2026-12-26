package com.mobilemail.notifications

import com.mobilemail.data.preferences.SavedSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object NtfyPushStateLock {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T {
        return mutex.withLock { block() }
    }
}

internal object NtfyPushProcessor {
    suspend fun process(
        topic: String,
        fetchPending: suspend () -> List<NtfyEnvelope>,
        publish: suspend (ResolvedPushNotification) -> PushPublishResult,
        acknowledge: suspend (String) -> Unit,
        isSessionActive: suspend () -> Boolean,
        savedSession: SavedSession? = null,
    ) {
        for (envelope in fetchPending()) {
            val shouldContinue = NtfyPushStateLock.withLock {
                if (!isSessionActive()) {
                    return@withLock false
                }
                val resolved = MobileMailPushOrchestrator.resolvePendingPayloads(
                    topic = topic,
                    envelopes = listOf(envelope),
                    savedSession = savedSession,
                )
                for (notification in resolved) {
                    if (publish(notification) != PushPublishResult.PUBLISHED) {
                        return@withLock false
                    }
                }
                if (!isSessionActive()) {
                    return@withLock false
                }
                envelope.id.takeIf { it.isNotBlank() }?.let { eventId -> acknowledge(eventId) }
                true
            }
            if (!shouldContinue) return
        }
    }
}

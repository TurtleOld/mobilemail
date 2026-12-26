package com.mobilemail.notifications

import com.mobilemail.data.jmap.JmapStateChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeSyncCoordinatorTest {

    @Test
    fun `triggers sync only for matching account and monitored types`() = runTest {
        val coordinator = RealtimeSyncCoordinator(debounceMillis = 0L)
        var syncCalls = 0
        var emit: (suspend (JmapStateChange) -> Unit)? = null

        coordinator.start(
            scope = this,
            accountKey = "https://mail.example.com|user@example.com|acc-1",
            accountId = "acc-1",
            listen = { onChange ->
                emit = onChange
                awaitCancellation()
            },
            triggerDeltaSync = { syncCalls++ }
        )
        advanceUntilIdle()
        assertTrue(coordinator.isRunning())

        // Foreign account -> ignored
        emit?.invoke(JmapStateChange(mapOf("acc-other" to mapOf("Email" to "s1"))))
        advanceUntilIdle()
        assertEquals(0, syncCalls)

        // Unmonitored type -> ignored
        emit?.invoke(JmapStateChange(mapOf("acc-1" to mapOf("CalendarEvent" to "c1"))))
        advanceUntilIdle()
        assertEquals(0, syncCalls)

        // Matching account and Email change -> triggers sync
        emit?.invoke(JmapStateChange(mapOf("acc-1" to mapOf("Email" to "s2"))))
        advanceUntilIdle()
        assertEquals(1, syncCalls)

        coordinator.stop()
        assertFalse(coordinator.isRunning())
    }

    @Test
    fun `stop cancels active listener coroutine immediately`() = runTest {
        val coordinator = RealtimeSyncCoordinator(debounceMillis = 0L)
        var cancelled = false

        coordinator.start(
            scope = this,
            accountKey = "key-1",
            accountId = "acc-1",
            listen = {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            triggerDeltaSync = {}
        )
        advanceUntilIdle()
        assertTrue(coordinator.isRunning())

        coordinator.stop()
        advanceUntilIdle()
        assertTrue("Expected listener coroutine to be cancelled on stop()", cancelled)
        assertFalse(coordinator.isRunning())
    }
}

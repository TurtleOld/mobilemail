package com.mobilemail.data.sync

import androidx.work.ListenableWorker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineQueueWorkerTest {

    @Test
    fun `resolveResult returns retry when summary has failed operations`() {
        val result = OfflineQueueWorker.resolveResult(
            OfflineQueueSummary(
                processedCount = 1,
                failedCount = 2,
                pendingCount = 3
            )
        )

        assertTrue(result is ListenableWorker.Result.Retry)
    }

    @Test
    fun `resolveResult schedules continuation without retry when successful batch leaves pending operations`() = runTest {
        var continuations = 0

        val result = OfflineQueueWorker.resolveResult(
            OfflineQueueSummary(
                processedCount = 25,
                failedCount = 0,
                pendingCount = 5
            )
        ) {
            continuations++
            true
        }

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(1, continuations)
    }

    @Test
    fun `resolveResult retries when continuation scheduling fails`() = runTest {
        val result = OfflineQueueWorker.resolveResult(
            OfflineQueueSummary(
                processedCount = 25,
                failedCount = 0,
                pendingCount = 5
            )
        ) {
            false
        }

        assertTrue(result is ListenableWorker.Result.Retry)
    }

    @Test
    fun `resolveResult keeps retry backoff on failures without scheduling continuation`() = runTest {
        var continuations = 0

        val result = OfflineQueueWorker.resolveResult(
            OfflineQueueSummary(
                processedCount = 0,
                failedCount = 1,
                pendingCount = 5
            )
        ) {
            continuations++
            true
        }

        assertTrue(result is ListenableWorker.Result.Retry)
        assertEquals(0, continuations)
    }

    @Test
    fun `resolveResult returns success when no failed operations`() {
        val result = OfflineQueueWorker.resolveResult(
            OfflineQueueSummary(
                processedCount = 3,
                failedCount = 0,
                pendingCount = 0
            )
        )

        assertTrue(result is ListenableWorker.Result.Success)
    }
}

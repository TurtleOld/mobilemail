package com.mobilemail.data.sync

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MailSyncWorkerTest {

    @Test
    fun `resolveResult retries when at least one account fails`() {
        val result = MailSyncWorker.resolveResult(
            MailSyncSummary(syncedCount = 1, failedCount = 1, skippedCount = 0)
        )

        assertEquals(ListenableWorker.Result.retry(), result)
    }

    @Test
    fun `resolveResult succeeds when accounts sync or skip without failures`() {
        val result = MailSyncWorker.resolveResult(
            MailSyncSummary(syncedCount = 1, failedCount = 0, skippedCount = 1)
        )

        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun `push triggers during active sync coalesce into one pending run`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = MailSyncWorkPolicy.UNIQUE_ONE_TIME
        val policy = MailSyncWorkPolicy.oneTimeExistingWorkPolicy()
        var runs = 0
        runtime.onWork(uniqueName) {
            runs++
            if (runs == 1) {
                repeat(100) {
                    assertTrue(scheduler.schedule(Unit, uniqueName, policy))
                }
                assertEquals(1, runtime.countInState(uniqueName, WorkInfo.State.BLOCKED))
                assertTrue(scheduler.schedule(Unit, uniqueName, policy))
                assertEquals(1, runtime.queuedCount(uniqueName))
            }
            ListenableWorker.Result.success()
        }

        assertTrue(scheduler.schedule(Unit, uniqueName, policy))
        val results = runtime.runAll(uniqueName)

        assertEquals(2, results.size)
        assertTrue(results.all { it is ListenableWorker.Result.Success })
        assertEquals(2, runs)
        assertEquals(2, runtime.enqueueCount(uniqueName))
        assertTrue(runtime.enqueuedPolicies.all { it == ExistingWorkPolicy.APPEND_OR_REPLACE })
    }
}

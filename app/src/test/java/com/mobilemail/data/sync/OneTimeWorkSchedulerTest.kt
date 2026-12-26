package com.mobilemail.data.sync

import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneTimeWorkSchedulerTest {

    @Test
    fun `queued work prevents duplicate enqueue`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.addWork(uniqueName, WorkInfo.State.ENQUEUED)
        repeat(100) {
            assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        }

        assertEquals(0, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `blocked work coalesces triggers into one pending run`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.addBlocked(uniqueName)
        repeat(100) {
            assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        }

        assertEquals(0, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `concurrent triggers create one queued run`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
        val enqueueEntered = CompletableDeferred<Unit>()
        val releaseEnqueue = CompletableDeferred<Unit>()
        runtime.beforeEnqueue = {
            enqueueEntered.complete(Unit)
            releaseEnqueue.await()
        }

        val first = async { scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY) }
        enqueueEntered.await()
        val second = async { scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY) }
        runCurrent()

        assertFalse("second trigger must wait for the first enqueue to finish", second.isCompleted)
        releaseEnqueue.complete(Unit)
        assertTrue(first.await())
        assertTrue(second.await())
        assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        assertEquals(1, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `one time work request requires connected network and exponential backoff`() {
        val request = OfflineQueueWorkPolicy.buildOneTimeWorkRequest()

        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)
        assertEquals(BackoffPolicy.EXPONENTIAL, request.workSpec.backoffPolicy)
        assertEquals(
            TimeUnit.SECONDS.toMillis(OfflineQueueWorkPolicy.BACKOFF_DELAY_SECONDS),
            request.workSpec.backoffDelayDuration
        )
        assertEquals(OfflineQueueWorker::class.java.name, request.workSpec.workerClassName)
    }

    @Test
    fun `periodic work request requires connected network`() {
        val request = OfflineQueueWorkPolicy.buildPeriodicWorkRequest()

        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)
        assertEquals(
            TimeUnit.MINUTES.toMillis(OfflineQueueWorkPolicy.PERIODIC_INTERVAL_MINUTES),
            request.workSpec.intervalDuration
        )
        assertEquals(OfflineQueueWorker::class.java.name, request.workSpec.workerClassName)
    }

    @Test
    fun `enqueue failure does not stick and next trigger schedules once`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.failNextEnqueue = true
        assertFalse(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        repeat(100) {
            assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        }

        assertEquals(1, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `state query failure falls back to direct enqueue and keeps coalescing`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.failNextStateQuery = true
        val fallbackResult = scheduler.scheduleWithFallback(Unit, uniqueName, DEFAULT_POLICY) {
            runtime.enqueue(uniqueName, DEFAULT_POLICY)
        }
        repeat(100) {
            assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        }

        assertTrue(fallbackResult)
        assertEquals(1, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `fallback enqueue failure returns false`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.failNextStateQuery = true
        runtime.failNextEnqueue = true
        val result = scheduler.scheduleWithFallback(Unit, uniqueName, DEFAULT_POLICY) {
            runtime.enqueue(uniqueName, DEFAULT_POLICY)
        }

        assertFalse(result)
        assertEquals(0, runtime.enqueueCount(uniqueName))
    }

    @Test
    fun `failed predecessor cancels blocked continuation and next trigger schedules new run`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
        var runs = 0
        runtime.onWork(uniqueName) {
            runs++
            if (runs == 1) {
                assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
                assertEquals(1, runtime.countInState(uniqueName, WorkInfo.State.BLOCKED))
                ListenableWorker.Result.failure()
            } else {
                ListenableWorker.Result.success()
            }
        }

        assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        val firstResult = runtime.runNext(uniqueName)
        assertTrue(firstResult is ListenableWorker.Result.Failure)
        assertEquals(1, runtime.countInState(uniqueName, WorkInfo.State.CANCELLED))
        assertEquals(0, runtime.queuedCount(uniqueName))
        assertEquals(2, runtime.enqueueCount(uniqueName))
        assertTrue(scheduler.schedule(Unit, uniqueName, DEFAULT_POLICY))
        assertEquals(3, runtime.enqueueCount(uniqueName))

        val results = runtime.runAll(uniqueName)

        assertEquals(1, results.size)
        assertTrue(results.single() is ListenableWorker.Result.Success)
        assertEquals(2, runs)
    }

    @Test
    fun `periodic work does not interfere with one time coalescing`() = runTest {
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val periodicName = OfflineQueueWorkPolicy.UNIQUE_PERIODIC
        val oneTimeName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME

        runtime.addWork(periodicName, WorkInfo.State.ENQUEUED)
        repeat(100) {
            assertTrue(scheduler.schedule(Unit, oneTimeName, DEFAULT_POLICY))
        }

        assertEquals(1, runtime.enqueueCount(oneTimeName))
        assertEquals(1, runtime.queuedCount(oneTimeName))
        assertEquals(1, runtime.queuedCount(periodicName))
    }

    private companion object {
        val DEFAULT_POLICY: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
    }
}

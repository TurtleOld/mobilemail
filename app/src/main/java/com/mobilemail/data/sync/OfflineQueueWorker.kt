package com.mobilemail.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters

class OfflineQueueWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val summary = OfflineQueueManager.processPending(applicationContext as android.app.Application)
        return resolveResult(summary) { scheduleContinuation(applicationContext) }
    }

    companion object {
        private val oneTimeScheduler = workManagerOneTimeScheduler(
            OfflineQueueWorkPolicy::buildOneTimeWorkRequest
        )

        internal fun resolveResult(summary: OfflineQueueSummary): Result {
            return if (summary.failedCount > 0) Result.retry() else Result.success()
        }

        internal suspend fun resolveResult(
            summary: OfflineQueueSummary,
            scheduleContinuation: suspend () -> Boolean
        ): Result {
            if (summary.failedCount > 0) return Result.retry()
            if (summary.pendingCount > 0 && !scheduleContinuation()) return Result.retry()
            return resolveResult(summary)
        }

        internal suspend fun scheduleContinuation(context: Context): Boolean {
            val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
            val policy = OfflineQueueWorkPolicy.oneTimeExistingWorkPolicy()
            return oneTimeScheduler.scheduleWithFallback(
                target = context,
                uniqueName = uniqueName,
                policy = policy
            ) {
                enqueueWorkManagerOneTimeWork(
                    context = context,
                    uniqueName = uniqueName,
                    policy = policy,
                    buildRequest = OfflineQueueWorkPolicy::buildOneTimeWorkRequest
                )
            }
        }

        fun schedulePeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                OfflineQueueWorkPolicy.UNIQUE_PERIODIC,
                OfflineQueueWorkPolicy.periodicExistingWorkPolicy(),
                OfflineQueueWorkPolicy.buildPeriodicWorkRequest()
            )
        }
    }
}

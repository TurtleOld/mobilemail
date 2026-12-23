package com.mobilemail.data.sync

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class OneTimeWorkScheduler<T>(
    private val getStates: suspend (T, String) -> List<WorkInfo.State>,
    private val enqueue: suspend (T, String, ExistingWorkPolicy) -> Boolean
) {
    private val mutex = Mutex()

    suspend fun schedule(target: T, uniqueName: String, policy: ExistingWorkPolicy): Boolean {
        return scheduleInternal(target, uniqueName, policy, fallbackEnqueue = null)
    }

    suspend fun scheduleWithFallback(
        target: T,
        uniqueName: String,
        policy: ExistingWorkPolicy,
        fallbackEnqueue: suspend () -> Boolean
    ): Boolean {
        return scheduleInternal(target, uniqueName, policy, fallbackEnqueue)
    }

    private suspend fun scheduleInternal(
        target: T,
        uniqueName: String,
        policy: ExistingWorkPolicy,
        fallbackEnqueue: (suspend () -> Boolean)?
    ): Boolean {
        return mutex.withLock {
            val states = try {
                getStates(target, uniqueName)
            } catch (error: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (_: Exception) {
                null
            }
            if (states != null) {
                if (states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }) {
                    return@withLock true
                }
                if (enqueueSafely { enqueue(target, uniqueName, policy) }) {
                    return@withLock true
                }
            }
            fallbackEnqueue?.let { fallback -> enqueueSafely(fallback) } ?: false
        }
    }

    private suspend fun enqueueSafely(action: suspend () -> Boolean): Boolean {
        return try {
            action()
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        } catch (_: Exception) {
            false
        }
    }
}

internal fun workManagerOneTimeScheduler(
    buildRequest: () -> OneTimeWorkRequest
): OneTimeWorkScheduler<Context> {
    return OneTimeWorkScheduler(
        getStates = { context, uniqueName -> workManagerStates(context, uniqueName) },
        enqueue = { context, uniqueName, policy ->
            enqueueWorkManagerOneTimeWork(context, uniqueName, policy, buildRequest)
        }
    )
}

internal suspend fun enqueueWorkManagerOneTimeWork(
    context: Context,
    uniqueName: String,
    policy: ExistingWorkPolicy,
    buildRequest: () -> OneTimeWorkRequest
): Boolean {
    WorkManager.getInstance(context).enqueueUniqueWork(
        uniqueName,
        policy,
        buildRequest()
    ).await()
    return true
}

private suspend fun workManagerStates(context: Context, uniqueName: String): List<WorkInfo.State> {
    return WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(uniqueName)
        .first()
        .map { it.state }
}

package com.mobilemail.data.sync

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.WorkInfo

internal class FakeOneTimeWorkManager {
    private class Work(
        val uniqueName: String,
        var state: WorkInfo.State,
        val execute: suspend () -> ListenableWorker.Result,
        val successors: MutableList<Work> = mutableListOf()
    )

    private val works = mutableListOf<Work>()
    private val actions = mutableMapOf<String, suspend () -> ListenableWorker.Result>()
    private val enqueuedCounts = mutableMapOf<String, Int>()
    private val executedCounts = mutableMapOf<String, Int>()
    val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()
    var failNextEnqueue = false
    var failNextStateQuery = false
    var beforeEnqueue: (suspend () -> Unit)? = null

    fun onWork(uniqueName: String, execute: suspend () -> ListenableWorker.Result) {
        actions[uniqueName] = execute
    }

    fun addWork(uniqueName: String, state: WorkInfo.State) {
        works += Work(
            uniqueName = uniqueName,
            state = state,
            execute = { ListenableWorker.Result.success() }
        )
    }

    fun addRunning(uniqueName: String) = addWork(uniqueName, WorkInfo.State.RUNNING)

    fun addBlocked(uniqueName: String) = addWork(uniqueName, WorkInfo.State.BLOCKED)

    suspend fun states(uniqueName: String): List<WorkInfo.State> {
        if (failNextStateQuery) {
            failNextStateQuery = false
            error("state query failed")
        }
        return works.filter { it.uniqueName == uniqueName }.map { it.state }
    }

    suspend fun enqueue(uniqueName: String, policy: ExistingWorkPolicy): Boolean {
        beforeEnqueue?.let { block ->
            beforeEnqueue = null
            block()
        }
        if (failNextEnqueue) {
            failNextEnqueue = false
            error("enqueue failed")
        }
        enqueuedCounts[uniqueName] = (enqueuedCounts[uniqueName] ?: 0) + 1
        enqueuedPolicies += policy
        val predecessor = works.lastOrNull {
            it.uniqueName == uniqueName && it.state in UNFINISHED_STATES
        }
        val work = Work(
            uniqueName = uniqueName,
            state = if (predecessor == null) WorkInfo.State.ENQUEUED else WorkInfo.State.BLOCKED,
            execute = { actions[uniqueName]?.invoke() ?: ListenableWorker.Result.success() }
        )
        predecessor?.successors?.add(work)
        works += work
        return true
    }

    suspend fun runNext(uniqueName: String): ListenableWorker.Result? {
        val work = works.firstOrNull {
            it.uniqueName == uniqueName && it.state == WorkInfo.State.ENQUEUED
        } ?: return null
        work.state = WorkInfo.State.RUNNING
        executedCounts[uniqueName] = (executedCounts[uniqueName] ?: 0) + 1
        val result = work.execute()
        when (result) {
            is ListenableWorker.Result.Success -> {
                work.state = WorkInfo.State.SUCCEEDED
                work.successors.forEach { successor ->
                    if (successor.state == WorkInfo.State.BLOCKED) {
                        successor.state = WorkInfo.State.ENQUEUED
                    }
                }
            }
            is ListenableWorker.Result.Retry -> {
                work.state = WorkInfo.State.ENQUEUED
            }
            else -> {
                work.state = WorkInfo.State.FAILED
                cancelSuccessors(work)
            }
        }
        return result
    }

    suspend fun runAll(uniqueName: String, maxRuns: Int = 10): List<ListenableWorker.Result> {
        val results = mutableListOf<ListenableWorker.Result>()
        repeat(maxRuns) {
            val result = runNext(uniqueName) ?: return results
            results += result
        }
        return results
    }

    fun enqueueCount(uniqueName: String): Int = enqueuedCounts[uniqueName] ?: 0

    fun queuedCount(uniqueName: String): Int {
        return countInState(uniqueName, WorkInfo.State.ENQUEUED) +
            countInState(uniqueName, WorkInfo.State.BLOCKED)
    }

    fun countInState(uniqueName: String, state: WorkInfo.State): Int {
        return works.count { it.uniqueName == uniqueName && it.state == state }
    }

    fun executedCount(uniqueName: String): Int = executedCounts[uniqueName] ?: 0

    fun scheduler(): OneTimeWorkScheduler<Unit> = OneTimeWorkScheduler(
        getStates = { _, uniqueName -> states(uniqueName) },
        enqueue = { _, uniqueName, policy -> enqueue(uniqueName, policy) }
    )

    private fun cancelSuccessors(work: Work) {
        work.successors.forEach { successor ->
            successor.state = WorkInfo.State.CANCELLED
            cancelSuccessors(successor)
        }
    }

    private companion object {
        val UNFINISHED_STATES = setOf(
            WorkInfo.State.RUNNING,
            WorkInfo.State.ENQUEUED,
            WorkInfo.State.BLOCKED
        )
    }
}

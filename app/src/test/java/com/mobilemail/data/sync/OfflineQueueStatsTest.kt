package com.mobilemail.data.sync

import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.domain.common.Result
import com.mobilemail.ui.messages.MessagesUiState
import com.mobilemail.ui.messages.withQueueStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineQueueStatsTest {
    private val server = "https://mail.example"
    private val email = "user@example.com"

    @Test
    fun `single failed operation is counted once in messages screen state and stats`() = runTest {
        val stats = OfflineQueueManager.statsFor(
            listOf(queueOperation(id = 1, status = OfflineQueueManager.STATUS_FAILED))
        )

        val uiState = MessagesUiState().withQueueStats(stats)

        assertEquals("messages screen pending counter", 1, uiState.pendingQueueCount)
        assertEquals("messages screen attention counter", 0, uiState.queueAttentionCount)
        assertEquals("failed count", 1, stats.failedCount)
        assertEquals("pending count excludes failed", 0, stats.pendingCount)
        assertEquals("total count", 1, stats.totalCount)
        assertEquals(
            "messages screen counters cover every operation",
            stats.totalCount,
            uiState.pendingQueueCount + uiState.queueAttentionCount
        )
    }

    @Test
    fun `mixed queue counts every status once and ignores other accounts and servers`() = runTest {
        val currentAccount = listOf(
            queueOperation(id = 1, status = OfflineQueueManager.STATUS_PENDING),
            queueOperation(id = 2, status = OfflineQueueManager.STATUS_IN_FLIGHT),
            queueOperation(id = 3, status = OfflineQueueManager.STATUS_RUNNING),
            queueOperation(id = 4, status = OfflineQueueManager.STATUS_SUBMITTING),
            queueOperation(id = 5, status = OfflineQueueManager.STATUS_FAILED),
            queueOperation(id = 6, status = OfflineQueueManager.STATUS_PERMANENT_FAILED),
            queueOperation(id = 7, status = OfflineQueueManager.STATUS_UNKNOWN_OUTCOME)
        )
        val otherAccount = listOf(
            queueOperation(id = 10, status = OfflineQueueManager.STATUS_FAILED, email = "other@example.com"),
            queueOperation(id = 11, status = OfflineQueueManager.STATUS_PENDING, server = "https://other.example")
        )
        val dao = FakePendingOperationDao(currentAccount + otherAccount)

        val stats = OfflineQueueManager.statsForAccount(dao, server, email)
        val uiState = MessagesUiState().withQueueStats(stats)

        assertEquals("pending and active statuses", 4, stats.pendingCount)
        assertEquals("failed status", 1, stats.failedCount)
        assertEquals("permanent failures", 1, stats.permanentFailedCount)
        assertEquals("unknown outcomes", 1, stats.unknownOutcomeCount)
        assertEquals("total account operations", 7, stats.totalCount)
        assertEquals("messages screen pending counter", 5, uiState.pendingQueueCount)
        assertEquals("messages screen attention counter", 2, uiState.queueAttentionCount)
        assertEquals(
            "each operation belongs to exactly one stats bucket",
            stats.totalCount,
            stats.pendingCount + stats.failedCount + stats.permanentFailedCount + stats.unknownOutcomeCount
        )
        assertEquals(
            "messages screen counters cover every operation",
            stats.totalCount,
            uiState.pendingQueueCount + uiState.queueAttentionCount
        )
    }

    @Test
    fun `observation flow updates after queue writes and stays isolated by account and server`() = runTest {
        val dao = FakePendingOperationDao(
            listOf(
                queueOperation(id = 1, status = OfflineQueueManager.STATUS_PENDING),
                queueOperation(id = 2, status = OfflineQueueManager.STATUS_FAILED, email = "other@example.com"),
                queueOperation(id = 3, status = OfflineQueueManager.STATUS_RUNNING, server = "https://other.example")
            )
        )
        val observed = mutableListOf<List<Pair<Long, String>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dao.observeForAccount(server, email).collect { operations ->
                observed += operations.map { it.id to it.status }
            }
        }

        runCurrent()
        assertEquals(
            "initial account queue",
            listOf(listOf(1L to OfflineQueueManager.STATUS_PENDING)),
            observed
        )

        dao.insert(queueOperation(id = 4, status = OfflineQueueManager.STATUS_RUNNING))
        runCurrent()
        assertEquals(
            "inserted operation appears",
            listOf(
                1L to OfflineQueueManager.STATUS_PENDING,
                4L to OfflineQueueManager.STATUS_RUNNING
            ),
            observed.last()
        )

        dao.updateStatus(
            id = 4,
            status = OfflineQueueManager.STATUS_FAILED,
            attemptCount = 1,
            lastError = "timeout",
            updatedAt = 10
        )
        runCurrent()
        assertEquals(
            "updated status appears",
            listOf(
                1L to OfflineQueueManager.STATUS_PENDING,
                4L to OfflineQueueManager.STATUS_FAILED
            ),
            observed.last()
        )

        dao.deleteById(1)
        runCurrent()
        assertEquals(
            "deleted operation disappears",
            listOf(4L to OfflineQueueManager.STATUS_FAILED),
            observed.last()
        )

        val emissionsBeforeOtherAccountWrite = observed.size
        dao.insert(queueOperation(id = 5, status = OfflineQueueManager.STATUS_PENDING, email = "other@example.com"))
        runCurrent()
        assertEquals("other account write is ignored", emissionsBeforeOtherAccountWrite, observed.size)

        job.cancel()
    }

    @Test
    fun `sync summary reports processed count only for current server and email`() = runTest {
        val otherServer = "https://other.example"
        val dao = FakePendingOperationDao(
            listOf(
                queueOperation(id = 1, status = OfflineQueueManager.STATUS_PENDING),
                queueOperation(id = 2, status = OfflineQueueManager.STATUS_PENDING, email = "other@example.com"),
                queueOperation(id = 3, status = OfflineQueueManager.STATUS_PENDING, server = otherServer)
            )
        )

        val summary = OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
            Result.Success(Unit)
        }

        assertEquals("current account processed", 1, summary.processedCountFor(server, email))
        assertEquals("other email processed", 1, summary.processedCountFor(server, "other@example.com"))
        assertEquals("same email on other server processed", 1, summary.processedCountFor(otherServer, email))
        assertEquals("total processed", 3, summary.processedCount)
    }

    private fun queueOperation(
        id: Long,
        status: String,
        server: String = this.server,
        email: String = this.email
    ) = PendingOperationEntity(
        id = id,
        type = OfflineQueueManager.TYPE_DELETE,
        server = server,
        email = email,
        accountId = "account",
        payload = """{"messageId":"message-$id"}""",
        status = status,
        attemptCount = 0,
        lastError = null,
        createdAt = id,
        updatedAt = id
    )
}

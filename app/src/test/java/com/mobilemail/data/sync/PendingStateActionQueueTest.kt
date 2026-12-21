@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.data.sync

import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingStateActionQueueTest {

    @Test
    fun `worker does not reset or execute active direct action`() = runTest {
        val dao = FakePendingOperationDao(emptyList())
        val actionId = PendingStateActionQueue.begin(
            dao = dao,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = true)
        )
        try {
            val attempts = mutableListOf<Long>()

            val summary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
                attempts += pending.id
                Result.Success(Unit)
            }

            assertEquals(emptyList<Long>(), attempts)
            assertEquals(OfflineQueueManager.STATUS_IN_FLIGHT, dao.operation(actionId)?.status)
            assertEquals(0, summary.processedCount)
        } finally {
            PendingStateActionQueue.discard(dao, actionId)
            PendingStateActionQueue.release(actionId)
        }
    }

    @Test
    fun `worker waits for active direct request before processing same message`() = runTest {
        val dao = FakePendingOperationDao(listOf(pendingMarkRead(id = 1, isRead = true)))
        val workerStarted = CompletableDeferred<Unit>()
        val releaseWorker = CompletableDeferred<Unit>()
        val worker = launch {
            OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
                workerStarted.complete(Unit)
                releaseWorker.await()
                Result.Success(Unit)
            }
        }
        workerStarted.await()

        val newer = async {
            PendingStateActionQueue.begin(
                dao = dao,
                type = OfflineQueueManager.TYPE_MARK_READ,
                server = SERVER,
                email = EMAIL,
                accountId = ACCOUNT,
                payload = markReadPayload(MESSAGE_ID, isRead = false)
            )
        }
        runCurrent()
        assertFalse(newer.isCompleted)

        releaseWorker.complete(Unit)
        worker.join()
        val newerId = newer.await()
        try {
            PendingStateActionQueue.complete(dao, newerId)
        } finally {
            PendingStateActionQueue.release(newerId)
        }

        assertNull(dao.operation(1L))
        assertNull(dao.operation(newerId))
    }

    @Test
    fun `newer direct success removes older requeued action`() = runTest {
        val dao = FakePendingOperationDao(emptyList())
        val olderId = PendingStateActionQueue.begin(
            dao = dao,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = true)
        )
        try {
            assertTrue(PendingStateActionQueue.requeue(dao, olderId))
        } finally {
            PendingStateActionQueue.release(olderId)
        }
        val newerId = PendingStateActionQueue.begin(
            dao = dao,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = false)
        )
        try {
            assertNotNull(dao.operation(olderId))
            PendingStateActionQueue.complete(dao, newerId)
        } finally {
            PendingStateActionQueue.release(newerId)
        }

        assertNull(dao.operation(olderId))
        assertNull(dao.operation(newerId))
        assertEquals(emptyList<PendingOperationEntity>(), dao.getAll())
    }

    @Test
    fun `permanent rejection of newer direct action keeps older pending action`() = runTest {
        val older = pendingMarkRead(id = 1, isRead = true)
        val dao = FakePendingOperationDao(listOf(older))
        val newerId = PendingStateActionQueue.begin(
            dao = dao,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = false)
        )
        try {
            assertNotNull(dao.operation(older.id))
            PendingStateActionQueue.discard(dao, newerId)
        } finally {
            PendingStateActionQueue.release(newerId)
        }

        assertEquals(OfflineQueueManager.STATUS_PENDING, dao.operation(older.id)?.status)
        assertNull(dao.operation(newerId))
    }

    @Test
    fun `requeue of newer direct action removes older action`() = runTest {
        val older = pendingMarkRead(id = 1, isRead = true)
        val dao = FakePendingOperationDao(listOf(older))
        val newerId = PendingStateActionQueue.begin(
            dao = dao,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = false)
        )
        try {
            assertNotNull(dao.operation(older.id))
            assertTrue(PendingStateActionQueue.requeue(dao, newerId))
        } finally {
            PendingStateActionQueue.release(newerId)
        }

        assertNull(dao.operation(older.id))
        assertEquals(OfflineQueueManager.STATUS_PENDING, dao.operation(newerId)?.status)
    }

    private fun pendingMarkRead(id: Long, isRead: Boolean): PendingOperationEntity =
        PendingOperationEntity(
            id = id,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = SERVER,
            email = EMAIL,
            accountId = ACCOUNT,
            payload = markReadPayload(MESSAGE_ID, isRead = isRead),
            status = OfflineQueueManager.STATUS_PENDING,
            attemptCount = 0,
            lastError = null,
            createdAt = id,
            updatedAt = id
        )

    private fun markReadPayload(messageId: String, isRead: Boolean): String =
        JSONObject().put("messageId", messageId).put("isRead", isRead).toString()

    private companion object {
        const val SERVER = "https://example.com"
        const val EMAIL = "user@example.com"
        const val ACCOUNT = "account"
        const val MESSAGE_ID = "message-1"
    }
}

package com.mobilemail.data.sync

import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import com.mobilemail.data.jmap.SendOutcomeUnknownException
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.FileNotFoundException

class OfflineQueueManagerProcessTest {

    @Test
    fun `send with missing attachment is marked failed and the next operation is still processed`() = runTest {
        val missingPath = "/tmp/mobilemail-missing-${System.nanoTime()}/attachment.bin"
        val send = operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload(missingPath))
        val delete = operation(id = 2, type = OfflineQueueManager.TYPE_DELETE)
        val dao = FakePendingOperationDao(listOf(send, delete))
        val processed = mutableListOf<Long>()

        val summary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            if (pending.type == OfflineQueueManager.TYPE_SEND) {
                val path = JSONObject(pending.payload)
                    .getJSONArray("attachments")
                    .getJSONObject(0)
                    .getString("localFilePath")
                OfflineAttachmentStorage.read(path)
                Result.Success(Unit)
            } else {
                processed += pending.id
                Result.Success(Unit)
            }
        }

        assertThrows(FileNotFoundException::class.java) { OfflineAttachmentStorage.read(missingPath) }
        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(1)?.status)
        assertNull(dao.operation(2))
        assertEquals(listOf(2L), processed)
        assertEquals(1, summary.processedCount)
        assertEquals(1, summary.failedCount)
    }

    @Test
    fun `worker uses fresh attempt count after manual retry resets it before claim`() = runTest {
        val base = FakePendingOperationDao(
            listOf(
                operation(
                    id = 11,
                    type = OfflineQueueManager.TYPE_TOGGLE_STAR,
                    status = OfflineQueueManager.STATUS_FAILED,
                    attemptCount = 7
                )
            )
        )
        val dao = object : PendingOperationDao by base {
            override suspend fun claimRunning(id: Long, updatedAt: Long): Int {
                val claimed = base.claimRunning(id, updatedAt)
                if (claimed > 0) {
                    base.updateStatus(id, OfflineQueueManager.STATUS_RUNNING, 0, null, updatedAt)
                }
                return claimed
            }
        }

        OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
            Result.Error(IOException("временный сбой"))
        }

        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.getById(11)?.status)
        assertEquals(1, dao.getById(11)?.attemptCount)
    }

    @Test
    fun `operation left running by a killed process is processed again`() = runTest {
        val stuck = operation(id = 7, type = OfflineQueueManager.TYPE_DELETE, status = OfflineQueueManager.STATUS_RUNNING)
        val dao = FakePendingOperationDao(listOf(stuck))
        val processed = mutableListOf<Long>()

        val summary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            processed += pending.id
            Result.Success(Unit)
        }

        assertEquals(1, dao.resetRunningCalls)
        assertEquals(listOf(7L), processed)
        assertNull(dao.operation(7))
        assertEquals(1, summary.processedCount)
    }

    @Test
    fun `send interrupted before the submission request stays retryable`() = runTest {
        val send = operation(id = 3, type = OfflineQueueManager.TYPE_SEND, status = OfflineQueueManager.STATUS_RUNNING)
        val dao = FakePendingOperationDao(listOf(send))
        val processed = mutableListOf<Long>()

        OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            processed += pending.id
            Result.Success(Unit)
        }

        assertEquals(listOf(3L), processed)
        assertNull(dao.operation(3))
    }

    @Test
    fun `send interrupted after the submission request becomes unknown outcome`() = runTest {
        val interrupted = operation(
            id = 4,
            type = OfflineQueueManager.TYPE_SEND,
            status = OfflineQueueManager.STATUS_SUBMITTING
        )
        val dao = FakePendingOperationDao(listOf(interrupted))
        val processed = mutableListOf<Long>()

        val summary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            processed += pending.id
            Result.Success(Unit)
        }

        assertEquals(emptyList<Long>(), processed)
        assertEquals(OfflineQueueManager.STATUS_UNKNOWN_OUTCOME, dao.operation(4)?.status)
        assertEquals(1, summary.unknownOutcomeCount)
        assertEquals(OfflineQueueManager.TYPE_SEND, dao.operation(4)?.type)
    }

    @Test
    fun `unknown send outcome is excluded from subsequent retries`() = runTest {
        val send = operation(id = 5, type = OfflineQueueManager.TYPE_SEND)
        val dao = FakePendingOperationDao(listOf(send))
        val processed = mutableListOf<Long>()

        val firstSummary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            processed += pending.id
            Result.Error(SendOutcomeUnknownException("ответ потерян"))
        }
        val secondSummary = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            processed += pending.id
            Result.Success(Unit)
        }

        assertEquals(OfflineQueueManager.STATUS_UNKNOWN_OUTCOME, dao.operation(5)?.status)
        assertEquals(listOf(5L), processed)
        assertEquals(0, firstSummary.failedCount)
        assertEquals(1, firstSummary.unknownOutcomeCount)
        assertEquals(1, secondSummary.unknownOutcomeCount)
        assertNotNull(dao.operation(5))
    }

    @Test
    fun `connection failure before submission keeps the send retryable`() = runTest {
        val send = operation(id = 6, type = OfflineQueueManager.TYPE_SEND)
        val dao = FakePendingOperationDao(listOf(send))

        OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
            Result.Error(java.net.ConnectException("connection refused"))
        }

        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(6)?.status)
    }

    @Test
    fun `successful operation releases its attachments after its row is gone`() = runTest {
        val send = operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload("/tmp/attachment.bin"))
        val dao = FakePendingOperationDao(listOf(send))
        val released = mutableListOf<Long>()

        OfflineQueueManager.processOperations(
            dao = dao,
            limit = 25,
            releaseAttachments = { pending ->
                assertNull(dao.operation(pending.id))
                released += pending.id
            }
        ) { _, _ -> Result.Success(Unit) }

        assertEquals(listOf(1L), released)
    }

    @Test
    fun `temporary failure of older read status does not override newer opposite action on retry`() = runTest {
        val older = operation(
            id = 1,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = true)
        )
        val newer = operation(
            id = 2,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = false)
        )
        val dao = FakePendingOperationDao(listOf(older, newer))
        val attempts = mutableListOf<Long>()
        val appliedReadStates = mutableListOf<Boolean>()
        var olderFailedOnce = false

        suspend fun runQueue() = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            attempts += pending.id
            if (pending.id == older.id && !olderFailedOnce) {
                olderFailedOnce = true
                Result.Error(IOException("request timed out"))
            } else {
                appliedReadStates += JSONObject(pending.payload).getBoolean("isRead")
                Result.Success(Unit)
            }
        }

        runQueue()
        runQueue()

        assertEquals(listOf(older.id, newer.id), attempts)
        assertEquals(listOf(false), appliedReadStates)
        assertEquals(listOf(older.id, newer.id), dao.deletedIds)
        assertNull(dao.operation(older.id))
        assertNull(dao.operation(newer.id))
    }

    @Test
    fun `newer state action is ordered by id when clock moves backwards`() = runTest {
        val older = operation(
            id = 1,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = true),
            createdAt = 2_000
        )
        val newer = operation(
            id = 2,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = false),
            createdAt = 1_000
        )
        val dao = FakePendingOperationDao(listOf(newer, older))
        val attempts = mutableListOf<Long>()
        var olderFailedOnce = false

        suspend fun runQueue() = OfflineQueueManager.processOperations(dao, limit = 25) { pending, _ ->
            attempts += pending.id
            if (pending.id == older.id && !olderFailedOnce) {
                olderFailedOnce = true
                Result.Error(IOException("request timed out"))
            } else {
                Result.Success(Unit)
            }
        }

        runQueue()
        runQueue()

        assertEquals(listOf(older.id, newer.id), attempts)
        assertNull(dao.operation(older.id))
        assertNull(dao.operation(newer.id))
    }

    @Test
    fun `operation removed from loaded batch is not executed`() = runTest {
        val pending = operation(
            id = 1,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = true)
        )
        val dao = FakePendingOperationDao(listOf(pending))
        val executed = mutableListOf<Long>()
        dao.afterGetProcessable = { dao.deleteById(pending.id) }

        val summary = OfflineQueueManager.processOperations(dao, limit = 25) { operation, _ ->
            executed += operation.id
            Result.Success(Unit)
        }

        assertEquals(emptyList<Long>(), executed)
        assertNull(dao.operation(pending.id))
        assertEquals(0, summary.processedCount)
    }

    @Test
    fun `successful batches larger than one page are completed through continuation`() = runTest {
        val dao = FakePendingOperationDao(
            (1L..30L).map { id ->
                operation(
                    id = id,
                    type = OfflineQueueManager.TYPE_DELETE,
                    payload = JSONObject().put("messageId", "message-$id").toString()
                )
            }
        )
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
        val policy = OfflineQueueWorkPolicy.oneTimeExistingWorkPolicy()
        val results = mutableListOf<ListenableWorker.Result>()
        runtime.onWork(uniqueName) {
            val summary = OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
                Result.Success(Unit)
            }
            val result = OfflineQueueWorker.resolveResult(summary) {
                scheduler.schedule(Unit, uniqueName, policy)
            }
            results += result
            result
        }

        assertTrue(scheduler.schedule(Unit, uniqueName, policy))
        runtime.runAll(uniqueName)

        assertEquals(2, results.size)
        assertTrue(results.all { it is ListenableWorker.Result.Success })
        assertEquals(2, runtime.executedCount(uniqueName))
        assertEquals(0, dao.getPendingCount())
    }

    @Test
    fun `failed continuation enqueue retries without losing remaining operations`() = runTest {
        val dao = FakePendingOperationDao(
            (1L..30L).map { id ->
                operation(
                    id = id,
                    type = OfflineQueueManager.TYPE_DELETE,
                    payload = JSONObject().put("messageId", "message-$id").toString()
                )
            }
        )
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
        val policy = OfflineQueueWorkPolicy.oneTimeExistingWorkPolicy()
        val results = mutableListOf<ListenableWorker.Result>()
        runtime.onWork(uniqueName) {
            val summary = OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
                Result.Success(Unit)
            }
            val result = OfflineQueueWorker.resolveResult(summary) {
                scheduler.schedule(Unit, uniqueName, policy)
            }
            results += result
            result
        }

        assertTrue(scheduler.schedule(Unit, uniqueName, policy))
        runtime.failNextEnqueue = true
        val firstResult = runtime.runNext(uniqueName)
        val pendingAfterFailure = dao.getPendingCount()
        val secondResult = runtime.runNext(uniqueName)

        assertTrue(firstResult is ListenableWorker.Result.Retry)
        assertEquals(5, pendingAfterFailure)
        assertTrue(secondResult is ListenableWorker.Result.Success)
        assertEquals(0, dao.getPendingCount())
        assertEquals(2, results.size)
    }

    @Test
    fun `late trigger during retry reuses queued retry and preserves failed operation delay`() = runTest {
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_DELETE))
        )
        val runtime = FakeOneTimeWorkManager()
        val scheduler = runtime.scheduler()
        val uniqueName = OfflineQueueWorkPolicy.UNIQUE_ONE_TIME
        val policy = OfflineQueueWorkPolicy.oneTimeExistingWorkPolicy()
        var shouldFail = true
        runtime.onWork(uniqueName) {
            val summary = OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
                if (shouldFail) Result.Error(IOException("timeout")) else Result.Success(Unit)
            }
            val result = OfflineQueueWorker.resolveResult(summary) {
                scheduler.schedule(Unit, uniqueName, policy)
            }
            if (shouldFail) {
                shouldFail = false
                assertTrue(scheduler.schedule(Unit, uniqueName, policy))
            }
            result
        }

        assertTrue(scheduler.schedule(Unit, uniqueName, policy))
        val firstResult = runtime.runNext(uniqueName)

        assertTrue(firstResult is ListenableWorker.Result.Retry)
        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(1)?.status)
        assertEquals(1, dao.operation(1)?.attemptCount)
        assertEquals(1, runtime.countInState(uniqueName, WorkInfo.State.BLOCKED))
        assertEquals(2, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.executedCount(uniqueName))

        assertTrue(scheduler.schedule(Unit, uniqueName, policy))
        assertEquals(2, runtime.enqueueCount(uniqueName))
        assertEquals(1, runtime.executedCount(uniqueName))

        val retryResult = runtime.runNext(uniqueName)
        assertTrue(retryResult is ListenableWorker.Result.Success)
        assertNull(dao.operation(1))
        assertEquals(1, runtime.countInState(uniqueName, WorkInfo.State.ENQUEUED))
        assertEquals(2, runtime.executedCount(uniqueName))

        val continuationResult = runtime.runNext(uniqueName)
        assertTrue(continuationResult is ListenableWorker.Result.Success)
        assertEquals(2, runtime.enqueueCount(uniqueName))
        assertEquals(0, runtime.queuedCount(uniqueName))
    }

    @Test
    fun `newer state action removes older permanently failed action`() = runTest {
        val older = operation(
            id = 1,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = true),
            status = OfflineQueueManager.STATUS_PERMANENT_FAILED
        )
        val newer = operation(
            id = 2,
            type = OfflineQueueManager.TYPE_MARK_READ,
            payload = markReadPayload("message-1", isRead = false)
        )
        val dao = FakePendingOperationDao(listOf(older, newer))

        OfflineQueueManager.processOperations(dao, limit = 25) { _, _ -> Result.Success(Unit) }

        assertNull(dao.operation(older.id))
        assertNull(dao.operation(newer.id))
    }

    @Test
    fun `failed operation keeps its attachments`() = runTest {
        val send = operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload("/tmp/attachment.bin"))
        val dao = FakePendingOperationDao(listOf(send))
        val released = mutableListOf<Long>()

        OfflineQueueManager.processOperations(
            dao = dao,
            limit = 25,
            releaseAttachments = { pending -> released += pending.id }
        ) { _, _ -> Result.Error(IOException("network is down")) }

        assertEquals(emptyList<Long>(), released)
        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(1)?.status)
    }

    private fun operation(
        id: Long,
        type: String,
        payload: String = JSONObject().put("messageId", "message-$id").toString(),
        status: String = OfflineQueueManager.STATUS_PENDING,
        createdAt: Long = id
    ) = PendingOperationEntity(
        id = id,
        type = type,
        server = "https://example.com",
        email = "user@example.com",
        accountId = "account",
        payload = payload,
        status = status,
        attemptCount = 0,
        lastError = null,
        createdAt = createdAt,
        updatedAt = createdAt
    )

    private fun markReadPayload(messageId: String, isRead: Boolean): String =
        JSONObject().put("messageId", messageId).put("isRead", isRead).toString()

    private fun sendPayload(localFilePath: String): String = JSONObject().apply {
        put("to", JSONArray().put("recipient@example.com"))
        put("subject", "subject")
        put("body", "body")
        put("draftId", JSONObject.NULL)
        put(
            "attachments",
            JSONArray().put(
                JSONObject().apply {
                    put("id", "attachment-1")
                    put("filename", "attachment.bin")
                    put("mime", "application/octet-stream")
                    put("size", 10)
                    put("localFilePath", localFilePath)
                    put("isUploaded", false)
                }
            )
        )
    }.toString()

    private class FakePendingOperationDao(initial: List<PendingOperationEntity>) : PendingOperationDao {
        private val operations = initial.toMutableList()
        val statusHistory = mutableListOf<Pair<Long, String>>()
        val deletedIds = mutableListOf<Long>()
        var resetRunningCalls = 0
            private set
        var afterGetProcessable: (suspend () -> Unit)? = null

        fun operation(id: Long): PendingOperationEntity? = operations.firstOrNull { it.id == id }

        override suspend fun resetRunning(updatedAt: Long) {
            resetRunningCalls++
            operations.indices.forEach { index ->
                val item = operations[index]
                if (item.status == OfflineQueueManager.STATUS_RUNNING) {
                    operations[index] = item.copy(status = OfflineQueueManager.STATUS_PENDING, updatedAt = updatedAt)
                }
            }
        }

        override suspend fun resetInterruptedSubmissions(updatedAt: Long) {
            operations.indices.forEach { index ->
                val item = operations[index]
                if (item.status == OfflineQueueManager.STATUS_SUBMITTING) {
                    operations[index] = item.copy(
                        status = OfflineQueueManager.STATUS_UNKNOWN_OUTCOME,
                        updatedAt = updatedAt
                    )
                }
            }
        }

        override suspend fun getProcessable(limit: Int): List<PendingOperationEntity> {
            val batch = operations
                .filter { it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED }
                .sortedBy { it.id }
                .take(limit)
            afterGetProcessable?.invoke()
            return batch
        }

        override suspend fun claimRunning(id: Long, updatedAt: Long): Int {
            val index = operations.indexOfFirst {
                it.id == id &&
                    (it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED)
            }
            if (index < 0) return 0
            operations[index] = operations[index].copy(
                status = OfflineQueueManager.STATUS_RUNNING,
                updatedAt = updatedAt
            )
            return 1
        }

        override suspend fun updateStatus(id: Long, status: String, attemptCount: Int, lastError: String?, updatedAt: Long) {
            statusHistory += id to status
            val index = operations.indexOfFirst { it.id == id }
            if (index >= 0) {
                operations[index] = operations[index].copy(
                    status = status,
                    attemptCount = attemptCount,
                    lastError = lastError,
                    updatedAt = updatedAt
                )
            }
        }

        override suspend fun updatePayload(id: Long, payload: String): Int = 0

    override suspend fun deleteById(id: Long) {
            deletedIds += id
            operations.removeAll { it.id == id }
        }

        override suspend fun getPendingCount(): Int = operations.count {
            it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED
        }

        override suspend fun getPendingCountForAccount(server: String, email: String): Int =
            getAll().count { it.server == server && it.email == email && it.status in listOf("pending", "failed") }

        override suspend fun getFailedCountForAccount(server: String, email: String): Int =
            getAll().count { it.server == server && it.email == email && it.status == "failed" }

        override suspend fun getPermanentFailedCountForAccount(server: String, email: String): Int =
            getAll().count { it.server == server && it.email == email && it.status == "permanent_failed" }

        override suspend fun getPermanentFailedCount(): Int = operations.count {
            it.status == OfflineQueueManager.STATUS_PERMANENT_FAILED
        }

        override suspend fun getUnknownOutcomeCount(): Int = operations.count {
            it.status == OfflineQueueManager.STATUS_UNKNOWN_OUTCOME
        }

        override suspend fun insert(operation: PendingOperationEntity): Long = error("not used")

        override suspend fun deleteByAccount(server: String, email: String) = error("not used")


        override fun observeAll(): Flow<List<PendingOperationEntity>> = emptyFlow()

        override fun observeForAccount(server: String, email: String): Flow<List<PendingOperationEntity>> = emptyFlow()

        override suspend fun getForAccount(server: String, email: String): List<PendingOperationEntity> =
            getAll().filter { it.server == server && it.email == email }

        override suspend fun getById(id: Long): PendingOperationEntity? = operations.firstOrNull { it.id == id }

        override suspend fun getUnknownOutcomeCountForAccount(server: String, email: String): Int =
            getAll().count { it.server == server && it.email == email && it.status == "unknown_outcome" }

        override suspend fun getAll(): List<PendingOperationEntity> = operations.toList()

        override suspend fun getActiveReadStatusOperations(): List<PendingOperationEntity> = error("not used")

        override suspend fun getFailedOperations(server: String, email: String): List<PendingOperationEntity> = error("not used")

        override suspend fun delete(id: Long) = error("not used")

        override suspend fun retryById(id: Long, updatedAt: Long) = error("not used")

        override suspend fun retryAllFailed(server: String, email: String, updatedAt: Long) = error("not used")

        override suspend fun clearFailed(server: String, email: String) = error("not used")
    }
}

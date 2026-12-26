package com.mobilemail.data.sync

import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val failedStatuses = setOf(
    OfflineQueueManager.STATUS_FAILED,
    OfflineQueueManager.STATUS_PERMANENT_FAILED
)

private val retryableStatuses = failedStatuses + OfflineQueueManager.STATUS_UNKNOWN_OUTCOME

internal fun operation(
    id: Long,
    type: String,
    payload: String = JSONObject().put("messageId", "message-$id").toString(),
    status: String = OfflineQueueManager.STATUS_PENDING,
    attemptCount: Int = 0,
    lastError: String? = null
) = PendingOperationEntity(
    id = id,
    type = type,
    server = "https://example.com",
    email = "user@example.com",
    accountId = "account",
    payload = payload,
    status = status,
    attemptCount = attemptCount,
    lastError = lastError,
    createdAt = id,
    updatedAt = id
)

internal fun sendPayload(localFilePath: String, isUploaded: Boolean = false): String = JSONObject().apply {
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
                put("isUploaded", isUploaded)
            }
        )
    )
}.toString()

internal class FakePendingOperationDao(initial: List<PendingOperationEntity>) : PendingOperationDao {
    private val operationsFlow = MutableStateFlow(initial.toList())
    private val operations: List<PendingOperationEntity>
        get() = operationsFlow.value
    private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1
    var resetRunningCalls = 0
        private set

    fun operation(id: Long): PendingOperationEntity? = operations.firstOrNull { it.id == id }

    override suspend fun resetRunning(updatedAt: Long) {
        resetRunningCalls++
        updateOperations { list ->
            list.map { item ->
                if (item.status == OfflineQueueManager.STATUS_RUNNING) {
                    item.copy(status = OfflineQueueManager.STATUS_PENDING, updatedAt = updatedAt)
                } else {
                    item
                }
            }
        }
    }

    override suspend fun resetInterruptedSubmissions(updatedAt: Long) {
        updateOperations { list ->
            list.map { item ->
                if (item.status == OfflineQueueManager.STATUS_SUBMITTING) {
                    item.copy(status = OfflineQueueManager.STATUS_UNKNOWN_OUTCOME, updatedAt = updatedAt)
                } else {
                    item
                }
            }
        }
    }

    override suspend fun getUnknownOutcomeCount(): Int = operations.count {
        it.status == OfflineQueueManager.STATUS_UNKNOWN_OUTCOME
    }

    override suspend fun getProcessable(limit: Int): List<PendingOperationEntity> = operations
        .filter { it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED }
        .sortedBy { it.id }
        .take(limit)

    override suspend fun claimRunning(id: Long, updatedAt: Long): Int {
        val index = operations.indexOfFirst {
            it.id == id &&
                (it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED)
        }
        if (index < 0) return 0
        updateOperations { list ->
            list.toMutableList().also { updated ->
                updated[index] = updated[index].copy(
                    status = OfflineQueueManager.STATUS_RUNNING,
                    updatedAt = updatedAt
                )
            }
        }
        return 1
    }

    override suspend fun updateStatus(id: Long, status: String, attemptCount: Int, lastError: String?, updatedAt: Long) {
        updateOperations { list ->
            list.map { item ->
                if (item.id == id) {
                    item.copy(
                        status = status,
                        attemptCount = attemptCount,
                        lastError = lastError,
                        updatedAt = updatedAt
                    )
                } else {
                    item
                }
            }
        }
    }

    override suspend fun updatePayload(id: Long, payload: String): Int {
        var updated = 0
        updateOperations { list ->
            list.map { item ->
                if (item.id == id) {
                    updated++
                    item.copy(payload = payload)
                } else {
                    item
                }
            }
        }
        return updated
    }

    override suspend fun deleteById(id: Long) {
        updateOperations { list -> list.filterNot { it.id == id } }
    }

    override suspend fun getPendingCount(): Int = operations.count {
        it.status == OfflineQueueManager.STATUS_PENDING || it.status == OfflineQueueManager.STATUS_FAILED
    }

    override suspend fun getPendingCountForAccount(server: String, email: String): Int =
        getForAccount(server, email).count {
            it.status in listOf(
                OfflineQueueManager.STATUS_PENDING,
                OfflineQueueManager.STATUS_RUNNING,
                OfflineQueueManager.STATUS_IN_FLIGHT,
                OfflineQueueManager.STATUS_SUBMITTING
            )
        }

    override suspend fun getFailedCountForAccount(server: String, email: String): Int =
        getForAccount(server, email).count { it.status == OfflineQueueManager.STATUS_FAILED }

    override suspend fun getPermanentFailedCountForAccount(server: String, email: String): Int =
        getForAccount(server, email).count { it.status == OfflineQueueManager.STATUS_PERMANENT_FAILED }

    override suspend fun getPermanentFailedCount(): Int = operations.count {
        it.status == OfflineQueueManager.STATUS_PERMANENT_FAILED
    }

    override suspend fun getUnknownOutcomeCountForAccount(server: String, email: String): Int =
        getForAccount(server, email).count { it.status == OfflineQueueManager.STATUS_UNKNOWN_OUTCOME }

    override suspend fun getAll(): List<PendingOperationEntity> = operations

    override suspend fun getForAccount(server: String, email: String): List<PendingOperationEntity> =
        operations.filter { it.server == server && it.email == email }

    override suspend fun insert(operation: PendingOperationEntity): Long {
        val id = if (operation.id == 0L) nextId++ else operation.id
        updateOperations { list -> list.filterNot { it.id == id } + operation.copy(id = id) }
        return id
    }

    override suspend fun deleteByAccount(server: String, email: String) = error("not used")

    override fun observeAll(): Flow<List<PendingOperationEntity>> = operationsFlow

    override fun observeForAccount(server: String, email: String): Flow<List<PendingOperationEntity>> =
        operationsFlow
            .map { list -> list.filter { it.server == server && it.email == email } }
            .distinctUntilChanged()

    override suspend fun getById(id: Long): PendingOperationEntity? = operations.firstOrNull { it.id == id }

    override suspend fun getActiveReadStatusOperations(): List<PendingOperationEntity> = error("not used")

    override suspend fun getFailedOperations(server: String, email: String): List<PendingOperationEntity> =
        getForAccount(server, email).filter { it.status in failedStatuses }

    override suspend fun delete(id: Long) {
        updateOperations { list -> list.filterNot { it.id == id } }
    }

    override suspend fun retryById(id: Long, updatedAt: Long) {
        updateOperations { list ->
            list.map { item ->
                if (item.id == id && item.status in retryableStatuses) {
                    item.copy(
                        status = OfflineQueueManager.STATUS_PENDING,
                        attemptCount = 0,
                        lastError = null,
                        updatedAt = updatedAt
                    )
                } else {
                    item
                }
            }
        }
    }

    override suspend fun retryAllFailed(server: String, email: String, updatedAt: Long) {
        updateOperations { list ->
            list.map { item ->
                if (item.server == server && item.email == email && item.status in failedStatuses) {
                    item.copy(
                        status = OfflineQueueManager.STATUS_PENDING,
                        attemptCount = 0,
                        lastError = null,
                        updatedAt = updatedAt
                    )
                } else {
                    item
                }
            }
        }
    }

    override suspend fun clearFailed(server: String, email: String) = error("not used")

    private fun updateOperations(transform: (List<PendingOperationEntity>) -> List<PendingOperationEntity>) {
        operationsFlow.value = transform(operationsFlow.value)
    }
}

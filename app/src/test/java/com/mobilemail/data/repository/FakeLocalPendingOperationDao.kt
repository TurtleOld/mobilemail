package com.mobilemail.data.repository

import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class FakeLocalPendingOperationDao(
    initial: List<PendingOperationEntity> = emptyList()
) : PendingOperationDao {
    val operations = initial.toMutableList()

    override suspend fun getActiveReadStatusOperations(): List<PendingOperationEntity> =
        operations.filter { it.type == "mark_read" }

    override suspend fun insert(operation: PendingOperationEntity): Long {
        operations += operation
        return operation.id
    }

    override suspend fun getProcessable(limit: Int): List<PendingOperationEntity> = emptyList()

    override suspend fun claimRunning(id: Long, updatedAt: Long): Int = 0

    override suspend fun updateStatus(
        id: Long,
        status: String,
        attemptCount: Int,
        lastError: String?,
        updatedAt: Long
    ) = Unit

    override suspend fun updatePayload(id: Long, payload: String): Int = 0

    override suspend fun deleteById(id: Long) {
        operations.removeAll { it.id == id }
    }

    override suspend fun resetRunning(updatedAt: Long) = Unit

    override suspend fun resetInterruptedSubmissions(updatedAt: Long) = Unit

    override suspend fun getUnknownOutcomeCount(): Int = 0

    override suspend fun deleteByAccount(server: String, email: String) = Unit

    override suspend fun getPendingCount(): Int = 0

    override suspend fun getPendingCountForAccount(server: String, email: String): Int = 0

    override suspend fun getFailedCountForAccount(server: String, email: String): Int = 0

    override suspend fun getPermanentFailedCountForAccount(server: String, email: String): Int = 0

    override suspend fun getPermanentFailedCount(): Int = 0

    override fun observeAll(): Flow<List<PendingOperationEntity>> = flowOf(operations.toList())

    override fun observeForAccount(server: String, email: String): Flow<List<PendingOperationEntity>> =
        flowOf(operations.filter { it.server == server && it.email == email })

    override suspend fun getForAccount(server: String, email: String): List<PendingOperationEntity> =
        operations.filter { it.server == server && it.email == email }

    override suspend fun getById(id: Long): PendingOperationEntity? = operations.firstOrNull { it.id == id }

    override suspend fun getUnknownOutcomeCountForAccount(server: String, email: String): Int = 0

    override suspend fun getAll(): List<PendingOperationEntity> = operations.toList()

    override suspend fun getFailedOperations(server: String, email: String): List<PendingOperationEntity> = emptyList()

    override suspend fun delete(id: Long) {
        operations.removeAll { it.id == id }
    }

    override suspend fun retryById(id: Long, updatedAt: Long) = Unit

    override suspend fun retryAllFailed(server: String, email: String, updatedAt: Long) = Unit

    override suspend fun clearFailed(server: String, email: String) = Unit
}

package com.mobilemail.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.flow.Flow

// Queue checkpoints and UI queries share this Room DAO.
@Suppress("TooManyFunctions")
@Dao
interface PendingOperationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(operation: PendingOperationEntity): Long

    @Query("SELECT * FROM pending_operations WHERE status IN ('pending', 'failed') ORDER BY id ASC LIMIT :limit")
    suspend fun getProcessable(limit: Int = 50): List<PendingOperationEntity>

    @Query("UPDATE pending_operations SET status = 'running', updatedAt = :updatedAt " +
        "WHERE id = :id AND status IN ('pending', 'failed')")
    suspend fun claimRunning(id: Long, updatedAt: Long): Int

    @Query("UPDATE pending_operations SET status = :status, attemptCount = :attemptCount, " +
        "lastError = :lastError, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, attemptCount: Int, lastError: String?, updatedAt: Long)

    @Query("UPDATE pending_operations SET payload = :payload WHERE id = :id")
    suspend fun updatePayload(id: Long, payload: String): Int

    @Query("DELETE FROM pending_operations WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE pending_operations SET status = 'pending', updatedAt = :updatedAt WHERE status = 'running'")
    suspend fun resetRunning(updatedAt: Long)

    /**
     * Переводит задания, прерванные после запроса отправки, в «результат неизвестен».
     * Такие задания не попадают в автоматический повтор.
     */
    @Query("UPDATE pending_operations SET status = 'unknown_outcome', updatedAt = :updatedAt WHERE status = 'submitting'")
    suspend fun resetInterruptedSubmissions(updatedAt: Long)

    @Query("DELETE FROM pending_operations WHERE server = :server AND email = :email")
    suspend fun deleteByAccount(server: String, email: String)

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status IN ('pending', 'failed')")
    suspend fun getPendingCount(): Int

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'permanent_failed'")
    suspend fun getPermanentFailedCount(): Int

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'unknown_outcome'")
    suspend fun getUnknownOutcomeCount(): Int
    @Query(
        "SELECT COUNT(*) FROM pending_operations " +
            "WHERE status IN ('pending', 'running', 'in_flight', 'submitting') " +
            "AND server = :server AND email = :email"
    )
    suspend fun getPendingCountForAccount(server: String, email: String): Int

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'failed' AND server = :server AND email = :email")
    suspend fun getFailedCountForAccount(server: String, email: String): Int

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'permanent_failed' AND server = :server AND email = :email")
    suspend fun getPermanentFailedCountForAccount(server: String, email: String): Int

    @Query("SELECT COUNT(*) FROM pending_operations WHERE status = 'unknown_outcome' AND server = :server AND email = :email")
    suspend fun getUnknownOutcomeCountForAccount(server: String, email: String): Int

    @Query("SELECT * FROM pending_operations ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<PendingOperationEntity>>

    @Query("SELECT * FROM pending_operations WHERE server = :server AND email = :email ORDER BY createdAt DESC")
    fun observeForAccount(server: String, email: String): Flow<List<PendingOperationEntity>>

    @Query("SELECT * FROM pending_operations WHERE server = :server AND email = :email")
    suspend fun getForAccount(server: String, email: String): List<PendingOperationEntity>

    @Query("SELECT * FROM pending_operations")
    suspend fun getAll(): List<PendingOperationEntity>

    @Query("SELECT * FROM pending_operations WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PendingOperationEntity?

    @Query("SELECT * FROM pending_operations WHERE status IN ('failed', 'permanent_failed') AND server = :server AND email = :email")
    suspend fun getFailedOperations(server: String, email: String): List<PendingOperationEntity>

    @Query(
        "SELECT * FROM pending_operations " +
            "WHERE type = 'mark_read' AND status IN ('pending', 'failed', 'running', 'in_flight') " +
            "ORDER BY id ASC"
    )
    suspend fun getActiveReadStatusOperations(): List<PendingOperationEntity>

    @Query("DELETE FROM pending_operations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE pending_operations SET status = 'pending', attemptCount = 0, lastError = NULL, " +
        "updatedAt = :updatedAt WHERE id = :id AND status IN ('failed', 'permanent_failed', 'unknown_outcome')")
    suspend fun retryById(id: Long, updatedAt: Long)

    @Query("UPDATE pending_operations SET status = 'pending', attemptCount = 0, lastError = NULL, " +
        "updatedAt = :updatedAt WHERE status IN ('failed', 'permanent_failed') " +
        "AND server = :server AND email = :email")
    suspend fun retryAllFailed(server: String, email: String, updatedAt: Long)

    @Query("DELETE FROM pending_operations WHERE status IN ('failed', 'permanent_failed') " +
        "AND server = :server AND email = :email")
    suspend fun clearFailed(server: String, email: String)
}

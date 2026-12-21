package com.mobilemail.data.sync

import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Последнее изменение флага письма отменяет более ранние действия того же типа
 * над тем же письмом. Запросы к одному письму и типу действия сериализуются,
 * чтобы прямой запрос и воркер не применяли противоположные состояния параллельно.
 */
internal object PendingStateActionQueue {
    private val actionTypes = setOf(
        OfflineQueueManager.TYPE_MARK_READ,
        OfflineQueueManager.TYPE_TOGGLE_STAR
    )
    private val removableStatuses = setOf(
        OfflineQueueManager.STATUS_PENDING,
        OfflineQueueManager.STATUS_FAILED,
        OfflineQueueManager.STATUS_RUNNING,
        OfflineQueueManager.STATUS_IN_FLIGHT,
        OfflineQueueManager.STATUS_PERMANENT_FAILED
    )
    private val lastOrder = AtomicLong(0L)
    private val actionLocks = ConcurrentHashMap<ActionKey, Mutex>()
    private val activeOperationIds = ConcurrentHashMap.newKeySet<Long>()
    private val activeLocksById = ConcurrentHashMap<Long, Mutex>()
    private val registryMutex = Mutex()

    private data class ActionKey(
        val type: String,
        val server: String,
        val email: String,
        val accountId: String,
        val messageId: String
    )

    suspend fun begin(
        dao: PendingOperationDao,
        type: String,
        server: String,
        email: String,
        accountId: String,
        payload: String
    ): Long {
        val key = buildActionKey(type, server, email, accountId, payloadMessageId(payload))
            ?: error("Unsupported state action: $type")
        val lock = lockFor(key)
        lock.lock()
        return try {
            val now = nextOrder()
            val operation = PendingOperationEntity(
                type = type,
                server = server,
                email = email,
                accountId = accountId,
                payload = payload,
                status = OfflineQueueManager.STATUS_IN_FLIGHT,
                attemptCount = 0,
                lastError = null,
                createdAt = now,
                updatedAt = now
            )
            registryMutex.withLock {
                val id = dao.insert(operation)
                activeOperationIds.add(id)
                activeLocksById[id] = lock
                id
            }
        } catch (error: Throwable) {
            lock.unlock()
            throw error
        }
    }

    suspend fun complete(dao: PendingOperationDao, id: Long) {
        val operation = dao.getById(id) ?: return
        removeOlderSuperseded(dao, operation)
        dao.deleteById(id)
    }

    suspend fun requeue(dao: PendingOperationDao, id: Long): Boolean {
        val operation = dao.getById(id) ?: return false
        removeOlderSuperseded(dao, operation)
        dao.updateStatus(
            id = id,
            status = OfflineQueueManager.STATUS_PENDING,
            attemptCount = operation.attemptCount,
            lastError = operation.lastError,
            updatedAt = System.currentTimeMillis()
        )
        return true
    }

    suspend fun discard(dao: PendingOperationDao, id: Long) {
        dao.deleteById(id)
    }

    fun release(id: Long) {
        activeOperationIds.remove(id)
        activeLocksById.remove(id)?.unlock()
    }

    suspend fun recoverInterrupted(dao: PendingOperationDao, updatedAt: Long) {
        registryMutex.withLock {
            dao.getAll()
                .filter {
                    it.status == OfflineQueueManager.STATUS_IN_FLIGHT &&
                        it.id !in activeOperationIds
                }
                .forEach { operation ->
                    dao.updateStatus(
                        id = operation.id,
                        status = OfflineQueueManager.STATUS_PENDING,
                        attemptCount = operation.attemptCount,
                        lastError = operation.lastError,
                        updatedAt = updatedAt
                    )
                }
        }
    }

    suspend fun withActionLock(operation: PendingOperationEntity, block: suspend () -> Unit) {
        val key = operation.actionKey()
        if (key == null) {
            block()
            return
        }
        lockFor(key).withLock { block() }
    }

    suspend fun removeOlderSuperseded(
        dao: PendingOperationDao,
        operation: PendingOperationEntity
    ): Set<Long> {
        val key = operation.actionKey() ?: return emptySet()
        val superseded = dao.getAll().filter {
            it.id != operation.id && it.isRemovable() && it.actionKey() == key && it.isOlderThan(operation)
        }
        superseded.forEach { dao.deleteById(it.id) }
        return superseded.mapTo(mutableSetOf()) { it.id }
    }

    fun orderFor(type: String): Long = if (type in actionTypes) nextOrder() else System.currentTimeMillis()

    private fun lockFor(key: ActionKey): Mutex = actionLocks.computeIfAbsent(key) { Mutex() }

    private fun nextOrder(): Long {
        while (true) {
            val current = lastOrder.get()
            val next = maxOf(System.currentTimeMillis(), current + 1)
            if (lastOrder.compareAndSet(current, next)) return next
        }
    }

    private fun PendingOperationEntity.isRemovable(): Boolean = status in removableStatuses

    private fun PendingOperationEntity.actionKey(): ActionKey? = buildActionKey(
        type = type,
        server = server,
        email = email,
        accountId = accountId,
        messageId = payloadMessageId(payload)
    )

    private fun buildActionKey(
        type: String,
        server: String,
        email: String,
        accountId: String,
        messageId: String?
    ): ActionKey? {
        if (type !in actionTypes || messageId.isNullOrBlank()) return null
        return ActionKey(type, server, email, accountId, messageId)
    }

    private fun payloadMessageId(payload: String): String? = runCatching {
        JSONObject(payload).optString("messageId").takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun PendingOperationEntity.isOlderThan(other: PendingOperationEntity): Boolean = id < other.id
}

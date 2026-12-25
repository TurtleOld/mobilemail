package com.mobilemail.data.security

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Монотонный барьер очистки данных.
 *
 * Фоновые задачи запоминают значение [current] перед сетевым запросом и используют
 * [withWriteGuard] (для синхронной записи) или [withSuspendWriteGuard] (для suspend-записи в Room)
 * для атомарной проверки и записи ответа.
 * Вайп вызывает [withWipeLock] / [withSuspendWipeLock] для инвалидации всех запущенных задач.
 */
object WipeEpoch {
    private val lock = ReentrantReadWriteLock()
    private val suspendMutex = Mutex()
    private var epoch = 0L

    fun current(): Long = lock.read { epoch }

    fun advance(): Long = lock.write { ++epoch }

    fun isCurrent(capturedEpoch: Long): Boolean = lock.read { epoch == capturedEpoch }

    /**
     * Выполняет синхронную запись под read-lock, только если [expectedEpoch]
     * всё ещё актуально. Возвращает `null`, если вайп уже начался.
     */
    fun <R> withWriteGuard(expectedEpoch: Long, block: () -> R): R? = lock.read {
        if (epoch != expectedEpoch) null else block()
    }

    /**
     * Под write-lock увеличивает поколение и выполняет синхронный блок очистки,
     * исключая вклинивание записей через [withWriteGuard] до конца блока.
     */
    fun <R> withWipeLock(block: () -> R): R = lock.write {
        epoch++
        block()
    }

    /**
     * Выполняет suspend-запись (например, `upsertListMessages`) под [suspendMutex],
     * только если [expectedEpoch] всё ещё актуально.
     */
    suspend fun <R> withSuspendWriteGuard(expectedEpoch: Long, block: suspend () -> R): R? =
        suspendMutex.withLock {
            if (!isCurrent(expectedEpoch)) null else block()
        }

    /**
     * Под [suspendMutex] увеличивает поколение и выполняет очистку,
     * исключая вклинивание suspend-записей через [withSuspendWriteGuard] до конца блока.
     */
    suspend fun <R> withSuspendWipeLock(block: suspend () -> R): R =
        suspendMutex.withLock {
            advance()
            block()
        }
}

package com.mobilemail.data.sync

import android.app.Application
import android.util.Log
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.security.ComposeDraftStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Освобождает локальные копии вложений, которые больше не нужны очереди отправки.
 *
 * Копия удаляется только тогда, когда её путь не указан ни в одной операции
 * очереди. Поэтому выполняющаяся, ожидающая повтора или ещё не разобранная
 * операция всегда сохраняет исходный файл для восстановления.
 */
internal object QueuedAttachmentCleanup {
    private const val TAG = "QueuedAttachmentCleanup"

    /**
     * Удаляет копии из [paths], если их не использует ни одна операция очереди.
     *
     * Ошибки очистки не должны ломать отправку, поэтому они только логируются.
     *
     * @param application контекст приложения.
     * @param paths пути копий, которые можно освободить.
     */
    suspend fun release(application: Application, paths: Collection<String?>) {
        release(application, pendingOperationDao(application), paths)
    }

    /**
     * Удаляет копии из [paths], если их не использует ни одна операция из [dao].
     *
     * @param application контекст приложения.
     * @param dao источник операций очереди.
     * @param paths пути копий, которые можно освободить.
     */
    suspend fun release(application: Application, dao: PendingOperationDao, paths: Collection<String?>) {
        runCatching {
            withAttachmentStorageLock {
                withContext(Dispatchers.IO) {
                    deleteUnreferencedLocked(dao, OfflineAttachmentStorage.forContext(application), paths)
                }
            }
        }.onFailure { Log.w(TAG, "Не удалось освободить локальные копии вложений", it) }
    }

    /**
     * Освобождает копии, когда общая блокировка уже удерживается вызывающим.
     */
    internal suspend fun releaseUnderLock(application: Application, paths: Collection<String?>) {
        releaseUnderLock(application, pendingOperationDao(application), paths)
    }

    private suspend fun releaseUnderLock(
        application: Application,
        dao: PendingOperationDao,
        paths: Collection<String?>
    ) {
        withContext(Dispatchers.IO) {
            deleteUnreferencedLocked(dao, OfflineAttachmentStorage.forContext(application), paths)
        }
    }

    /**
     * Удаляет копии вложений операций [operations], не нужные остальным операциям.
     *
     * @param application контекст приложения.
     * @param operations операции, чьи копии освобождаются.
     */
    suspend fun releaseForOperations(application: Application, operations: List<PendingOperationEntity>) {
        val dao = pendingOperationDao(application)
        release(application, dao, operations.flatMap { it.attachmentPaths() })
    }

    /**
     * Удаляет все копии вложений, которые не используются очередью и активными черновиками.
     *
     * @param application контекст приложения.
     */
    suspend fun releaseOrphans(application: Application) {
        runCatching {
            withContext(Dispatchers.IO) {
                cleanupOrphans(
                    dao = pendingOperationDao(application),
                    store = OfflineAttachmentStorage.forContext(application),
                    readDraftAttachmentPaths = {
                        try {
                            ComposeDraftStore.forContext(application).attachmentPaths()
                        } catch (error: Throwable) {
                            Log.w(TAG, "Не удалось прочитать вложения черновиков: очистка отложена", error)
                            throw DraftAttachmentPathsUnavailableException(error)
                        }
                    }
                )
            }
        }.onFailure { error ->
            if (error !is DraftAttachmentPathsUnavailableException) {
                Log.w(TAG, "Не удалось убрать неиспользуемые копии вложений", error)
            }
        }
    }

    /**
     * Удаляет копии, не упомянутые ни в операциях [dao], ни в путях активных черновиков.
     *
     * @param dao источник операций очереди.
     * @param store хранилище копий.
     * @param draftAttachmentPaths пути вложений активных черновиков.
     */
    internal suspend fun deleteOrphans(
        dao: PendingOperationDao,
        store: AttachmentFileStore,
        draftAttachmentPaths: Set<String>
    ) = cleanupOrphans(dao, store) { draftAttachmentPaths }

    /**
     * Читает пути черновиков под общей блокировкой и удаляет неиспользуемые копии.
     */
    internal suspend fun cleanupOrphans(
        dao: PendingOperationDao,
        store: AttachmentFileStore,
        readDraftAttachmentPaths: suspend () -> Set<String>
    ) = withAttachmentStorageLock {
        deleteOrphansLocked(dao, store, readDraftAttachmentPaths())
    }

    private suspend fun deleteOrphansLocked(
        dao: PendingOperationDao,
        store: AttachmentFileStore,
        draftAttachmentPaths: Set<String>
    ) {
        val referenced = dao.getAll().flatMap { it.attachmentPaths() }.toSet() + draftAttachmentPaths
        store.deleteOrphans(referenced)
    }

    /**
     * Удаляет копии из [paths], не упомянутые в операциях [dao].
     *
     * @param dao источник операций очереди.
     * @param store хранилище копий.
     * @param paths пути копий, которые можно освободить.
     */
    internal suspend fun deleteUnreferenced(
        dao: PendingOperationDao,
        store: AttachmentFileStore,
        paths: Collection<String?>
    ) = withAttachmentStorageLock {
        deleteUnreferencedLocked(dao, store, paths)
    }

    private suspend fun deleteUnreferencedLocked(
        dao: PendingOperationDao,
        store: AttachmentFileStore,
        paths: Collection<String?>
    ) {
        val candidates = paths.filterNotNull().filter { it.isNotBlank() }.toSet()
        if (candidates.isEmpty()) return
        val referenced = dao.getAll().flatMap { it.attachmentPaths() }.toSet()
        (candidates - referenced).forEach { store.delete(it) }
    }

    private fun pendingOperationDao(application: Application): PendingOperationDao =
        AppDatabase.getInstance(application).pendingOperationDao()

    private class DraftAttachmentPathsUnavailableException(cause: Throwable) : Exception(cause)

    private fun PendingOperationEntity.attachmentPaths(): List<String> =
        if (type == OfflineQueueManager.TYPE_SEND) sendAttachmentPaths(payload) else emptyList()
}

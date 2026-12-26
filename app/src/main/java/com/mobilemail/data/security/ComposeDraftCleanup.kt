package com.mobilemail.data.security

import android.app.Application
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.data.sync.withAttachmentStorageLock

/**
 * Удаляет локальные черновики и освобождает их файлы вложений при выходе или сбросе.
 *
 * Файлы, на которые ссылаются операции очереди отправки, не удаляются.
 */
class ComposeDraftCleanup(
    private val store: ComposeDraftStore,
    private val releasePaths: suspend (Collection<String?>) -> Unit,
    private val withLock: suspend (suspend () -> Unit) -> Unit = { block -> block() }
) {
    suspend fun clearAccount(accountKey: String) {
        withLock { release(store.deleteAccount(accountKey)) }
    }

    suspend fun clearAll() {
        withLock { release(store.clearAll()) }
    }

    private suspend fun release(drafts: List<StoredComposeDraft>) {
        val paths = drafts.flatMap { draft ->
            draft.attachments.mapNotNull { attachment -> attachment.localFilePath }
        }
        if (paths.isNotEmpty()) {
            releasePaths(paths)
        }
    }

    companion object {
        fun forApplication(application: Application): ComposeDraftCleanup = ComposeDraftCleanup(
            store = ComposeDraftStore.forContext(application),
            releasePaths = { paths -> QueuedAttachmentCleanup.releaseUnderLock(application, paths) },
            withLock = { block -> withAttachmentStorageLock { block() } }
        )
    }
}

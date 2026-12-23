package com.mobilemail.data.security

import android.app.Application
import com.mobilemail.data.sync.QueuedAttachmentCleanup

/**
 * Удаляет локальные черновики и освобождает их файлы вложений при выходе или сбросе.
 *
 * Файлы, на которые ссылаются операции очереди отправки, не удаляются.
 */
class ComposeDraftCleanup(
    private val store: ComposeDraftStore,
    private val releasePaths: suspend (Collection<String?>) -> Unit
) {
    suspend fun clearAccount(accountKey: String) {
        release(store.deleteAccount(accountKey))
    }

    suspend fun clearAll() {
        release(store.clearAll())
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
            releasePaths = { paths -> QueuedAttachmentCleanup.release(application, paths) }
        )
    }
}

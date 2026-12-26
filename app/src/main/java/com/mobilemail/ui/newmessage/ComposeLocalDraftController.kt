package com.mobilemail.ui.newmessage

import android.app.Application
import android.util.Log
import com.mobilemail.data.security.ComposeDraftStore
import com.mobilemail.data.security.StoredComposeDraft
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.data.sync.withAttachmentStorageLock
import com.mobilemail.domain.model.Attachment
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.ui.common.SnackbarDuration
import java.io.File

const val DEFAULT_COMPOSE_DRAFT_KEY = "new"

/**
 * Сохраняет, восстанавливает и очищает локальный снимок одного черновика аккаунта.
 */
class ComposeLocalDraftController(
    private val accountKey: String,
    private val draftKey: String,
    private val storeProvider: () -> ComposeDraftStore?,
    private val initialDraftId: String? = null
) {
    private val store: ComposeDraftStore? by lazy {
        runCatching { storeProvider() }
            .onFailure { Log.w(TAG, "Не удалось открыть локальное хранилище черновиков", it) }
            .getOrNull()
    }

    private val restoredSnapshot: StoredComposeDraft? by lazy {
        runCatching {
            val currentStore = store ?: return@runCatching null
            currentStore.load(accountKey, draftKey)
                ?: initialDraftId?.let { draftId -> currentStore.loadByDraftId(accountKey, draftId) }
        }
            .onFailure { Log.w(TAG, "Не удалось прочитать локальный черновик", it) }
            .getOrNull()
    }

    val hasRestoredDraft: Boolean
        get() = restoredSnapshot != null

    val restoredDraftId: String?
        get() = restoredSnapshot?.draftId

    private var currentDraftId: String? = restoredSnapshot?.draftId

    val draftId: String?
        get() = currentDraftId

    fun restoredEditorDraft(): ComposeDraft {
        val snapshot = restoredSnapshot ?: return ComposeDraft()
        return ComposeDraft(
            to = snapshot.to,
            cc = snapshot.cc,
            bcc = snapshot.bcc,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            autoSignatureBody = snapshot.autoSignatureBody,
            inReplyTo = snapshot.inReplyTo,
            references = snapshot.references
        )
    }

    fun restoreUiState(current: ComposeUiState): ComposeUiState {
        val snapshot = restoredSnapshot ?: return current
        val missing = snapshot.attachments
            .filterNot(::isAttachmentFileAvailable)
            .map { it.id }
            .toSet()
        if (missing.isEmpty()) {
            return current.copy(
                attachments = snapshot.attachments,
                missingAttachmentIds = emptySet()
            )
        }
        val names = snapshot.attachments
            .filter { it.id in missing }
            .joinToString(", ") { it.filename }
        return current.copy(
            attachments = snapshot.attachments,
            missingAttachmentIds = missing,
            notification = NotificationState.Snackbar(
                message = "Не найдены локальные файлы вложений: $names. Вложения сохранены в черновике.",
                duration = SnackbarDuration.Long
            )
        )
    }

    fun updateDraftId(draftId: String?) {
        currentDraftId = draftId
    }

    fun rebindDraftId(oldDraftId: String, newDraftId: String) {
        runCatching { store?.rebindDraftId(accountKey, oldDraftId, newDraftId) }
            .onFailure { Log.w(TAG, "Не удалось обновить привязку локального черновика", it) }
    }

    /** Удаляет снимки, привязанные к [draftId], и возвращает пути их локальных вложений. */
    fun clearForDraftId(draftId: String): List<String> {
        return runCatching {
            store?.deleteByDraftId(accountKey, draftId)
                .orEmpty()
                .flatMap { snapshot -> snapshot.attachments }
                .mapNotNull { attachment -> attachment.localFilePath?.takeIf { it.isNotBlank() } }
        }.onFailure { Log.w(TAG, "Не удалось удалить связанные локальные черновики", it) }
            .getOrDefault(emptyList())
    }

    fun persist(draft: ComposeDraft, attachments: List<Attachment>) {
        val snapshot = StoredComposeDraft(
            to = draft.to,
            cc = draft.cc,
            bcc = draft.bcc,
            subject = draft.subject,
            body = draft.body,
            attachments = attachments,
            autoSignatureBody = draft.autoSignatureBody,
            draftId = currentDraftId,
            inReplyTo = draft.inReplyTo,
            references = draft.references
        )
        val effective = draft.copy(attachments = attachments)
        runCatching {
            val currentStore = store ?: return@runCatching
            if (effective.isEmpty) {
                currentStore.delete(accountKey, draftKey)
            } else {
                currentStore.save(accountKey, draftKey, snapshot)
            }
        }.onFailure { Log.w(TAG, "Не удалось сохранить локальный черновик", it) }
    }

    fun clear() {
        runCatching { store?.delete(accountKey, draftKey) }
            .onFailure { Log.w(TAG, "Не удалось удалить локальный черновик", it) }
    }

    fun markMissing(current: ComposeUiState, attachment: Attachment): ComposeUiState =
        current.copy(missingAttachmentIds = current.missingAttachmentIds + attachment.id)

    suspend fun clearAndReleaseCopies(application: Application, paths: List<String>) {
        withAttachmentStorageLock {
            clear()
            if (paths.isEmpty()) return@withAttachmentStorageLock
            try {
                QueuedAttachmentCleanup.releaseUnderLock(application, paths)
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось освободить локальные копии вложений", e)
            }
        }
    }

    private fun isAttachmentFileAvailable(attachment: Attachment): Boolean {
        val path = attachment.localFilePath
        if (path.isNullOrBlank()) return attachment.isUploaded
        return File(path).isFile
    }

    private companion object {
        const val TAG = "ComposeViewModel"
    }
}

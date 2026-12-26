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
    private val storeProvider: () -> ComposeDraftStore?
) {
    private val store: ComposeDraftStore? by lazy {
        runCatching { storeProvider() }
            .onFailure { Log.w(TAG, "Не удалось открыть локальное хранилище черновиков", it) }
            .getOrNull()
    }

    private val restoredSnapshot: StoredComposeDraft? by lazy {
        runCatching { store?.load(accountKey, draftKey) }
            .onFailure { Log.w(TAG, "Не удалось прочитать локальный черновик", it) }
            .getOrNull()
    }

    val hasRestoredDraft: Boolean
        get() = restoredSnapshot != null

    val restoredDraftId: String?
        get() = restoredSnapshot?.draftId

    private var currentDraftId: String? = restoredSnapshot?.draftId

    fun restoredEditorDraft(): ComposeDraft {
        val snapshot = restoredSnapshot ?: return ComposeDraft()
        return ComposeDraft(
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments.filter { it.isUploaded },
            autoSignatureBody = snapshot.autoSignatureBody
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

    fun persist(draft: ComposeDraft, attachments: List<Attachment>) {
        val snapshot = StoredComposeDraft(
            to = draft.to,
            subject = draft.subject,
            body = draft.body,
            attachments = attachments,
            autoSignatureBody = draft.autoSignatureBody,
            draftId = currentDraftId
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

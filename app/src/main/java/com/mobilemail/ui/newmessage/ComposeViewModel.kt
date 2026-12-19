package com.mobilemail.ui.newmessage

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.toData
import com.mobilemail.data.repository.ComposeRepository
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.data.sync.OfflineAttachmentStorage
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.ui.common.SnackbarDuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ComposeUiState(
    val isSending: Boolean = false,
    val isSavingDraft: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    override val error: AppError? = null,
    override val notification: NotificationState = NotificationState.None
) : FeatureScreenUiState

class ComposeViewModel(
    application: Application,
    private val server: String,
    private val email: String,
    private val accountId: String,
    private val repositoryOverride: IComposeRepository? = null,
    private val attachmentStoreOverride: AttachmentFileStore? = null
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ComposeUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState

    private var repository: IComposeRepository? = null

    private val draftSync = DraftSyncCoordinator(
        scope = viewModelScope,
        saveDraft = ::saveDraftRemotely,
        sendMessage = ::sendRemotely
    )
    private val attachmentStore by lazy {
        attachmentStoreOverride ?: OfflineAttachmentStorage.forContext(getApplication())
    }
    private val attachmentMutex = Mutex()

    init {
        viewModelScope.launch {
            draftSync.isSaving.collect { saving ->
                _uiState.value = _uiState.value.copy(isSavingDraft = saving)
            }
        }
        if (repositoryOverride != null) {
            repository = repositoryOverride
        } else {
            viewModelScope.launch {
                try {
                    val jmapClient = MailClientFactory.create(getApplication(), server, email, accountId)
                    repository = ComposeRepository(jmapClient)
                } catch (e: Exception) {
                    Log.e("ComposeViewModel", "Ошибка инициализации клиента", e)
                    _uiState.value = _uiState.value.copy(error = ErrorMapper.mapException(e))
                }
            }
        }
    }

    private val draftEditor = ComposeDraftEditor(saveDraft = ::saveDraftToServer)
    val draft: StateFlow<ComposeDraft> = draftEditor.draft

    fun seedDraft(to: String, subject: String, body: String) = draftEditor.seed(to, subject, body)

    fun appendSignatureIfEmpty(signature: String) = draftEditor.appendSignatureIfEmpty(signature)

    fun updateTo(value: String) = draftEditor.updateTo(value)

    fun updateSubject(value: String) = draftEditor.updateSubject(value)

    fun updateBody(value: String) = draftEditor.updateBody(value)

    suspend fun autosaveDraft(): Boolean = draftEditor.autosave()

    /** Сохраняет черновик перед выходом; `false` — запись не подтверждена, текст остаётся в редакторе. */
    suspend fun flushDraft(): Boolean = attachmentMutex.withLock {
        if (!uploadPendingAttachments()) return@withLock false
        draftEditor.flush()
    }

    private suspend fun uploadPendingAttachments(): Boolean {
        val attachments = _uiState.value.attachments
        if (attachments.none { !it.isUploaded }) return true

        val repo = repository
        if (repo == null) {
            showAttachmentError("Клиент ещё не готов, попробуйте снова")
            return false
        }

        val resolved = mutableListOf<Attachment>()
        for (attachment in attachments) {
            if (attachment.isUploaded) {
                resolved += attachment
                continue
            }
            val uploaded = uploadPendingAttachment(attachment, repo) ?: return false
            resolved += uploaded
        }

        _uiState.value = _uiState.value.copy(attachments = resolved)
        draftEditor.updateAttachments(uploadedAttachments(resolved))
        return true
    }

    private suspend fun uploadPendingAttachment(
        attachment: Attachment,
        repo: IComposeRepository
    ): Attachment? {
        val localPath = attachment.localFilePath
        if (localPath.isNullOrBlank()) {
            showAttachmentError("Не удалось подготовить вложение ${attachment.filename}")
            return null
        }
        val bytes = runCatchingSuspend {
            withContext(Dispatchers.IO) { OfflineAttachmentStorage.read(localPath) }
        }.fold(
            onSuccess = { it },
            onError = { e ->
                showAttachmentError(
                    "Не удалось загрузить вложение ${attachment.filename}: ${ErrorMapper.mapException(e).getUserMessage()}"
                )
                return null
            }
        )
        return repo.uploadAttachment(bytes, attachment.mime, attachment.filename).fold(
            onSuccess = { it.copy(localFilePath = localPath) },
            onError = { e ->
                Log.w("ComposeViewModel", "Не удалось повторить загрузку вложения", e)
                showAttachmentError(
                    "Не удалось загрузить вложение ${attachment.filename}: ${ErrorMapper.mapException(e).getUserMessage()}"
                )
                null
            }
        )
    }

    fun sendMessage(
        to: List<String>,
        subject: String,
        body: String,
        onSuccess: () -> Unit
    ) {
        val recipients = to.map { it.trim() }.filter { it.isNotBlank() }
        val trimmedSubject = subject.trim()
        val trimmedBody = body.trim()
        Log.d(
            "ComposeViewModel",
            "Отправка письма: toCount=${recipients.size}, subject=${trimmedSubject.length}ch, " +
                "body=${trimmedBody.length}ch, attachments=${_uiState.value.attachments.size}, " +
                "draftId=${draftSync.draftId}"
        )

        if (!validateSendInputs(recipients, trimmedSubject, trimmedBody)) return

        viewModelScope.launch {
            if (repository == null) {
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Клиент ещё не готов, попробуйте снова",
                        duration = SnackbarDuration.Short
                    )
                )
                return@launch
            }
            _uiState.value = _uiState.value.copy(isSending = true)
            val resolvedAttachments = resolveAttachmentsForSend(_uiState.value.attachments)
            if (resolvedAttachments == null) {
                _uiState.value = _uiState.value.copy(isSending = false)
                return@launch
            }
            val snapshot = DraftSnapshot(
                to = recipients,
                subject = trimmedSubject,
                body = trimmedBody,
                attachments = resolvedAttachments
            )
            dispatchSend(snapshot, onSuccess)
        }
    }

    private fun validateSendInputs(recipients: List<String>, trimmedSubject: String, trimmedBody: String): Boolean {
        if (recipients.isEmpty()) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Введите адрес получателя",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
            return false
        }
        if (trimmedSubject.isBlank() && trimmedBody.isBlank()) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Письмо пустое",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
            return false
        }
        return true
    }

    private suspend fun dispatchSend(snapshot: DraftSnapshot, onSuccess: () -> Unit) {
        draftSync.send(snapshot).fold(
            onError = { e ->
                Log.e("ComposeViewModel", "Ошибка отправки письма", e)
                handleSendError(e, snapshot, onSuccess)
            },
            onSuccess = { submissionId ->
                Log.d("ComposeViewModel", "EmailSubmission создан, submissionId=$submissionId")
                // Подтверждённая отправка — единственный момент, когда копии точно больше не нужны.
                QueuedAttachmentCleanup.release(getApplication(), snapshot.attachments.mapNotNull { it.localFilePath })
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    attachments = emptyList(),
                    notification = NotificationState.Snackbar(
                        message = "Письмо отправлено (submissionId=$submissionId). Проверяем доставку...",
                        duration = SnackbarDuration.Short
                    )
                )
                onSuccess()
                viewModelScope.launch { pollSubmissionStatus(submissionId) }
            }
        )
    }

    private suspend fun handleSendError(
        e: Throwable,
        snapshot: DraftSnapshot,
        onSuccess: () -> Unit
    ) {
        val outcomeUnknown = OfflineQueueManager.isSendOutcomeUnknown(e)
        when {
            outcomeUnknown || OfflineQueueManager.shouldQueue(e) -> viewModelScope.launch {
                if (outcomeUnknown) {
                    Log.w("ComposeViewModel", "Результат отправки неизвестен", e)
                }
                OfflineQueueManager.enqueueSend(
                    application = getApplication(),
                    server = server,
                    email = email,
                    accountId = accountId,
                    to = snapshot.to,
                    subject = snapshot.subject,
                    body = snapshot.body,
                    attachments = snapshot.attachments.map { it.toData() },
                    draftId = draftSync.draftId,
                    outcomeUnknown = outcomeUnknown
                )
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    attachments = emptyList(),
                    notification = NotificationState.Snackbar(
                        message = if (outcomeUnknown) {
                            "Не удалось подтвердить отправку: сервер мог принять письмо. " +
                                "Автоматического повтора не будет — проверьте «Отправленные» и очередь."
                        } else {
                            "Нет сети. Письмо поставлено в очередь на отправку."
                        },
                        duration = SnackbarDuration.Long
                    )
                )
                onSuccess()
            }
            else -> {
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    notification = NotificationState.Snackbar(
                        message = "Не удалось отправить письмо: ${ErrorMapper.mapException(e).getUserMessage()}",
                        duration = SnackbarDuration.Long
                    )
                )
            }
        }
    }

    private suspend fun pollSubmissionStatus(submissionId: String) {
        val repo = repository ?: return
        // Пробуем 12 раз с интервалом 5 сек (≈ 1 минута)
        repeat(12) { attempt ->
            if (!viewModelScope.isActive) return
            kotlinx.coroutines.delay(5000)

            repo.getEmailSubmissionStatus(submissionId).fold(
                onError = { e ->
                    Log.w("ComposeViewModel", "EmailSubmission/get недоступен или ошибка статуса", e)
                    if (attempt == 0) {
                        _uiState.value = _uiState.value.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось проверить статус доставки (сервер не поддерживает EmailSubmission/get)",
                                duration = SnackbarDuration.Short
                            )
                        )
                    }
                    return
                },
                onSuccess = { status ->
                    val finalNotification = resolveSubmissionNotification(status)
                    if (finalNotification != null) {
                        _uiState.value = _uiState.value.copy(notification = finalNotification)
                        return
                    }
                }
            )
        }
    }

    fun addAttachment(
        resolver: ContentResolver,
        uri: Uri
    ) {
        viewModelScope.launch {
            attachmentMutex.withLock {
                val result = withContext(Dispatchers.IO) {
                    runCatching { readAttachmentFromUri(resolver, uri) }
                }

                result.fold(
                    onSuccess = { content -> addAttachmentContent(content.name, content.mime, content.bytes) },
                    onFailure = { e ->
                        Log.e("ComposeViewModel", "Ошибка чтения вложения", e)
                        showAttachmentError(e.message ?: "Не удалось добавить вложение", SnackbarDuration.Short)
                    }
                )
            }
        }
    }

    internal suspend fun addAttachmentContent(name: String, type: String, bytes: ByteArray) {
        val persisted = withContext(Dispatchers.IO) {
            runCatching { attachmentStore.persist(accountId, name, bytes) }
        }
        persisted.fold(
            onSuccess = { localPath -> uploadAttachmentFile(name, type, bytes, localPath, repository) },
            onFailure = { e ->
                Log.e("ComposeViewModel", "Ошибка сохранения вложения", e)
                showAttachmentError(e.message ?: "Не удалось добавить вложение", SnackbarDuration.Short)
            }
        )
    }

    private fun showAttachmentError(
        message: String,
        duration: SnackbarDuration = SnackbarDuration.Long
    ) {
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(message = message, duration = duration)
        )
    }

    private fun readAttachmentFromUri(resolver: ContentResolver, uri: Uri): AttachmentContent {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                } else null
            } ?: "attachment"

        val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))
                } else null
            }

        val type = resolver.getType(uri) ?: "application/octet-stream"
        val bytes = readAttachmentBytes(declaredSize = size) { resolver.openInputStream(uri) }
        return AttachmentContent(name, type, bytes)
    }

    private suspend fun uploadAttachmentFile(name: String, type: String, bytes: ByteArray, localPath: String?, repo: IComposeRepository?) {
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = "Загрузка вложения: $name",
                duration = com.mobilemail.ui.common.SnackbarDuration.Short
            )
        )
        if (repo == null) {
            handleUploadError(IllegalStateException("Клиент не готов"), name, type, bytes.size.toLong(), localPath)
            return
        }
        repo.uploadAttachment(bytes, type, name).fold(
            onError = { e ->
                Log.e("ComposeViewModel", "Ошибка загрузки вложения", e)
                handleUploadError(e, name, type, bytes.size.toLong(), localPath)
            },
            onSuccess = { attachment ->
                val attachments = _uiState.value.attachments + attachment.copy(localFilePath = localPath)
                _uiState.value = _uiState.value.copy(
                    attachments = attachments,
                    notification = NotificationState.Snackbar(
                        message = "Вложение добавлено: ${attachment.filename}",
                        duration = com.mobilemail.ui.common.SnackbarDuration.Short
                    )
                )
                draftEditor.updateAttachments(uploadedAttachments(attachments))
            }
        )
    }

    private fun handleUploadError(e: Throwable, name: String, type: String, size: Long, localPath: String?) {
        if (OfflineQueueManager.shouldQueue(e)) {
            val attachments = _uiState.value.attachments + Attachment(
                id = "local:${System.currentTimeMillis()}:$name",
                filename = name,
                mime = type,
                size = size,
                localFilePath = localPath,
                isUploaded = false
            )
            _uiState.value = _uiState.value.copy(
                attachments = attachments,
                notification = NotificationState.Snackbar(
                    message = "Нет сети. Вложение сохранено локально и будет загружено при отправке.",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                )
            )
        } else {
            // Вложение не попало в письмо и очередь, поэтому копия ему больше не нужна.
            attachmentStore.delete(localPath)
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Не удалось загрузить вложение: ${ErrorMapper.mapException(e).getUserMessage()}",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                )
            )
        }
    }

    fun removeAttachment(attachment: Attachment) {
        attachmentStore.delete(attachment.localFilePath)
        val attachments = _uiState.value.attachments.filterNot { it.id == attachment.id }
        _uiState.value = _uiState.value.copy(attachments = attachments)
        draftEditor.updateAttachments(uploadedAttachments(attachments))
    }

    private fun uploadedAttachments(attachments: List<Attachment>): List<Attachment> =
        attachments.filter { it.isUploaded }

    /**
     * Ставит черновик в очередь автосохранения. Сохранения и отправка одного письма
     * выполняются последовательно: правки, пришедшие во время сохранения, сохраняются
     * последним снимком.
     */
    fun saveDraft(to: List<String>, subject: String, body: String) {
        val snapshot = DraftSnapshot(
            to = to.map { it.trim() }.filter { it.isNotBlank() },
            subject = subject.trim(),
            body = body.trim(),
            attachments = uploadedAttachments(_uiState.value.attachments)
        )
        if (snapshot.isEmpty) return

        Log.d(
            "ComposeViewModel",
            "Сохранение черновика: toCount=${snapshot.to.size}, " +
                "subject=${snapshot.subject.length}ch, body=${snapshot.body.length}ch, " +
                "attachments=${snapshot.attachments.size}, draftId=${draftSync.draftId}"
        )

        draftSync.requestSave(snapshot)
    }

    private suspend fun saveDraftRemotely(snapshot: DraftSnapshot, draftId: String?): Result<String> {
        val repo = repository ?: return Result.Error(IllegalStateException("Клиент ещё не готов"))
        return repo.saveDraft(
            from = email,
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            draftId = draftId
        )
    }

    private suspend fun sendRemotely(snapshot: DraftSnapshot, draftId: String?): Result<String> {
        val repo = repository ?: return Result.Error(IllegalStateException("Клиент ещё не готов"))
        return repo.sendMessage(
            from = email,
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            draftId = draftId
        )
    }

    private suspend fun saveDraftToServer(draft: ComposeDraft): Boolean {
        val snapshot = DraftSnapshot(
            to = draft.to.split(",", ";").map { it.trim() }.filter { it.isNotBlank() },
            subject = draft.subject.trim(),
            body = draft.body.trim(),
            attachments = draft.attachments
        )
        val saved = draftSync.save(snapshot)
        if (!saved) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Не удалось сохранить черновик, попробуйте снова",
                    duration = SnackbarDuration.Long
                )
            )
        }
        return saved
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    private fun resolveSubmissionNotification(status: com.mobilemail.domain.model.EmailSubmissionStatus): NotificationState.Snackbar? {
        val text = status.lastStatusText
        if (!text.isNullOrBlank()) {
            return NotificationState.Snackbar(message = "Статус доставки: $text", duration = SnackbarDuration.Long)
        }
        if (status.failed == true) {
            return NotificationState.Snackbar(message = "Доставка письма не удалась", duration = SnackbarDuration.Long)
        }
        if (status.delivered == true) {
            return NotificationState.Snackbar(message = "Письмо доставлено", duration = SnackbarDuration.Short)
        }
        return null
    }

    private suspend fun resolveAttachmentsForSend(attachments: List<Attachment>): List<Attachment>? {
        val repo = repository ?: return null
        val resolved = mutableListOf<Attachment>()
        for (attachment in attachments) {
            if (attachment.isUploaded) {
                resolved += attachment
                continue
            }

            val localPath = attachment.localFilePath
            if (localPath.isNullOrBlank()) {
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Не удалось подготовить вложение ${attachment.filename}",
                        duration = SnackbarDuration.Long
                    )
                )
                return null
            }

            val bytes = withContext(Dispatchers.IO) { OfflineAttachmentStorage.read(localPath) }
            var uploadedAttachment: Attachment? = null
            repo.uploadAttachment(bytes, attachment.mime, attachment.filename).fold(
                onError = { e ->
                    if (OfflineQueueManager.shouldQueue(e)) {
                        uploadedAttachment = attachment
                    } else {
                        _uiState.value = _uiState.value.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось загрузить вложение ${attachment.filename}: " +
                                    ErrorMapper.mapException(e).getUserMessage(),
                                duration = SnackbarDuration.Long
                            )
                        )
                    }
                },
                onSuccess = { uploaded ->
                    uploadedAttachment = uploaded.copy(localFilePath = localPath)
                }
            )

            if (uploadedAttachment == null) return null
            resolved += uploadedAttachment
        }

        if (resolved != attachments) {
            _uiState.value = _uiState.value.copy(attachments = resolved)
            draftEditor.updateAttachments(uploadedAttachments(resolved))
        }
        return resolved
    }
}

private data class AttachmentContent(
    val name: String,
    val mime: String,
    val bytes: ByteArray
)

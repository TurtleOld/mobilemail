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
import com.mobilemail.data.sync.withAttachmentStorageLock
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.security.ComposeDraftStore
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.ui.common.SnackbarDuration
import com.mobilemail.util.LogRedactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private object DraftDeleteScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

data class ComposeUiState(
    val isSending: Boolean = false,
    val isSent: Boolean = false,
    val isDiscarded: Boolean = false,
    val isDiscarding: Boolean = false,
    val isSavingDraft: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val missingAttachmentIds: Set<String> = emptySet(),
    override val error: AppError? = null,
    override val notification: NotificationState = NotificationState.None
) : FeatureScreenUiState

@Suppress("LargeClass", "TooManyFunctions", "LongParameterList")
class ComposeViewModel(
    application: Application,
    private val server: String,
    private val email: String,
    private val accountId: String,
    private val repositoryOverride: IComposeRepository? = null,
    private val attachmentStoreOverride: AttachmentFileStore? = null,
    private val draftStoreOverride: ComposeDraftStore? = null,
    private val draftKey: String = DEFAULT_COMPOSE_DRAFT_KEY,
    private val onOpenOutbox: () -> Unit = {}
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ComposeUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState

    private var repository: IComposeRepository? = null
    private var pendingPostSendWarning: String? = null

    private val attachmentStore by lazy {
        attachmentStoreOverride ?: OfflineAttachmentStorage.forContext(getApplication())
    }
    private val attachmentMutationMutex = Mutex()

    private val localAccountKey = LocalAccountIdentity.of(server, email)

    private val localDrafts = ComposeLocalDraftController(
        accountKey = localAccountKey,
        draftKey = draftKey,
        storeProvider = {
            draftStoreOverride ?: ComposeDraftStore.forContext(getApplication())
        }
    )

    private val draftSync = DraftSyncCoordinator(
        scope = viewModelScope,
        saveDraft = ::saveDraftRemotely,
        sendMessage = ::sendRemotely,
        initialDraftId = localDrafts.restoredDraftId,
        onDraftIdChanged = ::onDraftIdChanged
    )

    private val draftEditor = ComposeDraftEditor(
        saveDraft = ::saveDraftToServer,
        initialDraft = localDrafts.restoredEditorDraft(),
        initialSeeded = localDrafts.hasRestoredDraft
    )
    val draft: StateFlow<ComposeDraft> = draftEditor.draft

    init {
        _uiState.value = localDrafts.restoreUiState(_uiState.value)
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

    fun seedDraft(to: String, subject: String, body: String) {
        if (!canEditDraft) return
        draftEditor.seed(to, subject, body)
        persistLocalDraft()
    }

    fun appendSignatureIfEmpty(signature: String) {
        if (!canEditDraft) return
        draftEditor.appendSignatureIfEmpty(signature)
        persistLocalDraft()
    }

    fun updateTo(value: String) {
        if (!canEditDraft) return
        draftEditor.updateTo(value)
        persistLocalDraft()
    }

    fun updateSubject(value: String) {
        if (!canEditDraft) return
        draftEditor.updateSubject(value)
        persistLocalDraft()
    }

    fun updateBody(value: String) {
        if (!canEditDraft) return
        draftEditor.updateBody(value)
        persistLocalDraft()
    }

    fun discardDraft(onDiscarded: () -> Unit = {}) {
        if (!canEditDraft) return
        val serverDraftId = draftSync.draftId
        if (serverDraftId == null) {
            completeDraftDiscard(onDiscarded)
            return
        }
        _uiState.value = _uiState.value.copy(isDiscarding = true)
        DraftDeleteScope.scope.launch {
            val result = deleteDraftOrQueue(serverDraftId)
            if (result.isSuccess) {
                completeDraftDiscard(onDiscarded)
            } else {
                _uiState.value = _uiState.value.copy(isDiscarding = false)
                val error = result.exceptionOrNull() ?: IllegalStateException("Не удалось удалить черновик")
                Log.w("ComposeViewModel", "Не удалось удалить черновик на сервере", error)
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Не удалось удалить черновик: ${ErrorMapper.mapException(error).getUserMessage()}",
                        duration = SnackbarDuration.Long
                    )
                )
            }
        }
    }

    private fun completeDraftDiscard(onDiscarded: () -> Unit) {
        val paths = _uiState.value.attachments.mapNotNull { it.localFilePath }
        draftSync.discard()
        draftEditor.discard()
        _uiState.value = _uiState.value.copy(
            isDiscarded = true,
            isDiscarding = false,
            attachments = emptyList(),
            missingAttachmentIds = emptySet()
        )
        localDrafts.updateDraftId(null)
        viewModelScope.launch {
            withContext(NonCancellable) {
                localDrafts.clearAndReleaseCopies(getApplication(), paths)
                withContext(Dispatchers.Main.immediate) { onDiscarded() }
            }
        }
    }

    /** Выход без сохранения: отбрасывает несохранённые локальные правки. */
    fun revertUnsavedChanges() {
        if (isComposeTerminal || _uiState.value.isDiscarding) return
        val reverted = draftEditor.revertToSaved()
        _uiState.value = _uiState.value.copy(
            attachments = reverted.attachments,
            missingAttachmentIds = emptySet(),
            notification = NotificationState.None
        )
        localDrafts.persist(reverted, reverted.attachments)
    }

    suspend fun autosaveDraft(): Boolean = if (canEditDraft) draftEditor.autosave() else true

    /** Сохраняет черновик перед выходом; `false` — запись не подтверждена, текст остаётся в редакторе. */
    suspend fun flushDraft(): Boolean = attachmentMutationMutex.withLock {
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

        _uiState.value = _uiState.value.copy(
            attachments = resolved,
            missingAttachmentIds = _uiState.value.missingAttachmentIds - resolved.map { it.id }.toSet()
        )
        draftEditor.updateAttachments(uploadedAttachments(resolved))
        persistLocalDraft()
        return true
    }

    private suspend fun uploadPendingAttachment(
        attachment: Attachment,
        repo: IComposeRepository
    ): Attachment? {
        val localPath = attachment.localFilePath
        if (localPath.isNullOrBlank() || !File(localPath).isFile) {
            _uiState.value = localDrafts.markMissing(_uiState.value, attachment)
            showAttachmentError("Не удалось загрузить вложение ${attachment.filename}: локальный файл недоступен")
            return null
        }
        val bytes = runCatchingSuspend {
            withContext(Dispatchers.IO) { OfflineAttachmentStorage.read(localPath) }
        }.fold(
            onSuccess = { it },
            onError = { e ->
                _uiState.value = localDrafts.markMissing(_uiState.value, attachment)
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
        onSuccess: () -> Unit,
        onPostSendWarning: (String) -> Unit = {}
    ) {
        if (!canEditDraft) return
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

        _uiState.value = _uiState.value.copy(isSending = true)
        viewModelScope.launch {
            if (repository == null) {
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    notification = NotificationState.Snackbar(
                        message = "Клиент ещё не готов, попробуйте снова",
                        duration = SnackbarDuration.Short
                    )
                )
                return@launch
            }
            attachmentMutationMutex.withLock {
                if (_uiState.value.isSent || _uiState.value.isDiscarded) {
                    _uiState.value = _uiState.value.copy(isSending = false)
                    return@withLock
                }
                val resolvedAttachments = resolveAttachmentsForSend(_uiState.value.attachments)
                if (resolvedAttachments == null) {
                    _uiState.value = _uiState.value.copy(isSending = false)
                    return@withLock
                }
                val snapshot = DraftSnapshot(
                    to = recipients,
                    subject = trimmedSubject,
                    body = trimmedBody,
                    attachments = resolvedAttachments
                )
                dispatchSend(snapshot, onSuccess, onPostSendWarning)
            }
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

    private suspend fun dispatchSend(
        snapshot: DraftSnapshot,
        onSuccess: () -> Unit,
        onPostSendWarning: (String) -> Unit
    ) {
        pendingPostSendWarning = null
        draftSync.send(snapshot).fold(
            onError = { e ->
                pendingPostSendWarning = null
                Log.e("ComposeViewModel", "Ошибка отправки письма", e)
                handleSendError(e, snapshot, onSuccess)
            },
            onSuccess = { submissionId ->
                val warning = pendingPostSendWarning
                pendingPostSendWarning = null
                Log.d("ComposeViewModel", "EmailSubmission создан, submissionId=$submissionId")
                _uiState.value = _uiState.value.copy(isSent = true)
                // Подтверждённая отправка — единственный момент, когда копии точно больше не нужны.
                localDrafts.clearAndReleaseCopies(
                    getApplication(),
                    snapshot.attachments.mapNotNull { it.localFilePath }
                )
                val notification = if (warning != null) {
                    NotificationState.Snackbar(message = warning, duration = SnackbarDuration.Long)
                } else {
                    NotificationState.Snackbar(
                        message = "Письмо отправлено (submissionId=$submissionId). Проверяем доставку...",
                        duration = SnackbarDuration.Short
                    )
                }
                _uiState.value = _uiState.value.copy(
                    isSent = true,
                    attachments = emptyList(),
                    missingAttachmentIds = emptySet(),
                    notification = notification
                )
                if (warning != null) {
                    onPostSendWarning(warning)
                }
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
                withAttachmentStorageLock {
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
                    localDrafts.clear()
                }
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    isSent = true,
                    attachments = emptyList(),
                    missingAttachmentIds = emptySet(),
                    notification = NotificationState.Snackbar(
                        message = if (outcomeUnknown) {
                            "Не удалось подтвердить отправку: сервер мог принять письмо. " +
                                "Автоматического повтора не будет — проверьте «Отправленные» и очередь."
                        } else {
                            "Нет сети. Письмо поставлено в очередь на отправку."
                        },
                        actionLabel = "Очередь",
                        onAction = onOpenOutbox,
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
        if (!canEditDraft) return
        viewModelScope.launch {
            attachmentMutationMutex.withLock {
                if (isComposeTerminal) return@withLock
                val result = withContext(Dispatchers.IO) {
                    runCatching { readAttachmentFromUri(resolver, uri) }
                }

                result.fold(
                    onSuccess = { content ->
                        addAcceptedAttachmentContent(content.name, content.mime, content.bytes)
                    },
                    onFailure = { e ->
                        Log.e("ComposeViewModel", "Ошибка чтения вложения", e)
                        showAttachmentError(e.message ?: "Не удалось добавить вложение", SnackbarDuration.Short)
                    }
                )
            }
        }
    }

    internal suspend fun addAttachmentContent(name: String, type: String, bytes: ByteArray) {
        if (!canEditDraft) return
        attachmentMutationMutex.withLock {
            if (isComposeTerminal) return@withLock
            addAcceptedAttachmentContent(name, type, bytes)
        }
    }

    private suspend fun addAcceptedAttachmentContent(name: String, type: String, bytes: ByteArray) {
        val pending = withAttachmentStorageLock {
            val persisted = withContext(Dispatchers.IO) {
                runCatching { attachmentStore.persist(localAccountKey, name, bytes) }
            }
            persisted.fold(
                onSuccess = { localPath ->
                    if (isComposeTerminal) {
                        attachmentStore.delete(localPath)
                        null
                    } else {
                        val attachment = Attachment(
                            id = "local:${System.currentTimeMillis()}:$name",
                            filename = name,
                            mime = type,
                            size = bytes.size.toLong(),
                            localFilePath = localPath,
                            isUploaded = false
                        )
                        _uiState.value = _uiState.value.copy(
                            attachments = _uiState.value.attachments + attachment
                        )
                        persistLocalDraft()
                        attachment
                    }
                },
                onFailure = { e ->
                    Log.e("ComposeViewModel", "Ошибка сохранения вложения", e)
                    showAttachmentError(e.message ?: "Не удалось добавить вложение", SnackbarDuration.Short)
                    null
                }
            )
        }
        if (pending != null) {
            uploadAttachmentFile(pending, bytes, repository)
        }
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

    private suspend fun uploadAttachmentFile(pending: Attachment, bytes: ByteArray, repo: IComposeRepository?) {
        val name = pending.filename
        val type = pending.mime
        val localPath = pending.localFilePath
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = "Загрузка вложения: $name",
                duration = com.mobilemail.ui.common.SnackbarDuration.Short
            )
        )
        if (repo == null) {
            handleUploadError(IllegalStateException("Клиент не готов"), pending)
            return
        }
        repo.uploadAttachment(bytes, type, name).fold(
            onError = { e ->
                Log.e("ComposeViewModel", "Ошибка загрузки вложения", e)
                handleUploadError(e, pending)
            },
            onSuccess = { attachment ->
                val uploaded = attachment.copy(localFilePath = localPath)
                val attachments = _uiState.value.attachments.map { existing ->
                    if (existing.id == pending.id) uploaded else existing
                }
                _uiState.value = _uiState.value.copy(
                    attachments = attachments,
                    missingAttachmentIds = _uiState.value.missingAttachmentIds - pending.id - uploaded.id,
                    notification = NotificationState.Snackbar(
                        message = "Вложение добавлено: ${attachment.filename}",
                        duration = com.mobilemail.ui.common.SnackbarDuration.Short
                    )
                )
                draftEditor.updateAttachments(uploadedAttachments(attachments))
                persistLocalDraft()
            }
        )
    }

    private suspend fun handleUploadError(e: Throwable, pending: Attachment) {
        withAttachmentStorageLock {
            if (OfflineQueueManager.shouldQueue(e)) {
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Нет сети. Вложение сохранено локально и будет загружено при отправке.",
                        duration = com.mobilemail.ui.common.SnackbarDuration.Long
                    )
                )
                persistLocalDraft()
            } else {
                // Вложение не попало в письмо и очередь, поэтому копия ему больше не нужна.
                attachmentStore.delete(pending.localFilePath)
                val attachments = _uiState.value.attachments.filterNot { it.id == pending.id }
                _uiState.value = _uiState.value.copy(
                    attachments = attachments,
                    missingAttachmentIds = _uiState.value.missingAttachmentIds - pending.id,
                    notification = NotificationState.Snackbar(
                        message = "Не удалось загрузить вложение: ${ErrorMapper.mapException(e).getUserMessage()}",
                        duration = com.mobilemail.ui.common.SnackbarDuration.Long
                    )
                )
                draftEditor.updateAttachments(uploadedAttachments(attachments))
                persistLocalDraft()
            }
        }
    }

    fun removeAttachment(attachment: Attachment) {
        if (!canEditDraft) return
        attachmentStore.delete(attachment.localFilePath)
        val attachments = _uiState.value.attachments.filterNot { it.id == attachment.id }
        _uiState.value = _uiState.value.copy(
            attachments = attachments,
            missingAttachmentIds = _uiState.value.missingAttachmentIds - attachment.id
        )
        draftEditor.updateAttachments(uploadedAttachments(attachments))
        persistLocalDraft()
    }

    private fun uploadedAttachments(attachments: List<Attachment>): List<Attachment> =
        attachments.filter { it.isUploaded }

    private fun onDraftIdChanged(draftId: String?) {
        if (_uiState.value.isDiscarded) {
            if (draftId != null) {
                DraftDeleteScope.scope.launch {
                    deleteDraftOrQueue(draftId).exceptionOrNull()?.let { error ->
                        Log.w("ComposeViewModel", "Не удалось удалить черновик на сервере", error)
                        _uiState.value = _uiState.value.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось удалить черновик: ${ErrorMapper.mapException(error).getUserMessage()}",
                                duration = SnackbarDuration.Long
                            )
                        )
                    }
                }
            }
            return
        }
        localDrafts.updateDraftId(draftId)
        persistLocalDraft()
    }

    private suspend fun deleteDraftOrQueue(draftId: String): kotlin.Result<Unit> {
        val enqueue = suspend {
            runCatching {
                OfflineQueueManager.enqueueDelete(getApplication(), server, email, accountId, draftId)
            }
        }
        val repo = repository ?: return enqueue()
        return repo.deleteDraft(draftId).fold(
            onError = { error ->
                if (OfflineQueueManager.shouldQueue(error)) enqueue() else kotlin.Result.failure(error)
            },
            onSuccess = { kotlin.Result.success(Unit) }
        )
    }

    private val isComposeTerminal: Boolean
        get() = _uiState.value.isSent || _uiState.value.isDiscarded

    private val canEditDraft: Boolean
        get() = !_uiState.value.isSending && !_uiState.value.isDiscarding && !isComposeTerminal

    private fun persistLocalDraft() {
        if (isComposeTerminal) return
        localDrafts.persist(draftEditor.draft.value, _uiState.value.attachments)
    }

    /**
     * Ставит черновик в очередь автосохранения. Сохранения и отправка одного письма
     * выполняются последовательно: правки, пришедшие во время сохранения, сохраняются
     * последним снимком.
     */
    fun saveDraft(to: List<String>, subject: String, body: String) {
        if (!canEditDraft) return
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
        return repo.sendMessageWithResult(
            from = email,
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            draftId = draftId
        ).fold(
            onError = { Result.Error(it) },
            onSuccess = { sendResult ->
                if (!sendResult.updateWarning.isNullOrBlank()) {
                    Log.w(
                        "ComposeViewModel",
                        "Письмо отправлено, но обновление черновика не выполнено: " +
                            LogRedactor.redact("submissionId=${sendResult.submissionId}, warning=${sendResult.updateWarning}")
                    )
                    pendingPostSendWarning = "Письмо отправлено, но не удалось переместить из черновиков"
                }
                Result.Success(sendResult.submissionId)
            }
        )
    }

    private suspend fun saveDraftToServer(draft: ComposeDraft): Boolean {
        val snapshot = DraftSnapshot(
            to = draft.to.split(",", ";").map { it.trim() }.filter { it.isNotBlank() },
            subject = draft.subject.trim(),
            body = draft.body.trim(),
            attachments = uploadedAttachments(draft.attachments)
        )
        return when (val result = draftSync.save(snapshot)) {
            DraftSaveResult.Success -> true
            is DraftSaveResult.Failure -> {
                _uiState.value = _uiState.value.copy(error = result.error)
                false
            }
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    private fun resolveSubmissionNotification(status: com.mobilemail.domain.model.EmailSubmissionStatus): NotificationState.Snackbar? {
        val text = status.lastStatusText?.takeIf { it.isNotBlank() }
        return when {
            status.failed == true -> NotificationState.Snackbar(
                message = if (text != null) "Доставка письма не удалась: $text" else "Доставка письма не удалась",
                duration = SnackbarDuration.Long
            )
            status.delivered == true -> NotificationState.Snackbar(
                message = if (text != null) "Письмо доставлено: $text" else "Письмо доставлено",
                duration = SnackbarDuration.Short
            )
            else -> null
        }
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
            val missingPath = localPath.isNullOrBlank() || !File(localPath).isFile
            val bytes = if (missingPath) {
                _uiState.value = localDrafts.markMissing(_uiState.value, attachment)
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Не удалось подготовить вложение ${attachment.filename}: локальный файл недоступен",
                        duration = SnackbarDuration.Long
                    )
                )
                null
            } else {
                runCatchingSuspend {
                    withContext(Dispatchers.IO) { OfflineAttachmentStorage.read(localPath) }
                }.fold(
                    onSuccess = { it },
                    onError = { e ->
                        _uiState.value = localDrafts.markMissing(_uiState.value, attachment)
                        _uiState.value = _uiState.value.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось подготовить вложение ${attachment.filename}: " +
                                    ErrorMapper.mapException(e).getUserMessage(),
                                duration = SnackbarDuration.Long
                            )
                        )
                        null
                    }
                )
            }
            var uploadedAttachment: Attachment? = null
            if (bytes != null) {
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
            }

            if (uploadedAttachment == null) return null
            resolved += uploadedAttachment
        }

        if (resolved != attachments) {
            _uiState.value = _uiState.value.copy(attachments = resolved)
            draftEditor.updateAttachments(uploadedAttachments(resolved))
            persistLocalDraft()
        }
        return resolved
    }
}

private data class AttachmentContent(
    val name: String,
    val mime: String,
    val bytes: ByteArray
)

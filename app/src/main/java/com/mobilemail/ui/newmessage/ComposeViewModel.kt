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
import com.mobilemail.domain.model.Identity
import com.mobilemail.domain.model.toData
import com.mobilemail.data.repository.ComposeRepository
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.data.sync.OfflineAttachmentStorage
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.data.sync.withAttachmentStorageLock
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.util.isValidEmail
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

internal object ComposeBackgroundScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

private object DraftDeleteScope {
    val scope: CoroutineScope = ComposeBackgroundScope.scope
}

data class ComposeUiState(
    val isSending: Boolean = false,
    val isSent: Boolean = false,
    val isDiscarded: Boolean = false,
    val isDiscarding: Boolean = false,
    val isSavingDraft: Boolean = false,
    val isLoadingDraft: Boolean = false,
    val isDraftLoadFailed: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val missingAttachmentIds: Set<String> = emptySet(),
    val identities: List<Identity> = emptyList(),
    val selectedIdentity: Identity? = null,
    val identitiesLoaded: Boolean = false,
    val isUndoSendPending: Boolean = false,
    val undoSendRemainingSeconds: Int = 0,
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
    private val onOpenOutbox: () -> Unit = {},
    private val initialDraftId: String? = null,
    private val sendStatusScope: CoroutineScope = ComposeBackgroundScope.scope,
    private val undoSendDelaySecondsOverride: Long? = null
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ComposeUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState

    private var repository: IComposeRepository? = null
    private var pendingPostSendWarning: String? = null
    private var pendingClearedDraftPaths: List<String> = emptyList()
    private var pendingSendJob: kotlinx.coroutines.Job? = null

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
        },
        initialDraftId = initialDraftId
    )

    private val shouldLoadExistingDraft: Boolean =
        initialDraftId != null && !localDrafts.hasRestoredDraft

    private val draftSync = DraftSyncCoordinator(
        scope = viewModelScope,
        saveDraft = ::saveDraftRemotely,
        sendMessage = ::sendRemotely,
        initialDraftId = localDrafts.restoredDraftId ?: initialDraftId,
        onDraftIdChanged = ::onDraftIdChanged,
        onDraftSent = ::onDraftSent
    )

    private val draftEditor = ComposeDraftEditor(
        saveDraft = ::saveDraftToServer,
        initialDraft = localDrafts.restoredEditorDraft(),
        initialSeeded = localDrafts.hasRestoredDraft,
        initialConfirmed = false
    )
    val draft: StateFlow<ComposeDraft> = draftEditor.draft

    init {
        _uiState.value = localDrafts.restoreUiState(_uiState.value)
        if (shouldLoadExistingDraft) {
            _uiState.value = _uiState.value.copy(isLoadingDraft = true)
            localDrafts.updateDraftId(initialDraftId)
        }
        viewModelScope.launch {
            draftSync.isSaving.collect { saving ->
                _uiState.value = _uiState.value.copy(isSavingDraft = saving)
            }
        }
        if (repositoryOverride != null) {
            repository = repositoryOverride
            viewModelScope.launch { loadIdentities(repositoryOverride) }
            if (shouldLoadExistingDraft) {
                viewModelScope.launch { loadExistingDraft(repositoryOverride) }
            }
        } else {
            viewModelScope.launch {
                try {
                    val jmapClient = MailClientFactory.create(getApplication(), server, email, accountId)
                    val repo = ComposeRepository(jmapClient)
                    repository = repo
                    loadIdentities(repo)
                    if (shouldLoadExistingDraft) loadExistingDraft(repo)
                } catch (e: Exception) {
                    Log.e("ComposeViewModel", "Ошибка инициализации клиента", e)
                    _uiState.value = _uiState.value.copy(
                        error = ErrorMapper.mapException(e),
                        isLoadingDraft = false,
                        isDraftLoadFailed = shouldLoadExistingDraft,
                        identitiesLoaded = true
                    )
                }
            }
        }
    }

    private suspend fun loadIdentities(repo: IComposeRepository) {
        repo.getIdentities().fold(
            onError = { error ->
                Log.w("ComposeViewModel", "Не удалось загрузить идентичности", error)
                _uiState.value = _uiState.value.copy(identitiesLoaded = true)
            },
            onSuccess = { identities ->
                val current = _uiState.value.selectedIdentity
                val selected = current?.let { chosen ->
                    identities.firstOrNull { it.id == chosen.id }
                } ?: identities.firstOrNull { it.email.equals(email, ignoreCase = true) }
                    ?: identities.firstOrNull()
                _uiState.value = _uiState.value.copy(
                    identities = identities,
                    selectedIdentity = selected,
                    identitiesLoaded = true
                )
            }
        )
    }

    fun selectIdentity(identityId: String) {
        if (!canEditDraft) return
        val identity = _uiState.value.identities.firstOrNull { it.id == identityId } ?: return
        _uiState.value = _uiState.value.copy(selectedIdentity = identity)
    }

    private fun currentFrom(): String =
        _uiState.value.selectedIdentity?.email?.takeIf { it.isNotBlank() } ?: email

    private fun currentIdentityId(): String? = _uiState.value.selectedIdentity?.id

    private fun currentReplyTo(): List<String> = _uiState.value.selectedIdentity?.replyTo.orEmpty()

    private suspend fun loadExistingDraft(repo: IComposeRepository) {
        val draftId = initialDraftId ?: return
        repo.loadDraft(draftId).fold(
            onError = { e ->
                Log.w("ComposeViewModel", "Не удалось загрузить черновик", e)
                _uiState.value = _uiState.value.copy(
                    isLoadingDraft = false,
                    isDraftLoadFailed = true,
                    error = ErrorMapper.mapException(e)
                )
            },
            onSuccess = { message ->
                val draft = message.toComposeDraft()
                draftEditor.loadInitial(draft)
                localDrafts.updateDraftId(message.id)
                _uiState.value = _uiState.value.copy(
                    isLoadingDraft = false,
                    isDraftLoadFailed = false,
                    attachments = draft.attachments,
                    missingAttachmentIds = emptySet()
                )
                persistLocalDraft()
            }
        )
    }

    private fun MessageDetail.toComposeDraft(): ComposeDraft {
        val plainBody = body.text?.takeIf { it.isNotBlank() }
            ?: ComposePrefillStore.messagePlainBody(this)
        return ComposeDraft(
            to = to.joinToString(", ") { it.email },
            cc = cc.orEmpty().joinToString(", ") { it.email },
            bcc = bcc.orEmpty().joinToString(", ") { it.email },
            subject = subject,
            body = plainBody,
            attachments = attachments.filter { it.isBlobId && it.id.isNotBlank() },
            inReplyTo = inReplyTo,
            references = references
        )
    }

    fun seedDraft(
        to: String,
        subject: String,
        body: String,
        cc: String = "",
        bcc: String = "",
        attachments: List<Attachment> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList()
    ) {
        if (!canEditDraft) return
        val applied = draftEditor.seed(
            to = to,
            subject = subject,
            body = body,
            cc = cc,
            bcc = bcc,
            attachments = attachments,
            inReplyTo = inReplyTo,
            references = references
        )
        if (applied && attachments.isNotEmpty()) {
            _uiState.value = _uiState.value.copy(
                attachments = attachments,
                missingAttachmentIds = emptySet()
            )
        }
        persistLocalDraft()
    }

    fun appendSignatureIfEmpty(signature: String) {
        if (!canEditDraft) return
        draftEditor.appendSignatureIfEmpty(signature)
        persistLocalDraft()
    }

    fun applyIdentitySignature(signature: String) {
        if (!canEditDraft) return
        draftEditor.applyIdentitySignature(signature)
        persistLocalDraft()
    }

    fun updateTo(value: String) {
        if (!canEditDraft) return
        draftEditor.updateTo(value)
        persistLocalDraft()
    }

    fun updateCc(value: String) {
        if (!canEditDraft) return
        draftEditor.updateCc(value)
        persistLocalDraft()
    }

    fun updateBcc(value: String) {
        if (!canEditDraft) return
        draftEditor.updateBcc(value)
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
        _uiState.value = _uiState.value.copy(isDiscarding = true)
        DraftDeleteScope.scope.launch {
            var linkedPaths: List<String> = emptyList()
            val result = draftSync.deleteDraft(
                delete = { draftId -> deleteDraftOrQueue(draftId) },
                onDeleted = { deletedDraftId ->
                    if (deletedDraftId != null) {
                        linkedPaths = localDrafts.clearForDraftId(deletedDraftId)
                    }
                }
            )
            if (result.isSuccess) {
                completeDraftDiscard(onDiscarded, linkedPaths)
            } else {
                _uiState.value = _uiState.value.copy(isDiscarding = false)
                val error = (result as? Result.Error)?.exception
                    ?: IllegalStateException("Не удалось удалить черновик")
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

    private fun completeDraftDiscard(onDiscarded: () -> Unit, linkedAttachmentPaths: List<String> = emptyList()) {
        val paths = (_uiState.value.attachments.mapNotNull { it.localFilePath } + linkedAttachmentPaths).distinct()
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

    @Suppress("LongParameterList")
    fun sendMessage(
        to: List<String>,
        subject: String,
        body: String,
        onSuccess: () -> Unit,
        onPostSendWarning: (String) -> Unit = {},
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        sendAt: String? = null
    ) {
        if (!canEditDraft || _uiState.value.isUndoSendPending) return
        val recipients = to.map { it.trim() }.filter { it.isNotBlank() }
        val ccRecipients = cc.map { it.trim() }.filter { it.isNotBlank() }
        val bccRecipients = bcc.map { it.trim() }.filter { it.isNotBlank() }
        val trimmedSubject = subject.trim()
        val trimmedBody = body.trim()
        Log.d(
            "ComposeViewModel",
            "Отправка письма: toCount=${recipients.size}, ccCount=${ccRecipients.size}, " +
                "bccCount=${bccRecipients.size}, subject=${trimmedSubject.length}ch, " +
                "body=${trimmedBody.length}ch, attachments=${_uiState.value.attachments.size}, " +
                "draftId=${draftSync.draftId}, scheduled=${!sendAt.isNullOrBlank()}"
        )

        if (!validateSendInputs(recipients, ccRecipients, bccRecipients, trimmedSubject, trimmedBody)) return

        _uiState.value = _uiState.value.copy(isSending = true)
        pendingSendJob?.cancel()
        pendingSendJob = viewModelScope.launch {
            if (!awaitUndoSendWindowIfNeeded(sendAt)) return@launch
            if (repository == null) {
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    isUndoSendPending = false,
                    undoSendRemainingSeconds = 0,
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
                val currentDraft = draftEditor.draft.value
                val snapshot = DraftSnapshot(
                    to = recipients,
                    cc = ccRecipients,
                    bcc = bccRecipients,
                    subject = trimmedSubject,
                    body = trimmedBody,
                    attachments = resolvedAttachments,
                    inReplyTo = currentDraft.inReplyTo,
                    references = currentDraft.references,
                    from = currentFrom(),
                    identityId = currentIdentityId(),
                    replyTo = currentReplyTo(),
                    sendAt = sendAt
                )
                dispatchSend(snapshot, onSuccess, onPostSendWarning)
            }
        }
    }

    fun cancelPendingSend() {
        val job = pendingSendJob ?: return
        job.cancel()
        pendingSendJob = null
        _uiState.value = _uiState.value.copy(
            isSending = false,
            isUndoSendPending = false,
            undoSendRemainingSeconds = 0,
            notification = NotificationState.Snackbar(
                message = "Отправка отменена",
                duration = SnackbarDuration.Short
            )
        )
    }

    private suspend fun awaitUndoSendWindowIfNeeded(sendAt: String?): Boolean {
        val undoDelaySeconds = if (sendAt.isNullOrBlank()) resolveUndoSendDelaySeconds() else 0L
        if (undoDelaySeconds <= 0L) return true
        for (remaining in undoDelaySeconds downTo 1L) {
            _uiState.value = _uiState.value.copy(
                isSending = false,
                isUndoSendPending = true,
                undoSendRemainingSeconds = remaining.toInt(),
                notification = NotificationState.Snackbar(
                    message = "Отправка через $remaining с…",
                    actionLabel = "Отменить",
                    onAction = { cancelPendingSend() },
                    duration = SnackbarDuration.Short
                )
            )
            kotlinx.coroutines.delay(1_000L)
        }
        _uiState.value = _uiState.value.copy(
            isSending = true,
            isUndoSendPending = false,
            undoSendRemainingSeconds = 0
        )
        return true
    }

    private suspend fun resolveUndoSendDelaySeconds(): Long {
        undoSendDelaySecondsOverride?.let { return it.coerceIn(0L, 30L) }
        if (repositoryOverride != null) return 0L
        return runCatching {
            com.mobilemail.data.preferences.PreferencesManager(getApplication<Application>())
                .getUndoSendDelaySeconds()
        }.getOrDefault(0L)
    }

    private fun validateSendInputs(
        recipients: List<String>,
        cc: List<String>,
        bcc: List<String>,
        trimmedSubject: String,
        trimmedBody: String
    ): Boolean {
        if (recipients.isEmpty()) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Введите адрес получателя",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
            return false
        }
        val invalid = (recipients + cc + bcc).firstOrNull { !it.isValidEmail() }
        if (invalid != null) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Некорректный адрес: $invalid",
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
        pendingClearedDraftPaths = emptyList()
        draftSync.send(snapshot).fold(
            onError = { e ->
                pendingPostSendWarning = null
                pendingClearedDraftPaths = emptyList()
                Log.e("ComposeViewModel", "Ошибка отправки письма", e)
                handleSendError(e, snapshot, onSuccess, onPostSendWarning)
            },
            onSuccess = { submissionId ->
                val warning = pendingPostSendWarning
                pendingPostSendWarning = null
                Log.d("ComposeViewModel", "EmailSubmission создан, submissionId=$submissionId")
                _uiState.value = _uiState.value.copy(isSent = true)
                // Подтверждённая отправка — единственный момент, когда копии точно больше не нужны.
                val releasedPaths = (
                    snapshot.attachments.mapNotNull { it.localFilePath } + pendingClearedDraftPaths
                    ).distinct()
                pendingClearedDraftPaths = emptyList()
                localDrafts.clearAndReleaseCopies(getApplication(), releasedPaths)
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
                sendStatusScope.launch { pollSubmissionStatus(submissionId, onPostSendWarning) }
            }
        )
    }

    private suspend fun handleSendError(
        e: Throwable,
        snapshot: DraftSnapshot,
        onSuccess: () -> Unit,
        onPostSendWarning: (String) -> Unit
    ) {
        val outcomeUnknown = OfflineQueueManager.isSendOutcomeUnknown(e)
        when {
            outcomeUnknown || OfflineQueueManager.shouldQueue(e) -> viewModelScope.launch {
                if (outcomeUnknown) {
                    Log.w("ComposeViewModel", "Результат отправки неизвестен", e)
                }
                val linkedPaths = draftSync.draftId
                    ?.let { localDrafts.clearForDraftId(it) }
                    .orEmpty()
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
                        outcomeUnknown = outcomeUnknown,
                        cc = snapshot.cc,
                        bcc = snapshot.bcc,
                        inReplyTo = snapshot.inReplyTo,
                        references = snapshot.references,
                        from = snapshot.from,
                        identityId = snapshot.identityId,
                        replyTo = snapshot.replyTo,
                        sendAt = snapshot.sendAt
                    )
                    localDrafts.clear()
                    if (linkedPaths.isNotEmpty()) {
                        QueuedAttachmentCleanup.releaseUnderLock(getApplication(), linkedPaths)
                    }
                }
                val warningMessage = if (outcomeUnknown) {
                    "Не удалось подтвердить отправку: сервер мог принять письмо. " +
                        "Автоматического повтора не будет — проверьте «Отправленные» и очередь."
                } else {
                    "Нет сети. Письмо поставлено в очередь на отправку."
                }
                _uiState.value = _uiState.value.copy(
                    isSending = false,
                    isSent = true,
                    attachments = emptyList(),
                    missingAttachmentIds = emptySet(),
                    notification = NotificationState.Snackbar(
                        message = warningMessage,
                        actionLabel = "Очередь",
                        onAction = onOpenOutbox,
                        duration = SnackbarDuration.Long
                    )
                )
                if (outcomeUnknown) {
                    onPostSendWarning(warningMessage)
                }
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

    private suspend fun pollSubmissionStatus(submissionId: String, onPostSendWarning: (String) -> Unit) {
        val repo = repository ?: return
        // Пробуем 12 раз с интервалом 5 сек (≈ 1 минута); экран редактора к этому моменту может быть закрыт.
        repeat(12) {
            kotlinx.coroutines.delay(5000)

            repo.getEmailSubmissionStatus(submissionId).fold(
                onError = { e ->
                    Log.w("ComposeViewModel", "EmailSubmission/get недоступен или ошибка статуса", e)
                    notifyDeliveryStatusUnknown(
                        "Статус доставки письма неизвестен: не удалось проверить результат отправки. " +
                            "Проверьте «Отправленные».",
                        onPostSendWarning
                    )
                    return
                },
                onSuccess = { status ->
                    val finalNotification = resolveSubmissionNotification(status)
                    if (finalNotification != null) {
                        notifyDeliveryStatus(finalNotification, onPostSendWarning)
                        return
                    }
                }
            )
        }
        notifyDeliveryStatusUnknown(
            "Статус доставки письма неизвестен: сервер не сообщил результат за 1 минуту. " +
                "Проверьте «Отправленные».",
            onPostSendWarning
        )
    }

    private fun notifyDeliveryStatusUnknown(message: String, onPostSendWarning: (String) -> Unit) {
        val notification = NotificationState.Snackbar(message = message, duration = SnackbarDuration.Long)
        _uiState.value = _uiState.value.copy(notification = notification)
        onPostSendWarning(message)
    }

    private fun notifyDeliveryStatus(
        notification: NotificationState.Snackbar,
        onPostSendWarning: (String) -> Unit
    ) {
        _uiState.value = _uiState.value.copy(notification = notification)
        onPostSendWarning(notification.message)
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
        require(ExternalComposeIntentParser.isSafeAttachmentUri(uri, getApplication<Application>().packageName)) {
            "Небезопасный URI вложения"
        }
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
                    deleteDraftOrQueue(draftId).fold(
                        onError = { error ->
                            Log.w("ComposeViewModel", "Не удалось удалить черновик на сервере", error)
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Не удалось удалить черновик: ${ErrorMapper.mapException(error).getUserMessage()}",
                                    duration = SnackbarDuration.Long
                                )
                            )
                        },
                        onSuccess = {}
                    )
                }
            }
            return
        }
        val previousDraftId = localDrafts.draftId
        if (draftId != null && previousDraftId != null && previousDraftId != draftId) {
            localDrafts.rebindDraftId(previousDraftId, draftId)
        }
        localDrafts.updateDraftId(draftId)
        persistLocalDraft()
    }

    private fun onDraftSent(draftId: String?) {
        val resolvedDraftId = draftId ?: localDrafts.draftId ?: return
        pendingClearedDraftPaths = localDrafts.clearForDraftId(resolvedDraftId)
    }

    private suspend fun deleteDraftOrQueue(draftId: String): Result<Unit> {
        val enqueue = suspend {
            runCatchingSuspend {
                OfflineQueueManager.enqueueDelete(getApplication(), server, email, accountId, draftId)
            }.map { Unit }
        }
        val repo = repository ?: return enqueue()
        return repo.deleteDraft(draftId).fold(
            onError = { error ->
                if (OfflineQueueManager.shouldQueue(error)) enqueue() else Result.Error(error)
            },
            onSuccess = { Result.Success(Unit) }
        )
    }

    private val isComposeTerminal: Boolean
        get() = _uiState.value.isSent || _uiState.value.isDiscarded

    private val canEditDraft: Boolean
        get() = !_uiState.value.isSending && !_uiState.value.isDiscarding &&
            !_uiState.value.isLoadingDraft && !_uiState.value.isDraftLoadFailed && !isComposeTerminal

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
        val currentDraft = draftEditor.draft.value
        val snapshot = DraftSnapshot(
            to = to.map { it.trim() }.filter { it.isNotBlank() },
            cc = parseRecipients(currentDraft.cc),
            bcc = parseRecipients(currentDraft.bcc),
            subject = subject.trim(),
            body = body.trim(),
            attachments = uploadedAttachments(_uiState.value.attachments),
            inReplyTo = currentDraft.inReplyTo,
            references = currentDraft.references,
            from = currentFrom(),
            identityId = currentIdentityId(),
            replyTo = currentReplyTo()
        )
        if (snapshot.isEmpty) return

        Log.d(
            "ComposeViewModel",
            "Сохранение черновика: toCount=${snapshot.to.size}, ccCount=${snapshot.cc.size}, " +
                "bccCount=${snapshot.bcc.size}, subject=${snapshot.subject.length}ch, " +
                "body=${snapshot.body.length}ch, attachments=${snapshot.attachments.size}, " +
                "draftId=${draftSync.draftId}"
        )

        draftSync.requestSave(snapshot)
    }

    private suspend fun saveDraftRemotely(snapshot: DraftSnapshot, draftId: String?): Result<String> {
        val repo = repository ?: return Result.Error(IllegalStateException("Клиент ещё не готов"))
        return repo.saveDraft(
            from = snapshot.from ?: email,
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            draftId = draftId,
            cc = snapshot.cc,
            bcc = snapshot.bcc,
            inReplyTo = snapshot.inReplyTo,
            references = snapshot.references
        )
    }

    private suspend fun sendRemotely(snapshot: DraftSnapshot, draftId: String?): Result<String> {
        val repo = repository ?: return Result.Error(IllegalStateException("Клиент ещё не готов"))
        return repo.sendMessageWithResult(
            from = snapshot.from ?: email,
            to = snapshot.to,
            subject = snapshot.subject,
            body = snapshot.body,
            attachments = snapshot.attachments,
            draftId = draftId,
            cc = snapshot.cc,
            bcc = snapshot.bcc,
            inReplyTo = snapshot.inReplyTo,
            references = snapshot.references,
            identityId = snapshot.identityId,
            replyTo = snapshot.replyTo,
            sendAt = snapshot.sendAt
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
            to = parseRecipients(draft.to),
            cc = parseRecipients(draft.cc),
            bcc = parseRecipients(draft.bcc),
            subject = draft.subject.trim(),
            body = draft.body.trim(),
            attachments = uploadedAttachments(draft.attachments),
            inReplyTo = draft.inReplyTo,
            references = draft.references,
            from = currentFrom(),
            identityId = currentIdentityId(),
            replyTo = currentReplyTo()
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

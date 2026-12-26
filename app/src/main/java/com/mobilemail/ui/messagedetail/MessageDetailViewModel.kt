package com.mobilemail.ui.messagedetail

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.domain.model.DeleteDestination
import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.model.MessageFolderPolicy
import com.mobilemail.data.repository.AttachmentRepository
import com.mobilemail.data.repository.IncomingAttachmentStorage
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.data.repository.MessageActionsRepository
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.R
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.util.LogRedactor
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.util.FileManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AttachmentProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?
)

data class MessageDetailUiState(
    val message: MessageDetail? = null,
    val folders: List<Folder> = emptyList(),
    val sourceFolderId: String? = null,
    val isLoading: Boolean = false,
    val attachmentProgress: Map<String, AttachmentProgress> = emptyMap(),
    override val error: AppError? = null,
    override val notification: NotificationState = NotificationState.None
) : FeatureScreenUiState

private object MessageActionScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

@Suppress("LargeClass", "TooManyFunctions", "LongParameterList")
class MessageDetailViewModel(
    application: Application,
    private val session: SavedSession,
    private val messageId: String,
    private val database: AppDatabase? = null,
    private val actionScope: CoroutineScope = MessageActionScope.scope,
    private val sourceFolderId: String? = null,
    private val onOpenOutbox: () -> Unit = {},
    private val repositoryOverride: MailRepository? = null,
    private val actionsRepositoryOverride: MessageActionsRepository? = null
) : AndroidViewModel(application) {

    private var repository: MailRepository? = null
    private var messageActionsRepository: MessageActionsRepository? = null
    private var attachmentRepository: AttachmentRepository? = null
    private data class PendingReadStatusUpdate(
        val messageId: String,
        val isUnread: Boolean
    )

    private data class PendingDetailAction(
        val id: String,
        val job: Job,
        val commit: suspend () -> com.mobilemail.domain.common.Result<Boolean>,
        val onCommitted: () -> Unit,
        val onQueued: suspend () -> Unit,
        val onFinished: (() -> Unit)? = null
    )

    private val _uiState = MutableStateFlow(MessageDetailUiState(sourceFolderId = sourceFolderId))
    val uiState: StateFlow<MessageDetailUiState> = _uiState
    private val app: Application = getApplication()
    private val tokenStore by lazy { TokenStore(app) }
    private val preferencesManager by lazy { PreferencesManager(app) }
    private val attachmentJobs = ConcurrentHashMap.newKeySet<Job>()
    val accountKey: String = com.mobilemail.data.local.LocalAccountIdentity.of(session.server, session.email)

    private var onReadStatusChangedCallback: ((String, Boolean) -> Unit)? = null
    private var onActionErrorCallback: ((AppError) -> Unit)? = null
    private var pendingDetailAction: PendingDetailAction? = null
    private var pendingReadStatusUpdate: PendingReadStatusUpdate? = null
    @Volatile
    private var isCleared = false

    init {
        Log.d("MessageDetailViewModel", "Инициализация: messageId=$messageId, accountId=${session.accountId}")
        viewModelScope.launch {
            PinLockState.isLocked.collect { locked ->
                if (locked) {
                    attachmentJobs.forEach { it.cancel() }
                    _uiState.update { it.copy(attachmentProgress = emptyMap()) }
                }
            }
        }
        viewModelScope.launch {
            if (repositoryOverride != null) {
                repository = repositoryOverride
                messageActionsRepository = actionsRepositoryOverride
            } else {
                try {
                    val jmapClient = MailClientFactory.create(app, session.server, session.email, session.accountId)
                    val db = database ?: withContext(Dispatchers.IO) {
                        runCatching { AppDatabase.getInstance(app) }.getOrNull()
                    }
                    val localAccountId = com.mobilemail.data.local.LocalAccountIdentity.of(session.server, session.email)
                    repository = MailRepository(
                        jmapClient = jmapClient,
                        messageDao = db?.messageDao(),
                        folderDao = db?.folderDao(),
                        pendingOperationDao = db?.pendingOperationDao(),
                        localAccountId = localAccountId,
                        syncStateDao = db?.syncStateDao()
                    )
                    messageActionsRepository = MessageActionsRepository(
                        jmapClient = jmapClient,
                        messageDao = db?.messageDao(),
                        localAccountId = localAccountId
                    )
                    attachmentRepository = AttachmentRepository(
                        jmapClient = jmapClient,
                        cache = IncomingAttachmentStorage.forContext(app),
                        accountKey = localAccountId
                    )
                } catch (e: Exception) {
                    Log.e("MessageDetailViewModel", "Ошибка инициализации клиента: ${LogRedactor.redact(e.message)}")
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = ErrorMapper.mapException(e)
                    )
                    return@launch
                }
            }
            loadFolders()
            loadMessage()
        }
    }
    
    fun setOnReadStatusChanged(callback: ((String, Boolean) -> Unit)?) {
        onReadStatusChangedCallback = callback
        if (callback != null) {
            pendingReadStatusUpdate?.let { pendingUpdate ->
                callback(pendingUpdate.messageId, pendingUpdate.isUnread)
                pendingReadStatusUpdate = null
            }
        }
    }

    fun setOnActionError(callback: ((AppError) -> Unit)?) {
        onActionErrorCallback = callback
    }

    private fun loadFolders() {
        viewModelScope.launch {
            repository?.getFolders()?.fold(
                onError = { e ->
                    _uiState.value = _uiState.value.copy(error = ErrorMapper.mapException(e))
                },
                onSuccess = { folders ->
                    _uiState.value = _uiState.value.copy(folders = folders)
                }
            )
        }
    }

    private fun loadMessage() {
        viewModelScope.launch {
            Log.d("MessageDetailViewModel", "Начало загрузки письма: messageId=$messageId")
            _uiState.value = _uiState.value.copy(isLoading = true)
            val mailRepository = repository ?: return@launch
            mailRepository.getMessage(messageId).fold(
                onError = { e ->
                    Log.e("MessageDetailViewModel", "Ошибка загрузки письма: ${LogRedactor.redact(e.message)}")
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = ErrorMapper.mapException(e)
                    )
                },
                onSuccess = { message ->
                    Log.d("MessageDetailViewModel", "Письмо получено успешно, unread=${message.flags.unread}")

                    // Ожидающее локальное действие важнее серверного статуса: иначе открытие
                    // письма сразу отменило бы, например, поставленную в очередь "непрочитанность".
                    val hasPendingLocalReadStatus = mailRepository.hasPendingReadStatusChange(messageId)

                    // Автоматически помечаем как прочитанное, если оно непрочитанное
                    // Делаем это ДО обновления UI, чтобы статус сразу был правильным
                    val shouldMarkRead = message.flags.unread &&
                        !hasPendingLocalReadStatus &&
                        !PinLockState.isLocked.value
                    if (shouldMarkRead) {
                        Log.d("MessageDetailViewModel", "Письмо непрочитанное, автоматически помечаем как прочитанное")
                        markAsReadSilently(message)
                    } else {
                        Log.d("MessageDetailViewModel", "Статус прочитанности не изменяем")
                    }

                    // Обновляем UI с правильным статусом
                    _uiState.value = _uiState.value.copy(
                        message = if (shouldMarkRead) {
                            // Если было непрочитанным, сразу обновляем статус в UI
                            message.copy(flags = message.flags.copy(unread = false))
                        } else {
                            message
                        },
                        isLoading = false
                    )
                }
            )
        }
    }
    
    private fun markAsReadSilently(initialMessage: com.mobilemail.domain.model.MessageDetail) {
        if (PinLockState.isLocked.value) return
        viewModelScope.launch {
            if (PinLockState.isLocked.value) return@launch
            Log.d("MessageDetailViewModel", "Начало автоматической пометки как прочитанного")
            val actionsRepo = messageActionsRepository ?: return@launch
            if (PinLockState.isLocked.value) return@launch
            val actionId = OfflineQueueManager.beginStateAction(
                application = app,
                type = OfflineQueueManager.TYPE_MARK_READ,
                server = session.server,
                email = session.email,
                accountId = session.accountId,
                messageId = messageId,
                value = true
            )
            if (PinLockState.isLocked.value) {
                OfflineQueueManager.discardStateAction(app, actionId)
                return@launch
            }
            try {
                actionsRepo.markAsRead(messageId, true, abortIfPinLocked = true).fold(
                    onError = { e ->
                        Log.e(
                            "MessageDetailViewModel",
                            "Ошибка автоматической пометки как прочитанного: ${LogRedactor.redact(e.message)}"
                        )
                        if (OfflineQueueManager.shouldQueue(e)) {
                            OfflineQueueManager.requeueStateAction(app, actionId)
                            notifyReadStatusChanged(messageId, isUnread = false)
                        } else {
                            OfflineQueueManager.discardStateAction(app, actionId)
                            _uiState.value = _uiState.value.copy(
                                message = initialMessage
                            )
                        }
                    },
                    onSuccess = {
                        Log.d("MessageDetailViewModel", "Письмо автоматически помечено как прочитанное на сервере")
                        OfflineQueueManager.completeStateAction(app, actionId)
                        val currentMessage = _uiState.value.message ?: initialMessage
                        _uiState.value = _uiState.value.copy(
                            message = currentMessage.copy(
                                flags = currentMessage.flags.copy(unread = false)
                            )
                        )
                        Log.d("MessageDetailViewModel", "UI обновлен, статус: unread=false")
                        Log.d("MessageDetailViewModel", "Отправка обновления статуса прочитанности")
                        notifyReadStatusChanged(messageId, isUnread = false)
                    }
                )
            } finally {
                OfflineQueueManager.releaseStateAction(actionId)
            }
        }
    }

    private fun notifyReadStatusChanged(messageId: String, isUnread: Boolean) {
        val callback = onReadStatusChangedCallback
        if (callback != null) {
            callback(messageId, isUnread)
        } else {
            pendingReadStatusUpdate = PendingReadStatusUpdate(messageId, isUnread)
        }
    }

    fun deleteMessage(onSuccess: () -> Unit, onMessageDeleted: ((String) -> Unit)? = null) {
        val current = _uiState.value
        val message = current.message ?: return
        val actionsRepo = messageActionsRepository ?: return
        val destination = MessageFolderPolicy.deleteDestinationForView(
            sourceFolderId = sourceFolderId,
            folders = current.folders,
            messageMailboxIds = message.mailboxIds
        )
        when (destination) {
            is DeleteDestination.Unavailable -> {
                _uiState.value = current.copy(
                    notification = NotificationState.Snackbar(
                        message = destination.message,
                        duration = com.mobilemail.ui.common.SnackbarDuration.Short
                    )
                )
            }
            DeleteDestination.PermanentlyDelete -> {
                scheduleDeferredAction(
                    pendingMessage = "Письмо удалено",
                    commitAction = { actionsRepo.deleteMessage(messageId) },
                    onCommitted = { onMessageDeleted?.invoke(messageId) },
                    onQueued = {
                        OfflineQueueManager.enqueueDelete(
                            app, session.server, session.email, session.accountId, messageId
                        )
                    },
                    onFinished = onSuccess,
                    allowUndo = false,
                    delayMillis = 0L
                )
            }
            is DeleteDestination.MoveToTrash -> {
                val fromFolderId = sourceFolderId
                    ?.takeIf { id ->
                        id in message.mailboxIds &&
                            id != destination.trashFolderId &&
                            current.folders.any { it.id == id }
                    }
                    ?: message.mailboxIds.firstOrNull { mailboxId ->
                        mailboxId != destination.trashFolderId &&
                            current.folders.firstOrNull { it.id == mailboxId }
                                ?.role
                                ?.let { !MessageFolderPolicy.isTrashOrSpam(it) } == true
                    }
                    ?: current.folders.firstOrNull { it.role == FolderRole.INBOX }?.id
                    ?: message.mailboxIds.firstOrNull { it != destination.trashFolderId }
                    ?: run {
                        _uiState.value = current.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось определить исходную папку",
                                duration = com.mobilemail.ui.common.SnackbarDuration.Short
                            )
                        )
                        return
                    }
                scheduleDeferredAction(
                    pendingMessage = "Письмо перемещено в Корзину",
                    commitAction = {
                        actionsRepo.moveMessage(messageId, fromFolderId, destination.trashFolderId)
                    },
                    onCommitted = { onMessageDeleted?.invoke(messageId) },
                    onQueued = {
                        OfflineQueueManager.enqueueMove(
                            app, session.server, session.email, session.accountId,
                            messageId, fromFolderId, destination.trashFolderId
                        )
                    },
                    onFinished = onSuccess
                )
            }
        }
    }

    fun toggleReadStatus(onReadStatusChanged: ((String, Boolean) -> Unit)? = null) {
        val currentMessage = _uiState.value.message ?: return
        val newReadStatus = !currentMessage.flags.unread
        
        viewModelScope.launch {
            val actionsRepo = messageActionsRepository ?: return@launch
            val actionId = OfflineQueueManager.beginStateAction(
                application = app,
                type = OfflineQueueManager.TYPE_MARK_READ,
                server = session.server,
                email = session.email,
                accountId = session.accountId,
                messageId = messageId,
                value = !newReadStatus
            )
            try {
                actionsRepo.markAsRead(messageId, !newReadStatus).fold(
                    onError = { e ->
                        Log.e("MessageDetailViewModel", "Ошибка изменения статуса прочитанности: ${LogRedactor.redact(e.message)}")
                        if (OfflineQueueManager.shouldQueue(e)) {
                            OfflineQueueManager.requeueStateAction(app, actionId)
                            _uiState.value = _uiState.value.copy(
                                message = currentMessage.copy(flags = currentMessage.flags.copy(unread = newReadStatus)),
                                notification = NotificationState.Snackbar(
                                    message = "Нет сети. Изменение прочитанности поставлено в очередь.",
                                    actionLabel = "Очередь",
                                    onAction = onOpenOutbox,
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                            onReadStatusChanged?.invoke(messageId, newReadStatus)
                        } else {
                            OfflineQueueManager.discardStateAction(app, actionId)
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Не удалось изменить статус: ${ErrorMapper.mapException(e).getUserMessage()}",
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        }
                    },
                    onSuccess = {
                        Log.d("MessageDetailViewModel", "Статус прочитанности изменен: $newReadStatus")
                        OfflineQueueManager.completeStateAction(app, actionId)
                        // Обновляем локальное состояние
                        _uiState.value = _uiState.value.copy(
                            message = currentMessage.copy(
                                flags = currentMessage.flags.copy(unread = newReadStatus)
                            ),
                            notification = NotificationState.Snackbar(
                                message = if (newReadStatus) "Помечено как непрочитанное" else "Помечено как прочитанное",
                                duration = com.mobilemail.ui.common.SnackbarDuration.Short
                            )
                        )
                        // Уведомляем о изменении статуса для обновления счетчика
                        Log.d("MessageDetailViewModel", "Вызов onReadStatusChanged: messageId=$messageId, isUnread=$newReadStatus")
                        onReadStatusChanged?.invoke(messageId, newReadStatus)
                    }
                )
            } finally {
                OfflineQueueManager.releaseStateAction(actionId)
            }
        }
    }

    fun toggleStarred() {
        val currentMessage = _uiState.value.message ?: return
        val newStarredStatus = !currentMessage.flags.starred
        
        viewModelScope.launch {
            val actionsRepo = messageActionsRepository ?: return@launch
            val actionId = OfflineQueueManager.beginStateAction(
                application = app,
                type = OfflineQueueManager.TYPE_TOGGLE_STAR,
                server = session.server,
                email = session.email,
                accountId = session.accountId,
                messageId = messageId,
                value = newStarredStatus
            )
            try {
                actionsRepo.toggleStarred(messageId, newStarredStatus).fold(
                    onError = { e ->
                        Log.e("MessageDetailViewModel", "Ошибка изменения статуса звездочки: ${LogRedactor.redact(e.message)}")
                        if (OfflineQueueManager.shouldQueue(e)) {
                            OfflineQueueManager.requeueStateAction(app, actionId)
                            _uiState.value = _uiState.value.copy(
                                message = currentMessage.copy(flags = currentMessage.flags.copy(starred = newStarredStatus)),
                                notification = NotificationState.Snackbar(
                                    message = "Нет сети. Изменение избранного поставлено в очередь.",
                                    actionLabel = "Очередь",
                                    onAction = onOpenOutbox,
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        } else {
                            OfflineQueueManager.discardStateAction(app, actionId)
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Не удалось изменить статус: ${ErrorMapper.mapException(e).getUserMessage()}",
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        }
                    },
                    onSuccess = {
                        Log.d("MessageDetailViewModel", "Статус звездочки изменен: $newStarredStatus")
                        OfflineQueueManager.completeStateAction(app, actionId)
                        // Обновляем локальное состояние
                        _uiState.value = _uiState.value.copy(
                            message = currentMessage.copy(
                                flags = currentMessage.flags.copy(starred = newStarredStatus)
                            ),
                            notification = NotificationState.Snackbar(
                                message = if (newStarredStatus) "Добавлено в избранное" else "Удалено из избранного",
                                duration = com.mobilemail.ui.common.SnackbarDuration.Short
                            )
                        )
                    }
                )
            } finally {
                OfflineQueueManager.releaseStateAction(actionId)
            }
        }
    }

    fun archiveMessage(onSuccess: () -> Unit, onMessageRemoved: ((String) -> Unit)? = null) {
        moveMessageToRole(FolderRole.ARCHIVE, onSuccess, onMessageRemoved)
    }

    fun reportSpam(onSuccess: () -> Unit, onMessageRemoved: ((String) -> Unit)? = null) {
        moveMessageToRole(FolderRole.SPAM, onSuccess, onMessageRemoved)
    }

    fun markNotSpam(onSuccess: () -> Unit, onMessageRemoved: ((String) -> Unit)? = null) {
        moveMessageToRole(FolderRole.INBOX, onSuccess, onMessageRemoved)
    }

    fun moveMessage(
        toFolderId: String,
        onSuccess: () -> Unit,
        onMessageRemoved: ((String) -> Unit)? = null
    ) {
        val currentMessage = _uiState.value.message ?: return
        val folders = _uiState.value.folders
        val fromFolderId = sourceFolderId
            ?.takeIf { id -> id != toFolderId && folders.any { it.id == id } }
            ?: currentMessage.mailboxIds.firstOrNull { it != toFolderId }
            ?: currentMessage.mailboxIds.firstOrNull()
            ?: folders.firstOrNull { it.role == FolderRole.INBOX }?.id
            ?: run {
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Не удалось определить исходную папку",
                        duration = com.mobilemail.ui.common.SnackbarDuration.Short
                    )
                )
                return
            }

        if (fromFolderId == toFolderId) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Письмо уже находится в выбранной папке",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
            return
        }

        val destinationFolder = folders.firstOrNull { it.id == toFolderId }
        val actionsRepo = messageActionsRepository ?: return
        scheduleDeferredAction(
            pendingMessage = "Письмо перемещается в ${destinationFolder?.name ?: "другую папку"}",
            commitAction = { actionsRepo.moveMessage(messageId, fromFolderId, toFolderId) },
            onCommitted = { onMessageRemoved?.invoke(messageId) },
            onQueued = {
                OfflineQueueManager.enqueueMove(
                    app, session.server, session.email, session.accountId,
                    messageId, fromFolderId, toFolderId
                )
            },
            onFinished = onSuccess
        )
    }

    private fun moveMessageToRole(
        role: FolderRole,
        onSuccess: () -> Unit,
        onMessageRemoved: ((String) -> Unit)? = null
    ) {
        val destination = MessageFolderPolicy.folderWithRole(_uiState.value.folders, role)
        if (destination == null) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = MessageFolderPolicy.unavailableMessage(role),
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
            return
        }
        moveMessage(destination.id, onSuccess, onMessageRemoved)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    private fun scheduleDeferredAction(
        pendingMessage: String,
        commitAction: suspend () -> com.mobilemail.domain.common.Result<Boolean>,
        onCommitted: () -> Unit,
        onQueued: suspend () -> Unit,
        onFinished: (() -> Unit)? = null,
        allowUndo: Boolean = true,
        delayMillis: Long = 5000L
    ) {
        val existingAction = pendingDetailAction
        if (existingAction != null) {
            actionScope.launch {
                finalizePendingDetailAction(existingAction)
                scheduleDeferredAction(
                    pendingMessage, commitAction, onCommitted, onQueued,
                    onFinished, allowUndo, delayMillis
                )
            }
            return
        }

        val actionId = UUID.randomUUID().toString()
        val job = actionScope.launch(start = CoroutineStart.LAZY) {
            if (delayMillis > 0) delay(delayMillis)
            pendingDetailAction?.takeIf { it.id == actionId }?.let { finalizePendingDetailAction(it) }
        }

        pendingDetailAction = PendingDetailAction(
            id = actionId,
            job = job,
            commit = commitAction,
            onCommitted = onCommitted,
            onQueued = onQueued,
            onFinished = onFinished
        )
        _uiState.value = _uiState.value.copy(
            notification = if (allowUndo && delayMillis > 0) {
                NotificationState.Snackbar(
                    message = pendingMessage,
                    actionLabel = "Отменить",
                    onAction = { undoPendingDetailAction(actionId) },
                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                )
            } else {
                NotificationState.Snackbar(
                    message = pendingMessage,
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            }
        )
        job.start()
    }

    private suspend fun finalizePendingDetailAction(action: PendingDetailAction) {
        if (pendingDetailAction?.id == action.id) pendingDetailAction = null
        action.commit().fold(
            onError = { e ->
                if (OfflineQueueManager.shouldQueue(e)) {
                    val queued = runCatchingSuspend { action.onQueued() }
                    if (queued is Result.Error) {
                        deliverActionError(queued.exception)
                    } else {
                        if (!isCleared) {
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Нет сети. Действие поставлено в очередь и будет повторено автоматически.",
                                    actionLabel = "Очередь",
                                    onAction = onOpenOutbox,
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        }
                        action.onCommitted()
                        if (!isCleared) action.onFinished?.invoke()
                    }
                } else {
                    deliverActionError(e)
                }
            },
            onSuccess = {
                action.onCommitted()
                if (!isCleared) action.onFinished?.invoke()
            }
        )
    }

    private fun deliverActionError(error: Throwable) {
        val mapped = ErrorMapper.mapException(error)
        if (!isCleared) {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Не удалось синхронизировать изменения: ${mapped.getUserMessage()}",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                )
            )
        }
        onActionErrorCallback?.invoke(mapped)
    }

    private fun undoPendingDetailAction(actionId: String) {
        val action = pendingDetailAction?.takeIf { it.id == actionId } ?: return
        action.job.cancel()
        pendingDetailAction = null
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = "Действие отменено",
                duration = com.mobilemail.ui.common.SnackbarDuration.Short
            )
        )
    }

    override fun onCleared() {
        isCleared = true
        val action = pendingDetailAction
        if (action != null) {
            pendingDetailAction = null
            action.job.cancel()
            actionScope.launch { finalizePendingDetailAction(action) }
        }
        super.onCleared()
    }

    fun openAttachment(
        attachmentId: String,
        filename: String,
        mimeType: String = "application/octet-stream",
        isBlobId: Boolean = true
    ) {
        if (!isBlobId) {
            showUnavailableAttachment()
            return
        }
        if (AttachmentSecurityPolicy.isInstallablePackage(filename, mimeType)) {
            showBlockedInstallableAttachment()
            return
        }
        launchAttachmentTask {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = getApplication<Application>().getString(
                        R.string.detail_attachment_opening,
                        filename
                    ),
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )

            val repository = attachmentRepository ?: return@launchAttachmentTask
            val result = try {
                repository.downloadAttachment(attachmentId, filename) { downloaded, total ->
                    updateAttachmentProgress(attachmentId, downloaded, total)
                }
            } finally {
                clearAttachmentProgress(attachmentId)
            }
            result.fold(
                onError = { e ->
                    Log.e("MessageDetailViewModel", "Ошибка загрузки вложения: ${LogRedactor.redact(e.message)}")
                    _uiState.value = _uiState.value.copy(
                        notification = NotificationState.Snackbar(
                            message = getApplication<Application>().getString(
                                R.string.detail_attachment_download_failed,
                                ErrorMapper.mapException(e).getUserMessage()
                            ),
                            duration = com.mobilemail.ui.common.SnackbarDuration.Long
                        )
                    )
                },
                onSuccess = { file ->
                    if (!canUseAttachments()) {
                        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
                        return@fold
                    }
                    if (AttachmentSecurityPolicy.isBlockedStoredFile(file, filename, mimeType)) {
                        showBlockedInstallableAttachment()
                        return@fold
                    }
                    Log.d("MessageDetailViewModel", "Вложение загружено: ${file.length()} байт")
                    FileManager.getCacheUri(getApplication(), file).fold(
                        onError = { e ->
                            Log.e("MessageDetailViewModel", "Ошибка создания временного файла: ${LogRedactor.redact(e.message)}")
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Не удалось открыть файл: ${ErrorMapper.mapException(e).getUserMessage()}",
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        },
                        onSuccess = { uri ->
                            openFile(uri, file, filename, mimeType)
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.None
                            )
                        }
                    )
                }
            )
        }
    }

    fun downloadAttachment(
        attachmentId: String,
        filename: String,
        mimeType: String = "application/octet-stream",
        isBlobId: Boolean = true
    ) {
        if (!isBlobId) {
            showUnavailableAttachment()
            return
        }
        launchAttachmentTask {
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Загрузка вложения: $filename",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )

            val repository = attachmentRepository ?: return@launchAttachmentTask
            val result = try {
                repository.downloadAttachment(attachmentId, filename) { downloaded, total ->
                    updateAttachmentProgress(attachmentId, downloaded, total)
                }
            } finally {
                clearAttachmentProgress(attachmentId)
            }
            result.fold(
                onError = { e ->
                    Log.e("MessageDetailViewModel", "Ошибка загрузки вложения: ${LogRedactor.redact(e.message)}")
                    _uiState.value = _uiState.value.copy(
                        notification = NotificationState.Snackbar(
                            message = getApplication<Application>().getString(
                                R.string.detail_attachment_download_failed,
                                ErrorMapper.mapException(e).getUserMessage()
                            ),
                            duration = com.mobilemail.ui.common.SnackbarDuration.Long
                        )
                    )
                },
                onSuccess = { file ->
                    if (!canUseAttachments()) {
                        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
                        return@fold
                    }
                    Log.d("MessageDetailViewModel", "Вложение загружено: ${file.length()} байт")
                    FileManager.saveToDownloads(getApplication(), filename, file, mimeType).fold(
                        onError = { e ->
                            Log.e("MessageDetailViewModel", "Ошибка сохранения файла: ${LogRedactor.redact(e.message)}")
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = "Не удалось сохранить файл: ${ErrorMapper.mapException(e).getUserMessage()}",
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        },
                        onSuccess = { uri ->
                            val filePath = FileManager.getFilePath(getApplication(), uri)
                            Log.d("MessageDetailViewModel", "Файл сохранен: $filePath")
                            _uiState.value = _uiState.value.copy(
                                notification = NotificationState.Snackbar(
                                    message = getApplication<Application>().getString(
                                        R.string.detail_attachment_downloaded,
                                        filename,
                                        formatFileSize(file.length())
                                    ),
                                    actionLabel = getApplication<Application>().getString(
                                        R.string.detail_attachment_open
                                    ),
                                    onAction = {
                                        viewModelScope.launch { openFile(uri, file, filename, mimeType) }
                                    },
                                    duration = com.mobilemail.ui.common.SnackbarDuration.Long
                                )
                            )
                        }
                    )
                }
            )
        }
    }

    private fun launchAttachmentTask(block: suspend () -> Unit) {
        if (PinLockState.isLocked.value) return
        val job = viewModelScope.launch { block() }
        attachmentJobs += job
        job.invokeOnCompletion { attachmentJobs.remove(job) }
    }

    private suspend fun canUseAttachments(): Boolean {
        if (PinLockState.isLocked.value) return false
        val activeSession = preferencesManager.getSavedSession()
        val sessionMatches = activeSession != null &&
            activeSession.server == session.server &&
            activeSession.email == session.email
        return sessionMatches &&
            tokenStore.getTokens(session.server, session.email) != null &&
            !PinLockState.isLocked.value
    }

    private fun showUnavailableAttachment() {
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = "Вложение недоступно: сервер не передал идентификатор blobId",
                duration = com.mobilemail.ui.common.SnackbarDuration.Long
            )
        )
    }

    private fun showBlockedInstallableAttachment() {
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = "Открытие установочных пакетов Android из писем заблокировано",
                duration = com.mobilemail.ui.common.SnackbarDuration.Long
            )
        )
    }

    private fun updateAttachmentProgress(attachmentId: String, downloadedBytes: Long, totalBytes: Long?) {
        _uiState.update { state ->
            state.copy(
                attachmentProgress = state.attachmentProgress +
                    (attachmentId to AttachmentProgress(downloadedBytes, totalBytes))
            )
        }
    }

    private fun clearAttachmentProgress(attachmentId: String) {
        _uiState.update { state ->
            state.copy(attachmentProgress = state.attachmentProgress - attachmentId)
        }
    }
    
    private suspend fun openFile(uri: Uri, storedFile: java.io.File, filename: String, mimeType: String) {
        if (!canUseAttachments()) return
        if (AttachmentSecurityPolicy.isBlockedStoredFile(storedFile, filename, mimeType)) {
            showBlockedInstallableAttachment()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            Log.e("MessageDetailViewModel", "Ошибка открытия файла: ${LogRedactor.redact(e.message)}")
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = "Не удалось открыть файл",
                    duration = com.mobilemail.ui.common.SnackbarDuration.Short
                )
            )
        }
    }

    private fun formatFileSize(bytes: Long): String {
        val application = getApplication<Application>()
        return when {
            bytes < 1024L -> application.getString(R.string.attachment_size_bytes, bytes)
            bytes < 1024L * 1024L -> application.getString(
                R.string.attachment_size_kb,
                bytes / 1024L
            )
            else -> application.getString(
                R.string.attachment_size_mb,
                bytes / (1024.0 * 1024.0)
            )
        }
    }
}

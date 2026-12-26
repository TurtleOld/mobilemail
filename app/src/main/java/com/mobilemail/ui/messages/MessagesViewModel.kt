package com.mobilemail.ui.messages

import android.app.Application
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.room.withTransaction
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.paging.MailPagingSource
import com.mobilemail.domain.model.DeleteDestination
import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.domain.model.MessageFolderPolicy
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.data.model.BatchEmailSetResult
import com.mobilemail.data.repository.MessageActionsRepository
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.data.sync.OfflineQueueStats
import com.mobilemail.data.sync.PendingReadStatusQueue
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.ui.common.SnackbarDuration
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.mergeMessagePages
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

data class MessagesUiState(
    val folders: List<Folder> = emptyList(),
    val selectedFolder: Folder? = null,
    val messages: List<MessageListItem> = emptyList(),
    val selectedMessageId: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val currentPosition: Int = 0,
    val pendingQueueCount: Int = 0,
    val queueAttentionCount: Int = 0,
    val hiddenMessageIds: Set<String> = emptySet(),
    val readStatusOverrides: Map<String, Boolean> = emptyMap(),
    val collapseThreads: Boolean = true,
    override val error: AppError? = null,
    val selectedMessageIds: Set<String> = emptySet(),
    override val notification: NotificationState = NotificationState.None
) : FeatureScreenUiState

internal val OfflineQueueStats.messagesQueueCount: Int
    get() = pendingCount + failedCount

internal val OfflineQueueStats.messagesAttentionCount: Int
    get() = permanentFailedCount + unknownOutcomeCount

internal fun MessagesUiState.withQueueStats(stats: OfflineQueueStats): MessagesUiState = copy(
    pendingQueueCount = stats.messagesQueueCount,
    queueAttentionCount = stats.messagesAttentionCount
)

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass", "TooManyFunctions", "LongParameterList")
class MessagesViewModel(
    private val app: Application,
    private val server: String,
    private val email: String,
    private val accountId: String,
    private val database: AppDatabase? = null,
    private val onOpenOutbox: () -> Unit = {},
    private val repositoryOverride: MailRepository? = null,
    private val actionsRepositoryOverride: MessageActionsRepository? = null,
    private val observeQueueOperations: (
        Application,
        String,
        String
    ) -> Flow<List<PendingOperationEntity>> = OfflineQueueManager::observeForAccount,
    collapseThreadsFlowOverride: Flow<Boolean>? = null
) : ViewModel() {

    private val collapseThreadsFlow: Flow<Boolean> = collapseThreadsFlowOverride ?: run {
        if (repositoryOverride == null) {
            com.mobilemail.data.preferences.PreferencesManager(app).collapseThreads
        } else {
            kotlinx.coroutines.flow.flowOf(false)
        }
    }

    private var repository: MailRepository? = null
    private var messageActionsRepository: MessageActionsRepository? = null

    private data class PendingFolderAction(
        val id: String,
        val restoreState: MessagesUiState,
        val targetIds: Set<String>,
        val job: Job,
        val commit: suspend () -> Result<BatchEmailSetResult>,
        val onQueued: suspend (Set<String>) -> Unit
    )

    private val _uiState = MutableStateFlow(MessagesUiState())
    val uiState: StateFlow<MessagesUiState> = _uiState

    private var pendingFolderAction: PendingFolderAction? = null
    private val pagingRefreshTrigger = MutableStateFlow(0)

    val pagedMessages: Flow<PagingData<MessageListItem>> = combine(
        _uiState.map { it.selectedFolder?.id }.distinctUntilChanged(),
        pagingRefreshTrigger,
        collapseThreadsFlow
    ) { folderId, refreshVersion, collapseThreads -> Triple(folderId, refreshVersion, collapseThreads) }
        .flatMapLatest { (folderId, _, collapseThreads) ->
            val repo = repository
            if (folderId == null || repo == null) {
                kotlinx.coroutines.flow.flowOf(PagingData.empty())
            } else {
                Pager(
                    config = PagingConfig(
                        pageSize = 25,
                        initialLoadSize = 50,
                        prefetchDistance = 10,
                        enablePlaceholders = false
                    ),
                    pagingSourceFactory = { MailPagingSource(repo, folderId, collapseThreads) }
                ).flow
            }
        }
        .cachedIn(viewModelScope)

    init {
        observeQueueStats()
        observeCollapseThreads()
        viewModelScope.launch {
            if (repositoryOverride != null) {
                repository = repositoryOverride
                messageActionsRepository = actionsRepositoryOverride
            } else {
                try {
                    val jmapClient = MailClientFactory.create(app, server, email, accountId)
                    repository = MailRepository(
                        jmapClient = jmapClient,
                        messageDao = database?.messageDao(),
                        folderDao = database?.folderDao(),
                        pendingOperationDao = database?.pendingOperationDao(),
                        localAccountId = LocalAccountIdentity.of(server, email),
                        syncStateDao = database?.syncStateDao(),
                        runInTransaction = { block ->
                            val db = database
                            if (db != null) db.withTransaction(block) else block()
                        }
                    )
                    messageActionsRepository = MessageActionsRepository(
                        jmapClient = jmapClient,
                        messageDao = database?.messageDao(),
                        localAccountId = LocalAccountIdentity.of(server, email)
                    )
                } catch (e: Exception) {
                    android.util.Log.e("MessagesViewModel", "Ошибка инициализации клиента", e)
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = ErrorMapper.mapException(e)
                    )
                    return@launch
                }
            }
            loadFolders()
        }
    }

    private fun loadFolders() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            repository?.getFolders()?.fold(
                onError = { e ->
                    android.util.Log.e("MessagesViewModel", "Ошибка загрузки папок", e)
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = ErrorMapper.mapException(e)
                    )
                },
                onSuccess = { folders ->
                    val inbox = folders.firstOrNull { it.role == FolderRole.INBOX }
                    
                    _uiState.value = _uiState.value.copy(
                        folders = folders,
                        selectedFolder = inbox,
                        isLoading = false
                    )
                    
                    if (inbox != null) {
                        delay(50)
                        pagingRefreshTrigger.value += 1
                    } else {
                        android.util.Log.w("MessagesViewModel", "Inbox не найден, письма не будут загружены")
                    }
                }
            )
        }
    }

    fun createFolder(name: String, parentId: String? = null) {
        val repo = repository ?: return
        viewModelScope.launch {
            repo.createFolder(name, parentId).fold(
                onError = ::showFolderActionError,
                onSuccess = ::applyFoldersAfterChange
            )
        }
    }

    fun renameFolder(folder: Folder, newName: String) {
        val repo = repository ?: return
        viewModelScope.launch {
            repo.renameFolder(folder, newName).fold(
                onError = ::showFolderActionError,
                onSuccess = ::applyFoldersAfterChange
            )
        }
    }

    fun deleteFolder(folder: Folder) {
        val repo = repository ?: return
        viewModelScope.launch {
            repo.deleteFolder(folder).fold(
                onError = ::showFolderActionError,
                onSuccess = ::applyFoldersAfterChange
            )
        }
    }

    private fun applyFoldersAfterChange(folders: List<Folder>) {
        val current = _uiState.value
        val selectedId = current.selectedFolder?.id
        val selected = folders.firstOrNull { it.id == selectedId }
            ?: folders.firstOrNull { it.role == FolderRole.INBOX }
            ?: folders.firstOrNull()
        _uiState.value = current.copy(folders = folders, selectedFolder = selected)
        if (selected != null && selected.id != selectedId) {
            selectFolder(selected)
        }
    }

    private fun showFolderActionError(error: Throwable) {
        _uiState.value = _uiState.value.copy(
            notification = NotificationState.Snackbar(
                message = ErrorMapper.mapException(error).getUserMessage(),
                duration = SnackbarDuration.Long
            )
        )
    }

    fun selectFolder(folder: Folder) {
        _uiState.value = _uiState.value.copy(
            selectedFolder = folder,
            messages = emptyList(),
            selectedMessageId = null,
            hiddenMessageIds = emptySet(),
            readStatusOverrides = emptyMap(),
            currentPosition = 0,
            hasMore = true,
            selectedMessageIds = emptySet()
        )
        pagingRefreshTrigger.value += 1
    }

    private fun loadMessages(folderId: String, reset: Boolean = false) {
        viewModelScope.launch {
            val currentState = _uiState.value
            val position = if (reset) 0 else currentState.currentPosition
            
            if (reset) {
                _uiState.value = currentState.copy(isLoading = true, currentPosition = 0)
            } else {
                if (!currentState.hasMore || currentState.isLoadingMore) return@launch
                _uiState.value = currentState.copy(isLoadingMore = true)
            }
            
            repository?.getMessages(folderId, position = position)?.fold(
                onError = { e ->
                    android.util.Log.e("MessagesViewModel", "Ошибка загрузки писем", e)
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        error = ErrorMapper.mapException(e)
                    )
                },
                onSuccess = { newMessages ->
                    val updatedMessages = mergeMessagePages(
                        if (reset) newMessages else currentState.messages + newMessages
                    )
                    val hasMore = newMessages.size >= 50
                    val newPosition = position + newMessages.size
                    
                    _uiState.value = _uiState.value.copy(
                        messages = updatedMessages,
                        selectedMessageId = updatedMessages.firstOrNull()?.id?.takeIf {
                            reset && currentState.selectedMessageId == null
                        } ?: _uiState.value.selectedMessageId?.takeIf { selectedId ->
                            updatedMessages.any { it.id == selectedId }
                        },
                        isLoading = false,
                        isLoadingMore = false,
                        hasMore = hasMore,
                        currentPosition = newPosition
                    )
                }
            )
        }
    }
    
    fun refresh() {
        // Optimistic read-status overrides are only meant to bridge the gap until fresh data
        // arrives; a refresh must show the server state (or queued intents from the repository).
        _uiState.value = _uiState.value.copy(
            hiddenMessageIds = emptySet(),
            readStatusOverrides = emptyMap()
        )
        viewModelScope.launch {
            repository?.syncChanges()
            refreshFoldersPreservingSelection()
            pagingRefreshTrigger.value += 1
        }
    }

    fun queueStar(messageId: String, isStarred: Boolean) {
        viewModelScope.launch {
            OfflineQueueManager.enqueueToggleStar(app, server, email, accountId, messageId, isStarred)
            refreshQueueStats()
        }
    }
    
    fun removeMessage(messageId: String) {
        _uiState.value = _uiState.value.copy(
            messages = _uiState.value.messages.filter { it.id != messageId },
            selectedMessageId = _uiState.value.selectedMessageId.takeIf { it != messageId },
            hiddenMessageIds = _uiState.value.hiddenMessageIds + messageId
        )
    }
    
    fun updateMessageReadStatus(messageId: String, isUnread: Boolean) {
        val currentState = _uiState.value
        
        val oldMessage = currentState.messages.find { it.id == messageId }
        val wasUnread = oldMessage?.flags?.unread == true
        
        viewModelScope.launch {
            syncReadStatus(messageId, isUnread)
        }

        val updatedMessages = currentState.messages.map { message ->
            if (message.id == messageId) {
                message.copy(flags = message.flags.copy(unread = isUnread))
            } else {
                message
            }
        }
        
        val selectedFolder = currentState.selectedFolder
        if (selectedFolder != null) {
            val currentUnreadCount = selectedFolder.unreadCount
            
            val newUnreadCount = when {
                isUnread && !wasUnread -> currentUnreadCount + 1
                !isUnread && wasUnread -> maxOf(0, currentUnreadCount - 1)
                else -> currentUnreadCount
            }
            
            val updatedFolders = currentState.folders.map { folder ->
                if (folder.id == selectedFolder.id) {
                    folder.copy(unreadCount = newUnreadCount)
                } else {
                    folder
                }
            }
            
            val updatedSelectedFolder = updatedFolders.find { it.id == selectedFolder.id }
            
            _uiState.value = currentState.copy(
                messages = updatedMessages,
                folders = updatedFolders,
                selectedFolder = updatedSelectedFolder,
                readStatusOverrides = currentState.readStatusOverrides + (messageId to isUnread)
            )
        } else {
            android.util.Log.w("MessagesViewModel", "Выбранная папка не найдена, обновляем только список писем")
            _uiState.value = currentState.copy(
                messages = updatedMessages,
                readStatusOverrides = currentState.readStatusOverrides + (messageId to isUnread)
            )
        }
    }

    private suspend fun syncReadStatus(messageId: String, isUnread: Boolean) {
        val actionsRepo = messageActionsRepository
        if (actionsRepo == null) {
            OfflineQueueManager.enqueueMarkRead(app, server, email, accountId, messageId, !isUnread)
            refreshQueueStats()
            return
        }
        val actionId = OfflineQueueManager.beginStateAction(
            application = app,
            type = OfflineQueueManager.TYPE_MARK_READ,
            server = server,
            email = email,
            accountId = accountId,
            messageId = messageId,
            value = !isUnread
        )
        try {
            actionsRepo.markAsRead(messageId, isRead = !isUnread).fold(
                onError = { e ->
                    android.util.Log.e("MessagesViewModel", "Не удалось синхронизировать статус прочитанности на сервере", e)
                    if (OfflineQueueManager.shouldQueue(e)) {
                        // The queued intent keeps overriding the server value until it settles.
                        OfflineQueueManager.requeueStateAction(app, actionId)
                        refreshQueueStats()
                    } else {
                        // The server refused the change: drop the optimistic value and show server state.
                        OfflineQueueManager.discardStateAction(app, actionId)
                        _uiState.value = _uiState.value.copy(
                            readStatusOverrides = _uiState.value.readStatusOverrides - messageId
                        )
                    }
                },
                onSuccess = {
                    OfflineQueueManager.completeStateAction(app, actionId)
                    repository?.updateMessageReadStatus(messageId, isUnread)
                }
            )
        } finally {
            OfflineQueueManager.releaseStateAction(actionId)
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun handleBackgroundActionError(error: AppError) {
        _uiState.value = _uiState.value.copy(error = error)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    fun deleteSelected() {
        val selectedIds = _uiState.value.selectedMessageIds
        if (selectedIds.isEmpty()) return
        deleteMessages(
            messageIds = selectedIds,
            pendingMessage = if (selectedIds.size == 1) "Письмо удалено" else "Удалено писем: ${selectedIds.size}"
        )
    }

    fun selectMessage(messageId: String?) {
        _uiState.value = _uiState.value.copy(selectedMessageId = messageId)
        if (messageId != null) {
            val selectedMessage = _uiState.value.messages.find { it.id == messageId }
            if (selectedMessage?.flags?.unread == true) {
                updateMessageReadStatus(messageId, isUnread = false)
            }
        }
    }

    fun toggleMessageSelection(messageId: String) {
        val current = _uiState.value.selectedMessageIds
        val updated = if (current.contains(messageId)) current - messageId else current + messageId
        _uiState.value = _uiState.value.copy(selectedMessageIds = updated)
    }

    fun clearSelection() {
        _uiState.value = _uiState.value.copy(selectedMessageIds = emptySet())
    }

    fun markSelectedReadStatus(isUnread: Boolean) {
        val ids = _uiState.value.selectedMessageIds.toList()
        if (ids.isEmpty()) return
        val actionsRepo = messageActionsRepository
        if (ids.size == 1 || actionsRepo == null) {
            ids.forEach { updateMessageReadStatus(it, isUnread = isUnread) }
            clearSelection()
            return
        }
        val currentState = _uiState.value
        val updatedMessages = currentState.messages.map { message ->
            if (message.id in ids) message.copy(flags = message.flags.copy(unread = isUnread)) else message
        }
        val updatedOverrides = currentState.readStatusOverrides.toMutableMap().apply {
            ids.forEach { id -> this[id] = isUnread }
        }
        _uiState.value = currentState.copy(
            messages = updatedMessages,
            readStatusOverrides = updatedOverrides,
            selectedMessageIds = emptySet()
        )
        viewModelScope.launch {
            actionsRepo.updateKeywordsBatchResult(ids, mapOf("\$seen" to !isUnread)).fold(
                onSuccess = { batchResult ->
                    val succeeded = batchResult.succeeded
                    val failedIds = batchResult.failed.keys
                    val remainingOverrides = _uiState.value.readStatusOverrides - succeeded - failedIds
                    val restoredMessages = if (failedIds.isEmpty()) {
                        _uiState.value.messages
                    } else {
                        val originalById = currentState.messages.associateBy { it.id }
                        _uiState.value.messages.map { msg ->
                            if (msg.id in failedIds) originalById[msg.id] ?: msg else msg
                        }
                    }
                    _uiState.value = _uiState.value.copy(
                        messages = restoredMessages,
                        readStatusOverrides = remainingOverrides,
                        notification = if (failedIds.isEmpty()) {
                            _uiState.value.notification
                        } else {
                            NotificationState.Snackbar(
                                message = "Не удалось обновить писем: ${failedIds.size}",
                                duration = SnackbarDuration.Long
                            )
                        }
                    )
                },
                onError = { error ->
                    if (OfflineQueueManager.shouldQueue(error)) {
                        ids.forEach { id ->
                            OfflineQueueManager.enqueueMarkRead(app, server, email, accountId, id, isRead = !isUnread)
                        }
                    } else {
                        _uiState.value = _uiState.value.copy(
                            messages = currentState.messages,
                            readStatusOverrides = currentState.readStatusOverrides,
                            notification = NotificationState.Snackbar(
                                message = ErrorMapper.mapException(error).getUserMessage(),
                                duration = SnackbarDuration.Long
                            )
                        )
                    }
                }
            )
        }
    }

    fun updateVisibleMessages(messages: List<MessageListItem>) {
        val currentState = _uiState.value
        val hiddenIds = currentState.hiddenMessageIds
        val readStatusOverrides = currentState.readStatusOverrides
        _uiState.value = _uiState.value.copy(
            messages = mergeMessagePages(
                messages
                    .filterNot { it.id in hiddenIds }
                    .map { message ->
                        val isUnread = readStatusOverrides[message.id]
                        if (isUnread == null) message else message.copy(flags = message.flags.copy(unread = isUnread))
                    }
            )
        )
    }

    fun selectAll() {
        _uiState.value = _uiState.value.copy(
            selectedMessageIds = _uiState.value.messages.map { it.id }.toSet()
        )
    }

    fun archiveSelected() {
        moveSelectedToRole(FolderRole.ARCHIVE)
    }

    fun reportSpamSelected() {
        moveSelectedToRole(FolderRole.SPAM)
    }

    fun markSelectedNotSpam() {
        moveSelectedToRole(FolderRole.INBOX)
    }

    fun markNotSpam(messageId: String) {
        moveSingleToRole(messageId, FolderRole.INBOX)
    }

    fun clearCurrentFolder() {
        val state = _uiState.value
        val folder = state.selectedFolder ?: return
        if (!MessageFolderPolicy.canEmptyFolder(folder.role)) return
        val actionsRepo = messageActionsRepository ?: return
        val mailRepo = repository ?: return
        viewModelScope.launch {
            val ids = mailRepo.getServerFolderMessageIds(folder.id)
                .fold(
                    onError = { e ->
                        _uiState.value = _uiState.value.copy(
                            notification = NotificationState.Snackbar(
                                message = "Не удалось очистить папку: ${ErrorMapper.mapException(e).getUserMessage()}",
                                duration = SnackbarDuration.Long
                            )
                        )
                        return@launch
                    },
                    onSuccess = { it }
                )
            if (ids.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    notification = NotificationState.Snackbar(
                        message = "Папка уже пуста",
                        duration = SnackbarDuration.Short
                    )
                )
                return@launch
            }
            scheduleFolderAction(
                messageIds = ids.toSet(),
                pendingMessage = if (ids.size == 1) "Письмо удалено" else "Удалено писем: ${ids.size}",
                commitAction = { batchIds -> actionsRepo.deleteMessagesBatchResult(batchIds.toList()) },
                enqueueAction = { messageId ->
                    OfflineQueueManager.enqueueDelete(app, server, email, accountId, messageId)
                },
                allowUndo = false
            )
        }
    }

    fun moveSelected(toFolderId: String) {
        val currentState = _uiState.value
        val fromFolderId = currentState.selectedFolder?.id
        val destinationFolder = currentState.folders.firstOrNull { it.id == toFolderId }
        val selectedIds = currentState.selectedMessageIds.toList()
        val actionsRepo = messageActionsRepository

        val errorMessage = when {
            fromFolderId == null -> "Не выбрана исходная папка"
            destinationFolder == null -> "Не удалось найти целевую папку"
            fromFolderId == toFolderId -> "Письма уже находятся в папке ${destinationFolder.name}"
            else -> null
        }
        if (errorMessage != null) {
            _uiState.value = currentState.copy(
                notification = NotificationState.Snackbar(message = errorMessage, duration = SnackbarDuration.Short)
            )
            return
        }
        if (selectedIds.isEmpty() || actionsRepo == null) return
        if (fromFolderId == null || destinationFolder == null) return

        scheduleFolderAction(
            messageIds = selectedIds.toSet(),
            pendingMessage = if (selectedIds.size == 1) {
                "Письмо перемещено в ${destinationFolder.name}"
            } else {
                "Подготовлено к перемещению: ${selectedIds.size}"
            },
            commitAction = { batchIds ->
                actionsRepo.moveMessagesBatchResult(batchIds.toList(), fromFolderId, toFolderId)
            },
            enqueueAction = { messageId ->
                OfflineQueueManager.enqueueMove(app, server, email, accountId, messageId, fromFolderId, toFolderId)
            }
        )
    }

    fun archiveMessage(messageId: String) {
        moveSingleToRole(messageId, FolderRole.ARCHIVE)
    }

    fun deleteMessageWithUndo(messageId: String) {
        deleteMessages(messageIds = setOf(messageId), pendingMessage = "Письмо удалено")
    }

    private fun deleteMessages(messageIds: Set<String>, pendingMessage: String) {
        val state = _uiState.value
        val actionsRepo = messageActionsRepository ?: return
        if (messageIds.isEmpty()) return
        when (val destination = MessageFolderPolicy.deleteDestination(state.selectedFolder, state.folders)) {
            is DeleteDestination.Unavailable -> {
                _uiState.value = state.copy(
                    notification = NotificationState.Snackbar(
                        message = destination.message,
                        duration = SnackbarDuration.Short
                    )
                )
            }
            DeleteDestination.PermanentlyDelete -> {
                scheduleFolderAction(
                    messageIds = messageIds,
                    pendingMessage = pendingMessage,
                    commitAction = { batchIds -> actionsRepo.deleteMessagesBatchResult(batchIds.toList()) },
                    enqueueAction = { id ->
                        OfflineQueueManager.enqueueDelete(app, server, email, accountId, id)
                    }
                )
            }
            is DeleteDestination.MoveToTrash -> {
                val sourceFolderId = state.selectedFolder?.id ?: return
                scheduleFolderAction(
                    messageIds = messageIds,
                    pendingMessage = if (messageIds.size == 1) {
                        "Письмо перемещено в Корзину"
                    } else {
                        "Перемещено в Корзину: ${messageIds.size}"
                    },
                    commitAction = { batchIds ->
                        actionsRepo.moveMessagesBatchResult(batchIds.toList(), sourceFolderId, destination.trashFolderId)
                    },
                    enqueueAction = { id ->
                        OfflineQueueManager.enqueueMove(
                            app, server, email, accountId, id, sourceFolderId, destination.trashFolderId
                        )
                    }
                )
            }
        }
    }

    private fun moveSingleToRole(messageId: String, role: FolderRole) {
        val state = _uiState.value
        val actionsRepo = messageActionsRepository ?: return
        val currentFolderId = state.selectedFolder?.id ?: return
        val targetFolder = MessageFolderPolicy.folderWithRole(state.folders, role)
            ?: run {
                _uiState.value = state.copy(
                    notification = NotificationState.Snackbar(
                        message = MessageFolderPolicy.unavailableMessage(role),
                        duration = SnackbarDuration.Short
                    )
                )
                return
            }

        scheduleFolderAction(
            messageIds = setOf(messageId),
            pendingMessage = when (role) {
                FolderRole.ARCHIVE -> "Письмо архивировано"
                FolderRole.SPAM -> "Письмо помечено как спам"
                FolderRole.INBOX -> "Письмо возвращено во Входящие"
                else -> "Письмо перемещено"
            },
            commitAction = { batchIds ->
                actionsRepo.moveMessagesBatchResult(batchIds.toList(), currentFolderId, targetFolder.id)
            },
            enqueueAction = { id ->
                OfflineQueueManager.enqueueMove(app, server, email, accountId, id, currentFolderId, targetFolder.id)
            }
        )
    }

    private fun moveSelectedToRole(role: FolderRole) {
        val state = _uiState.value
        val targetFolder = MessageFolderPolicy.folderWithRole(state.folders, role)
            ?: run {
                _uiState.value = state.copy(
                    notification = NotificationState.Snackbar(
                        message = MessageFolderPolicy.unavailableMessage(role),
                        duration = SnackbarDuration.Short
                    )
                )
                return
            }
        moveSelected(targetFolder.id)
    }

    private fun scheduleFolderAction(
        messageIds: Set<String>,
        pendingMessage: String,
        commitAction: suspend (Set<String>) -> Result<BatchEmailSetResult>,
        enqueueAction: suspend (String) -> Unit,
        allowUndo: Boolean = true,
        commitDelayMs: Long = 5000L
    ) {
        if (messageIds.isEmpty()) return

        val existingAction = pendingFolderAction
        if (existingAction != null) {
            viewModelScope.launch {
                finalizePendingAction(existingAction)
                scheduleFolderAction(messageIds, pendingMessage, commitAction, enqueueAction, allowUndo, commitDelayMs)
            }
            return
        }

        val currentState = _uiState.value
        val removedMessages = currentState.messages.filter { it.id in messageIds }
        val removedUnreadCount = removedMessages.count { it.flags.unread }
        val updatedSelectedFolder = currentState.selectedFolder?.copy(
            unreadCount = maxOf(0, currentState.selectedFolder.unreadCount - removedUnreadCount)
        )
        val updatedFolders = currentState.folders.map { folder ->
            if (folder.id == currentState.selectedFolder?.id && updatedSelectedFolder != null) updatedSelectedFolder else folder
        }
        val restoreState = currentState.copy(notification = NotificationState.None)
        val actionId = UUID.randomUUID().toString()

        pendingFolderAction = PendingFolderAction(
            id = actionId,
            restoreState = restoreState,
            targetIds = messageIds,
            job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                if (commitDelayMs > 0) {
                    delay(commitDelayMs)
                }
                pendingFolderAction?.takeIf { it.id == actionId }?.let { finalizePendingAction(it) }
            },
            commit = { commitAction(messageIds) },
            onQueued = { idsToQueue ->
                idsToQueue.forEach { enqueueAction(it) }
            }
        )
        pendingFolderAction?.job?.start()

        _uiState.value = currentState.copy(
            messages = currentState.messages.filterNot { it.id in messageIds },
            selectedMessageIds = currentState.selectedMessageIds - messageIds,
            selectedMessageId = currentState.selectedMessageId.takeIf { it !in messageIds },
            hiddenMessageIds = currentState.hiddenMessageIds + messageIds,
            selectedFolder = updatedSelectedFolder,
            folders = updatedFolders,
            notification = if (allowUndo && commitDelayMs > 0) {
                NotificationState.Snackbar(
                    message = pendingMessage,
                    actionLabel = "Отменить",
                    onAction = { undoPendingAction(actionId) },
                    duration = SnackbarDuration.Long
                )
            } else {
                NotificationState.Snackbar(
                    message = pendingMessage,
                    duration = SnackbarDuration.Short
                )
            }
        )
    }

    private suspend fun finalizePendingAction(action: PendingFolderAction) {
        pendingFolderAction = null
        when (val result = action.commit()) {
            is Result.Success -> {
                val batchResult = result.data
                if (batchResult.allSucceeded) {
                    refreshFoldersPreservingSelection()
                    _uiState.value.selectedFolder?.let { folder -> loadMessages(folder.id, reset = true) }
                } else {
                    val failedIds = batchResult.failed.keys
                    val restoredMessages = action.restoreState.messages.filter { it.id in failedIds }
                    val current = _uiState.value
                    _uiState.value = current.copy(
                        messages = (current.messages + restoredMessages).distinctBy { it.id }
                            .sortedByDescending { it.date },
                        hiddenMessageIds = current.hiddenMessageIds - failedIds,
                        notification = NotificationState.Snackbar(
                            message = "Не удалось обработать писем: ${failedIds.size}",
                            duration = SnackbarDuration.Long
                        )
                    )
                    refreshFoldersPreservingSelection()
                }
            }
            is Result.Error -> {
                android.util.Log.e("MessagesViewModel", "Не удалось синхронизировать действие с сервером", result.exception)
                if (OfflineQueueManager.shouldQueue(result.exception)) {
                    action.onQueued(action.targetIds)
                    refreshFoldersPreservingSelection()
                    _uiState.value = _uiState.value.copy(
                        notification = NotificationState.Snackbar(
                            message = "Нет сети. Действие поставлено в очередь и будет повторено автоматически.",
                            actionLabel = "Очередь",
                            onAction = onOpenOutbox,
                            duration = SnackbarDuration.Long
                        )
                    )
                } else {
                    _uiState.value = action.restoreState.copy(
                        notification = NotificationState.Snackbar(
                            message = "Не удалось синхронизировать изменения: " +
                                ErrorMapper.mapException(result.exception).getUserMessage(),
                            duration = SnackbarDuration.Long
                        )
                    )
                }
            }
        }
    }

    private fun undoPendingAction(actionId: String) {
        val action = pendingFolderAction?.takeIf { it.id == actionId } ?: return
        action.job.cancel()
        pendingFolderAction = null
        _uiState.value = action.restoreState.copy(
            notification = NotificationState.Snackbar(
                message = "Действие отменено",
                duration = SnackbarDuration.Short
            )
        )
    }

    private fun refreshFoldersPreservingSelection() {
        viewModelScope.launch {
            val queueSummary = OfflineQueueManager.processPending(app)
            val queueStats = refreshQueueStats()
            val processedCount = queueSummary.processedCountFor(server, email)
            repository?.getFolders()?.fold(
                onError = { },
                onSuccess = { folders ->
                    val selectedFolderId = _uiState.value.selectedFolder?.id
                    _uiState.value = _uiState.value.copy(
                        folders = folders,
                        selectedFolder = folders.firstOrNull { it.id == selectedFolderId } ?: _uiState.value.selectedFolder,
                        notification = when {
                            processedCount > 0 -> NotificationState.Snackbar(
                                message = "Синхронизировано операций: $processedCount",
                                duration = SnackbarDuration.Short
                            )
                            queueStats.messagesAttentionCount > 0 -> NotificationState.Snackbar(
                                message = "Есть операции, требующие внимания: ${queueStats.messagesAttentionCount}",
                                actionLabel = "Очередь",
                                onAction = onOpenOutbox,
                                duration = SnackbarDuration.Long
                            )
                            queueStats.messagesQueueCount > 0 -> NotificationState.Snackbar(
                                message = "Ожидают синхронизации: ${queueStats.messagesQueueCount}",
                                actionLabel = "Очередь",
                                onAction = onOpenOutbox,
                                duration = SnackbarDuration.Short
                            )
                            else -> _uiState.value.notification
                        }
                    )
                }
            )
        }
    }

    private fun observeCollapseThreads() {
        viewModelScope.launch {
            collapseThreadsFlow.collect { enabled ->
                val changed = _uiState.value.collapseThreads != enabled
                _uiState.value = _uiState.value.copy(collapseThreads = enabled)
                if (changed && repository != null) {
                    pagingRefreshTrigger.value += 1
                }
            }
        }
    }

    private fun observeQueueStats() {
        viewModelScope.launch {
            observeQueueOperations(app, server, email).collect { accountOperations ->
                val stats = OfflineQueueManager.statsFor(accountOperations)
                val currentState = _uiState.value
                val rejectedReadStatusIds = PendingReadStatusQueue.permanentlyFailedMessageIds(accountOperations)
                _uiState.value = currentState.withQueueStats(stats).copy(
                    // A rejected intent no longer overrides the server value.
                    readStatusOverrides = currentState.readStatusOverrides - rejectedReadStatusIds
                )
            }
        }
    }

    private suspend fun refreshQueueStats(): OfflineQueueStats {
        val stats = OfflineQueueManager.getStats(app, server, email)
        _uiState.value = _uiState.value.withQueueStats(stats)
        return stats
    }
}

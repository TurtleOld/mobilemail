package com.mobilemail.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.domain.model.MessageFolderPolicy
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.ui.common.mergeMessagePages
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.preferences.SwipeAction
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.AuthExpiredBanner
import com.mobilemail.ui.common.EmailListSkeleton
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.OfflineBanner
import com.mobilemail.ui.common.UpdateOfferBanner
import com.mobilemail.ui.common.isExpandedWindowWidth
import com.mobilemail.domain.model.UpdateCheckResult
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(
    viewModel: MessagesViewModel,
    currentSession: SavedSession,
    onMessageClick: (String) -> Unit,
    detailPane: @Composable (String?) -> Unit = {},
    onSearchClick: () -> Unit = {},
    onComposeClick: () -> Unit = {},
    onOutboxClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onLogout: () -> Unit = {},
    swipeRightAction: SwipeAction = SwipeAction.ARCHIVE,
    swipeLeftAction: SwipeAction = SwipeAction.DELETE,
    updateOfferState: UpdateCheckResult? = null,
    onUpdateOfferClick: () -> Unit = {},
    onUpdateOfferDismiss: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pagingItems = viewModel.pagedMessages.collectAsLazyPagingItems()
    val isExpandedLayout = isExpandedWindowWidth()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()
    var showMoveDialog by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var deleteConfirmationMessageId by remember { mutableStateOf<String?>(null) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }
    var showEmptyFolderDialog by remember { mutableStateOf(false) }
    val selectedFolderRole = uiState.selectedFolder?.role
    val isInTrashOrSpam = MessageFolderPolicy.isTrashOrSpam(selectedFolderRole)
    val isInSpam = selectedFolderRole == FolderRole.SPAM

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    LaunchedEffect(pagingItems.itemSnapshotList.items, uiState.hiddenMessageIds) {
        viewModel.updateVisibleMessages(
            pagingItems.itemSnapshotList.items.filterNot { it.id in uiState.hiddenMessageIds }
        )
    }

    if (showMoveDialog) {
        val currentFolderId = uiState.selectedFolder?.id
        AlertDialog(
            onDismissRequest = { showMoveDialog = false },
            title = { Text("Переместить в папку") },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp)
                ) {
                    items(
                        uiState.folders.filter { it.id != currentFolderId },
                        key = { it.id }
                    ) { folder ->
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            supportingContent = {
                                Text(
                                    when (folder.role) {
                                        FolderRole.ARCHIVE -> "Архив"
                                        FolderRole.SPAM -> "Спам"
                                        FolderRole.TRASH -> "Корзина"
                                        FolderRole.SENT -> "Отправленные"
                                        FolderRole.DRAFTS -> "Черновики"
                                        FolderRole.INBOX -> "Входящие"
                                        FolderRole.CUSTOM -> "Папка"
                                    }
                                )
                            },
                            modifier = Modifier.clickable {
                                viewModel.moveSelected(folder.id)
                                showMoveDialog = false
                            }
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showMoveDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("Выйти из аккаунта?") },
            text = { Text("Вы уверены, что хотите выйти из аккаунта?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        onLogout()
                    }
                ) {
                    Text("Выйти")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    deleteConfirmationMessageId?.let { messageId ->
        AlertDialog(
            onDismissRequest = { deleteConfirmationMessageId = null },
            title = { Text("Удалить письмо навсегда?") },
            text = { Text("Письмо будет удалено без возможности восстановления.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmationMessageId = null
                        viewModel.deleteMessageWithUndo(messageId)
                    }
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmationMessageId = null }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showDeleteSelectedDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteSelectedDialog = false },
            title = { Text("Удалить выбранные письма навсегда?") },
            text = { Text("Письма будут удалены без возможности восстановления.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteSelectedDialog = false
                        viewModel.deleteSelected()
                    }
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSelectedDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showEmptyFolderDialog) {
        val folderName = uiState.selectedFolder?.name.orEmpty()
        AlertDialog(
            onDismissRequest = { showEmptyFolderDialog = false },
            title = { Text("Очистить папку «$folderName»?") },
            text = { Text("Все письма в папке будут удалены навсегда.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyFolderDialog = false
                        viewModel.clearCurrentFolder()
                    }
                ) {
                    Text("Очистить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyFolderDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    val closeDrawerOnMobile: () -> Unit = {
        if (!isExpandedLayout) {
            scope.launch { drawerState.close() }
        }
    }

    val navigationContent: @Composable () -> Unit = {
        MailDrawerContent(
            currentSession = currentSession,
            folders = uiState.folders,
            selectedFolderId = uiState.selectedFolder?.id,
            onFolderSelected = { folder ->
                viewModel.selectFolder(folder)
                closeDrawerOnMobile()
            },
            onCompose = {
                closeDrawerOnMobile()
                onComposeClick()
            },
            onOutbox = {
                closeDrawerOnMobile()
                onOutboxClick()
            },
            onSettings = {
                closeDrawerOnMobile()
                onSettingsClick()
            },
        )
    }

    val screenContent: @Composable () -> Unit = {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                if (uiState.selectedMessageIds.isEmpty()) {
                    ExtendedFloatingActionButton(
                        onClick = onComposeClick,
                        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        text = { Text("Написать") },
                    )
                }
            },
            topBar = {
                if (uiState.selectedMessageIds.isNotEmpty()) {
                    var showSelectionMenu by remember { mutableStateOf(false) }
                    TopAppBar(
                        title = { Text("${uiState.selectedMessageIds.size} выбрано") },
                        navigationIcon = {
                            IconButton(onClick = { viewModel.clearSelection() }) {
                                Icon(Icons.Default.Close, contentDescription = "Отменить выбор")
                            }
                        },
                        actions = {
                            IconButton(onClick = { viewModel.markSelectedReadStatus(isUnread = false) }) {
                                Icon(Icons.Default.MarkEmailRead, contentDescription = "Прочитано")
                            }
                            IconButton(onClick = { viewModel.archiveSelected() }) {
                                Icon(Icons.Default.Archive, contentDescription = "Архивировать")
                            }
                            IconButton(onClick = {
                                if (isInTrashOrSpam) {
                                    showDeleteSelectedDialog = true
                                } else {
                                    viewModel.deleteSelected()
                                }
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Удалить")
                            }
                            Box {
                                IconButton(onClick = { showSelectionMenu = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Ещё")
                                }
                                DropdownMenu(
                                    expanded = showSelectionMenu,
                                    onDismissRequest = { showSelectionMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Отметить непрочитанным") },
                                        leadingIcon = { Icon(Icons.Default.MarkEmailUnread, null) },
                                        onClick = {
                                            showSelectionMenu = false
                                            viewModel.markSelectedReadStatus(isUnread = true)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Переместить") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                                        onClick = {
                                            showSelectionMenu = false
                                            showMoveDialog = true
                                        }
                                    )
                                    if (isInSpam) {
                                        DropdownMenuItem(
                                            text = { Text("Не спам") },
                                            leadingIcon = { Icon(Icons.Default.Email, null) },
                                            onClick = {
                                                showSelectionMenu = false
                                                viewModel.markSelectedNotSpam()
                                            }
                                        )
                                    } else {
                                        DropdownMenuItem(
                                            text = { Text("В спам") },
                                            leadingIcon = { Icon(Icons.Default.Report, null) },
                                            onClick = {
                                                showSelectionMenu = false
                                                viewModel.reportSpamSelected()
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Выбрать все") },
                                        leadingIcon = { Icon(Icons.Default.SelectAll, null) },
                                        onClick = {
                                            showSelectionMenu = false
                                            viewModel.selectAll()
                                        }
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                } else {
                    TopAppBar(
                        title = { Text(uiState.selectedFolder?.name ?: "Почта") },
                        navigationIcon = {
                            if (!isExpandedLayout) {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Меню")
                                }
                            }
                        },
                        actions = {
                            IconButton(onClick = onSearchClick) {
                                Icon(Icons.Default.Search, contentDescription = "Поиск")
                            }
                            if (isInTrashOrSpam) {
                                IconButton(onClick = { showEmptyFolderDialog = true }) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Очистить папку")
                                }
                            }
                            IconButton(onClick = { viewModel.refresh() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                            }
                            IconButton(onClick = { showLogoutDialog = true }) {
                                Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Выход")
                            }
                        }
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                OfflineBanner()
                MessagesQueueCountersBar(uiState = uiState, onQueueClick = onOutboxClick)
                if (uiState.error is AppError.AuthError) {
                    AuthExpiredBanner(onRelogin = { showLogoutDialog = true })
                }
                if (updateOfferState is UpdateCheckResult.UpdateAvailable) {
                    UpdateOfferBanner(
                        versionName = updateOfferState.versionName,
                        apkSizeBytes = updateOfferState.apkSizeBytes,
                        onUpdateClick = onUpdateOfferClick,
                        onLaterClick = onUpdateOfferDismiss
                    )
                }
                MessagesList(
                pagingItems = pagingItems,
                messages = uiState.messages,
                hiddenMessageIds = uiState.hiddenMessageIds,
                readStatusOverrides = uiState.readStatusOverrides,
                selectedIds = uiState.selectedMessageIds,
                selectedMessageId = uiState.selectedMessageId,
                swipeRightAction = swipeRightAction,
                swipeLeftAction = swipeLeftAction,
                onMessageClick = { messageId ->
                    when {
                        uiState.selectedMessageIds.isNotEmpty() -> viewModel.toggleMessageSelection(messageId)
                        selectedFolderRole == FolderRole.DRAFTS -> onMessageClick(messageId)
                        isExpandedLayout -> viewModel.selectMessage(messageId)
                        else -> {
                            viewModel.updateMessageReadStatus(messageId, isUnread = false)
                            onMessageClick(messageId)
                        }
                    }
                },
                onMessageLongClick = { messageId -> viewModel.toggleMessageSelection(messageId) },
                onSwipeArchive = { messageId -> viewModel.archiveMessage(messageId) },
                onSwipeDelete = { messageId ->
                    if (isInTrashOrSpam) {
                        deleteConfirmationMessageId = messageId
                    } else {
                        viewModel.deleteMessageWithUndo(messageId)
                    }
                },
                onSwipeMarkRead = { messageId -> viewModel.updateMessageReadStatus(messageId, isUnread = false) },
                onRefresh = { viewModel.refresh() },
                modifier = Modifier.weight(1f)
            )
            } // Column
        }
    }

    if (isExpandedLayout) {
        Row(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(300.dp),
                tonalElevation = 1.dp,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                navigationContent()
            }
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(1.dp)
                    .padding(vertical = 12.dp)
            ) {
                HorizontalDivider(modifier = Modifier.fillMaxSize())
            }
            Row(modifier = Modifier.weight(1f)) {
                Box(modifier = Modifier.weight(0.9f)) {
                    screenContent()
                }
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(1.dp)
                        .padding(vertical = 12.dp)
                ) {
                    HorizontalDivider(modifier = Modifier.fillMaxSize())
                }
                Box(modifier = Modifier.weight(1.1f)) {
                    detailPane(uiState.selectedMessageId)
                }
            }
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet {
                    navigationContent()
                }
            },
        ) {
            screenContent()
        }
    }
}

@Composable
fun FoldersList(
    folders: List<com.mobilemail.domain.model.Folder>,
    selectedFolder: com.mobilemail.domain.model.Folder?,
    onFolderSelected: (com.mobilemail.domain.model.Folder) -> Unit,
    modifier: Modifier = Modifier
) {
    val defaultOrder = listOf(
        FolderRole.INBOX,
        FolderRole.DRAFTS,
        FolderRole.SENT,
        FolderRole.SPAM,
        FolderRole.TRASH
    )
    val defaultFolders = defaultOrder.mapNotNull { role ->
        folders.firstOrNull { it.role == role }
    }
    val locale = LocalConfiguration.current.locales[0]
    val customFolders = folders
        .filter { it.role !in defaultOrder }
        .sortedBy { it.name.lowercase(locale) }

    LazyColumn(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(defaultFolders, key = { it.id }) { folder ->
            FolderItem(
                folder = folder,
                isSelected = folder.id == selectedFolder?.id,
                onClick = { onFolderSelected(folder) }
            )
        }

        if (defaultFolders.isNotEmpty() && customFolders.isNotEmpty()) {
            item {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            }
        }

        items(customFolders, key = { it.id }) { folder ->
            FolderItem(
                folder = folder,
                isSelected = folder.id == selectedFolder?.id,
                onClick = { onFolderSelected(folder) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderItem(
    folder: com.mobilemail.domain.model.Folder,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                selected = isSelected
                contentDescription = if (folder.unreadCount > 0) {
                    "${folder.name}, непрочитанных ${folder.unreadCount}"
                } else {
                    folder.name
                }
            }
            .clickable(onClick = onClick),
        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        tonalElevation = if (isSelected) 1.dp else 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Email,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = folder.name,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
            )
            if (folder.unreadCount > 0) {
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Text(folder.unreadCount.toString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
internal fun MessagesQueueCountersBar(
    uiState: MessagesUiState,
    modifier: Modifier = Modifier,
    onQueueClick: () -> Unit = {}
) {
    val pendingCount = uiState.pendingQueueCount
    val attentionCount = uiState.queueAttentionCount
    if (pendingCount <= 0 && attentionCount <= 0) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (pendingCount > 0) {
            QueueCounterChip(
                icon = Icons.Default.Refresh,
                text = "В очереди: $pendingCount",
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = onQueueClick
            )
        }
        if (attentionCount > 0) {
            QueueCounterChip(
                icon = Icons.Default.Report,
                text = "Требуют внимания: $attentionCount",
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                onClick = onQueueClick
            )
        }
    }
}

@Composable
private fun QueueCounterChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesList(
    pagingItems: androidx.paging.compose.LazyPagingItems<MessageListItem>,
    messages: List<MessageListItem> = mergeMessagePages(pagingItems.itemSnapshotList.items),
    hiddenMessageIds: Set<String>,
    readStatusOverrides: Map<String, Boolean>,
    selectedIds: Set<String>,
    selectedMessageId: String?,
    onMessageClick: (String) -> Unit,
    onMessageLongClick: (String) -> Unit,
    onSwipeArchive: (String) -> Unit,
    onSwipeDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSwipeMarkRead: (String) -> Unit = {},
    swipeRightAction: SwipeAction = SwipeAction.ARCHIVE,
    swipeLeftAction: SwipeAction = SwipeAction.DELETE,
    onRefresh: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val refreshState = pagingItems.loadState.refresh
    val appendState = pagingItems.loadState.append
    val isRefreshing = refreshState is LoadState.Loading && pagingItems.itemCount > 0
    val pullRefreshState = rememberPullToRefreshState()

    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            pagingItems.refresh()
            onRefresh()
        },
        state = pullRefreshState,
        modifier = modifier.fillMaxSize()
    ) {
        if (refreshState is LoadState.Loading && pagingItems.itemCount == 0) {
            EmailListSkeleton(modifier = Modifier.fillMaxSize())
        } else if (refreshState is LoadState.Error && pagingItems.itemCount == 0) {
            val message = refreshState.error.message ?: "Не удалось загрузить письма"
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Button(onClick = { pagingItems.retry() }) {
                    Text("Повторить")
                }
            }
        } else if (pagingItems.itemCount == 0 && refreshState !is LoadState.Loading) {
            Text(
                text = "Нет писем",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)
            ) {
                var lastSectionKey = ""
                for (message in messages) {
                    if (message.id in hiddenMessageIds) continue
                    val sectionKey = dateSectionKey(message.date)
                    if (sectionKey != lastSectionKey) {
                        lastSectionKey = sectionKey
                        item(key = "section_$sectionKey") {
                            DateSectionHeader(label = dateSectionLabel(message.date))
                        }
                    }
                    item(key = message.id) {
                        val displayedMessage = readStatusOverrides[message.id]?.let { isUnread ->
                            message.copy(flags = message.flags.copy(unread = isUnread))
                        } ?: message
                        SwipeableEmailItem(
                            message = displayedMessage,
                            onClick = { onMessageClick(message.id) },
                            onLongClick = { onMessageLongClick(message.id) },
                            onArchive = { onSwipeArchive(message.id) },
                            onDelete = { onSwipeDelete(message.id) },
                            onMarkRead = { onSwipeMarkRead(message.id) },
                            swipeRightAction = swipeRightAction,
                            swipeLeftAction = swipeLeftAction,
                            isSelected = selectedIds.contains(message.id),
                            isActive = selectedMessageId == message.id,
                            swipeEnabled = selectedIds.isEmpty(),
                        )
                    }
                }

                item(key = "paging_append_trigger") {
                    if (pagingItems.itemCount > 0) {
                        pagingItems[0]
                        pagingItems[pagingItems.itemCount - 1]
                    }
                }

                if (appendState is LoadState.Loading) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }
                if (appendState is LoadState.Error) {
                    item {
                        ElevatedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            colors = CardDefaults.elevatedCardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = appendState.error.message ?: "Ошибка загрузки дополнительных писем",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { pagingItems.retry() }) {
                                    Text("Повторить")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

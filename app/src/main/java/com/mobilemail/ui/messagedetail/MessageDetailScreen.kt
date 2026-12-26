package com.mobilemail.ui.messagedetail

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.ReplyAll
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.mobilemail.ui.common.isExpandedWindowWidth
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.domain.model.DeleteDestination
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.model.MessageFolderPolicy
import com.mobilemail.ui.messagedetail.content.MessageBodySection
import com.mobilemail.ui.messagedetail.content.openExternalUriSafely
import com.mobilemail.ui.common.MonogramAvatar
import java.util.regex.Pattern
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageDetailScreen(
    viewModel: MessageDetailViewModel,
    onBack: () -> Unit,
    onReply: ((com.mobilemail.domain.model.MessageDetail) -> Unit)? = null,
    onReplyAll: ((com.mobilemail.domain.model.MessageDetail) -> Unit)? = null,
    onForward: ((com.mobilemail.domain.model.MessageDetail) -> Unit)? = null,
    onMessageDeleted: ((String) -> Unit)? = null,
    onReadStatusChanged: ((String, Boolean) -> Unit)? = null,
    onMessageMoved: ((String) -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var showReplyMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showHeadersDialog by remember { mutableStateOf(false) }
    var showUnsubscribeDialog by remember { mutableStateOf(false) }
    var isUnsubscribing by remember { mutableStateOf(false) }
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val unsubscribeSuccessText = stringResource(R.string.detail_unsubscribe_success)
    val unsubscribeErrorText = stringResource(R.string.detail_unsubscribe_error)
    val sourceFolder = uiState.folders.firstOrNull { it.id == uiState.sourceFolderId }
    val isInTrashOrSpam = MessageFolderPolicy.deleteDestinationForView(
        sourceFolderId = uiState.sourceFolderId,
        folders = uiState.folders,
        messageMailboxIds = uiState.message?.mailboxIds
    ) == DeleteDestination.PermanentlyDelete
    val isInSpam = sourceFolder?.role == FolderRole.SPAM

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    // Диалог подтверждения удаления
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.detail_delete_forever_title)) },
            text = { Text(stringResource(R.string.detail_delete_forever_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.deleteMessage(onBack, onMessageDeleted)
                    }
                ) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showMoveDialog) {
        val currentMailboxIds = uiState.message?.mailboxIds.orEmpty()
        AlertDialog(
            onDismissRequest = { showMoveDialog = false },
            title = { Text(stringResource(R.string.detail_move_title)) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(
                        uiState.folders.filter { it.id !in currentMailboxIds },
                        key = { it.id }
                    ) { folder ->
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            modifier = Modifier.clickable {
                                viewModel.moveMessage(
                                    toFolderId = folder.id,
                                    onSuccess = onBack,
                                    onMessageRemoved = onMessageMoved
                                )
                                showMoveDialog = false
                            }
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showMoveDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showHeadersDialog) {
        val currentMessage = uiState.message
        if (currentMessage != null) {
            MessageHeadersDialog(
                message = currentMessage,
                onDismiss = { showHeadersDialog = false }
            )
        }
    }

    if (showUnsubscribeDialog) {
        val currentMessage = uiState.message
        val unsubscribeInfo = currentMessage?.let { MessageHeadersParser.parseListUnsubscribe(it.headers) }
        if (unsubscribeInfo != null && unsubscribeInfo.hasAction) {
            AlertDialog(
                onDismissRequest = { if (!isUnsubscribing) showUnsubscribeDialog = false },
                title = { Text(stringResource(R.string.detail_unsubscribe_title)) },
                text = {
                    Text(
                        stringResource(
                            if (unsubscribeInfo.isOneClickPost) {
                                R.string.detail_unsubscribe_one_click_message
                            } else {
                                R.string.detail_unsubscribe_message
                            }
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !isUnsubscribing,
                        onClick = {
                            when {
                                unsubscribeInfo.isOneClickPost && unsubscribeInfo.httpsUrl != null -> {
                                    isUnsubscribing = true
                                    coroutineScope.launch {
                                        val result = MessageHeadersParser.performOneClickUnsubscribe(
                                            unsubscribeInfo.httpsUrl
                                        )
                                        isUnsubscribing = false
                                        showUnsubscribeDialog = false
                                        snackbarHostState.showSnackbar(
                                            if (result.isSuccess) unsubscribeSuccessText else unsubscribeErrorText
                                        )
                                    }
                                }
                                unsubscribeInfo.httpsUrl != null -> {
                                    showUnsubscribeDialog = false
                                    openExternalUriSafely(context, unsubscribeInfo.httpsUrl.toUri())
                                }
                                unsubscribeInfo.mailtoUri != null -> {
                                    showUnsubscribeDialog = false
                                    openExternalUriSafely(context, unsubscribeInfo.mailtoUri.toUri())
                                }
                            }
                        }
                    ) {
                        Text(stringResource(R.string.detail_unsubscribe))
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !isUnsubscribing,
                        onClick = { showUnsubscribeDialog = false }
                    ) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            )
        }
    }

        uiState.attachmentPreview?.let { preview ->
            AttachmentPreviewDialog(
                preview = preview,
                onDismiss = viewModel::dismissAttachmentPreview
            )
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                uiState.message?.let { message ->
                    Surface(tonalElevation = 2.dp) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = uiState.quickReplyText,
                                    onValueChange = viewModel::updateQuickReply,
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text(stringResource(R.string.detail_quick_reply_hint)) },
                                    maxLines = 3,
                                    enabled = !uiState.isSendingQuickReply,
                                )
                                IconButton(
                                    onClick = viewModel::sendQuickReply,
                                    enabled = !uiState.isSendingQuickReply && uiState.quickReplyText.isNotBlank(),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = stringResource(R.string.detail_quick_reply_send),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = { onReply?.invoke(message) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.detail_reply))
                                }
                                OutlinedButton(
                                    onClick = { onForward?.invoke(message) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.detail_forward))
                                }
                            }
                        }
                    }
                }
            },
            topBar = {
                TopAppBar(
                    title = { 
                        Text(
                            text = uiState.message?.subject ?: stringResource(R.string.detail_fallback_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    uiState.message?.let { message ->
                        // Кнопка звездочки
                        IconButton(onClick = { viewModel.toggleStarred() }) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = if (message.flags.starred) {
                                    stringResource(R.string.detail_star_remove)
                                } else {
                                    stringResource(R.string.detail_star_add)
                                },
                                tint = if (message.flags.starred) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        // Кнопка пометки прочитанным
                        IconButton(onClick = { viewModel.toggleReadStatus(onReadStatusChanged) }) {
                            Icon(
                                imageVector = if (message.flags.unread) {
                                    Icons.Default.Email
                                } else {
                                    Icons.Default.MailOutline
                                },
                                contentDescription = if (message.flags.unread) {
                                    stringResource(R.string.detail_mark_read)
                                } else {
                                    stringResource(R.string.detail_mark_unread)
                                }
                            )
                        }
                        IconButton(onClick = {
                            viewModel.archiveMessage(
                                onSuccess = onBack,
                                onMessageRemoved = onMessageMoved
                            )
                        }) {
                            Icon(Icons.Default.Archive, contentDescription = stringResource(R.string.detail_archive))
                        }
                        if (isInSpam) {
                            IconButton(onClick = {
                                viewModel.markNotSpam(
                                    onSuccess = onBack,
                                    onMessageRemoved = onMessageMoved
                                )
                            }) {
                                Icon(Icons.Default.Inbox, contentDescription = stringResource(R.string.detail_not_spam))
                            }
                        } else {
                            IconButton(onClick = {
                                viewModel.reportSpam(
                                    onSuccess = onBack,
                                    onMessageRemoved = onMessageMoved
                                )
                            }) {
                                Icon(Icons.Default.Report, contentDescription = stringResource(R.string.detail_spam))
                            }
                        }
                        IconButton(onClick = { showMoveDialog = true }) {
                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = stringResource(R.string.detail_move))
                        }
                        Box {
                            IconButton(onClick = { showReplyMenu = true }) {
                                Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = stringResource(R.string.detail_reply))
                            }
                            DropdownMenu(
                                expanded = showReplyMenu,
                                onDismissRequest = { showReplyMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.detail_reply)) },
                                    onClick = {
                                        showReplyMenu = false
                                        onReply?.invoke(message)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.detail_reply_all)) },
                                    onClick = {
                                        showReplyMenu = false
                                        onReplyAll?.invoke(message)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.ReplyAll, contentDescription = null)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.detail_forward)) },
                                    onClick = {
                                        showReplyMenu = false
                                        onForward?.invoke(message)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = null)
                                    }
                                )
                            }
                        }
                        // Кнопка удаления
                        IconButton(onClick = {
                            if (isInTrashOrSpam) {
                                showDeleteDialog = true
                            } else {
                                viewModel.deleteMessage(onBack, onMessageDeleted)
                            }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.common_delete))
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.detail_more_actions)
                                )
                            }
                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false }
                            ) {
                                val unsubscribeInfo = MessageHeadersParser.parseListUnsubscribe(message.headers)
                                if (unsubscribeInfo?.hasAction == true) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_unsubscribe)) },
                                        onClick = {
                                            showMoreMenu = false
                                            showUnsubscribeDialog = true
                                        },
                                        leadingIcon = {
                                            Icon(Icons.Default.Unsubscribe, contentDescription = null)
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.detail_view_headers)) },
                                    onClick = {
                                        showMoreMenu = false
                                        showHeadersDialog = true
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.Info, contentDescription = null)
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else {
            uiState.message?.let { message ->
                ThreadMessageFeed(
                    messages = uiState.threadMessages.ifEmpty { listOf(message) },
                    selectedMessageId = message.id,
                    accountKey = viewModel.accountKey,
                    attachmentProgress = uiState.attachmentProgress,
                    inlineFiles = uiState.inlineFiles,
                    onDownloadAttachment = { attachmentId, filename, mimeType, isBlobId ->
                        viewModel.downloadAttachment(attachmentId, filename, mimeType, isBlobId)
                    },
                    onOpenAttachment = { attachmentId, filename, mimeType, isBlobId ->
                        viewModel.previewAttachment(attachmentId, filename, mimeType, isBlobId)
                    },
                    onShareAttachment = { attachmentId, filename, mimeType, isBlobId ->
                        viewModel.shareAttachment(attachmentId, filename, mimeType, isBlobId)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                )
            } ?: run {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    Text(uiState.error?.getUserMessage() ?: stringResource(R.string.detail_not_found))
                }
            }
        }
    }
}

@Composable
fun MessageContent(
    message: com.mobilemail.domain.model.MessageDetail,
    modifier: Modifier = Modifier,
    accountKey: String = "",
    attachmentProgress: Map<String, AttachmentProgress> = emptyMap(),
    inlineFiles: Map<String, String> = emptyMap(),
    onDownloadAttachment: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
    onOpenAttachment: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
    onShareAttachment: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
) {
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0]
    val dateFormat = remember(locale) { SimpleDateFormat("dd.MM.yyyy HH:mm", locale) }
    val scrollState = rememberScrollState()
    val isExpandedLayout = isExpandedWindowWidth()
    val noAddressLabel = stringResource(R.string.detail_no_address)
    val messageContentDescription = stringResource(R.string.detail_content_description)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { contentDescription = messageContentDescription }
    ) {
        Text(
            text = message.subject,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        Row(
            modifier = Modifier.padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonogramAvatar(name = message.from.name ?: message.from.email, size = 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = formatEmailAddressForHeader(message.from, noAddressLabel),
                    style = MaterialTheme.typography.titleSmall,
                )
                val toText = message.to.takeIf { it.isNotEmpty() }?.let { recipients ->
                    stringResource(
                        R.string.detail_to_prefix,
                        recipients.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                    )
                }
                Text(
                    text = listOfNotNull(toText, dateFormat.format(message.date)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                message.cc?.takeIf { it.isNotEmpty() }?.let { ccList ->
                    Text(
                        text = stringResource(
                            R.string.detail_cc_prefix,
                            ccList.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                message.bcc?.takeIf { it.isNotEmpty() }?.let { bccList ->
                    Text(
                        text = stringResource(
                            R.string.detail_bcc_prefix,
                            bccList.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        MessageExpandedContent(
            accountKey = accountKey,
            message = message,
            attachmentProgress = attachmentProgress,
            inlineFiles = inlineFiles,
            onDownloadAttachment = onDownloadAttachment,
            onOpenAttachment = onOpenAttachment,
            onShareAttachment = onShareAttachment,
            isExpandedLayout = isExpandedLayout
        )
    }
}

internal fun formatEmailAddressForHeader(
    address: com.mobilemail.domain.model.EmailAddress,
    noAddressLabel: String = ""
): String {
    val name = address.name?.trim().orEmpty()
    val email = address.email.trim()
    return when {
        name.isNotEmpty() && email.isNotEmpty() && !name.equals(email, ignoreCase = true) -> "$name <$email>"
        email.isNotEmpty() -> email
        name.isNotEmpty() -> name
        else -> noAddressLabel
    }
}

@Composable
internal fun MessageExpandedContent(
    accountKey: String,
    message: MessageDetail,
    attachmentProgress: Map<String, AttachmentProgress>,
    onDownloadAttachment: (String, String, String, Boolean) -> Unit,
    onOpenAttachment: (String, String, String, Boolean) -> Unit,
    isExpandedLayout: Boolean,
    modifier: Modifier = Modifier,
    inlineFiles: Map<String, String> = emptyMap(),
    onShareAttachment: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (message.attachments.isNotEmpty()) {
            Text(
                text = stringResource(R.string.detail_attachments_count, message.attachments.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            message.attachments.forEach { attachment ->
                AttachmentItem(
                    attachment = attachment,
                    progress = attachmentProgress[attachment.id],
                    onDownload = {
                        onDownloadAttachment(attachment.id, attachment.filename, attachment.mime, attachment.isBlobId)
                    },
                    onOpen = {
                        onOpenAttachment(attachment.id, attachment.filename, attachment.mime, attachment.isBlobId)
                    },
                    onShare = {
                        onShareAttachment(attachment.id, attachment.filename, attachment.mime, attachment.isBlobId)
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        MessageBodySection(
            accountKey = accountKey,
            message = message,
            isExpandedLayout = isExpandedLayout,
            inlineFiles = inlineFiles
        )
    }
}

@Composable
private fun attachmentFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> stringResource(R.string.attachment_size_bytes, bytes)
        bytes < 1024L * 1024L -> stringResource(R.string.attachment_size_kb, bytes / 1024L)
        else -> stringResource(
            R.string.attachment_size_mb,
            bytes / (1024.0 * 1024.0)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentItem(
    attachment: com.mobilemail.domain.model.Attachment,
    onDownload: () -> Unit,
    onOpen: () -> Unit,
    progress: AttachmentProgress? = null,
    onShare: () -> Unit = {}
) {
    val sizeText = attachmentFileSize(attachment.size)
    val attachmentDescription = stringResource(
        R.string.attachment_content_description,
        attachment.filename,
        sizeText
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = attachmentDescription
            },
        onClick = onOpen,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Email,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = attachment.filename,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val mimeText = if (attachment.mime == "application/octet-stream") "" else attachment.mime
                val metaText = if (mimeText.isEmpty()) sizeText else "$sizeText • $mimeText"
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (progress != null) {
                    val totalBytes = progress.totalBytes
                    if (totalBytes != null && totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = {
                                (progress.downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        )
                    }
                }
            }
            Row {
                TextButton(onClick = onOpen) {
                    Text(stringResource(R.string.detail_attachment_open), style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = onDownload) {
                    Text(stringResource(R.string.detail_attachment_download), style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = onShare) {
                    Text(stringResource(R.string.detail_attachment_share), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
fun ClickableTextWithLinks(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    context: Context
) {
    val urlPattern = Pattern.compile(
        "(?:(?:https?|ftp)://|www\\.)[\\w\\-]+(?:\\.[\\w\\-]+)+[\\w\\-.,@?^=%&:/~+#]*[\\w\\-@?^=%&/~+#]",
        Pattern.CASE_INSENSITIVE
    )
    val primary = MaterialTheme.colorScheme.primary

    val annotatedString = buildAnnotatedString {
        val matcher = urlPattern.matcher(text)
        var lastIndex = 0

        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            var url = matcher.group()

            if (start > lastIndex) append(text.substring(lastIndex, start))

            if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
            addLink(
                url = LinkAnnotation.Url(
                    url = url,
                    styles = TextLinkStyles(
                        style = SpanStyle(color = primary, textDecoration = TextDecoration.Underline)
                    ),
                    linkInteractionListener = { annotation ->
                        try {
                            openExternalUriSafely(context, (annotation as LinkAnnotation.Url).url.toUri())
                        } catch (e: Exception) {
                            android.util.Log.e("MessageDetailScreen", "Ошибка открытия ссылки", e)
                        }
                    }
                ),
                start = length,
                end = length + matcher.group().length
            )
            withStyle(SpanStyle(color = primary, textDecoration = TextDecoration.Underline)) {
                append(matcher.group())
            }

            lastIndex = end
        }

        if (lastIndex < text.length) append(text.substring(lastIndex))
    }

    Text(text = annotatedString, style = style, modifier = modifier)
}

@Composable
private fun MessageHeadersDialog(
    message: MessageDetail,
    onDismiss: () -> Unit
) {
    val authResults = remember(message.headers) { MessageHeadersParser.parseAuthResults(message.headers) }
    val allHeaders = remember(message) {
        buildList {
            if (message.messageId.isNotEmpty()) {
                add("Message-ID" to message.messageId.joinToString(" "))
            }
            if (message.inReplyTo.isNotEmpty()) {
                add("In-Reply-To" to message.inReplyTo.joinToString(" "))
            }
            if (message.references.isNotEmpty()) {
                add("References" to message.references.joinToString(" "))
            }
            message.headers.forEach { (name, value) -> add(name to value) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_headers_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.detail_auth_results_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AuthStatusChip(
                        label = stringResource(
                            R.string.detail_auth_spf,
                            authResults.spf ?: stringResource(R.string.detail_auth_unknown)
                        ),
                        isPass = authResults.spf == "pass"
                    )
                    AuthStatusChip(
                        label = stringResource(
                            R.string.detail_auth_dkim,
                            authResults.dkim ?: stringResource(R.string.detail_auth_unknown)
                        ),
                        isPass = authResults.dkim == "pass" || authResults.dkim == "present"
                    )
                    AuthStatusChip(
                        label = stringResource(
                            R.string.detail_auth_dmarc,
                            authResults.dmarc ?: stringResource(R.string.detail_auth_unknown)
                        ),
                        isPass = authResults.dmarc == "pass"
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                if (allHeaders.isEmpty()) {
                    Text(
                        text = stringResource(R.string.detail_headers_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    allHeaders.forEach { (name, value) ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = value,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_ok))
            }
        }
    )
}

@Composable
private fun AuthStatusChip(
    label: String,
    isPass: Boolean
) {
    Surface(
        color = if (isPass) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isPass) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

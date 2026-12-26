package com.mobilemail.ui.newmessage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.R
import com.mobilemail.domain.common.getOrElse
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.domain.model.Attachment
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi

@Suppress("UnusedParameter")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewMessageScreen(
    viewModel: ComposeViewModel,
    server: String,
    email: String,
    accountId: String,
    initialTo: String = "",
    initialSubject: String = "",
    initialBody: String = "",
    onBack: () -> Unit,
    onPostSendWarning: (String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()
    val context = LocalContext.current
    val preferencesManager = remember(context) { PreferencesManager(context) }
    val scope = rememberCoroutineScope()
    var exiting by remember { mutableStateOf(false) }
    var showExitDialog by remember { mutableStateOf(false) }
    var exitJob by remember { mutableStateOf<Job?>(null) }
    val attachmentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!exiting) {
            uris.forEach { uri ->
                viewModel.addAttachment(context.contentResolver, uri)
            }
        }
    }

    LaunchedEffect(server, email) {
        viewModel.seedDraft(initialTo, initialSubject, initialBody)
        val signature = preferencesManager.getSignature(server, email).orEmpty()
        viewModel.appendSignatureIfEmpty(signature)
    }

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    LaunchedEffect(draft, uiState.isSending, uiState.isSent, uiState.isDiscarded) {
        if (!uiState.isSending && !uiState.isSent && !uiState.isDiscarded) {
            viewModel.autosaveDraft()
        }
    }

    val finishExit: () -> Unit = {
        if (!exiting) {
            exiting = true
            onBack()
        }
    }

    // Сохраняем перед выходом: иначе правка, сделанная раньше задержки автосохранения, пропадает.
    val requestExit = {
        if (!showExitDialog && !uiState.isDiscarding) {
            if (exiting) {
                exitJob?.cancel()
                exitJob = null
                exiting = false
                showExitDialog = true
            } else {
                exiting = true
                exitJob = scope.launch {
                    val saved = runCatchingSuspend { viewModel.flushDraft() }.getOrElse { false }
                    exitJob = null
                    if (saved) {
                        onBack()
                    } else {
                        exiting = false
                        showExitDialog = true
                    }
                }
            }
        }
    }
    BackHandler(onBack = requestExit)

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = {
                showExitDialog = false
                exiting = false
            },
            title = { Text(stringResource(R.string.compose_exit_dialog_title)) },
            text = { Text(stringResource(R.string.compose_exit_dialog_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitDialog = false
                        viewModel.discardDraft(onDiscarded = finishExit)
                    }
                ) {
                    Text(stringResource(R.string.compose_discard_draft))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showExitDialog = false
                            exiting = true
                            viewModel.revertUnsavedChanges()
                            onBack()
                        }
                    ) {
                        Text(stringResource(R.string.compose_exit_without_saving))
                    }
                    TextButton(
                        onClick = {
                            showExitDialog = false
                            exiting = false
                        }
                    ) {
                        Text(stringResource(R.string.compose_stay))
                    }
                }
            }
        )
    }

    val editable = !uiState.isSending && !uiState.isSent &&
        !uiState.isDiscarded && !uiState.isDiscarding
    NewMessageScreenContent(
        email = email,
        to = draft.to,
        onToChange = viewModel::updateTo,
        subject = draft.subject,
        onSubjectChange = viewModel::updateSubject,
        body = draft.body,
        onBodyChange = viewModel::updateBody,
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onBack = requestExit,
        onPickAttachments = { if (!exiting) attachmentPicker.launch(arrayOf("*/*")) },
        onSend = {
            viewModel.sendMessage(
                to = draft.to.split(",", ";")
                    .map { it.trim() }
                    .filter { it.isNotBlank() },
                subject = draft.subject,
                body = draft.body,
                onSuccess = onBack,
                onPostSendWarning = onPostSendWarning
            )
        },
        onRemoveAttachment = { attachment ->
            if (!exiting && editable) viewModel.removeAttachment(attachment)
        },
        onDiscard = {
            if (!exiting && editable) {
                viewModel.discardDraft(onDiscarded = finishExit)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun NewMessageScreenContent(
    email: String,
    to: String,
    onToChange: (String) -> Unit,
    subject: String,
    onSubjectChange: (String) -> Unit,
    body: String,
    onBodyChange: (String) -> Unit,
    uiState: ComposeUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onPickAttachments: () -> Unit,
    onSend: () -> Unit,
    onRemoveAttachment: (Attachment) -> Unit,
    onDiscard: () -> Unit = {}
) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.compose_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    val editable = !uiState.isSending && !uiState.isSent &&
                        !uiState.isDiscarded && !uiState.isDiscarding
                    IconButton(
                        onClick = onPickAttachments,
                        enabled = editable
                    ) {
                        Icon(Icons.Filled.Attachment, contentDescription = stringResource(R.string.compose_add_attachment))
                    }
                    IconButton(
                        onClick = onDiscard,
                        enabled = editable
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.compose_delete_draft))
                    }
                    IconButton(
                        onClick = onSend,
                        enabled = editable
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.compose_send))
                    }
                }
            )
        }
    ) { padding ->
        NewMessageFormContent(
            email = email,
            to = to,
            onToChange = onToChange,
            subject = subject,
            onSubjectChange = onSubjectChange,
            body = body,
            onBodyChange = onBodyChange,
            uiState = uiState,
            onRemoveAttachment = onRemoveAttachment,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewMessageFormContent(
    email: String,
    to: String,
    onToChange: (String) -> Unit,
    subject: String,
    onSubjectChange: (String) -> Unit,
    body: String,
    onBodyChange: (String) -> Unit,
    uiState: ComposeUiState,
    onRemoveAttachment: (Attachment) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val transparentColors = TextFieldDefaults.colors(
            focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        )
        val unknownSender = stringResource(R.string.compose_unknown_sender)
        Text(
            text = stringResource(R.string.compose_from, email.ifBlank { unknownSender }),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextField(
            value = to,
            onValueChange = onToChange,
            label = { Text(stringResource(R.string.compose_to)) },
            placeholder = { Text("example@mail.com") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = transparentColors,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextField(
            value = subject,
            onValueChange = onSubjectChange,
            label = { Text(stringResource(R.string.compose_subject)) },
            placeholder = { Text(stringResource(R.string.compose_subject_placeholder)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = transparentColors,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextField(
            value = body,
            onValueChange = onBodyChange,
            placeholder = { Text(stringResource(R.string.compose_body_placeholder)) },
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
            maxLines = 10,
            colors = transparentColors,
        )
        if (uiState.attachments.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = stringResource(R.string.compose_attachments_count, uiState.attachments.size),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                uiState.attachments.forEach { attachment ->
                    AssistChip(
                        onClick = { onRemoveAttachment(attachment) },
                        enabled = !uiState.isSending && !uiState.isSent &&
                            !uiState.isDiscarded && !uiState.isDiscarding,
                        label = {
                            Text(
                                when {
                                    attachment.id in uiState.missingAttachmentIds ->
                                        stringResource(
                                            R.string.compose_attachment_unavailable,
                                            attachment.filename
                                        )
                                    attachment.isUploaded -> attachment.filename
                                    else -> stringResource(
                                        R.string.compose_attachment_offline,
                                        attachment.filename
                                    )
                                }
                            )
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.compose_remove_attachment),
                                modifier = Modifier.width(12.dp)
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors(
                            labelColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = when {
                uiState.isSending -> stringResource(R.string.compose_status_sending)
                uiState.isDiscarding -> stringResource(R.string.compose_status_discarding)
                uiState.isSavingDraft -> stringResource(R.string.compose_status_saving)
                else -> ""
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

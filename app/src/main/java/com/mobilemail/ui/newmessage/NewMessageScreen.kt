package com.mobilemail.ui.newmessage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ScheduleSend
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.mobilemail.domain.model.displayLabel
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction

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
    initialCc: String = "",
    initialBcc: String = "",
    initialAttachments: List<Attachment> = emptyList(),
    initialInReplyTo: List<String> = emptyList(),
    initialReferences: List<String> = emptyList(),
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
    val toController = remember { RecipientFieldController() }
    val ccController = remember { RecipientFieldController() }
    val bccController = remember { RecipientFieldController() }
    val commitPendingRecipients: () -> Boolean = {
        val current = viewModel.draft.value
        val toError = toController.commit(current.to, viewModel::updateTo)
        val ccError = ccController.commit(current.cc, viewModel::updateCc)
        val bccError = bccController.commit(current.bcc, viewModel::updateBcc)
        toError == null && ccError == null && bccError == null
    }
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
        viewModel.seedDraft(
            to = initialTo,
            subject = initialSubject,
            body = initialBody,
            cc = initialCc,
            bcc = initialBcc,
            attachments = initialAttachments,
            inReplyTo = initialInReplyTo,
            references = initialReferences
        )
    }

    LaunchedEffect(uiState.identitiesLoaded, uiState.selectedIdentity?.id) {
        if (!uiState.identitiesLoaded) return@LaunchedEffect
        val signature = preferencesManager
            .getSignature(server, email, uiState.selectedIdentity?.id)
            .orEmpty()
        viewModel.applyIdentitySignature(signature)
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
    val requestExit: () -> Unit = requestExit@{
        if (!showExitDialog && !uiState.isDiscarding) {
            if (exiting) {
                exitJob?.cancel()
                exitJob = null
                exiting = false
                showExitDialog = true
            } else if (!commitPendingRecipients()) {
                return@requestExit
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
        !uiState.isDiscarded && !uiState.isDiscarding &&
        !uiState.isLoadingDraft && !uiState.isDraftLoadFailed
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
        onIdentitySelected = viewModel::selectIdentity,
        onSend = {
            val current = viewModel.draft.value
            viewModel.sendMessage(
                to = parseRecipients(current.to),
                cc = parseRecipients(current.cc),
                bcc = parseRecipients(current.bcc),
                subject = current.subject,
                body = current.body,
                onSuccess = onBack,
                onPostSendWarning = onPostSendWarning
            )
        },
        onScheduleSend = { sendAtIso ->
            val current = viewModel.draft.value
            viewModel.sendMessage(
                to = parseRecipients(current.to),
                cc = parseRecipients(current.cc),
                bcc = parseRecipients(current.bcc),
                subject = current.subject,
                body = current.body,
                onSuccess = onBack,
                onPostSendWarning = onPostSendWarning,
                sendAt = sendAtIso
            )
        },
        onRemoveAttachment = { attachment ->
            if (!exiting && editable) viewModel.removeAttachment(attachment)
        },
        onDiscard = {
            if (!exiting && editable) {
                viewModel.discardDraft(onDiscarded = finishExit)
            }
        },
        cc = draft.cc,
        onCcChange = viewModel::updateCc,
        bcc = draft.bcc,
        onBccChange = viewModel::updateBcc,
        toController = toController,
        ccController = ccController,
        bccController = bccController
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
    onScheduleSend: (String) -> Unit = {},
    onRemoveAttachment: (Attachment) -> Unit,
    onDiscard: () -> Unit = {},
    onIdentitySelected: (String) -> Unit = {},
    cc: String = "",
    onCcChange: (String) -> Unit = {},
    bcc: String = "",
    onBccChange: (String) -> Unit = {},
    toController: RecipientFieldController = remember { RecipientFieldController() },
    ccController: RecipientFieldController = remember { RecipientFieldController() },
    bccController: RecipientFieldController = remember { RecipientFieldController() }
) {
    var showScheduleDialog by remember { mutableStateOf(false) }

    if (showScheduleDialog) {
        ScheduleSendDialog(
            onDismiss = { showScheduleDialog = false },
            onSelectSendAt = { sendAtIso ->
                showScheduleDialog = false
                onScheduleSend(sendAtIso)
            }
        )
    }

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
                        !uiState.isDiscarded && !uiState.isDiscarding &&
                        !uiState.isLoadingDraft && !uiState.isDraftLoadFailed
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
                        onClick = {
                            val toError = toController.commit(to, onToChange)
                            val ccError = ccController.commit(cc, onCcChange)
                            val bccError = bccController.commit(bcc, onBccChange)
                            if (toError == null && ccError == null && bccError == null) {
                                showScheduleDialog = true
                            }
                        },
                        enabled = editable
                    ) {
                        Icon(
                            Icons.Filled.ScheduleSend,
                            contentDescription = stringResource(R.string.compose_schedule_send)
                        )
                    }
                    IconButton(
                        onClick = {
                            val toError = toController.commit(to, onToChange)
                            val ccError = ccController.commit(cc, onCcChange)
                            val bccError = bccController.commit(bcc, onBccChange)
                            if (toError == null && ccError == null && bccError == null) {
                                onSend()
                            }
                        },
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
                .padding(padding),
            cc = cc,
            onCcChange = onCcChange,
            bcc = bcc,
            onBccChange = onBccChange,
            toController = toController,
            ccController = ccController,
            bccController = bccController,
            onIdentitySelected = onIdentitySelected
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
    modifier: Modifier = Modifier,
    onIdentitySelected: (String) -> Unit = {},
    cc: String = "",
    onCcChange: (String) -> Unit = {},
    bcc: String = "",
    onBccChange: (String) -> Unit = {},
    toController: RecipientFieldController = remember { RecipientFieldController() },
    ccController: RecipientFieldController = remember { RecipientFieldController() },
    bccController: RecipientFieldController = remember { RecipientFieldController() }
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
        val editable = !uiState.isSending && !uiState.isSent &&
            !uiState.isDiscarded && !uiState.isDiscarding &&
            !uiState.isLoadingDraft && !uiState.isDraftLoadFailed
        var showCc by remember { mutableStateOf(cc.isNotBlank()) }
        var showBcc by remember { mutableStateOf(bcc.isNotBlank()) }
        LaunchedEffect(cc) {
            if (cc.isNotBlank()) showCc = true
        }
        LaunchedEffect(bcc) {
            if (bcc.isNotBlank()) showBcc = true
        }
        val unknownSender = stringResource(R.string.compose_unknown_sender)
        val selectedIdentity = uiState.selectedIdentity
        val fromLabel = selectedIdentity?.displayLabel() ?: email.ifBlank { unknownSender }
        if (uiState.identities.size > 1) {
            var identityMenuExpanded by remember { mutableStateOf(false) }
            Box {
                Row(
                    modifier = Modifier
                        .clickable(enabled = editable) { identityMenuExpanded = true }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.compose_from, fromLabel),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = stringResource(R.string.compose_identity_select),
                    )
                }
                DropdownMenu(
                    expanded = identityMenuExpanded,
                    onDismissRequest = { identityMenuExpanded = false },
                ) {
                    uiState.identities.forEach { identity ->
                        DropdownMenuItem(
                            text = { Text(identity.displayLabel()) },
                            onClick = {
                                onIdentitySelected(identity.id)
                                identityMenuExpanded = false
                            },
                        )
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.compose_from, fromLabel),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        RecipientField(
            label = stringResource(R.string.compose_to),
            value = to,
            onValueChange = onToChange,
            controller = toController,
            enabled = editable,
            colors = transparentColors
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(onClick = { showCc = !showCc }, enabled = editable) {
                Text("CC")
            }
            TextButton(onClick = { showBcc = !showBcc }, enabled = editable) {
                Text("BCC")
            }
        }
        if (showCc) {
            RecipientField(
                label = stringResource(R.string.compose_cc),
                value = cc,
                onValueChange = onCcChange,
                controller = ccController,
                enabled = editable,
                colors = transparentColors
            )
        }
        if (showBcc) {
            RecipientField(
                label = stringResource(R.string.compose_bcc),
                value = bcc,
                onValueChange = onBccChange,
                controller = bccController,
                enabled = editable,
                colors = transparentColors
            )
        }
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
                uiState.isLoadingDraft -> stringResource(R.string.compose_status_loading_draft)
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


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecipientField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    controller: RecipientFieldController,
    enabled: Boolean,
    colors: androidx.compose.material3.TextFieldColors,
    modifier: Modifier = Modifier
) {
    val recipients = remember(value) { parseRecipients(value) }
    Column(modifier = modifier.fillMaxWidth()) {
        if (recipients.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recipients.forEach { email ->
                    AssistChip(
                        onClick = {
                            if (enabled) onValueChange(removeRecipient(value, email))
                        },
                        enabled = enabled,
                        label = { Text(email) },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.compose_remove_recipient),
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
        TextField(
            value = controller.input,
            onValueChange = { new ->
                controller.error = null
                if (new.endsWith(",") || new.endsWith(";") || new.contains('\n')) {
                    controller.input = new.trimEnd(',', ';', '\n')
                    controller.commit(value, onValueChange)
                } else {
                    controller.input = new
                }
            },
            label = { Text(label) },
            placeholder = { Text("example@mail.com") },
            singleLine = true,
            enabled = enabled,
            isError = controller.error != null,
            supportingText = controller.error?.let { error -> { Text(error) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                controller.commit(value, onValueChange)
            }),
            modifier = Modifier.fillMaxWidth(),
            colors = colors
        )
    }
}

@Composable
private fun ScheduleSendDialog(
    onDismiss: () -> Unit,
    onSelectSendAt: (String) -> Unit
) {
    val now = remember { java.time.Instant.now() }
    val zone = remember { java.time.ZoneId.systemDefault() }
    val inOneHour = remember(now) { now.plusSeconds(3_600L).truncatedTo(java.time.temporal.ChronoUnit.SECONDS) }
    val tomorrowMorning = remember(now, zone) {
        java.time.LocalDate.now(zone)
            .plusDays(1)
            .atTime(9, 0)
            .atZone(zone)
            .toInstant()
    }
    val nextWeek = remember(now, zone) {
        java.time.LocalDate.now(zone)
            .plusDays(7)
            .atTime(9, 0)
            .atZone(zone)
            .toInstant()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.compose_schedule_send_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onSelectSendAt(inOneHour.toString()) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.compose_schedule_in_1_hour))
                }
                TextButton(
                    onClick = { onSelectSendAt(tomorrowMorning.toString()) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.compose_schedule_tomorrow_morning))
                }
                TextButton(
                    onClick = { onSelectSendAt(nextWeek.toString()) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.compose_schedule_next_week))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

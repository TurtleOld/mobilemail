package com.mobilemail.ui.outbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.R
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutboxScreen(
    viewModel: OutboxViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.outbox_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (uiState.queueUnavailableMessage == null) {
                        if (uiState.isProcessing) {
                            CircularProgressIndicator(modifier = Modifier.padding(12.dp))
                        } else {
                            if (uiState.stats.failedCount + uiState.stats.permanentFailedCount > 0) {
                                IconButton(onClick = viewModel::retryFailed) {
                                    Icon(Icons.Default.Warning, contentDescription = stringResource(R.string.outbox_retry_failed))
                                }
                            }
                            IconButton(onClick = viewModel::retryNow) {
                                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.outbox_retry))
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = uiState.isProcessing,
            onRefresh = viewModel::retryNow,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                uiState.queueUnavailableMessage != null -> QueueUnavailableState(
                    message = uiState.queueUnavailableMessage.orEmpty()
                )
                uiState.operations.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(stringResource(R.string.outbox_empty_title), style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.padding(4.dp))
                        Text(stringResource(R.string.outbox_empty_message))
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QueueStatChip(
                                label = stringResource(R.string.outbox_stat_pending),
                                count = uiState.stats.pendingCount
                            )
                            QueueStatChip(
                                label = stringResource(R.string.outbox_stat_failed),
                                count = uiState.stats.failedCount
                            )
                            QueueStatChip(
                                label = stringResource(R.string.outbox_stat_attention),
                                count = uiState.stats.permanentFailedCount
                            )
                            if (uiState.stats.unknownOutcomeCount > 0) {
                                QueueStatChip(
                                    label = stringResource(R.string.outbox_stat_unknown),
                                    count = uiState.stats.unknownOutcomeCount
                                )
                            }
                        }
                        if (uiState.stats.failedCount + uiState.stats.permanentFailedCount > 0) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AssistChip(
                                    onClick = viewModel::retryFailed,
                                    label = { Text(stringResource(R.string.outbox_retry_failed)) }
                                )
                                AssistChip(
                                    onClick = viewModel::clearFailed,
                                    label = { Text(stringResource(R.string.outbox_clear_failed)) }
                                )
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(uiState.operations, key = { it.id }) { operation ->
                                PendingOperationCard(
                                    operation = operation,
                                    onRemove = { viewModel.remove(operation.id) },
                                    onRetry = { viewModel.retryOperation(operation.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueUnavailableState(message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.padding(8.dp))
        Text(
            text = stringResource(R.string.outbox_unavailable_title),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.padding(4.dp))
        Text(text = message)
    }
}

@Composable
private fun PendingOperationCard(
    operation: PendingOperationEntity,
    onRemove: () -> Unit,
    onRetry: () -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { SimpleDateFormat("dd.MM.yyyy HH:mm", locale) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(operationTypeLabel(operation.type), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row {
                    if (operation.status == "failed" || operation.status == "permanent_failed") {
                        IconButton(onClick = onRetry) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.outbox_retry_operation))
                        }
                    }
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.outbox_remove_operation))
                    }
                }
            }
            Text(stringResource(R.string.outbox_status, operationStatusLabel(operation.status)))
            if (operation.type == OfflineQueueManager.TYPE_SEND) {
                sendSubject(operation.payload)?.let { subject ->
                    Text(stringResource(R.string.outbox_subject, subject))
                }
            }
            Text(stringResource(R.string.outbox_attempts, operation.attemptCount))
            Text(stringResource(R.string.outbox_created, formatter.format(Date(operation.createdAt))))
            if (operation.status == OfflineQueueManager.STATUS_UNKNOWN_OUTCOME) {
                HorizontalDivider()
                Text(
                    stringResource(R.string.outbox_unknown_outcome_hint),
                    style = MaterialTheme.typography.bodySmall
                )
                AssistChip(onClick = onRetry, label = { Text(stringResource(R.string.outbox_resend)) })
            }
            if (!operation.lastError.isNullOrBlank()) {
                HorizontalDivider()
                Text(operation.lastError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun QueueStatChip(label: String, count: Int) {
    AssistChip(
        onClick = {},
        enabled = false,
        label = { Text(stringResource(R.string.outbox_stat_chip, label, count)) }
    )
}

private fun sendSubject(payload: String): String? = runCatching {
    JSONObject(payload).optString("subject").takeIf { it.isNotBlank() }
}.getOrNull()

@Composable
private fun operationTypeLabel(type: String): String = when (type) {
    "send" -> stringResource(R.string.operation_type_send)
    "move" -> stringResource(R.string.operation_type_move)
    "delete" -> stringResource(R.string.operation_type_delete)
    "mark_read" -> stringResource(R.string.operation_type_mark_read)
    "toggle_star" -> stringResource(R.string.operation_type_toggle_star)
    else -> type
}

@Composable
private fun operationStatusLabel(status: String): String = when (status) {
    "pending" -> stringResource(R.string.operation_status_pending)
    "running", "in_flight" -> stringResource(R.string.operation_status_running)
    "submitting" -> stringResource(R.string.operation_status_submitting)
    "failed" -> stringResource(R.string.operation_status_failed)
    "unknown_outcome" -> stringResource(R.string.operation_status_unknown_outcome)
    "permanent_failed" -> stringResource(R.string.operation_status_permanent_failed)
    else -> status
}

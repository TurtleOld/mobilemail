package com.mobilemail.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.PushTransportMode
import com.mobilemail.data.sync.MailSyncWorkPolicy
import com.mobilemail.data.sync.MailSyncWorker
import com.mobilemail.notifications.PushCredentialsStore
import com.mobilemail.notifications.PushSubscriptionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PushAndSyncSection(
    preferencesManager: PreferencesManager,
    onShowMessage: suspend (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialsStore = remember(context) { PushCredentialsStore(context) }

    var realtimeEnabled by remember { mutableStateOf(true) }
    var pushMode by remember { mutableStateOf(PushTransportMode.POLLING_ONLY) }
    var syncIntervalMinutes by remember { mutableLongStateOf(MailSyncWorkPolicy.PERIODIC_INTERVAL_MINUTES) }
    var ntfyServerUrl by remember { mutableStateOf("") }
    var ntfyTopic by remember { mutableStateOf("") }
    var ntfyToken by remember { mutableStateOf("") }
    var unifiedPushEndpoint by remember { mutableStateOf("") }
    var fcmRelayUrl by remember { mutableStateOf("") }

    val savedMessage = stringResource(R.string.settings_push_saved)
    val invalidUrlMessage = stringResource(R.string.settings_push_invalid_url)
    val subscriptionFailedMessage = stringResource(R.string.settings_push_subscription_failed)

    LaunchedEffect(Unit) {
        realtimeEnabled = preferencesManager.isRealtimeSyncEnabled()
        pushMode = preferencesManager.getPushTransportMode()
        syncIntervalMinutes = preferencesManager.getSyncIntervalMinutes()
        ntfyServerUrl = preferencesManager.getNtfyServerUrl().orEmpty()
        ntfyTopic = preferencesManager.getNtfyTopic() ?: PushSubscriptionManager.generateHighEntropyTopic()
        ntfyToken = withContext(Dispatchers.IO) { credentialsStore.getNtfyToken().orEmpty() }
        unifiedPushEndpoint = preferencesManager.getUnifiedPushEndpoint().orEmpty()
        fcmRelayUrl = preferencesManager.getFcmRelayUrl() ?: preferencesManager.getServerUrl().orEmpty()
    }

    Text(
        text = stringResource(R.string.settings_push_section),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_realtime_sync_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.settings_realtime_sync_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = realtimeEnabled,
                    onCheckedChange = { enabled ->
                        realtimeEnabled = enabled
                        scope.launch { preferencesManager.setRealtimeSyncEnabled(enabled) }
                    }
                )
            }
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            PushModePickerRow(
                selected = pushMode,
                onChange = { mode ->
                    pushMode = mode
                    scope.launch {
                        preferencesManager.setPushTransportMode(mode)
                        if (mode == PushTransportMode.POLLING_ONLY) {
                            withContext(Dispatchers.IO) {
                                PushSubscriptionManager.unregisterBestEffort(context, preferencesManager)
                            }
                        }
                    }
                }
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            SyncIntervalPickerRow(
                selectedMinutes = syncIntervalMinutes,
                onChange = { minutes ->
                    syncIntervalMinutes = minutes
                    scope.launch {
                        preferencesManager.setSyncIntervalMinutes(minutes)
                        MailSyncWorker.schedulePeriodic(
                            context = context,
                            intervalMinutes = minutes,
                            updateExisting = true
                        )
                    }
                }
            )

            if (pushMode == PushTransportMode.FCM_RELAY) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = fcmRelayUrl,
                        onValueChange = { fcmRelayUrl = it },
                        label = { Text(stringResource(R.string.settings_fcm_relay_url_label)) },
                        placeholder = { Text(stringResource(R.string.settings_fcm_relay_url_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val validated = runCatching {
                                    OAuthOriginValidator.requireHttpsOrigin(
                                        fcmRelayUrl,
                                        "fcmRelayUrl"
                                    ).toString()
                                }.getOrNull()
                                if (validated == null) {
                                    onShowMessage(invalidUrlMessage)
                                    return@launch
                                }
                                preferencesManager.setFcmRelayUrl(validated)
                                val result = trySubscribeFcmRelay(context, preferencesManager, validated)
                                val message = result.fold(
                                    onSuccess = { savedMessage },
                                    onFailure = { error ->
                                        val detail = com.mobilemail.util.LogRedactor.redact(error.message).trim()
                                        if (detail.isNotEmpty()) "$subscriptionFailedMessage: $detail" else subscriptionFailedMessage
                                    }
                                )
                                onShowMessage(message)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.settings_fcm_relay_apply))
                    }
                }
            }

            if (pushMode == PushTransportMode.NTFY_DIRECT) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = ntfyServerUrl,
                        onValueChange = { ntfyServerUrl = it },
                        label = { Text(stringResource(R.string.settings_ntfy_server_label)) },
                        placeholder = { Text(stringResource(R.string.settings_ntfy_server_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ntfyTopic,
                        onValueChange = { ntfyTopic = it },
                        label = { Text(stringResource(R.string.settings_ntfy_topic_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = { ntfyTopic = PushSubscriptionManager.generateHighEntropyTopic() }
                    ) {
                        Text(stringResource(R.string.settings_ntfy_topic_regenerate))
                    }
                    OutlinedTextField(
                        value = ntfyToken,
                        onValueChange = { ntfyToken = it },
                        label = { Text(stringResource(R.string.settings_ntfy_token_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val topicToSave = ntfyTopic.trim()
                                    .ifEmpty { PushSubscriptionManager.generateHighEntropyTopic() }
                                val endpoint = runCatching {
                                    PushSubscriptionManager.buildNtfyEndpointUrl(ntfyServerUrl, topicToSave)
                                }.getOrNull()
                                if (endpoint == null) {
                                    onShowMessage(invalidUrlMessage)
                                    return@launch
                                }
                                ntfyTopic = topicToSave
                                preferencesManager.setNtfyServerUrl(ntfyServerUrl)
                                preferencesManager.setNtfyTopic(topicToSave)
                                withContext(Dispatchers.IO) {
                                    credentialsStore.saveNtfyToken(ntfyToken)
                                }
                                val subscribed = trySubscribe(context, preferencesManager, endpoint)
                                onShowMessage(if (subscribed) savedMessage else subscriptionFailedMessage)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.settings_push_save))
                    }
                }
            }

            if (pushMode == PushTransportMode.UNIFIED_PUSH) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = unifiedPushEndpoint,
                        onValueChange = { unifiedPushEndpoint = it },
                        label = { Text(stringResource(R.string.settings_unifiedpush_endpoint_label)) },
                        placeholder = { Text(stringResource(R.string.settings_unifiedpush_endpoint_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val validated = runCatching {
                                    OAuthOriginValidator.requireHttpsOrigin(
                                        unifiedPushEndpoint,
                                        "unifiedPushEndpoint"
                                    ).toString()
                                }.getOrNull()
                                if (validated == null) {
                                    onShowMessage(invalidUrlMessage)
                                    return@launch
                                }
                                preferencesManager.setUnifiedPushEndpoint(validated)
                                val subscribed = trySubscribe(context, preferencesManager, validated)
                                onShowMessage(if (subscribed) savedMessage else subscriptionFailedMessage)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.settings_push_save))
                    }
                }
            }
        }
    }
}

private suspend fun trySubscribeFcmRelay(
    context: android.content.Context,
    preferencesManager: PreferencesManager,
    relayBaseUrl: String
): Result<Unit> = withContext(Dispatchers.IO) {
    val session = preferencesManager.getSavedSession()
        ?: return@withContext Result.failure(IllegalStateException("Аккаунт не найден"))
    val previousId = preferencesManager.getJmapPushSubscriptionId()
    val previousChannelId = preferencesManager.getFcmChannelId()
    val client = runCatching {
        MailClientFactory.create(
            application = context.applicationContext,
            server = session.server,
            email = session.email,
            accountId = session.accountId
        )
    }.getOrElse { return@withContext Result.failure(it) }
    val accessToken = runCatching { client.getValidAccessToken() }
        .getOrElse { return@withContext Result.failure(it) }
    PushSubscriptionManager.registerFcmRelay(
        jmapApi = client,
        accountId = session.accountId,
        relayBaseUrl = relayBaseUrl,
        accessToken = accessToken,
        previousChannelId = previousChannelId,
        previousSubscriptionId = previousId,
        saveChannelId = { channelId -> preferencesManager.setFcmChannelId(channelId) },
        saveSubscriptionId = { newId -> preferencesManager.setJmapPushSubscriptionId(newId) }
    ).map { }
}

private suspend fun trySubscribe(
    context: android.content.Context,
    preferencesManager: PreferencesManager,
    endpointUrl: String
): Boolean = withContext(Dispatchers.IO) {
    val session = preferencesManager.getSavedSession() ?: return@withContext false
    val previousId = preferencesManager.getJmapPushSubscriptionId()
    val client = runCatching {
        MailClientFactory.create(
            application = context.applicationContext,
            server = session.server,
            email = session.email,
            accountId = session.accountId
        )
    }.getOrNull() ?: return@withContext false
    PushSubscriptionManager.register(
        jmapApi = client,
        accountId = session.accountId,
        endpointUrl = endpointUrl,
        previousSubscriptionId = previousId,
        saveSubscriptionId = { newId -> preferencesManager.setJmapPushSubscriptionId(newId) }
    ).isSuccess
}

@Composable
private fun PushModePickerRow(
    selected: PushTransportMode,
    onChange: (PushTransportMode) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_push_mode_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = selected.descriptionText(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = selected.labelText(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PushTransportMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.labelText()) },
                    onClick = {
                        onChange(mode)
                        expanded = false
                    },
                    trailingIcon = if (mode == selected) {
                        {
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun SyncIntervalPickerRow(
    selectedMinutes: Long,
    onChange: (Long) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_sync_interval_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = formatSyncInterval(selectedMinutes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MailSyncWorkPolicy.ALLOWED_INTERVAL_MINUTES.forEach { minutes ->
                DropdownMenuItem(
                    text = { Text(formatSyncInterval(minutes)) },
                    onClick = {
                        onChange(minutes)
                        expanded = false
                    },
                    trailingIcon = if (minutes == selectedMinutes) {
                        {
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun formatSyncInterval(minutes: Long): String {
    return if (minutes >= 60L && minutes % 60L == 0L) {
        stringResource(R.string.settings_sync_interval_hours, (minutes / 60L).toInt())
    } else {
        stringResource(R.string.settings_sync_interval_minutes, minutes.toInt())
    }
}

@Composable
private fun PushTransportMode.labelText(): String = when (this) {
    PushTransportMode.FCM_RELAY -> stringResource(R.string.settings_push_mode_fcm_relay)
    PushTransportMode.POLLING_ONLY -> stringResource(R.string.settings_push_mode_polling)
    PushTransportMode.UNIFIED_PUSH -> stringResource(R.string.settings_push_mode_unifiedpush)
    PushTransportMode.NTFY_DIRECT -> stringResource(R.string.settings_push_mode_ntfy)
}

@Composable
private fun PushTransportMode.descriptionText(): String = when (this) {
    PushTransportMode.FCM_RELAY -> stringResource(R.string.settings_push_mode_fcm_relay_desc)
    PushTransportMode.POLLING_ONLY -> stringResource(R.string.settings_push_mode_polling_desc)
    PushTransportMode.UNIFIED_PUSH -> stringResource(R.string.settings_push_mode_unifiedpush_desc)
    PushTransportMode.NTFY_DIRECT -> stringResource(R.string.settings_push_mode_ntfy_desc)
}

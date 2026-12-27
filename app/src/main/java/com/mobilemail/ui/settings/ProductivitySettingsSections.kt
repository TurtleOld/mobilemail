package com.mobilemail.ui.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.model.JmapQuota
import com.mobilemail.data.model.JmapVacationResponse
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.ThemeMode
import com.mobilemail.util.normalizeServerUrl
import java.util.Locale
import kotlinx.coroutines.launch

private val UNDO_SEND_OPTIONS_SECONDS = listOf(0L, 5L, 10L, 15L, 30L)
private const val BYTES_PER_KB = 1024.0
private const val BYTES_PER_MB = BYTES_PER_KB * 1024.0
private const val BYTES_PER_GB = BYTES_PER_MB * 1024.0

@Composable
internal fun AppearanceSection(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit
) {
    var themeMenuExpanded by remember { mutableStateOf(false) }

    Text(
        text = stringResource(R.string.settings_appearance),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { themeMenuExpanded = true }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_theme_mode),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = themeModeLabel(themeMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = themeMenuExpanded,
                    onDismissRequest = { themeMenuExpanded = false }
                ) {
                    ThemeMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(themeModeLabel(mode)) },
                            onClick = {
                                themeMenuExpanded = false
                                onThemeModeChange(mode)
                            }
                        )
                    }
                }
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_dynamic_color),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.settings_dynamic_color_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = dynamicColor,
                    onCheckedChange = onDynamicColorChange
                )
            }
        }
    }
}

@Composable
private fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
    ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
    ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
}

@Composable
internal fun UndoSendSection(
    delaySeconds: Long,
    onDelayChange: (Long) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { menuExpanded = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_undo_send_delay),
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = if (delaySeconds == 0L) {
                        stringResource(R.string.settings_undo_send_off)
                    } else {
                        stringResource(R.string.settings_undo_send_seconds, delaySeconds)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                UNDO_SEND_OPTIONS_SECONDS.forEach { seconds ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (seconds == 0L) {
                                    stringResource(R.string.settings_undo_send_off)
                                } else {
                                    stringResource(R.string.settings_undo_send_seconds, seconds)
                                }
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelayChange(seconds)
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun QuotaSection(
    server: String,
    email: String,
    preferencesManager: PreferencesManager
) {
    val context = LocalContext.current
    var quotas by remember { mutableStateOf<List<JmapQuota>?>(null) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(server, email) {
        isLoading = true
        quotas = loadQuotas(context.applicationContext, server, email, preferencesManager)
        isLoading = false
    }

    Text(
        text = stringResource(R.string.settings_quota_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                isLoading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.settings_quota_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                quotas.isNullOrEmpty() -> {
                    Text(
                        text = stringResource(R.string.settings_quota_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    quotas.orEmpty().forEach { quota ->
                        QuotaItemRow(quota)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuotaItemRow(quota: JmapQuota) {
    val limit = quota.hardLimit
    val usageText = if (quota.resourceType.equals("octets", ignoreCase = true)) {
        if (limit != null && limit > 0L) {
            "${formatBytes(quota.used)} / ${formatBytes(limit)}"
        } else {
            formatBytes(quota.used)
        }
    } else {
        if (limit != null && limit > 0L) "${quota.used} / $limit" else quota.used.toString()
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = quota.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = usageText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (limit != null && limit > 0L) {
            val fraction = (quota.used.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun VacationResponderSection(
    server: String,
    email: String,
    preferencesManager: PreferencesManager,
    onShowMessage: suspend (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedMessage = stringResource(R.string.settings_vacation_saved)
    val errorMessage = stringResource(R.string.settings_vacation_error)

    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var isSupported by remember { mutableStateOf(false) }
    var isEnabled by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf("") }
    var textBody by remember { mutableStateOf("") }
    var fromDate by remember { mutableStateOf("") }
    var toDate by remember { mutableStateOf("") }

    LaunchedEffect(server, email) {
        isLoading = true
        val loaded = loadVacationResponse(context.applicationContext, server, email, preferencesManager)
        if (loaded != null) {
            isSupported = true
            isEnabled = loaded.isEnabled
            subject = loaded.subject.orEmpty()
            textBody = loaded.textBody.orEmpty()
            fromDate = loaded.fromDate.orEmpty()
            toDate = loaded.toDate.orEmpty()
        } else {
            isSupported = false
        }
        isLoading = false
    }

    Text(
        text = stringResource(R.string.settings_vacation_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when {
                isLoading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.settings_vacation_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                !isSupported -> {
                    Text(
                        text = stringResource(R.string.settings_vacation_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.settings_vacation_enable),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { isEnabled = it }
                        )
                    }
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it },
                        label = { Text(stringResource(R.string.settings_vacation_subject)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = textBody,
                        onValueChange = { textBody = it },
                        label = { Text(stringResource(R.string.settings_vacation_body)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = fromDate,
                            onValueChange = { fromDate = it },
                            label = { Text(stringResource(R.string.settings_vacation_from), maxLines = 1) },
                            placeholder = { Text("2026-12-26T00:00:00Z") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = toDate,
                            onValueChange = { toDate = it },
                            label = { Text(stringResource(R.string.settings_vacation_to), maxLines = 1) },
                            placeholder = { Text("2027-01-05T00:00:00Z") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            isSaving = true
                            scope.launch {
                                val ok = saveVacationResponse(
                                    context = context.applicationContext,
                                    server = server,
                                    email = email,
                                    preferencesManager = preferencesManager,
                                    vacation = JmapVacationResponse(
                                        isEnabled = isEnabled,
                                        subject = subject.trim().takeIf { it.isNotEmpty() },
                                        textBody = textBody.trim().takeIf { it.isNotEmpty() },
                                        fromDate = fromDate.trim().takeIf { it.isNotEmpty() },
                                        toDate = toDate.trim().takeIf { it.isNotEmpty() }
                                    )
                                )
                                isSaving = false
                                onShowMessage(if (ok) savedMessage else errorMessage)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.common_save))
                    }
                }
            }
        }
    }
}

private suspend fun loadQuotas(
    context: Context,
    server: String,
    email: String,
    preferencesManager: PreferencesManager
): List<JmapQuota> = runCatching {
    val session = preferencesManager.getSavedSession() ?: return emptyList()
    if (session.server.normalizeServerUrl() != server.normalizeServerUrl() || session.email != email) {
        return emptyList()
    }
    MailClientFactory.create(context, server, email, session.accountId).getQuotas(session.accountId)
}.getOrDefault(emptyList())

private suspend fun loadVacationResponse(
    context: Context,
    server: String,
    email: String,
    preferencesManager: PreferencesManager
): JmapVacationResponse? = runCatching {
    val session = preferencesManager.getSavedSession() ?: return null
    if (session.server.normalizeServerUrl() != server.normalizeServerUrl() || session.email != email) {
        return null
    }
    MailClientFactory.create(context, server, email, session.accountId).getVacationResponse(session.accountId)
}.getOrNull()

private suspend fun saveVacationResponse(
    context: Context,
    server: String,
    email: String,
    preferencesManager: PreferencesManager,
    vacation: JmapVacationResponse
): Boolean = runCatching {
    val session = preferencesManager.getSavedSession() ?: return false
    if (session.server.normalizeServerUrl() != server.normalizeServerUrl() || session.email != email) {
        return false
    }
    MailClientFactory.create(context, server, email, session.accountId)
        .setVacationResponse(vacation, session.accountId)
}.getOrDefault(false)

internal fun formatBytes(bytes: Long): String = when {
    bytes >= BYTES_PER_GB -> String.format(Locale.US, "%.1f GB", bytes / BYTES_PER_GB)
    bytes >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB", bytes / BYTES_PER_MB)
    bytes >= BYTES_PER_KB -> String.format(Locale.US, "%.1f KB", bytes / BYTES_PER_KB)
    else -> "$bytes B"
}

package com.mobilemail.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.data.preferences.SwipeAction
import com.mobilemail.data.preferences.ThemeMode
import com.mobilemail.domain.model.UpdateCheckResult
import com.mobilemail.domain.model.UpdateDownloadState
import com.mobilemail.domain.model.UpdateInstallState
import com.mobilemail.domain.model.UpdateReleaseManifest
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.mobilemail.R
import com.mobilemail.ui.common.isExpandedWindowWidth
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mobilemail.BuildConfig
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.domain.model.Identity
import com.mobilemail.domain.model.displayLabel
import com.mobilemail.domain.model.toDomain
import com.mobilemail.util.normalizeServerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    server: String,
    email: String,
    preferencesManager: PreferencesManager,
    onBack: () -> Unit,
    onPinSetupClick: () -> Unit = {},
    updateCheckCoordinator: UpdateCheckCoordinator? = null,
    updateDownloadCoordinator: UpdateDownloadCoordinator? = null,
    updateInstallCoordinator: UpdateInstallCoordinator? = null
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val isExpandedLayout = isExpandedWindowWidth()
    val signatureSavedMessage = stringResource(R.string.settings_signature_saved)
    val context = LocalContext.current
    var signature by remember { mutableStateOf("") }
    var signatureIdentityId by remember { mutableStateOf<String?>(null) }
    var identities by remember { mutableStateOf(emptyList<Identity>()) }
    var blockRemoteContent by remember { mutableStateOf(true) }
    var notificationPrivacyMode by remember { mutableStateOf(NotificationPrivacyMode.SHOW_DETAILS) }
    var clearCacheOnLogout by remember { mutableStateOf(true) }
    var collapseThreads by remember { mutableStateOf(true) }
    var swipeRightAction by remember { mutableStateOf(SwipeAction.ARCHIVE) }
    var swipeLeftAction  by remember { mutableStateOf(SwipeAction.DELETE) }
    var themeMode by remember { mutableStateOf(ThemeMode.SYSTEM) }
    var dynamicColor by remember { mutableStateOf(true) }
    var undoSendDelaySeconds by remember { mutableStateOf(PreferencesManager.DEFAULT_UNDO_SEND_DELAY_SECONDS) }

    LaunchedEffect(server, email) {
        blockRemoteContent = preferencesManager.isBlockRemoteContentEnabled()
        notificationPrivacyMode = preferencesManager.getNotificationPrivacyMode()
        clearCacheOnLogout = preferencesManager.isClearCacheOnLogoutEnabled()
        collapseThreads = preferencesManager.isCollapseThreadsEnabled()
        themeMode = preferencesManager.getThemeMode()
        dynamicColor = preferencesManager.isDynamicColorEnabled()
        undoSendDelaySeconds = preferencesManager.getUndoSendDelaySeconds()
        preferencesManager.swipeRightAction.collect { swipeRightAction = it }
    }
    LaunchedEffect(server, email) {
        identities = loadIdentities(context.applicationContext, server, email, preferencesManager)
    }
    LaunchedEffect(server, email, signatureIdentityId) {
        signature = preferencesManager.getSignature(server, email, signatureIdentityId).orEmpty()
    }
    LaunchedEffect(Unit) {
        preferencesManager.swipeLeftAction.collect { swipeLeftAction = it }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isExpandedLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(0.9f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AppearanceSection(
                            themeMode = themeMode,
                            onThemeModeChange = { mode ->
                                themeMode = mode
                                scope.launch { preferencesManager.setThemeMode(mode) }
                            },
                            dynamicColor = dynamicColor,
                            onDynamicColorChange = { enabled ->
                                dynamicColor = enabled
                                scope.launch { preferencesManager.setDynamicColor(enabled) }
                            }
                        )
                        SecuritySection(onPinSetupClick = onPinSetupClick)
                        PrivacySection(
                            blockRemoteContent = blockRemoteContent,
                            onBlockRemoteContentChange = { enabled ->
                                blockRemoteContent = enabled
                                scope.launch { preferencesManager.setBlockRemoteContent(enabled) }
                            },
                            notificationPrivacyMode = notificationPrivacyMode,
                            onNotificationPrivacyModeChange = { mode ->
                                notificationPrivacyMode = mode
                                scope.launch { preferencesManager.setNotificationPrivacyMode(mode) }
                            },
                            clearCacheOnLogout = clearCacheOnLogout,
                            onClearCacheOnLogoutChange = { enabled ->
                                clearCacheOnLogout = enabled
                                scope.launch { preferencesManager.setClearCacheOnLogout(enabled) }
                            }
                        )
                        MailSection(
                            collapseThreads = collapseThreads,
                            onCollapseThreadsChange = { enabled ->
                                collapseThreads = enabled
                                scope.launch { preferencesManager.setCollapseThreads(enabled) }
                            }
                        )
                        UndoSendSection(
                            delaySeconds = undoSendDelaySeconds,
                            onDelayChange = { seconds ->
                                undoSendDelaySeconds = seconds
                                scope.launch { preferencesManager.setUndoSendDelaySeconds(seconds) }
                            }
                        )
                        PushAndSyncSection(
                            preferencesManager = preferencesManager,
                            onShowMessage = { snackbarHostState.showSnackbar(it) }
                        )
                        GesturesSection(
                            swipeRightAction = swipeRightAction,
                            swipeLeftAction = swipeLeftAction,
                            onSwipeRightChange = { action ->
                                swipeRightAction = action
                                scope.launch { preferencesManager.setSwipeRightAction(action) }
                            },
                            onSwipeLeftChange = { action ->
                                swipeLeftAction = action
                                scope.launch { preferencesManager.setSwipeLeftAction(action) }
                            }
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1.1f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SignatureSection(
                            signature = signature,
                            onSignatureChange = { signature = it },
                            identities = identities,
                            selectedIdentityId = signatureIdentityId,
                            onIdentitySelected = { signatureIdentityId = it },
                            onSave = {
                                scope.launch {
                                    preferencesManager.saveSignature(
                                        server,
                                        email,
                                        signature,
                                        signatureIdentityId
                                    )
                                    snackbarHostState.showSnackbar(signatureSavedMessage)
                                }
                            }
                        )
                        VacationResponderSection(
                            server = server,
                            email = email,
                            preferencesManager = preferencesManager,
                            onShowMessage = { snackbarHostState.showSnackbar(it) }
                        )
                        QuotaSection(
                            server = server,
                            email = email,
                            preferencesManager = preferencesManager
                        )
                    }
                }
            } else {
                AppearanceSection(
                    themeMode = themeMode,
                    onThemeModeChange = { mode ->
                        themeMode = mode
                        scope.launch { preferencesManager.setThemeMode(mode) }
                    },
                    dynamicColor = dynamicColor,
                    onDynamicColorChange = { enabled ->
                        dynamicColor = enabled
                        scope.launch { preferencesManager.setDynamicColor(enabled) }
                    }
                )
                SecuritySection(onPinSetupClick = onPinSetupClick)
                PrivacySection(
                    blockRemoteContent = blockRemoteContent,
                    onBlockRemoteContentChange = { enabled ->
                        blockRemoteContent = enabled
                        scope.launch { preferencesManager.setBlockRemoteContent(enabled) }
                    },
                    notificationPrivacyMode = notificationPrivacyMode,
                    onNotificationPrivacyModeChange = { mode ->
                        notificationPrivacyMode = mode
                        scope.launch { preferencesManager.setNotificationPrivacyMode(mode) }
                    },
                    clearCacheOnLogout = clearCacheOnLogout,
                    onClearCacheOnLogoutChange = { enabled ->
                        clearCacheOnLogout = enabled
                        scope.launch { preferencesManager.setClearCacheOnLogout(enabled) }
                    }
                )
                MailSection(
                    collapseThreads = collapseThreads,
                    onCollapseThreadsChange = { enabled ->
                        collapseThreads = enabled
                        scope.launch { preferencesManager.setCollapseThreads(enabled) }
                    }
                )
                UndoSendSection(
                    delaySeconds = undoSendDelaySeconds,
                    onDelayChange = { seconds ->
                        undoSendDelaySeconds = seconds
                        scope.launch { preferencesManager.setUndoSendDelaySeconds(seconds) }
                    }
                )
                PushAndSyncSection(
                    preferencesManager = preferencesManager,
                    onShowMessage = { snackbarHostState.showSnackbar(it) }
                )
                GesturesSection(
                    swipeRightAction = swipeRightAction,
                    swipeLeftAction = swipeLeftAction,
                    onSwipeRightChange = { action ->
                        swipeRightAction = action
                        scope.launch { preferencesManager.setSwipeRightAction(action) }
                    },
                    onSwipeLeftChange = { action ->
                        swipeLeftAction = action
                        scope.launch { preferencesManager.setSwipeLeftAction(action) }
                    }
                )
                SignatureSection(
                    signature = signature,
                    onSignatureChange = { signature = it },
                    identities = identities,
                    selectedIdentityId = signatureIdentityId,
                    onIdentitySelected = { signatureIdentityId = it },
                    onSave = {
                        scope.launch {
                            preferencesManager.saveSignature(
                                server,
                                email,
                                signature,
                                signatureIdentityId
                            )
                            snackbarHostState.showSnackbar(signatureSavedMessage)
                        }
                    }
                )
                VacationResponderSection(
                    server = server,
                    email = email,
                    preferencesManager = preferencesManager,
                    onShowMessage = { snackbarHostState.showSnackbar(it) }
                )
                QuotaSection(
                    server = server,
                    email = email,
                    preferencesManager = preferencesManager
                )
            }
            UpdateSection(updateCheckCoordinator, updateDownloadCoordinator, updateInstallCoordinator)
            Spacer(modifier = Modifier.height(4.dp))
            AppVersionFooter()
        }
    }
}

@Composable
private fun UpdateSection(
    checkCoordinator: UpdateCheckCoordinator?,
    downloadCoordinator: UpdateDownloadCoordinator?,
    installCoordinator: UpdateInstallCoordinator?
) {
    if (checkCoordinator == null) return
    val scope = rememberCoroutineScope()
    val checkState by checkCoordinator.state.collectAsState()
    val downloadState by (downloadCoordinator?.state?.collectAsState() ?: remember { mutableStateOf(UpdateDownloadState.Idle) })
    val installState by (
        installCoordinator?.state?.collectAsState()
            ?: remember { mutableStateOf<UpdateInstallState>(UpdateInstallState.Idle) }
        )
    val isOfferDismissed by (installCoordinator?.isOfferDismissed?.collectAsState() ?: remember { mutableStateOf(false) })

    Text(
        text = stringResource(R.string.settings_updates),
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
            when (val install = installState) {
                is UpdateInstallState.Installed -> {
                    Text(
                        text = stringResource(R.string.settings_install_installed, install.manifest.versionName),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                is UpdateInstallState.AwaitingPermission -> {
                    InstallWaiting(stringResource(R.string.settings_install_permission))
                }
                is UpdateInstallState.AwaitingConfirmation -> {
                    InstallWaiting(stringResource(R.string.settings_install_awaiting))
                }
                is UpdateInstallState.Ready -> {
                    InstallOffer(
                        manifest = install.manifest,
                        dismissed = isOfferDismissed,
                        onInstall = { installCoordinator?.install(scope) },
                        onLater = { installCoordinator?.dismissOffer() }
                    )
                }
                is UpdateInstallState.Cancelled -> {
                    InstallResult(
                        stringResource(R.string.settings_install_cancelled),
                        stringResource(R.string.settings_install_confirm)
                    ) { installCoordinator?.install(scope) }
                }
                is UpdateInstallState.Failed -> {
                    InstallResult(
                        install.error.getUserMessage(),
                        stringResource(R.string.settings_install_retry)
                    ) { installCoordinator?.install(scope) }
                }
                is UpdateInstallState.Expired -> {
                    InstallResult(
                        stringResource(R.string.settings_install_expired),
                        stringResource(R.string.settings_check_updates)
                    ) {
                        scope.launch { checkCoordinator.checkForUpdate(BuildConfig.VERSION_CODE) }
                    }
                }
                UpdateInstallState.Idle -> {
                    if (installCoordinator == null || downloadCoordinator == null || downloadState is UpdateDownloadState.Idle) {
                        UpdateCheckSection(checkState, checkCoordinator, downloadCoordinator, scope)
                    } else {
                        UpdateDownloadSection(downloadState, checkState, downloadCoordinator, checkCoordinator, scope)
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallOffer(
    manifest: UpdateReleaseManifest,
    dismissed: Boolean,
    onInstall: () -> Unit,
    onLater: () -> Unit
) {
    Text(
        text = stringResource(R.string.settings_install_ready, manifest.versionName),
        style = MaterialTheme.typography.bodyMedium
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(onClick = onInstall) {
            Text(stringResource(R.string.settings_install_confirm))
        }
        if (!dismissed) {
            TextButton(onClick = onLater) {
                Text(stringResource(R.string.common_later))
            }
        }
    }
}

@Composable
private fun InstallWaiting(message: String) {
    Text(text = message, style = MaterialTheme.typography.bodyMedium)
    CircularProgressIndicator(modifier = Modifier.size(20.dp))
}

@Composable
private fun InstallResult(message: String, action: String, onClick: () -> Unit) {
    Text(text = message, style = MaterialTheme.typography.bodyMedium)
    Button(onClick = onClick) {
        Text(action)
    }
}

@Composable
private fun UpdateCheckSection(
    state: UpdateCheckResult,
    checkCoordinator: UpdateCheckCoordinator,
    downloadCoordinator: UpdateDownloadCoordinator?,
    scope: CoroutineScope
) {
    Text(text = updateStatusText(state), style = MaterialTheme.typography.bodyMedium)
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state is UpdateCheckResult.UpdateAvailable && downloadCoordinator != null) {
            Button(onClick = { downloadCoordinator.startDownload(scope, state.manifest) }) {
                Text(stringResource(R.string.common_update))
            }
        } else {
            Button(
                onClick = { scope.launch { checkCoordinator.checkForUpdate(BuildConfig.VERSION_CODE) } },
                enabled = state != UpdateCheckResult.Checking
            ) {
                Text(stringResource(R.string.settings_check_updates))
            }
        }
        if (state == UpdateCheckResult.Checking) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun UpdateDownloadSection(
    state: UpdateDownloadState,
    checkState: UpdateCheckResult,
    downloadCoordinator: UpdateDownloadCoordinator,
    checkCoordinator: UpdateCheckCoordinator,
    scope: CoroutineScope
) {
    Text(text = updateDownloadStatusText(state), style = MaterialTheme.typography.bodyMedium)

    when (state) {
        is UpdateDownloadState.Downloading -> {
            DownloadProgressIndicator(state.progress.bytesDownloaded, state.progress.totalBytes)
            TextButton(onClick = { downloadCoordinator.cancelDownload(scope) }) {
                Text(stringResource(R.string.settings_update_cancel))
            }
        }
        UpdateDownloadState.Requesting, UpdateDownloadState.WaitingForNetwork, UpdateDownloadState.Verifying -> {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                TextButton(onClick = { downloadCoordinator.cancelDownload(scope) }) {
                    Text(stringResource(R.string.settings_update_cancel))
                }
            }
        }
        is UpdateDownloadState.Failed -> {
            Button(onClick = { downloadCoordinator.retryDownload(scope) }) {
                Text(stringResource(R.string.settings_update_retry))
            }
        }
        is UpdateDownloadState.Expired -> {
            Button(onClick = { scope.launch { checkCoordinator.checkForUpdate(BuildConfig.VERSION_CODE) } }) {
                Text(stringResource(R.string.settings_check_updates))
            }
        }
        is UpdateDownloadState.Ready -> Unit
        UpdateDownloadState.Cancelled -> {
            val freshManifest = (checkState as? UpdateCheckResult.UpdateAvailable)?.manifest
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = { downloadCoordinator.retryDownload(scope, freshManifest) }) {
                    Text(stringResource(R.string.settings_download_again))
                }
                TextButton(onClick = {
                    downloadCoordinator.resetCancelled()
                    scope.launch { checkCoordinator.checkForUpdate(BuildConfig.VERSION_CODE) }
                }) {
                    Text(stringResource(R.string.settings_check_again))
                }
            }
        }
        UpdateDownloadState.Idle -> Unit
    }
}

@Composable
private fun DownloadProgressIndicator(bytesDownloaded: Long, totalBytes: Long?) {
    if (totalBytes != null) {
        val progress = (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth()
        )
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun updateStatusText(state: UpdateCheckResult): String = when (state) {
    UpdateCheckResult.Idle -> stringResource(R.string.settings_check_idle)
    UpdateCheckResult.Checking -> stringResource(R.string.settings_check_checking)
    is UpdateCheckResult.UpdateAvailable -> {
        val sizeMb = state.apkSizeBytes / (1024.0 * 1024.0)
        stringResource(R.string.settings_check_available, state.versionName, sizeMb)
    }
    UpdateCheckResult.UpToDate -> stringResource(R.string.settings_check_up_to_date)
    UpdateCheckResult.ReleaseNotReady -> stringResource(R.string.settings_check_not_ready)
    is UpdateCheckResult.Failed -> state.error.getUserMessage()
}

@Composable
private fun updateDownloadStatusText(state: UpdateDownloadState): String = when (state) {
    UpdateDownloadState.Idle -> ""
    UpdateDownloadState.Requesting -> stringResource(R.string.settings_download_requesting)
    is UpdateDownloadState.Downloading -> downloadProgressText(
        state.progress.bytesDownloaded,
        state.progress.totalBytes
    )
    UpdateDownloadState.WaitingForNetwork -> stringResource(R.string.settings_download_waiting_network)
    UpdateDownloadState.Verifying -> stringResource(R.string.settings_download_verifying)
    is UpdateDownloadState.Ready -> stringResource(R.string.settings_install_ready, state.manifest.versionName)
    UpdateDownloadState.Cancelled -> stringResource(R.string.settings_download_cancelled)
    is UpdateDownloadState.Expired -> stringResource(R.string.settings_download_expired)
    is UpdateDownloadState.Failed -> state.error.getUserMessage()
}

@Composable
private fun downloadProgressText(bytesDownloaded: Long, totalBytes: Long?): String {
    val downloadedMb = bytesDownloaded / (1024.0 * 1024.0)
    return if (totalBytes != null) {
        val totalMb = totalBytes / (1024.0 * 1024.0)
        val percent = (bytesDownloaded * 100L / totalBytes).coerceIn(0, 100)
        stringResource(
            R.string.settings_download_progress_total,
            percent,
            downloadedMb,
            totalMb
        )
    } else {
        stringResource(R.string.settings_download_progress, downloadedMb)
    }
}

@Composable
private fun AppVersionFooter() {
    Text(
        text = stringResource(
            R.string.settings_version_footer,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        ),
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun PrivacySection(
    blockRemoteContent: Boolean,
    onBlockRemoteContentChange: (Boolean) -> Unit,
    notificationPrivacyMode: NotificationPrivacyMode,
    onNotificationPrivacyModeChange: (NotificationPrivacyMode) -> Unit,
    clearCacheOnLogout: Boolean,
    onClearCacheOnLogoutChange: (Boolean) -> Unit,
) {
    Text(
        text = stringResource(R.string.settings_privacy),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            PrivacyToggleRow(
                title = stringResource(R.string.settings_block_remote_title),
                subtitle = stringResource(R.string.settings_block_remote_subtitle),
                checked = blockRemoteContent,
                onCheckedChange = onBlockRemoteContentChange
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            NotificationPrivacyPickerRow(
                selected = notificationPrivacyMode,
                onChange = onNotificationPrivacyModeChange
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            PrivacyToggleRow(
                title = stringResource(R.string.settings_clear_cache_title),
                subtitle = stringResource(R.string.settings_clear_cache_subtitle),
                checked = clearCacheOnLogout,
                onCheckedChange = onClearCacheOnLogoutChange
            )
        }
    }
}

@Composable
private fun NotificationPrivacyPickerRow(
    selected: NotificationPrivacyMode,
    onChange: (NotificationPrivacyMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_notifications_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = selected.descriptionText(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = selected.labelText(),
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
            NotificationPrivacyMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.labelText()) },
                    onClick = {
                        onChange(mode)
                        expanded = false
                    },
                    trailingIcon = if (mode == selected) {
                        { Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun PrivacyToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SecuritySection(
    onPinSetupClick: () -> Unit
) {
    Text(
        text = stringResource(R.string.settings_security),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPinSetupClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.settings_pin_setup_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.settings_pin_setup_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MailSection(
    collapseThreads: Boolean,
    onCollapseThreadsChange: (Boolean) -> Unit,
) {
    Text(
        text = stringResource(R.string.settings_mail_section),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            PrivacyToggleRow(
                title = stringResource(R.string.settings_collapse_threads_title),
                subtitle = stringResource(R.string.settings_collapse_threads_subtitle),
                checked = collapseThreads,
                onCheckedChange = onCollapseThreadsChange
            )
        }
    }
}

@Composable
private fun GesturesSection(
    swipeRightAction: SwipeAction,
    swipeLeftAction: SwipeAction,
    onSwipeRightChange: (SwipeAction) -> Unit,
    onSwipeLeftChange: (SwipeAction) -> Unit,
) {
    Text(
        text = stringResource(R.string.settings_gestures),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            SwipeActionPickerRow(
                label = stringResource(R.string.settings_swipe_right),
                selected = swipeRightAction,
                onChange = onSwipeRightChange,
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            SwipeActionPickerRow(
                label = stringResource(R.string.settings_swipe_left),
                selected = swipeLeftAction,
                onChange = onSwipeLeftChange,
            )
        }
    }
}

@Composable
private fun SwipeActionPickerRow(
    label: String,
    selected: SwipeAction,
    onChange: (SwipeAction) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = selected.labelText(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SwipeAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.labelText()) },
                    onClick = {
                        onChange(action)
                        expanded = false
                    },
                    trailingIcon = if (action == selected) {
                        { Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null
                )
            }
        }
    }
}

private suspend fun loadIdentities(
    context: android.content.Context,
    server: String,
    email: String,
    preferencesManager: PreferencesManager
): List<Identity> {
    val session = preferencesManager.getSavedSession()
        ?.takeIf { it.email.equals(email, ignoreCase = true) && it.server == server.normalizeServerUrl() }
        ?: return emptyList()
    return runCatching {
        MailClientFactory.create(context, server, email, session.accountId)
            .getIdentities(session.accountId)
            .map { it.toDomain() }
    }.getOrDefault(emptyList())
}

@Composable
private fun SignatureSection(
    signature: String,
    onSignatureChange: (String) -> Unit,
    onSave: () -> Unit,
    identities: List<Identity> = emptyList(),
    selectedIdentityId: String? = null,
    onIdentitySelected: (String?) -> Unit = {},
) {
    Text(
        text = stringResource(R.string.settings_signature),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium
    )
    if (identities.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        val accountLabel = stringResource(R.string.settings_signature_account_default)
        val selectedLabel = identities.firstOrNull { it.id == selectedIdentityId }?.displayLabel()
            ?: accountLabel
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_signature_identity),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(accountLabel) },
                    onClick = {
                        onIdentitySelected(null)
                        expanded = false
                    },
                )
                identities.forEach { identity ->
                    DropdownMenuItem(
                        text = { Text(identity.displayLabel()) },
                        onClick = {
                            onIdentitySelected(identity.id)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
    OutlinedTextField(
        value = signature,
        onValueChange = onSignatureChange,
        label = { Text(stringResource(R.string.settings_signature_label)) },
        placeholder = { Text(stringResource(R.string.settings_signature_placeholder)) },
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp),
        maxLines = 6
    )
    Spacer(modifier = Modifier.height(4.dp))
    androidx.compose.material3.Button(onClick = onSave) {
        Text(stringResource(R.string.common_save))
    }
}

@Composable
private fun NotificationPrivacyMode.labelText(): String = when (this) {
    NotificationPrivacyMode.SHOW_DETAILS -> stringResource(R.string.settings_privacy_show_details)
    NotificationPrivacyMode.PRIVATE_CONTENT -> stringResource(R.string.settings_privacy_private_content)
    NotificationPrivacyMode.HIDE_ON_LOCK_SCREEN -> stringResource(R.string.settings_privacy_hide_on_lock_screen)
    NotificationPrivacyMode.DISABLED -> stringResource(R.string.settings_privacy_disabled)
}

@Composable
private fun NotificationPrivacyMode.descriptionText(): String = when (this) {
    NotificationPrivacyMode.SHOW_DETAILS -> stringResource(R.string.settings_privacy_show_details_desc)
    NotificationPrivacyMode.PRIVATE_CONTENT -> stringResource(R.string.settings_privacy_private_content_desc)
    NotificationPrivacyMode.HIDE_ON_LOCK_SCREEN -> stringResource(R.string.settings_privacy_hide_on_lock_screen_desc)
    NotificationPrivacyMode.DISABLED -> stringResource(R.string.settings_privacy_disabled_desc)
}

@Composable
private fun SwipeAction.labelText(): String = when (this) {
    SwipeAction.ARCHIVE -> stringResource(R.string.settings_swipe_archive)
    SwipeAction.DELETE -> stringResource(R.string.settings_swipe_delete)
    SwipeAction.MARK_READ -> stringResource(R.string.settings_swipe_mark_read)
    SwipeAction.NONE -> stringResource(R.string.settings_swipe_none)
}

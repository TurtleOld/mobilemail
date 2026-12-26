package com.mobilemail.ui.login

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.mobilemail.ui.common.isExpandedWindowWidth
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.R
import com.mobilemail.data.oauth.OAuthFlow
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import kotlinx.coroutines.delay

@Composable
fun LoginScreen(
    viewModel: LoginViewModel,
    onLoginSuccess: (String, String, String, String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()
    val isExpandedLayout = isExpandedWindowWidth()
    var hasOpenedAuthPage by remember { mutableStateOf(false) }
    var showAdvancedOptions by remember { mutableStateOf(false) }
    val pendingCallbackUri by OAuthCallbackStore.pendingCallbackUri.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val verificationUri = uiState.oauthVerificationUriComplete ?: uiState.oauthVerificationUri
    val serverDescription = stringResource(R.string.login_server_description)

    DisposableEffect(context) {
        onDispose {
            OAuthBrowserSession.onLoginDisposed(
                isChangingConfigurations = context.findActivity()?.isChangingConfigurations == true
            )
        }
    }

    // Remaining seconds until device-code expires; null when no code is active.
    var remainingSeconds by remember(uiState.oauthExpiresAt) {
        mutableStateOf(uiState.oauthExpiresAt?.let { ((it - System.currentTimeMillis()) / 1000).coerceAtLeast(0) })
    }
    LaunchedEffect(uiState.oauthExpiresAt) {
        val expiresAt = uiState.oauthExpiresAt ?: return@LaunchedEffect
        while (true) {
            val remaining = ((expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            remainingSeconds = remaining
            if (remaining <= 0L) break
            delay(1_000)
        }
    }
    val isCodeExpired = remainingSeconds != null && remainingSeconds!! <= 0L

    LaunchedEffect(uiState.loggedInSession) {
        uiState.loggedInSession?.let { session ->
            onLoginSuccess(
                session.server,
                session.email,
                "",
                session.accountId
            )
        }
    }

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    LaunchedEffect(pendingCallbackUri) {
        if (pendingCallbackUri != null) {
            val uri = OAuthCallbackStore.consume() ?: return@LaunchedEffect
            viewModel.handleAuthorizationCallback(uri)
        }
    }

    LaunchedEffect(uiState.oauthAuthorizationUrl) {
        val authUrl = uiState.oauthAuthorizationUrl ?: return@LaunchedEffect
        val result = openAuthorizationPage(context, authUrl)
        if (result.opened) {
            OAuthBrowserSession.markActive()
            viewModel.clearOAuthAuthorizationUrl()
        } else {
            viewModel.onAuthorizationPageOpenFailed(result.errorMessage)
        }
    }

    LaunchedEffect(verificationUri, uiState.oauthUserCode) {
        if (!verificationUri.isNullOrBlank() && uiState.oauthUserCode != null && !hasOpenedAuthPage) {
            val result = openAuthorizationPage(context, verificationUri)
            if (result.opened) {
                OAuthBrowserSession.markActive()
                hasOpenedAuthPage = true
            } else {
                viewModel.onAuthorizationPageOpenFailed(result.errorMessage)
            }
        }
        if (uiState.oauthUserCode == null) {
            hasOpenedAuthPage = false
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = if (isExpandedLayout) 32.dp else 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    Text(
                        text = stringResource(R.string.login_title),
                        style = MaterialTheme.typography.headlineLarge
                    )

                    OutlinedTextField(
                        value = uiState.server,
                        onValueChange = viewModel::updateServer,
                        label = { Text(stringResource(R.string.server_hint)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = serverDescription },
                        singleLine = true,
                        placeholder = { Text("https://mail.example.com") }
                    )

                    TextButton(
                        onClick = { showAdvancedOptions = !showAdvancedOptions },
                        modifier = Modifier.align(Alignment.Start)
                    ) {
                        Text(
                            stringResource(
                                if (showAdvancedOptions) {
                                    R.string.login_advanced_options_hide
                                } else {
                                    R.string.login_advanced_options_show
                                }
                            )
                        )
                    }

                    if (showAdvancedOptions) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.customClientId,
                                onValueChange = viewModel::updateCustomClientId,
                                label = { Text(stringResource(R.string.login_client_id_label)) },
                                placeholder = { Text(stringResource(R.string.login_client_id_placeholder)) },
                                supportingText = { Text(stringResource(R.string.login_client_id_supporting)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            Text(
                                text = stringResource(R.string.login_flow_label),
                                style = MaterialTheme.typography.labelMedium
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = uiState.selectedOAuthFlow == null,
                                    onClick = { viewModel.selectOAuthFlow(null) },
                                    label = { Text(stringResource(R.string.login_flow_auto)) }
                                )
                                FilterChip(
                                    selected = uiState.selectedOAuthFlow == OAuthFlow.AUTHORIZATION_CODE_PKCE,
                                    onClick = { viewModel.selectOAuthFlow(OAuthFlow.AUTHORIZATION_CODE_PKCE) },
                                    label = { Text(stringResource(R.string.login_flow_pkce)) }
                                )
                                FilterChip(
                                    selected = uiState.selectedOAuthFlow == OAuthFlow.DEVICE_CODE,
                                    onClick = { viewModel.selectOAuthFlow(OAuthFlow.DEVICE_CODE) },
                                    label = { Text(stringResource(R.string.login_flow_device)) }
                                )
                            }
                        }
                    }

                    if (uiState.isWaitingForBrowserCallback) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                    Text(
                                        text = stringResource(R.string.login_waiting_browser),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                TextButton(
                                    onClick = { viewModel.cancelOAuthLogin() },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(R.string.login_cancel))
                                }
                            }
                        }
                    }

                    val oauthUserCode = uiState.oauthUserCode
                    if (oauthUserCode != null) {
                        val codeDescription = stringResource(R.string.login_code_description, oauthUserCode)
                        val cardColor = if (isCodeExpired)
                            MaterialTheme.colorScheme.errorContainer
                        else
                            MaterialTheme.colorScheme.primaryContainer
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = cardColor)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (isCodeExpired) {
                                    Text(
                                        text = stringResource(R.string.login_code_expired_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = stringResource(R.string.login_code_expired_message),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Button(
                                        onClick = {
                                            viewModel.cancelOAuthLogin()
                                            hasOpenedAuthPage = false
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error
                                        )
                                    ) {
                                        Text(stringResource(R.string.login_restart))
                                    }
                                } else {
                                    Text(
                                        text = stringResource(R.string.login_code_label),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    Text(
                                        text = oauthUserCode,
                                        style = MaterialTheme.typography.headlineMedium,
                                        modifier = Modifier.semantics {
                                            contentDescription = codeDescription
                                        }
                                    )
                                    remainingSeconds?.let { secs ->
                                        val mins = secs / 60
                                        val s = secs % 60
                                        Text(
                                            text = stringResource(R.string.login_code_countdown, mins, s),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (secs <= 30)
                                                MaterialTheme.colorScheme.error
                                            else
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    if (verificationUri != null) {
                                        Button(
                                            onClick = {
                                                val result = openAuthorizationPage(context, verificationUri)
                                                if (result.opened) {
                                                    OAuthBrowserSession.markActive()
                                                    hasOpenedAuthPage = true
                                                } else {
                                                    viewModel.onAuthorizationPageOpenFailed(result.errorMessage)
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(stringResource(R.string.login_open_auth_page))
                                        }
                                    }
                                    TextButton(
                                        onClick = { viewModel.cancelOAuthLogin() },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(stringResource(R.string.login_cancel))
                                    }
                                }
                            }
                        }
                    }

                    Button(
                        onClick = { viewModel.startOAuthLogin { } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                        enabled = !uiState.isLoading && !uiState.isWaitingForBrowserCallback && (uiState.oauthUserCode == null)
                    ) {
                        if (uiState.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(stringResource(R.string.login_oauth_button))
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

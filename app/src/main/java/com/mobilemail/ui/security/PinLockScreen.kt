package com.mobilemail.ui.security

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.mobilemail.R
import com.mobilemail.ui.common.isExpandedWindowWidth
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.mobilemail.data.security.PinManager

private fun Context.findActivity(): FragmentActivity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is FragmentActivity) return context
        context = context.baseContext
    }
    return null
}

@Composable
fun PinLockScreen(
    viewModel: PinLockViewModel,
    onUnlocked: () -> Unit,
    onLogout: (forceFullWipe: Boolean) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val isExpandedLayout = isExpandedWindowWidth()
    val enteredDigitsDescription = stringResource(
        R.string.pin_lock_entered_digits,
        uiState.pin.length,
        PinManager.PIN_LENGTH
    )
    val biometricTitle = stringResource(R.string.pin_lock_biometric_title)
    val biometricSubtitle = stringResource(R.string.pin_lock_biometric_subtitle)
    val biometricNegative = stringResource(R.string.pin_lock_biometric_negative)
    val biometricDescription = stringResource(R.string.pin_lock_biometric)
    val deleteDigitDescription = stringResource(R.string.pin_lock_delete_digit)

    // Prevent dismissing the lock screen with the system Back button to avoid exposing mail content.
    BackHandler(enabled = true) { }

    LaunchedEffect(uiState.isUnlocked) {
        if (uiState.isUnlocked) {
            onUnlocked()
        }
    }

    LaunchedEffect(uiState.shouldLogout) {
        if (uiState.shouldLogout) {
            onLogout(uiState.isMaxAttemptsExceeded)
        }
    }

    LaunchedEffect(uiState.showBiometricPrompt, uiState.isMaxAttemptsExceeded, uiState.remainingLockoutMillis) {
        val activity = context.findActivity()
        val canLaunchBiometric = uiState.showBiometricPrompt &&
            uiState.isBiometricEnabled &&
            !uiState.isMaxAttemptsExceeded &&
            uiState.remainingLockoutMillis <= 0L
        if (canLaunchBiometric && activity != null) {
            val executor = ContextCompat.getMainExecutor(activity)
            val biometricPrompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        viewModel.onBiometricSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                            viewModel.onBiometricError(errString.toString())
                        } else {
                            viewModel.onBiometricDismissed()
                        }
                    }

                    override fun onAuthenticationFailed() {
                        // User can try again
                    }
                }
            )

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(biometricTitle)
                .setSubtitle(biometricSubtitle)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText(biometricNegative)
                .build()

            biometricPrompt.authenticate(promptInfo)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (isExpandedLayout) 48.dp else 32.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 520.dp),
                tonalElevation = if (isExpandedLayout) 2.dp else 0.dp,
                shape = MaterialTheme.shapes.large
            ) {
                if (uiState.isRecoveryRequired) {
                    PinRecoveryContent(
                        errorMessage = uiState.error,
                        onRetry = viewModel::retryReadPinConfig,
                        onResetClick = viewModel::requestResetAndLogout
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.Email,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "MobileMail",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = stringResource(R.string.pin_lock_enter_pin),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(32.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.semantics {
                                contentDescription = enteredDigitsDescription
                            }
                        ) {
                            repeat(PinManager.PIN_LENGTH) { index ->
                                PinDot(isFilled = index < uiState.pin.length)
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        uiState.error?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                        }

                        if (uiState.isMaxAttemptsExceeded && uiState.hasWipeFailed && !uiState.isWiping) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = { onLogout(true) }) {
                                Text(stringResource(R.string.pin_lock_retry_wipe))
                            }
                        }

                        Spacer(modifier = Modifier.height(32.dp))

                        Column(
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            listOf(
                                listOf("1", "2", "3"),
                                listOf("4", "5", "6"),
                                listOf("7", "8", "9"),
                                listOf(
                                    if (uiState.isBiometricEnabled && !uiState.isMaxAttemptsExceeded) "bio" else "",
                                    "0",
                                    "del"
                                )
                            ).forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    row.forEach { key ->
                                        when (key) {
                                            "bio" -> {
                                                KeypadButton(
                                                    onClick = { viewModel.requestBiometric() },
                                                    contentDescription = biometricDescription
                                                ) {
                                                    Icon(
                                                        Icons.Default.Fingerprint,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(28.dp)
                                                    )
                                                }
                                            }
                                            "del" -> {
                                                KeypadButton(
                                                    onClick = { viewModel.onPinDigitDeleted() },
                                                    contentDescription = deleteDigitDescription
                                                ) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.Backspace,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                            }
                                            "" -> {
                                                Spacer(modifier = Modifier.size(72.dp))
                                            }
                                            else -> {
                                                KeypadButton(
                                                    onClick = { viewModel.onPinDigitEntered(key) },
                                                    contentDescription = stringResource(R.string.pin_lock_digit, key)
                                                ) {
                                                    Text(
                                                        text = key,
                                                        fontSize = 24.sp,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (uiState.showResetConfirmation) {
        AlertDialog(
            onDismissRequest = viewModel::dismissResetConfirmation,
            title = { Text(stringResource(R.string.pin_lock_reset_title)) },
            text = {
                Text(stringResource(R.string.pin_lock_reset_message))
            },
            confirmButton = {
                Button(onClick = viewModel::confirmResetAndLogout) {
                    Text(stringResource(R.string.pin_lock_reset_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissResetConfirmation) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun PinRecoveryContent(
    errorMessage: String?,
    onRetry: () -> Unit,
    onResetClick: () -> Unit
) {
    Column(
        modifier = Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.error
        )
        Text(
            text = stringResource(R.string.pin_lock_recovery_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.pin_lock_recovery_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.common_retry))
        }
        TextButton(
            onClick = onResetClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.pin_lock_reset_button))
        }
    }
}

@Composable
private fun PinDot(isFilled: Boolean) {
    Box(
        modifier = Modifier
            .size(16.dp)
            .clip(CircleShape)
            .then(
                if (isFilled) {
                    Modifier.background(MaterialTheme.colorScheme.primary)
                } else {
                    Modifier.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = CircleShape
                    )
                }
            )
    )
}

@Composable
private fun KeypadButton(
    onClick: () -> Unit,
    contentDescription: String,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

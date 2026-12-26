package com.mobilemail

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinLockPolicy
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinManager
import com.mobilemail.domain.usecase.HandleMessagesStartupUseCase
import com.mobilemail.domain.usecase.LogoutAccountUseCase
import com.mobilemail.domain.usecase.LogoutAllUseCase
import com.mobilemail.domain.usecase.PublishPushNavigationFromIntentUseCase
import com.mobilemail.domain.usecase.ResolveMessagesViewModelContextUseCase
import com.mobilemail.domain.usecase.ResolvePushNavigationUseCase
import com.mobilemail.domain.usecase.ResolveValidSessionUseCase
import com.mobilemail.notifications.NtfyAccountPushTopicsAdapter
import com.mobilemail.ui.common.DatabaseRecoveryScreen
import com.mobilemail.ui.navigation.AppNavigationDependencies
import com.mobilemail.ui.navigation.AppNavigationHost
import com.mobilemail.ui.navigation.AppRoutes
import com.mobilemail.ui.settings.UpdateDownloadCoordinatorHolder
import com.mobilemail.ui.settings.UpdateInstallCoordinatorHolder
import com.mobilemail.ui.login.OAuthBrowserSession
import com.mobilemail.ui.theme.MobileMailTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private var database by mutableStateOf<AppDatabase?>(null)
    private var databaseError by mutableStateOf<Throwable?>(null)
    private var openDatabaseJob: Job? = null
    private val preferencesManager by lazy { PreferencesManager(applicationContext) }
    private val tokenStore by lazy { TokenStore(applicationContext) }
    private val pinManager by lazy { PinManager(applicationContext) }
    private val installCoordinator by lazy { UpdateInstallCoordinatorHolder.get(applicationContext) }
    private val downloadCoordinator by lazy { UpdateDownloadCoordinatorHolder.get(applicationContext) }
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val publishPushNavigationFromIntentUseCase = PublishPushNavigationFromIntentUseCase()
    private val autoLockHandler = Handler(Looper.getMainLooper())
    private val autoLockRunnable = Runnable {
        if (pinManager.isPinEnabled() && !PinLockState.isLocked.value) {
            updatePinLocked(true)
        }
    }

    private val navigationDependencies by lazy {
        AppNavigationDependencies(
            database = requireNotNull(database),
            preferencesManager = preferencesManager,
            tokenStore = tokenStore,
            activityScope = activityScope,
            resolveValidSessionUseCase = ResolveValidSessionUseCase(),
            logoutAccountUseCase = LogoutAccountUseCase(),
            logoutAllUseCase = LogoutAllUseCase(),
            resolvePushNavigationUseCase = ResolvePushNavigationUseCase(),
            handleMessagesStartupUseCase = HandleMessagesStartupUseCase(),
            resolveMessagesViewModelContextUseCase = ResolveMessagesViewModelContextUseCase(),
            accountPushTopicsPort = NtfyAccountPushTopicsAdapter(),
        )
    }

    private var navigationIntent by mutableStateOf<Intent?>(null)
    private var lastUserInteractionAtMillis = 0L

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navigationIntent = intent
        publishPushNavigationFromIntentUseCase(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pinConfigState = pinManager.readConfigState()
        val pinEnabled = pinConfigState !is PinConfigState.Disabled
        PinLockState.updatePinEnabled(pinEnabled)
        updatePinLocked(pinEnabled)
        lastUserInteractionAtMillis = SystemClock.elapsedRealtime()
        syncSecureWindowFlag(pinEnabled)
        lifecycleScope.launch {
            PinLockState.isPinEnabled.collect { enabled ->
                syncSecureWindowFlag(enabled)
            }
        }
        scheduleAutoLock()
        navigationIntent = intent
        publishPushNavigationFromIntentUseCase(intent)
        openDatabase()
        setContent {
            val isPinLocked by PinLockState.isLocked.collectAsStateWithLifecycle()
            MobileMailTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val error = databaseError
                    when {
                        error != null -> DatabaseRecoveryScreen(error = error, onRetry = ::openDatabase)
                        database == null -> Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                        else -> {
                            val startDestination = if (isPinLocked) AppRoutes.PinLock else AppRoutes.Login
                            AppNavigationHost(
                                dependencies = navigationDependencies,
                                startDestination = startDestination,
                                intent = navigationIntent,
                                onPinUnlocked = {
                                    updatePinLocked(false)
                                    installCoordinator.onAppForegrounded(activityScope, unlocked = true)
                                    lastUserInteractionAtMillis = SystemClock.elapsedRealtime()
                                    scheduleAutoLock()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun openDatabase() {
        if (database != null || openDatabaseJob?.isActive == true) return
        databaseError = null
        openDatabaseJob = activityScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AppDatabase.getInstance(applicationContext) }
            }
            result.onSuccess { opened ->
                database = opened
                databaseError = null
            }.onFailure { error -> databaseError = error }
        }
    }

    override fun onResume() {
        super.onResume()
        OAuthBrowserSession.onAppResumed()
        val pinEnabled = pinManager.isPinEnabled()
        PinLockState.updatePinEnabled(pinEnabled)
        syncSecureWindowFlag(pinEnabled)
        scheduleAutoLock()
        downloadCoordinator.reconcile(activityScope)
        installCoordinator.onAppForegrounded(
            activityScope,
            unlocked = !PinLockState.isLocked.value
        )
    }

    override fun onDestroy() {
        autoLockHandler.removeCallbacks(autoLockRunnable)
        activityScope.cancel()
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            downloadCoordinator.onAppBackgrounded()
        }
        installCoordinator.onAppBackgrounded()
        val shouldLock = PinLockPolicy.shouldLockOnBackground(
            isChangingConfigurations = isChangingConfigurations,
            pinConfigState = pinManager.readConfigState(),
            isOAuthBrowserSessionActive = OAuthBrowserSession.isActive()
        )
        if (shouldLock) {
            updatePinLocked(true)
        }
        autoLockHandler.removeCallbacks(autoLockRunnable)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastUserInteractionAtMillis = SystemClock.elapsedRealtime()
        scheduleAutoLock()
    }

    private fun updatePinLocked(locked: Boolean) {
        PinLockState.update(locked)
    }

    private fun scheduleAutoLock() {
        autoLockHandler.removeCallbacks(autoLockRunnable)
        if (!pinManager.isPinEnabled() || PinLockState.isLocked.value) return

        val elapsedSinceInteraction = SystemClock.elapsedRealtime() - lastUserInteractionAtMillis
        val remainingDelay = (AUTO_LOCK_TIMEOUT_MILLIS - elapsedSinceInteraction).coerceAtLeast(0L)
        autoLockHandler.postDelayed(autoLockRunnable, remainingDelay)
    }

    private fun syncSecureWindowFlag(pinEnabled: Boolean) {
        if (pinEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private companion object {
        const val AUTO_LOCK_TIMEOUT_MILLIS = 5 * 60 * 1_000L
    }
}

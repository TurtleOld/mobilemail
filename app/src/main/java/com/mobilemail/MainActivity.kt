package com.mobilemail

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.ThemeMode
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
import com.mobilemail.ui.login.OAuthCallbackStore
import com.mobilemail.ui.newmessage.ExternalComposeIntentStore
import com.mobilemail.ui.theme.MobileMailTheme
import kotlinx.coroutines.CancellationException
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
    private val resolveValidSessionUseCase = ResolveValidSessionUseCase()
    private val publishPushNavigationFromIntentUseCase = PublishPushNavigationFromIntentUseCase()
    private val autoLockHandler = Handler(Looper.getMainLooper())
    private val autoLockRunnable = Runnable {
        if (PinLockState.isPinEnabled.value && !PinLockState.isLocked.value) {
            updatePinLocked(true)
        }
    }

    private val navigationDependencies by lazy {
        AppNavigationDependencies(
            database = requireNotNull(database),
            preferencesManager = preferencesManager,
            tokenStore = tokenStore,
            activityScope = activityScope,
            resolveValidSessionUseCase = resolveValidSessionUseCase,
            logoutAccountUseCase = LogoutAccountUseCase(),
            logoutAllUseCase = LogoutAllUseCase(),
            resolvePushNavigationUseCase = ResolvePushNavigationUseCase(),
            handleMessagesStartupUseCase = HandleMessagesStartupUseCase(),
            resolveMessagesViewModelContextUseCase = ResolveMessagesViewModelContextUseCase(),
            accountPushTopicsPort = NtfyAccountPushTopicsAdapter(),
        )
    }

    private var navigationIntent by mutableStateOf<Intent?>(null)
    private var isPinGateResolved by mutableStateOf(false)
    private var hasRestorableSession by mutableStateOf(false)
    private var cachedPinConfigState: PinConfigState = PinConfigState.Disabled
    private var lastUserInteractionAtMillis = 0L

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navigationIntent = intent
        if (!OAuthCallbackStore.publishFromIntent(intent)) {
            if (!ExternalComposeIntentStore.publishFromIntent(intent, packageName)) {
                publishPushNavigationFromIntentUseCase(intent)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastUserInteractionAtMillis = SystemClock.elapsedRealtime()
        lifecycleScope.launch {
            PinLockState.isPinEnabled.collect { enabled ->
                syncSecureWindowFlag(enabled)
            }
        }
        navigationIntent = intent
        if (!OAuthCallbackStore.publishFromIntent(intent)) {
            val handledExternal = savedInstanceState == null &&
                ExternalComposeIntentStore.publishFromIntent(intent, packageName)
            if (!handledExternal) {
                publishPushNavigationFromIntentUseCase(intent)
            }
        }
        openDatabase()
        setContent {
            val isPinLocked by PinLockState.isLocked.collectAsStateWithLifecycle()
            val themeMode by preferencesManager.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            val dynamicColor by preferencesManager.dynamicColor.collectAsStateWithLifecycle(initialValue = true)
            val useDarkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            MobileMailTheme(darkTheme = useDarkTheme, dynamicColor = dynamicColor) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val error = databaseError
                    when {
                        error != null -> DatabaseRecoveryScreen(error = error, onRetry = ::openDatabase)
                        database == null || !isPinGateResolved -> Box(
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
        lifecycleScope.launch {
            resolveStartupPinGate()
        }
    }

    private suspend fun resolveStartupPinGate() {
        hasRestorableSession = try {
            withContext(Dispatchers.IO) {
                val savedSession = preferencesManager.getSavedSession()
                resolveValidSessionUseCase(savedSession) { session ->
                    tokenStore.getTokens(session.server, session.email)?.canRestoreSession() == true
                } != null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        val pinConfigState = withContext(Dispatchers.IO) { pinManager.readConfigState() }
        cachedPinConfigState = pinConfigState
        val pinEnabled = PinLockPolicy.shouldActivatePinGate(
            pinConfigState = pinConfigState,
            hasRestorableSession = hasRestorableSession,
        )
        PinLockState.updatePinEnabled(pinEnabled)
        updatePinLocked(pinEnabled)
        syncSecureWindowFlag(pinEnabled)
        isPinGateResolved = true
        scheduleAutoLock()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            installCoordinator.onAppForegrounded(activityScope, unlocked = !PinLockState.isLocked.value)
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
        downloadCoordinator.reconcile(activityScope)
        if (isPinGateResolved) {
            val pinEnabled = PinLockState.isPinEnabled.value
            syncSecureWindowFlag(pinEnabled)
            scheduleAutoLock()
            installCoordinator.onAppForegrounded(
                activityScope,
                unlocked = !PinLockState.isLocked.value
            )
        }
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
        val pinConfigState = when {
            !PinLockState.isPinEnabled.value -> PinConfigState.Disabled
            cachedPinConfigState is PinConfigState.Unreadable -> cachedPinConfigState
            else -> PinConfigState.Enabled
        }
        val shouldLock = PinLockPolicy.shouldLockOnBackground(
            isChangingConfigurations = isChangingConfigurations,
            pinConfigState = pinConfigState,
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
        if (!PinLockState.isPinEnabled.value || PinLockState.isLocked.value) return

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

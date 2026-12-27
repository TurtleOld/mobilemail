package com.mobilemail.ui.navigation

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.notifications.PushSubscriptionManager
import com.mobilemail.notifications.RealtimeSyncCoordinator
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.data.oauth.OAuthTokenRevocation
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.preferences.SwipeAction
import com.mobilemail.data.repository.IncomingAttachmentStorage
import com.mobilemail.data.security.ComposeDraftCleanup
import com.mobilemail.data.security.WipeEpoch
import com.mobilemail.data.sync.MailSyncWorkPolicy
import com.mobilemail.data.sync.OfflineAttachmentStorage
import com.mobilemail.data.sync.withAttachmentStorageLock
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.data.sync.OfflineQueueWorkPolicy
import com.mobilemail.data.sync.TokenRefreshWorkPolicy
import androidx.work.WorkManager
import com.mobilemail.domain.usecase.HandleMessagesStartupUseCase
import com.mobilemail.domain.usecase.LogoutAccountUseCase
import com.mobilemail.domain.usecase.LogoutAllParams
import com.mobilemail.domain.usecase.LogoutAllUseCase
import com.mobilemail.domain.usecase.ResolveMessagesViewModelContextUseCase
import com.mobilemail.domain.usecase.ResolvePushNavigationUseCase
import com.mobilemail.domain.usecase.ResolveValidSessionUseCase
import com.mobilemail.notifications.NtfyPushStateCleaner
import com.mobilemail.notifications.PushNavigationStore
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.login.LoginScreen
import com.mobilemail.ui.login.LoginViewModel
import com.mobilemail.ui.messagedetail.MessageDetailScreen
import com.mobilemail.ui.messagedetail.MessageDetailViewModel
import com.mobilemail.ui.messagedetail.MessageDetailViewModelFactory
import com.mobilemail.ui.messagedetail.content.RemoteContentAllowanceStore
import com.mobilemail.ui.messages.MessagesScreen
import com.mobilemail.ui.messages.MessagesViewModel
import com.mobilemail.ui.messages.MessagesViewModelFactory
import com.mobilemail.ui.newmessage.ComposePrefillStore
import com.mobilemail.ui.newmessage.ExternalComposeIntentStore
import com.mobilemail.ui.newmessage.composePrefillText
import com.mobilemail.ui.newmessage.ComposeViewModel
import com.mobilemail.ui.newmessage.ComposeViewModelFactory
import com.mobilemail.ui.newmessage.NewMessageScreen
import com.mobilemail.ui.newmessage.ReplyAction
import com.mobilemail.ui.orchestration.MessageListBridgeCoordinator
import com.mobilemail.ui.outbox.OutboxScreen
import com.mobilemail.ui.outbox.OutboxViewModel
import com.mobilemail.ui.outbox.OutboxViewModelFactory
import com.mobilemail.ui.search.SearchScreen
import com.mobilemail.ui.search.SearchViewModel
import com.mobilemail.ui.search.SearchViewModelFactory
import com.mobilemail.ui.security.PinLockScreen
import com.mobilemail.ui.security.PinLockViewModel
import com.mobilemail.ui.security.PinLockViewModelFactory
import com.mobilemail.ui.security.PinSetupScreen
import com.mobilemail.ui.security.PinSetupViewModel
import com.mobilemail.ui.security.PinSetupViewModelFactory
import com.mobilemail.ui.settings.SettingsScreen
import com.mobilemail.ui.settings.UpdateCheckCoordinatorHolder
import com.mobilemail.domain.model.UpdateCheckResult
import com.mobilemail.domain.model.UpdateDownloadState
import com.mobilemail.ui.settings.UpdateDownloadCoordinatorHolder
import com.mobilemail.ui.settings.UpdateInstallCoordinatorHolder
import com.mobilemail.BuildConfig
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
fun AppNavGraph(
    navController: NavHostController,
    startDestination: String,
    dependencies: AppNavigationDependencies,
    isPinLocked: Boolean,
    onPinUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val application = LocalContext.current.applicationContext as Application
    val pendingPushTarget by PushNavigationStore.pendingTarget.collectAsStateWithLifecycle()
    val preferencesManager = dependencies.preferencesManager
    val tokenStore = dependencies.tokenStore
    val activityScope = dependencies.activityScope
    val database = dependencies.database
    val resolveValidSessionUseCase = dependencies.resolveValidSessionUseCase
    val logoutAccountUseCase = dependencies.logoutAccountUseCase
    val logoutAllUseCase = dependencies.logoutAllUseCase
    val resolvePushNavigationUseCase = dependencies.resolvePushNavigationUseCase
    val handleMessagesStartupUseCase = dependencies.handleMessagesStartupUseCase
    val resolveMessagesViewModelContextUseCase = dependencies.resolveMessagesViewModelContextUseCase
    val accountPushTopicsPort = dependencies.accountPushTopicsPort

    val lifecycleOwner = LocalLifecycleOwner.current
    val currentIsPinLocked by rememberUpdatedState(isPinLocked)
    val updateDownloadCoordinator = remember { UpdateDownloadCoordinatorHolder.get(application) }
    val updateInstallCoordinator = remember { UpdateInstallCoordinatorHolder.get(application) }

    LaunchedEffect(updateDownloadCoordinator, updateInstallCoordinator) {
        updateDownloadCoordinator.state.collect { downloadState ->
            when (downloadState) {
                is UpdateDownloadState.Ready -> {
                    val isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    updateInstallCoordinator.onDownloadCompleted(
                        scope = activityScope,
                        manifest = downloadState.manifest,
                        apkFilePath = downloadState.apkFilePath,
                        autoContinue = downloadState.autoContinue && isResumed && !currentIsPinLocked
                    )
                }
                is UpdateDownloadState.Expired -> {
                    updateInstallCoordinator.onApkExpired(activityScope, downloadState.manifest)
                }
                else -> Unit
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
    ) {
        composable(AppRoutes.PinLock) {
            val viewModel: PinLockViewModel = viewModel(
                factory = PinLockViewModelFactory(application)
            )
            PinLockScreen(
                viewModel = viewModel,
                onUnlocked = {
                    onPinUnlocked()
                    if (!navController.popBackStack()) {
                        navController.navigate(AppRoutes.Login) {
                            popUpTo(AppRoutes.PinLock) { inclusive = true }
                        }
                    }
                },
                onLogout = { forceFullWipe ->
                    if (!viewModel.onWipeStarted()) return@PinLockScreen
                    LogoutCleanupScope.launchCleanup {
                        try {
                            val savedSession = readOrDefault(null) {
                                preferencesManager.getSavedSession()
                            }
                            val savedAccounts = listOfNotNull(savedSession)
                            val accountIds = savedAccounts.map { it.accountId }
                            val revocationSnapshots = savedAccounts.mapNotNull { session ->
                                readOrDefault(null) {
                                    val stored = tokenStore.getTokens(session.server, session.email)
                                        ?: return@readOrDefault null
                                    val endpoint = preferencesManager.getOAuthMetadata(session.server)
                                        ?.revocationEndpoint
                                        ?: return@readOrDefault null
                                    buildTokenRevocationSnapshot(
                                        server = session.server,
                                        endpoint = endpoint,
                                        accessToken = stored.accessToken,
                                        refreshToken = stored.refreshToken,
                                        clientId = preferencesManager.resolveOAuthClientId(session.server),
                                    )
                                }
                            }
                            PinLockWipeCoordinator(logoutAllUseCase).execute(
                                forceFullWipe = forceFullWipe,
                                params = LogoutAllParams(
                                    accountIds = accountIds,
                                    beforeLocalWipe = {
                                        withContext(Dispatchers.IO) {
                                            PushSubscriptionManager.unregisterBestEffort(application, preferencesManager)
                                        }
                                        WipeEpoch.advance()
                                        cancelBackgroundMailWorkers(application)
                                        ExternalComposeIntentStore.clear()
                                    },
                                    unsubscribeTopic = {},
                                    revokeAllTokens = {},
                                    clearAllSessions = { preferencesManager.clearAllSessions() },
                                    clearAllTokens = {
                                        WipeEpoch.withWipeLock {
                                            check(tokenStore.clearAllTokens()) { "Не удалось очистить токены" }
                                        }
                                    },
                                    clearComposeDrafts = {
                                        withContext(Dispatchers.IO) {
                                            ComposeDraftCleanup.forApplication(application).clearAll()
                                        }
                                    },
                                    clearJmapCaches = { JmapOAuthClient.clearCache() },
                                    clearPushState = {
                                        withContext(Dispatchers.IO) {
                                            NtfyPushStateCleaner.forContext(application).clearAll()
                                        }
                                        preferencesManager.clearPushConfiguration()
                                    },
                                    clearIncomingAttachmentCache = {
                                        withContext(Dispatchers.IO) {
                                            IncomingAttachmentStorage.forContext(application).clearAll()
                                        }
                                    },
                                    clearRemoteContentAllowances = {
                                        RemoteContentAllowanceStore.clearAll()
                                    },
                                    clearPin = {
                                        withContext(Dispatchers.IO) { PinManager(application).clearPin() }
                                    },
                                    clearDatabase = {
                                        withContext(Dispatchers.IO) {
                                            WipeEpoch.withSuspendWipeLock {
                                                database.clearAllTables()
                                                withAttachmentStorageLock {
                                                    OfflineAttachmentStorage.forContext(application).clearAll()
                                                }
                                            }
                                        }
                                    },
                                    shouldClearLocalCache = preferencesManager::isClearCacheOnLogoutEnabled,
                                ),
                                onUnlocked = {
                                    PinLockState.update(false)
                                    onPinUnlocked()
                                },
                                onLogoutFailed = viewModel::onLogoutResetFailed,
                                launchPostWipeNetworkCleanup = {
                                    launchPostWipeNetworkCleanup(
                                        scope = LogoutCleanupScope.scope,
                                        accountIds = accountIds,
                                        unsubscribeTopic = accountPushTopicsPort::unsubscribe,
                                        revocationSnapshots = revocationSnapshots,
                                    )
                                },
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            viewModel.onLogoutResetFailed()
                        }
                    }
                }
            )
        }

        composable(AppRoutes.Login) {
            val isLogoutCleaning by LogoutCleanupScope.isCleaning.collectAsStateWithLifecycle()
            var isCheckingSession by remember { mutableStateOf(true) }

            LaunchedEffect(isLogoutCleaning) {
                if (isLogoutCleaning) return@LaunchedEffect
                isCheckingSession = true
                val activeSession = preferencesManager.getSavedSession()
                val validSession = resolveValidSessionUseCase(activeSession) { session ->
                    tokenStore.getTokens(session.server, session.email)?.canRestoreSession() == true
                }

                if (validSession != null) {
                    preferencesManager.saveSession(
                        validSession.server,
                        validSession.email,
                        validSession.accountId
                    )
                    navController.navigate(AppRoutes.messages(validSession)) {
                        popUpTo(0) { inclusive = true }
                    }
                } else {
                    isCheckingSession = false
                }
            }

            if (isLogoutCleaning || isCheckingSession) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            } else {
                val viewModel: LoginViewModel = viewModel(
                    factory = object : ViewModelProvider.Factory {
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                            @Suppress("UNCHECKED_CAST")
                            return LoginViewModel(
                                application = application,
                                autoLoginEnabled = true,
                                beforeSaveSession = {
                                    prepareCleanSessionBeforeLogin(
                                        application = application,
                                        database = database,
                                        preferencesManager = preferencesManager,
                                    )
                                }
                            ) as T
                        }
                    }
                )
                LoginScreen(
                    viewModel = viewModel,
                    onLoginSuccess = { server, email, _, accountId ->
                        navController.navigate(
                            AppRoutes.messages(SavedSession(server, email, accountId))
                        ) {
                            popUpTo(AppRoutes.Login) { inclusive = true }
                        }
                    }
                )
            }
        }

        composable(AppRoutes.MessagesPattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeAccountRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val currentSession = remember(server, email, accountId) { SavedSession(server, email, accountId) }
            val swipeRightAction by preferencesManager.swipeRightAction.collectAsStateWithLifecycle(initialValue = SwipeAction.ARCHIVE)
            val swipeLeftAction  by preferencesManager.swipeLeftAction.collectAsStateWithLifecycle(initialValue = SwipeAction.DELETE)

            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {
                accountPushTopicsPort.subscribe(accountId)
            }

            val updateCheckCoordinator = remember { UpdateCheckCoordinatorHolder.get() }
            val updateCheckState by updateCheckCoordinator.state.collectAsStateWithLifecycle()
            val isUpdateOfferDismissed by updateCheckCoordinator.isOfferDismissed.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                updateCheckCoordinator.checkOnStartupOnce(BuildConfig.VERSION_CODE)
            }

            LaunchedEffect(accountId) {
                when (
                    handleMessagesStartupUseCase(
                        accountId = accountId,
                        sdkInt = Build.VERSION.SDK_INT,
                        tiramisuSdkInt = Build.VERSION_CODES.TIRAMISU,
                        alreadyRequestedPermission = preferencesManager.isNotificationPermissionRequested(),
                        processPending = { OfflineQueueManager.processPending(application) },
                        subscribeToTopic = accountPushTopicsPort::subscribe,
                        markPermissionRequested = { preferencesManager.markNotificationPermissionRequested() }
                    )
                ) {
                    HandleMessagesStartupUseCase.Action.RequestNotificationPermission -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    HandleMessagesStartupUseCase.Action.NoPermissionRequest -> Unit
                }
            }

            val messagesViewModelContext = remember(server, email, accountId) {
                resolveMessagesViewModelContextUseCase(
                    server = server,
                    email = email,
                    accountId = accountId,
                    buildMessagesRoute = { AppRoutes.messages(it) }
                )
            }
            val viewModel: MessagesViewModel = viewModel(
                key = messagesViewModelContext.key,
                factory = MessagesViewModelFactory(
                    application,
                    server,
                    email,
                    accountId,
                    database,
                    onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) }
                )
            )

            val realtimeEnabled by preferencesManager.realtimeSyncEnabled.collectAsStateWithLifecycle(initialValue = false)
            val realtimeCoordinator = remember { RealtimeSyncCoordinator() }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, server, email, accountId, realtimeEnabled, isPinLocked) {
                fun startRealtimeIfAllowed() {
                    if (!realtimeEnabled || isPinLocked || PinLockState.isLocked.value) {
                        realtimeCoordinator.stop()
                        return
                    }
                    realtimeCoordinator.start(
                        scope = activityScope,
                        accountKey = "$server|$email|$accountId",
                        accountId = accountId,
                        listen = { onStateChange ->
                            val client = withContext(Dispatchers.IO) {
                                MailClientFactory.create(application, server, email, accountId)
                            }
                            client.listenForStateChanges(onStateChange = onStateChange)
                        },
                        triggerDeltaSync = {
                            viewModel.refresh()
                        }
                    )
                }

                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> startRealtimeIfAllowed()
                        Lifecycle.Event.ON_STOP -> realtimeCoordinator.stop()
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    startRealtimeIfAllowed()
                }
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    realtimeCoordinator.stop()
                }
            }

            LaunchedEffect(pendingPushTarget, currentSession, isPinLocked) {
                val target = pendingPushTarget ?: return@LaunchedEffect
                executeMessagesPushNavigation(
                    target = target,
                    currentSession = currentSession,
                    isPinLocked = { isPinLocked || com.mobilemail.data.security.PinLockState.isLocked.value },
                    resolvePushNavigationUseCase = resolvePushNavigationUseCase,
                    navigateToMessage = { session, messageId ->
                        navController.navigate(AppRoutes.message(session, messageId)) {
                            launchSingleTop = true
                        }
                    },
                    clearTarget = PushNavigationStore::clear,
                )
            }

            MessagesScreen(
                viewModel = viewModel,
                currentSession = currentSession,
                onMessageClick = { messageId ->
                    val selectedFolder = viewModel.uiState.value.selectedFolder
                    if (selectedFolder?.role == FolderRole.DRAFTS) {
                        navController.navigate(
                            AppRoutes.compose(
                                server,
                                email,
                                accountId,
                                ComposePrefillStore.draftEditToken(messageId)
                            )
                        )
                    } else {
                        navController.navigate(
                            AppRoutes.message(
                                SavedSession(server, email, accountId),
                                messageId,
                                selectedFolder?.id
                            )
                        )
                    }
                },
                detailPane = { selectedMessageId ->
                    if (selectedMessageId == null) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Выберите письмо для просмотра",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        val messagesUiState by viewModel.uiState.collectAsStateWithLifecycle()
                        val detailViewModel: MessageDetailViewModel = viewModel(
                            key = "embedded_message_${server}_${email}_${accountId}_${selectedMessageId}_" +
                                messagesUiState.selectedFolder?.id.orEmpty(),
                            factory = MessageDetailViewModelFactory(
                                application,
                                SavedSession(server, email, accountId),
                                selectedMessageId,
                                database,
                                sourceFolderId = messagesUiState.selectedFolder?.id,
                                onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) }
                            )
                        )
                        val bridgeCoordinator = remember(viewModel) {
                            MessageListBridgeCoordinator(
                                removeMessage = { viewModel.removeMessage(it) },
                                updateReadStatus = { id, unread ->
                                    viewModel.updateMessageReadStatus(id, unread)
                                }
                            )
                        }
                        LaunchedEffect(detailViewModel, viewModel) {
                            bridgeCoordinator.bindDetailReadStatusCallback {
                                detailViewModel.setOnReadStatusChanged(it)
                            }
                            detailViewModel.setOnActionError {
                                viewModel.handleBackgroundActionError(it)
                            }
                        }
                        MessageDetailScreen(
                            viewModel = detailViewModel,
                            onBack = {
                                if (viewModel.uiState.value.selectedMessageId == selectedMessageId) {
                                    viewModel.selectMessage(null)
                                }
                            },
                            onReply = { message ->
                                navController.navigate(replyDraftRoute(
                                    application,
                                    server,
                                    email,
                                    accountId,
                                    message,
                                    ReplyAction.REPLY
                                ))
                            },
                            onReplyAll = { message ->
                                navController.navigate(replyDraftRoute(
                                    application,
                                    server,
                                    email,
                                    accountId,
                                    message,
                                    ReplyAction.REPLY_ALL
                                ))
                            },
                            onForward = { message ->
                                navController.navigate(replyDraftRoute(
                                    application,
                                    server,
                                    email,
                                    accountId,
                                    message,
                                    ReplyAction.FORWARD
                                ))
                            },
                            onMessageDeleted = bridgeCoordinator::onMessageDeleted,
                            onMessageMoved = bridgeCoordinator::onMessageMoved,
                            onReadStatusChanged = bridgeCoordinator::onReadStatusChanged
                        )
                    }
                },
                onSearchClick = {
                    navController.navigate(AppRoutes.search(server, email, accountId))
                },
                onComposeClick = {
                    navController.navigate(AppRoutes.compose(server, email, accountId))
                },
                onOutboxClick = {
                    navController.navigate(AppRoutes.outbox(server, email, accountId))
                },
                onSettingsClick = {
                    navController.navigate(AppRoutes.settings(server, email))
                },
                updateOfferState = if (isUpdateOfferDismissed) null else updateCheckState,
                onUpdateOfferClick = {
                    val available = updateCheckState as? UpdateCheckResult.UpdateAvailable
                    if (available != null) {
                        updateDownloadCoordinator.startDownload(activityScope, available.manifest)
                    }
                    navController.navigate(AppRoutes.settings(server, email))
                },
                onUpdateOfferDismiss = { updateCheckCoordinator.dismissOffer() },
                swipeRightAction = swipeRightAction,
                swipeLeftAction = swipeLeftAction,
                onLogout = {
                    realtimeCoordinator.stop()
                    LogoutCleanupScope.launchCleanup {
                        withContext(Dispatchers.IO) {
                            PushSubscriptionManager.unregisterBestEffort(application, preferencesManager)
                        }
                        WipeEpoch.advance()
                        ExternalComposeIntentStore.clear()
                        val loggedOut = logoutAccountUseCase(
                            session = SavedSession(server, email, accountId),
                            unsubscribeTopic = accountPushTopicsPort::unsubscribe,
                            revokeTokens = { targetServer, targetEmail ->
                                revokeTokensBestEffort(
                                    server = targetServer,
                                    email = targetEmail,
                                    tokenStore = tokenStore,
                                    preferencesManager = preferencesManager
                                )
                            },
                            clearTokens = { targetServer, targetEmail ->
                                WipeEpoch.withWipeLock {
                                    tokenStore.clearTokens(targetServer, targetEmail)
                                }
                            },
                            clearDraft = { loggedOutSession ->
                                withContext(Dispatchers.IO) {
                                    val localAccountId = LocalAccountIdentity.of(
                                        loggedOutSession.server,
                                        loggedOutSession.email
                                    )
                                    ComposeDraftCleanup.forApplication(application).clearAccount(localAccountId)
                                }
                            },
                            clearSession = {
                                preferencesManager.clearPushConfiguration()
                                preferencesManager.clearSession()
                            },
                            clearPushState = { loggedOutSession ->
                                withContext(Dispatchers.IO) {
                                    NtfyPushStateCleaner.forContext(application).clearAccount(loggedOutSession.accountId)
                                }
                            },
                            clearIncomingAttachmentCache = { loggedOutSession ->
                                withContext(Dispatchers.IO) {
                                    val localAccountId = LocalAccountIdentity.of(
                                        loggedOutSession.server,
                                        loggedOutSession.email
                                    )
                                    IncomingAttachmentStorage.forContext(application).clearAccount(localAccountId)
                                }
                            },
                            clearRemoteContentAllowances = { loggedOutSession ->
                                val localAccountId = LocalAccountIdentity.of(
                                    loggedOutSession.server,
                                    loggedOutSession.email
                                )
                                RemoteContentAllowanceStore.clearAccount(localAccountId)
                            },
                            clearLocalCache = { _ ->
                                clearAllLocalSessionData(application, database)
                            },
                            clearJmapCache = { JmapOAuthClient.clearCache() },
                            clearPin = {
                                val cleared = withContext(Dispatchers.IO) { PinManager(application).clearPin() }
                                if (cleared) {
                                    PinLockState.updatePinEnabled(false)
                                    PinLockState.update(false)
                                }
                                cleared
                            }
                        )
                        if (!loggedOut) {
                            viewModel.handleBackgroundActionError(
                                AppError.UnknownError(
                                    "Не удалось сбросить PIN. Попробуйте выйти из аккаунта ещё раз."
                                )
                            )
                            return@launchCleanup
                        }
                    }
                }
            )
        }

        composable(AppRoutes.ComposePattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeComposeRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val draftToken = routeArgs.draftToken
            val prefill = remember(draftToken) { ComposePrefillStore.consume(draftToken) }
            val draftKey = remember(draftToken) { ComposePrefillStore.draftKeyForToken(draftToken) }
            val existingDraftId = remember(draftToken) { ComposePrefillStore.draftEditIdFromToken(draftToken) }

            val viewModel: ComposeViewModel = viewModel(
                factory = ComposeViewModelFactory(
                    application,
                    server,
                    email,
                    accountId,
                    draftKey,
                    onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) },
                    initialDraftId = existingDraftId
                )
            )
            LaunchedEffect(draftToken, prefill) {
                prefill?.pendingAttachmentUris.orEmpty().forEach { uri ->
                    viewModel.addAttachment(application.contentResolver, uri)
                }
            }
            NewMessageScreen(
                viewModel = viewModel,
                server = server,
                email = email,
                accountId = accountId,
                initialTo = prefill?.to.orEmpty(),
                initialSubject = prefill?.subject.orEmpty(),
                initialBody = prefill?.body.orEmpty(),
                initialCc = prefill?.cc.orEmpty(),
                initialBcc = prefill?.bcc.orEmpty(),
                initialAttachments = prefill?.attachments.orEmpty(),
                initialInReplyTo = prefill?.inReplyTo.orEmpty(),
                initialReferences = prefill?.references.orEmpty(),
                onBack = { navController.popBackStack() },
                onPostSendWarning = { warning ->
                    android.widget.Toast.makeText(
                        application,
                        warning,
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            )
        }

        composable(AppRoutes.SearchPattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeAccountRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId

            val viewModel: SearchViewModel = viewModel(
                factory = SearchViewModelFactory(application, server, email, accountId, database)
            )
            SearchScreen(
                viewModel = viewModel,
                onMessageClick = { messageId ->
                    val selectedFolder = viewModel.uiState.value.selectedFolder
                    if (selectedFolder?.role == FolderRole.DRAFTS) {
                        navController.navigate(
                            AppRoutes.compose(
                                server,
                                email,
                                accountId,
                                ComposePrefillStore.draftEditToken(messageId)
                            )
                        )
                    } else {
                        navController.navigate(
                            AppRoutes.message(
                                SavedSession(server, email, accountId),
                                messageId,
                                selectedFolder?.id
                            )
                        )
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(AppRoutes.OutboxPattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeAccountRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val viewModel: OutboxViewModel = viewModel(
                factory = OutboxViewModelFactory(application, server, email)
            )
            OutboxScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(AppRoutes.SettingsPattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeSettingsRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email

            val updateCheckCoordinator = remember { UpdateCheckCoordinatorHolder.get() }
            SettingsScreen(
                server = server,
                email = email,
                preferencesManager = preferencesManager,
                onBack = { navController.popBackStack() },
                onPinSetupClick = {
                    navController.navigate(AppRoutes.PinSetup)
                },
                updateCheckCoordinator = updateCheckCoordinator,
                updateDownloadCoordinator = updateDownloadCoordinator,
                updateInstallCoordinator = updateInstallCoordinator
            )
        }

        composable(AppRoutes.PinSetup) {
            val viewModel: PinSetupViewModel = viewModel(
                factory = PinSetupViewModelFactory(application)
            )
            PinSetupScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = AppRoutes.MessageRoutePattern,
            arguments = listOf(
                navArgument("folderId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val routeArgs = backStackEntry.decodeMessageRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val messageId = routeArgs.messageId
            val viewModel: MessageDetailViewModel = viewModel(
                key = "message_${server}_${email}_${accountId}_${messageId}_${routeArgs.folderId.orEmpty()}",
                factory = MessageDetailViewModelFactory(
                    application,
                    SavedSession(server, email, accountId),
                    messageId,
                    database,
                    sourceFolderId = routeArgs.folderId,
                    onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) }
                )
            )

            val messagesViewModelContext = remember(server, email, accountId) {
                resolveMessagesViewModelContextUseCase(
                    server = server,
                    email = email,
                    accountId = accountId,
                    buildMessagesRoute = { AppRoutes.messages(it) }
                )
            }
            val parentEntry = remember(backStackEntry, messagesViewModelContext.route) {
                navController.getBackStackEntry(messagesViewModelContext.route)
            }

            val messagesViewModel: MessagesViewModel = viewModel(
                parentEntry,
                key = messagesViewModelContext.key,
                factory = MessagesViewModelFactory(
                    application,
                    server,
                    email,
                    accountId,
                    database,
                    onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) }
                )
            )
            val bridgeCoordinator = remember(messagesViewModel) {
                MessageListBridgeCoordinator(
                    removeMessage = { messagesViewModel.removeMessage(it) },
                    updateReadStatus = { id, unread ->
                        messagesViewModel.updateMessageReadStatus(id, unread)
                    }
                )
            }
            val searchParentEntry = remember(backStackEntry) {
                navController.previousBackStackEntry?.takeIf {
                    it.destination.route == AppRoutes.SearchPattern
                }
            }
            val searchViewModel: SearchViewModel? = if (searchParentEntry != null) {
                viewModel(
                    searchParentEntry,
                    factory = SearchViewModelFactory(application, server, email, accountId, database)
                )
            } else {
                null
            }

            LaunchedEffect(viewModel, messagesViewModel, searchViewModel) {
                bridgeCoordinator.bindDetailReadStatusCallback {
                    viewModel.setOnReadStatusChanged(it)
                }
                viewModel.setOnActionError { error ->
                    if (searchViewModel != null) {
                        searchViewModel.handleBackgroundActionError(error)
                    } else {
                        messagesViewModel.handleBackgroundActionError(error)
                    }
                }
            }

            MessageDetailScreen(
                viewModel = viewModel,
                onBack = {
                    navController.popBackStack()
                },
                onReply = { message ->
                    navController.navigate(
                        replyDraftRoute(
                            application,
                            server,
                            email,
                            accountId,
                            message,
                            ReplyAction.REPLY
                        )
                    )
                },
                onReplyAll = { message ->
                    navController.navigate(
                        replyDraftRoute(
                            application,
                            server,
                            email,
                            accountId,
                            message,
                            ReplyAction.REPLY_ALL
                        )
                    )
                },
                onForward = { message ->
                    navController.navigate(
                        replyDraftRoute(
                            application,
                            server,
                            email,
                            accountId,
                            message,
                            ReplyAction.FORWARD
                        )
                    )
                },
                onMessageDeleted = bridgeCoordinator::onMessageDeleted,
                onMessageMoved = bridgeCoordinator::onMessageMoved,
                onReadStatusChanged = bridgeCoordinator::onReadStatusChanged
            )
        }
    }
}

private suspend fun prepareCleanSessionBeforeLogin(
    application: Application,
    database: AppDatabase,
    preferencesManager: PreferencesManager,
): Boolean {
    WipeEpoch.advance()
    preferencesManager.clearSession()
    clearAllLocalSessionData(application, database)
    JmapOAuthClient.clearCache()
    val cleared = withContext(Dispatchers.IO) { PinManager(application).clearPin() }
    if (cleared) {
        PinLockState.update(false)
        PinLockState.updatePinEnabled(false)
    }
    return cleared
}

private suspend fun clearAllLocalSessionData(
    application: Application,
    database: AppDatabase,
) {
    RemoteContentAllowanceStore.clearAll()
    withContext(Dispatchers.IO) {
        WipeEpoch.withSuspendWipeLock {
            database.clearAllTables()
            withAttachmentStorageLock {
                OfflineAttachmentStorage.forContext(application).clearAll()
            }
            IncomingAttachmentStorage.forContext(application).clearAll()
            ComposeDraftCleanup.forApplication(application).clearAll()
            NtfyPushStateCleaner.forContext(application).clearAll()
        }
    }
}

private suspend fun <T> readOrDefault(default: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    default
}

private fun cancelBackgroundMailWorkers(application: Application) {
    val workManager = WorkManager.getInstance(application)
    workManager.cancelUniqueWork(TokenRefreshWorkPolicy.UNIQUE_PERIODIC)
    workManager.cancelUniqueWork(MailSyncWorkPolicy.UNIQUE_PERIODIC)
    workManager.cancelUniqueWork(MailSyncWorkPolicy.UNIQUE_ONE_TIME)
    workManager.cancelUniqueWork(OfflineQueueWorkPolicy.UNIQUE_PERIODIC)
    workManager.cancelUniqueWork(OfflineQueueWorkPolicy.UNIQUE_ONE_TIME)
}

private fun launchPostWipeNetworkCleanup(
    scope: CoroutineScope,
    accountIds: List<String>,
    unsubscribeTopic: (String) -> Unit,
    revocationSnapshots: List<TokenRevocationSnapshot>,
) {
    scope.launch(Dispatchers.IO) {
        accountIds.forEach { accountId ->
            try {
                unsubscribeTopic(accountId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // best-effort: unsubscribe failure after local wipe must not crash
            }
        }
        revocationSnapshots.forEach { snapshot ->
            try {
                revokeSnapshotBestEffort(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // best-effort: revocation failure after local wipe must not crash
            }
        }
    }
}

internal data class TokenRevocationSnapshot(
    val server: String,
    val endpoint: String,
    val clientId: String,
    val accessToken: String,
    val refreshToken: String?,
)

internal fun buildTokenRevocationSnapshot(
    server: String,
    endpoint: String,
    accessToken: String,
    refreshToken: String?,
    clientId: String = BuildConfig.OAUTH_CLIENT_ID,
): TokenRevocationSnapshot = TokenRevocationSnapshot(
    server = server,
    endpoint = endpoint,
    clientId = clientId,
    accessToken = accessToken,
    refreshToken = refreshToken,
)

internal suspend fun revokeSnapshotBestEffort(
    snapshot: TokenRevocationSnapshot,
    client: okhttp3.OkHttpClient = OAuthTokenRevocation.createClient(),
) {
    val revocation = OAuthTokenRevocation(
        revocationEndpoint = snapshot.endpoint,
        clientId = snapshot.clientId,
        client = client,
        expectedServerUrl = snapshot.server,
    )
    snapshot.refreshToken?.let { revocation.revokeToken(it, "refresh_token") }
    revocation.revokeToken(snapshot.accessToken, "access_token")
}

private suspend fun revokeTokensBestEffort(
    server: String,
    email: String,
    tokenStore: TokenStore,
    preferencesManager: PreferencesManager
) {
    val stored = tokenStore.getTokens(server, email) ?: return
    val metadata = preferencesManager.getOAuthMetadata(server) ?: return
    val endpoint = metadata.revocationEndpoint ?: return

    revokeSnapshotBestEffort(
        buildTokenRevocationSnapshot(
            server = server,
            endpoint = endpoint,
            accessToken = stored.accessToken,
            refreshToken = stored.refreshToken,
            clientId = preferencesManager.resolveOAuthClientId(server),
        )
    )
}

private fun replyDraftRoute(
    context: Context,
    server: String,
    email: String,
    accountId: String,
    message: MessageDetail,
    action: ReplyAction,
): String {
    val token = ComposePrefillStore.createReplyDraft(
        message = message,
        currentUserEmail = email,
        action = action,
        text = composePrefillText(context)
    )
    return AppRoutes.compose(server, email, accountId, token)
}

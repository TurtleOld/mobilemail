package com.mobilemail.ui.navigation

import android.app.Application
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
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.database.AppDatabase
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
import com.mobilemail.ui.login.LoginScreen
import com.mobilemail.ui.login.LoginViewModel
import com.mobilemail.ui.messagedetail.MessageDetailScreen
import com.mobilemail.ui.messagedetail.MessageDetailViewModel
import com.mobilemail.ui.messagedetail.MessageDetailViewModelFactory
import com.mobilemail.ui.messages.MessagesScreen
import com.mobilemail.ui.messages.MessagesViewModel
import com.mobilemail.ui.messages.MessagesViewModelFactory
import com.mobilemail.ui.newmessage.ComposePrefillStore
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
                    activityScope.launch {
                        try {
                            val savedAccounts = readOrDefault(emptyList()) {
                                preferencesManager.getSavedAccounts()
                            }
                            val accountIds = savedAccounts.map { it.accountId }
                            val revocationSnapshots = savedAccounts.mapNotNull { session ->
                                readOrDefault(null) {
                                    val stored = tokenStore.getTokens(session.server, session.email)
                                        ?: return@readOrDefault null
                                    val endpoint = preferencesManager.getOAuthMetadata(session.server)
                                        ?.revocationEndpoint
                                        ?: return@readOrDefault null
                                    TokenRevocationSnapshot(
                                        endpoint = endpoint,
                                        clientId = session.server,
                                        accessToken = stored.accessToken,
                                        refreshToken = stored.refreshToken,
                                    )
                                }
                            }
                            PinLockWipeCoordinator(logoutAllUseCase).execute(
                                forceFullWipe = forceFullWipe,
                                params = LogoutAllParams(
                                    accountIds = accountIds,
                                    beforeLocalWipe = {
                                        WipeEpoch.advance()
                                        cancelBackgroundMailWorkers(application)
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
                                    },
                                    clearIncomingAttachmentCache = {
                                        withContext(Dispatchers.IO) {
                                            IncomingAttachmentStorage.forContext(application).clearAll()
                                        }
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
                                onUnlocked = onPinUnlocked,
                                onNavigateToLogin = {
                                    navController.navigate(AppRoutes.Login) {
                                        popUpTo(0) { inclusive = true }
                                    }
                                },
                                onLogoutFailed = viewModel::onLogoutResetFailed,
                                launchPostWipeNetworkCleanup = {
                                    launchPostWipeNetworkCleanup(
                                        scope = activityScope,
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
            var isCheckingSession by remember { mutableStateOf(true) }

            LaunchedEffect(Unit) {
                val activeSession = preferencesManager.getSavedSession()
                val savedAccounts = preferencesManager.getSavedAccounts()
                val validSession = resolveValidSessionUseCase(
                    activeSession = activeSession,
                    savedAccounts = savedAccounts
                ) { session ->
                    val tokens = tokenStore.getTokens(session.server, session.email)
                    tokens != null && (tokens.isValid() || tokens.refreshToken != null)
                }

                if (validSession != null) {
                    preferencesManager.setActiveSession(validSession)
                    navController.navigate(AppRoutes.messages(validSession)) {
                        popUpTo(0) { inclusive = true }
                    }
                } else {
                    isCheckingSession = false
                }
            }

            if (isCheckingSession) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            } else {
                val viewModel: LoginViewModel = viewModel(
                    factory = object : ViewModelProvider.Factory {
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                            @Suppress("UNCHECKED_CAST")
                            return LoginViewModel(application, autoLoginEnabled = true) as T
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

        composable(AppRoutes.AddAccount) {
            val viewModel: LoginViewModel = viewModel(
                key = "add_account_login",
                factory = object : ViewModelProvider.Factory {
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        @Suppress("UNCHECKED_CAST")
                        return LoginViewModel(application, autoLoginEnabled = false) as T
                    }
                }
            )
            LoginScreen(
                viewModel = viewModel,
                onLoginSuccess = { server, email, _, accountId ->
                    navController.navigate(AppRoutes.messages(SavedSession(server, email, accountId))) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable(AppRoutes.MessagesPattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeAccountRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val currentSession = remember(server, email, accountId) { SavedSession(server, email, accountId) }
            val savedAccounts by preferencesManager.savedAccounts.collectAsStateWithLifecycle(initialValue = emptyList())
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

            LaunchedEffect(pendingPushTarget, currentSession, savedAccounts) {
                val target = pendingPushTarget ?: return@LaunchedEffect
                when (
                    val action = resolvePushNavigationUseCase.resolveInMessages(
                        ResolvePushNavigationUseCase.MessagesInput(
                            target = target,
                            currentSession = currentSession,
                            savedAccounts = savedAccounts
                        )
                    )
                ) {
                    is ResolvePushNavigationUseCase.MessagesAction.SwitchSessionAndOpenInbox -> {
                        preferencesManager.setActiveSession(action.session)
                        navController.navigate(AppRoutes.messages(action.session)) {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                    is ResolvePushNavigationUseCase.MessagesAction.OpenMessage -> {
                        PushNavigationStore.clear(target)
                        navController.navigate(AppRoutes.message(currentSession, action.messageId)) {
                            launchSingleTop = true
                        }
                    }
                }
            }

            MessagesScreen(
                viewModel = viewModel,
                accounts = savedAccounts,
                activeAccountEmail = email,
                onMessageClick = { messageId ->
                    navController.navigate(
                        AppRoutes.message(
                            SavedSession(server, email, accountId),
                            messageId
                        )
                    )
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
                        val detailViewModel: MessageDetailViewModel = viewModel(
                            key = "embedded_message_${server}_${email}_${accountId}_$selectedMessageId",
                            factory = MessageDetailViewModelFactory(
                                application,
                                SavedSession(server, email, accountId),
                                selectedMessageId,
                                database,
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
                        }
                        MessageDetailScreen(
                            viewModel = detailViewModel,
                            onBack = { viewModel.selectMessage(null) },
                            onReply = { message ->
                                navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.REPLY))
                            },
                            onReplyAll = { message ->
                                navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.REPLY_ALL))
                            },
                            onForward = { message ->
                                navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.FORWARD))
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
                onAddAccountClick = {
                    navController.navigate(AppRoutes.AddAccount)
                },
                onSwitchAccount = { session ->
                    if (session.server != server || session.email != email || session.accountId != accountId) {
                        activityScope.launch {
                            preferencesManager.setActiveSession(session)
                            navController.navigate(AppRoutes.messages(session)) {
                                popUpTo(0) { inclusive = true }
                            }
                        }
                    }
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
                    activityScope.launch {
                        val nextSession = logoutAccountUseCase(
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
                                tokenStore.clearTokens(targetServer, targetEmail)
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
                            removeSavedAccount = { targetServer, targetEmail ->
                                preferencesManager.removeSavedAccount(targetServer, targetEmail)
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
                            clearLocalCache = { loggedOutSession ->
                                withContext(Dispatchers.IO) {
                                    val localAccountId = LocalAccountIdentity.of(
                                        loggedOutSession.server,
                                        loggedOutSession.email
                                    )
                                    database.messageDao().deleteMessagesByAccount(localAccountId)
                                    database.folderDao().deleteFoldersByAccount(localAccountId)
                                    val removedOperations = database.pendingOperationDao().getAll().filter {
                                        it.server == loggedOutSession.server && it.email == loggedOutSession.email
                                    }
                                    database.pendingOperationDao().deleteByAccount(
                                        loggedOutSession.server,
                                        loggedOutSession.email
                                    )
                                    com.mobilemail.data.sync.QueuedAttachmentCleanup.releaseForOperations(application, removedOperations)
                                }
                            },
                            shouldClearLocalCache = preferencesManager::isClearCacheOnLogoutEnabled
                        )
                        if (nextSession == null && preferencesManager.isClearCacheOnLogoutEnabled()) {
                            withContext(Dispatchers.IO) {
                                database.clearAllTables()
                                withAttachmentStorageLock {
                                    OfflineAttachmentStorage.forContext(application).clearAll()
                                }
                                IncomingAttachmentStorage.forContext(application).clearAll()
                                NtfyPushStateCleaner.forContext(application).clearAll()
                            }
                        }
                        JmapOAuthClient.clearCache()
                        val target = nextSession?.let { AppRoutes.messages(it) } ?: AppRoutes.Login
                        navController.navigate(target) {
                            popUpTo(0) { inclusive = true }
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

            val viewModel: ComposeViewModel = viewModel(
                factory = ComposeViewModelFactory(
                    application,
                    server,
                    email,
                    accountId,
                    draftKey,
                    onOpenOutbox = { navController.navigate(AppRoutes.outbox(server, email, accountId)) }
                )
            )
            NewMessageScreen(
                viewModel = viewModel,
                server = server,
                email = email,
                accountId = accountId,
                initialTo = prefill?.to.orEmpty(),
                initialSubject = prefill?.subject.orEmpty(),
                initialBody = prefill?.body.orEmpty(),
                onBack = { navController.popBackStack() }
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
                    navController.navigate(
                        AppRoutes.message(
                            SavedSession(server, email, accountId),
                            messageId
                        )
                    )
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

        composable(AppRoutes.MessagePattern) { backStackEntry ->
            val routeArgs = backStackEntry.decodeMessageRouteArgs() ?: return@composable
            val server = routeArgs.server
            val email = routeArgs.email
            val accountId = routeArgs.accountId
            val messageId = routeArgs.messageId
            val viewModel: MessageDetailViewModel = viewModel(
                factory = MessageDetailViewModelFactory(
                    application,
                    SavedSession(server, email, accountId),
                    messageId,
                    database,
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

            LaunchedEffect(viewModel, messagesViewModel) {
                bridgeCoordinator.bindDetailReadStatusCallback {
                    viewModel.setOnReadStatusChanged(it)
                }
            }

            MessageDetailScreen(
                viewModel = viewModel,
                onBack = {
                    navController.popBackStack()
                },
                onReply = { message ->
                    navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.REPLY))
                },
                onReplyAll = { message ->
                    navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.REPLY_ALL))
                },
                onForward = { message ->
                    navController.navigate(replyDraftRoute(server, email, accountId, message, ReplyAction.FORWARD))
                },
                onMessageDeleted = bridgeCoordinator::onMessageDeleted,
                onMessageMoved = bridgeCoordinator::onMessageMoved,
                onReadStatusChanged = bridgeCoordinator::onReadStatusChanged
            )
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

private data class TokenRevocationSnapshot(
    val endpoint: String,
    val clientId: String,
    val accessToken: String,
    val refreshToken: String?,
)

private suspend fun revokeSnapshotBestEffort(snapshot: TokenRevocationSnapshot) {
    val revocation = OAuthTokenRevocation(
        revocationEndpoint = snapshot.endpoint,
        clientId = snapshot.clientId,
        client = OAuthTokenRevocation.createClient()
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
        TokenRevocationSnapshot(
            endpoint = endpoint,
            clientId = server,
            accessToken = stored.accessToken,
            refreshToken = stored.refreshToken,
        )
    )
}

private fun replyDraftRoute(
    server: String,
    email: String,
    accountId: String,
    message: MessageDetail,
    action: ReplyAction,
): String {
    val token = ComposePrefillStore.createReplyDraft(message, email, action)
    return AppRoutes.compose(server, email, accountId, token)
}

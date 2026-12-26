package com.mobilemail.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.security.PinLockState
import com.mobilemail.domain.usecase.ResolvePushNavigationUseCase
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNavigationStore

@Composable
internal fun RootPushNavigationEffect(
    navController: NavHostController,
    currentRoute: String?,
    pendingPushTarget: PushMessageTarget?,
    preferencesManager: PreferencesManager,
    resolvePushNavigationUseCase: ResolvePushNavigationUseCase,
    isPinLocked: Boolean = false,
) {
    val livePinLocked by PinLockState.isLocked.collectAsStateWithLifecycle()
    val locked = isPinLocked || livePinLocked
    LaunchedEffect(pendingPushTarget, currentRoute, locked) {
        val target = pendingPushTarget ?: return@LaunchedEffect
        executeRootPushNavigation(
            currentRoute = currentRoute,
            target = target,
            isPinLocked = { locked || PinLockState.isLocked.value },
            getActiveSession = { preferencesManager.getSavedSession() },
            resolvePushNavigationUseCase = resolvePushNavigationUseCase,
            navigateToMessages = { session ->
                navController.navigate(AppRoutes.messages(session)) {
                    launchSingleTop = true
                }
            },
            clearTarget = PushNavigationStore::clear,
        )
    }
}

@Suppress("LongParameterList")
internal suspend fun executeRootPushNavigation(
    currentRoute: String?,
    target: PushMessageTarget,
    isPinLocked: () -> Boolean,
    getActiveSession: suspend () -> SavedSession?,
    resolvePushNavigationUseCase: ResolvePushNavigationUseCase,
    navigateToMessages: (SavedSession) -> Unit,
    clearTarget: (PushMessageTarget) -> Unit = {},
): Boolean {
    if (isPinLocked()) return false
    val activeSession = getActiveSession()
    val action = resolvePushNavigationUseCase(
        ResolvePushNavigationUseCase.RootInput(
            currentRoute = currentRoute,
            pinLockRoute = AppRoutes.PinLock,
            messagesPatternRoute = AppRoutes.MessagesPattern,
            target = target,
            activeSession = activeSession,
            isPinLocked = isPinLocked(),
        )
    )
    return when (action) {
        ResolvePushNavigationUseCase.RootAction.NoOp -> false
        ResolvePushNavigationUseCase.RootAction.DiscardTarget -> {
            clearTarget(target)
            false
        }
        is ResolvePushNavigationUseCase.RootAction.NavigateToMessages -> {
            val delivered = !isPinLocked()
            if (delivered) {
                navigateToMessages(action.session)
                clearTarget(target)
            }
            delivered
        }
    }
}

@Suppress("LongParameterList")
internal suspend fun executeMessagesPushNavigation(
    target: PushMessageTarget,
    currentSession: SavedSession,
    isPinLocked: () -> Boolean,
    resolvePushNavigationUseCase: ResolvePushNavigationUseCase,
    navigateToMessage: (SavedSession, String) -> Unit,
    clearTarget: (PushMessageTarget) -> Unit,
): Boolean {
    if (isPinLocked()) return false
    val action = resolvePushNavigationUseCase.resolveInMessages(
        ResolvePushNavigationUseCase.MessagesInput(
            target = target,
            currentSession = currentSession,
            isPinLocked = isPinLocked(),
        )
    )
    return when (action) {
        ResolvePushNavigationUseCase.MessagesAction.NoOp -> false
        ResolvePushNavigationUseCase.MessagesAction.DiscardTarget -> {
            clearTarget(target)
            false
        }
        is ResolvePushNavigationUseCase.MessagesAction.OpenMessage -> {
            val delivered = !isPinLocked()
            if (delivered) {
                clearTarget(target)
                navigateToMessage(currentSession, action.messageId)
            }
            delivered
        }
    }
}

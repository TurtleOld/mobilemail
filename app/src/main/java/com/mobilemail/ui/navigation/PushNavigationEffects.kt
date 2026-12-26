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
            getSavedAccounts = { preferencesManager.getSavedAccounts() },
            setActiveSessionIfUnlocked = { session, checkLocked ->
                preferencesManager.setActiveSessionIfUnlocked(session, checkLocked)
            },
            resolvePushNavigationUseCase = resolvePushNavigationUseCase,
            navigateToMessages = { session ->
                navController.navigate(AppRoutes.messages(session)) {
                    launchSingleTop = true
                }
            },
        )
    }
}

@Suppress("LongParameterList")
internal suspend fun executeRootPushNavigation(
    currentRoute: String?,
    target: PushMessageTarget,
    isPinLocked: () -> Boolean,
    getActiveSession: suspend () -> SavedSession?,
    getSavedAccounts: suspend () -> List<SavedSession>,
    setActiveSessionIfUnlocked: suspend (SavedSession, () -> Boolean) -> Boolean,
    resolvePushNavigationUseCase: ResolvePushNavigationUseCase,
    navigateToMessages: (SavedSession) -> Unit,
    clearTarget: (PushMessageTarget) -> Unit = {},
): Boolean {
    if (isPinLocked()) return false
    val activeSession = getActiveSession()
    val savedAccounts = getSavedAccounts()
    val action = resolvePushNavigationUseCase(
        ResolvePushNavigationUseCase.RootInput(
            currentRoute = currentRoute,
            pinLockRoute = AppRoutes.PinLock,
            messagesPatternRoute = AppRoutes.MessagesPattern,
            target = target,
            activeSession = activeSession,
            savedAccounts = savedAccounts,
            isPinLocked = isPinLocked(),
        )
    )
    return if (action is ResolvePushNavigationUseCase.RootAction.NavigateToMessages) {
        val switchedOrUnchanged = activeSession == action.session ||
            setActiveSessionIfUnlocked(action.session, isPinLocked)
        val delivered = switchedOrUnchanged && !isPinLocked()
        if (delivered) {
            navigateToMessages(action.session)
            clearTarget(target)
        }
        delivered
    } else {
        false
    }
}

@Suppress("LongParameterList")
internal suspend fun executeMessagesPushNavigation(
    target: PushMessageTarget,
    currentSession: SavedSession,
    savedAccounts: List<SavedSession>,
    isPinLocked: () -> Boolean,
    resolvePushNavigationUseCase: ResolvePushNavigationUseCase,
    setActiveSessionIfUnlocked: suspend (SavedSession, () -> Boolean) -> Boolean,
    navigateToInbox: (SavedSession) -> Unit,
    navigateToMessage: (SavedSession, String) -> Unit,
    clearTarget: (PushMessageTarget) -> Unit,
): Boolean {
    if (isPinLocked()) return false
    val action = resolvePushNavigationUseCase.resolveInMessages(
        ResolvePushNavigationUseCase.MessagesInput(
            target = target,
            currentSession = currentSession,
            savedAccounts = savedAccounts,
            isPinLocked = isPinLocked(),
        )
    )
    return when (action) {
        ResolvePushNavigationUseCase.MessagesAction.NoOp -> false
        is ResolvePushNavigationUseCase.MessagesAction.SwitchSessionAndOpenInbox -> {
            val updated = setActiveSessionIfUnlocked(action.session, isPinLocked)
            val delivered = updated && !isPinLocked()
            if (delivered) {
                navigateToInbox(action.session)
            }
            delivered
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

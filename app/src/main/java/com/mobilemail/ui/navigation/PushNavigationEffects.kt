package com.mobilemail.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import com.mobilemail.data.preferences.PreferencesManager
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
) {
    LaunchedEffect(pendingPushTarget, currentRoute) {
        val target = pendingPushTarget ?: return@LaunchedEffect
        val activeSession = preferencesManager.getSavedSession()
        when (
            val action = resolvePushNavigationUseCase(
                ResolvePushNavigationUseCase.RootInput(
                    currentRoute = currentRoute,
                    pinLockRoute = AppRoutes.PinLock,
                    messagesPatternRoute = AppRoutes.MessagesPattern,
                    target = target,
                    activeSession = activeSession
                )
            )
        ) {
            ResolvePushNavigationUseCase.RootAction.NoOp -> Unit
            ResolvePushNavigationUseCase.RootAction.DiscardTarget -> {
                PushNavigationStore.clear(target)
            }
            is ResolvePushNavigationUseCase.RootAction.NavigateToMessages -> {
                navController.navigate(AppRoutes.messages(action.session)) {
                    launchSingleTop = true
                }
            }
        }
    }
}

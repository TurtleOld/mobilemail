package com.mobilemail.ui.navigation

import android.content.Intent
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavDeepLinkRequest
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mobilemail.data.security.PinLockPolicy
import com.mobilemail.data.security.PinLockState
import com.mobilemail.notifications.PushNavigationStore
import com.mobilemail.util.LogRedactor

private const val TAG = "AppNavigationHost"

@Composable
fun AppNavigationHost(
    dependencies: AppNavigationDependencies,
    startDestination: String,
    intent: Intent?,
    hasRestorableSession: Boolean,
    isPinLocked: Boolean,
    onPinUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val pendingPushTarget by PushNavigationStore.pendingTarget.collectAsStateWithLifecycle()

    LaunchedEffect(hasRestorableSession, currentBackStackEntry != null) {
        if (
            !hasRestorableSession &&
            currentBackStackEntry != null &&
            currentBackStackEntry?.destination?.route != AppRoutes.Login
        ) {
            navController.navigate(AppRoutes.Login) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    RootPushNavigationEffect(
        navController = navController,
        currentRoute = currentBackStackEntry?.destination?.route,
        pendingPushTarget = pendingPushTarget,
        getActiveSession = {
            val savedSession = dependencies.preferencesManager.getSavedSession()
            dependencies.resolveValidSessionUseCase(savedSession) { session ->
                dependencies.tokenStore.getTokens(session.server, session.email)?.canRestoreSession() == true
            }
        },
        resolvePushNavigationUseCase = dependencies.resolvePushNavigationUseCase,
        isPinLocked = isPinLocked,
    )

    PinLockNavigationEffect(
        navController = navController,
        isPinLocked = isPinLocked,
        currentRoute = currentBackStackEntry?.destination?.route,
    )

    AppNavGraph(
        navController = navController,
        startDestination = startDestination,
        dependencies = dependencies,
        isPinLocked = isPinLocked,
        onPinUnlocked = onPinUnlocked,
        modifier = modifier,
    )

    IncomingDeepLinkEffect(
        navController = navController,
        intent = intent,
        isPinLocked = isPinLocked,
    )
}

@Composable
private fun PinLockNavigationEffect(
    navController: NavHostController,
    isPinLocked: Boolean,
    currentRoute: String?,
) {
    LaunchedEffect(isPinLocked, currentRoute) {
        if (
            PinLockPolicy.shouldRedirectToPinLock(
                isPinLocked = isPinLocked,
                isLockStateActive = PinLockState.isLocked.value,
                currentRoute = currentRoute,
                pinLockRoute = AppRoutes.PinLock,
            )
        ) {
            navController.navigate(AppRoutes.PinLock) {
                launchSingleTop = true
            }
        }
    }
}

@Composable
private fun IncomingDeepLinkEffect(
    navController: NavHostController,
    intent: Intent?,
    isPinLocked: Boolean,
) {
    if (isPinLocked) return
    val data = intent?.data ?: return
    val request = NavDeepLinkRequest.Builder.fromUri(data).build()
    if (!navController.graph.hasDeepLink(request)) {
        Log.w(TAG, "Deep link not in graph, ignoring: ${LogRedactor.redact(data.toString())}")
        return
    }
    LaunchedEffect(data, intent) {
        try {
            navController.handleDeepLink(intent)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Deep link not matched, ignoring: ${LogRedactor.redact(data.toString())}", e)
        }
    }
}

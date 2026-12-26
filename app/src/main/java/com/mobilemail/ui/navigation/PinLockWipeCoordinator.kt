package com.mobilemail.ui.navigation

import com.mobilemail.domain.usecase.LogoutAllParams
import com.mobilemail.domain.usecase.LogoutAllUseCase

data class PinLockWipeResult(
    val completed: Boolean,
    val postWipeCleanupStarted: Boolean = false,
)

/**
 * Координирует выход и полный локальный вайп с экрана PIN-блокировки.
 *
 * Гарантирует, что локальная очистка и удаление PIN завершаются до разблокировки
 * состояния, а сетевой этап запускается только после них. Переход на экран входа
 * выполняет общий эффект навигации после завершения локальной очистки.
 */
class PinLockWipeCoordinator(
    private val logoutAllUseCase: LogoutAllUseCase = LogoutAllUseCase(),
) {
    suspend fun execute(
        forceFullWipe: Boolean,
        params: LogoutAllParams,
        onUnlocked: () -> Unit,
        onLogoutFailed: () -> Unit,
        launchPostWipeNetworkCleanup: () -> Unit,
    ): PinLockWipeResult {
        val completed = logoutAllUseCase(
            params.copy(
                unsubscribeTopic = {},
                revokeAllTokens = {},
                shouldClearLocalCache = { forceFullWipe || params.shouldClearLocalCache() },
            )
        )
        if (!completed) {
            onLogoutFailed()
            return PinLockWipeResult(completed = false)
        }
        onUnlocked()
        launchPostWipeNetworkCleanup()
        return PinLockWipeResult(completed = true, postWipeCleanupStarted = true)
    }
}

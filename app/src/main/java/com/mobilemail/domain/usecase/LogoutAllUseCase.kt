package com.mobilemail.domain.usecase

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

data class LogoutAllParams(
    val accountIds: List<String>,
    val unsubscribeTopic: suspend (String) -> Unit,
    val revokeAllTokens: suspend () -> Unit,
    val clearAllSessions: suspend () -> Unit,
    val clearAllTokens: suspend () -> Unit,
    val clearJmapCaches: suspend () -> Unit,
    val clearPushState: suspend () -> Unit = {},
    val clearIncomingAttachmentCache: suspend () -> Unit = {},
    val clearRemoteContentAllowances: suspend () -> Unit = {},
    val clearPin: suspend () -> Boolean = { true },
    val clearDatabase: suspend () -> Unit = {},
    val shouldClearLocalCache: suspend () -> Boolean = { false },
    val clearComposeDrafts: suspend () -> Unit = {},
    val beforeLocalWipe: suspend () -> Unit = {},
)

class LogoutAllUseCase {
    suspend operator fun invoke(params: LogoutAllParams): Boolean = withContext(NonCancellable) {
        try {
            params.beforeLocalWipe()
            params.clearAllSessions()
            params.clearAllTokens()
            params.clearComposeDrafts()
            params.clearJmapCaches()
            params.clearIncomingAttachmentCache()
            params.clearRemoteContentAllowances()
            params.clearPushState()
            if (params.shouldClearLocalCache()) {
                params.clearDatabase()
            }
            if (!params.clearPin()) {
                return@withContext false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext false
        }
        params.accountIds.forEach { accountId ->
            runBestEffort { params.unsubscribeTopic(accountId) }
        }
        runBestEffort { params.revokeAllTokens() }
        true
    }

    private suspend fun runBestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // best-effort: post-wipe external cleanup failure must not block logout
        }
    }
}

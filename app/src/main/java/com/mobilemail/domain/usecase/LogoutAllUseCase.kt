package com.mobilemail.domain.usecase

data class LogoutAllParams(
    val accountIds: List<String>,
    val unsubscribeTopic: suspend (String) -> Unit,
    val revokeAllTokens: suspend () -> Unit,
    val clearAllSessions: suspend () -> Unit,
    val clearAllTokens: suspend () -> Unit,
    val clearJmapCaches: suspend () -> Unit,
    val clearPushState: suspend () -> Unit = {},
    val clearIncomingAttachmentCache: suspend () -> Unit = {},
    val clearPin: suspend () -> Boolean = { true },
    val clearDatabase: suspend () -> Unit = {},
    val shouldClearLocalCache: suspend () -> Boolean = { false },
    val clearComposeDrafts: suspend () -> Unit = {},
)

class LogoutAllUseCase {
    suspend operator fun invoke(params: LogoutAllParams): Boolean {
        params.accountIds.forEach { params.unsubscribeTopic(it) }
        try {
            params.revokeAllTokens()
        } catch (_: Exception) {
            // best-effort: revocation failure must not block local session clearing
        }
        params.clearAllSessions()
        params.clearAllTokens()
        if (!params.clearPin()) {
            return false
        }
        params.clearComposeDrafts()
        params.clearJmapCaches()
        params.clearIncomingAttachmentCache()
        params.clearPushState()
        if (params.shouldClearLocalCache()) {
            params.clearDatabase()
        }
        return true
    }
}

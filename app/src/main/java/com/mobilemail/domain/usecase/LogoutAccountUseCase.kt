package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class LogoutAccountUseCase {
    @Suppress("LongParameterList")
    suspend operator fun invoke(
        session: SavedSession,
        unsubscribeTopic: suspend (String) -> Unit,
        revokeTokens: suspend (String, String) -> Unit,
        clearTokens: suspend (String, String) -> Unit,
        clearSession: suspend () -> Unit,
        clearPushState: suspend (SavedSession) -> Unit = {},
        clearIncomingAttachmentCache: suspend (SavedSession) -> Unit = {},
        clearRemoteContentAllowances: suspend (SavedSession) -> Unit = {},
        clearLocalCache: suspend (SavedSession) -> Unit = {},
        clearJmapCache: suspend () -> Unit = {},
        clearDraft: suspend (SavedSession) -> Unit = {},
        clearPin: suspend () -> Boolean = { true }
    ): Boolean = withContext(NonCancellable) {
        unsubscribeTopic(session.accountId)
        try {
            revokeTokens(session.server, session.email)
        } catch (_: Exception) {
            // best-effort: revocation failure must not block local token clearing
        }
        clearTokens(session.server, session.email)
        clearDraft(session)
        clearIncomingAttachmentCache(session)
        clearRemoteContentAllowances(session)
        clearLocalCache(session)
        clearJmapCache()
        clearPushState(session)
        val pinCleared = clearPin()
        if (pinCleared) {
            clearSession()
        }
        pinCleared
    }
}

package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession

class LogoutAccountUseCase {
    @Suppress("LongParameterList")
    suspend operator fun invoke(
        session: SavedSession,
        unsubscribeTopic: suspend (String) -> Unit,
        revokeTokens: suspend (String, String) -> Unit,
        clearTokens: suspend (String, String) -> Unit,
        removeSavedAccount: suspend (String, String) -> SavedSession?,
        clearPushState: suspend (SavedSession) -> Unit = {},
        clearIncomingAttachmentCache: suspend (SavedSession) -> Unit = {},
        clearRemoteContentAllowances: suspend (SavedSession) -> Unit = {},
        clearLocalCache: suspend (SavedSession) -> Unit = {},
        shouldClearLocalCache: suspend () -> Boolean = { false },
        clearDraft: suspend (SavedSession) -> Unit = {}
    ): SavedSession? {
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
        if (shouldClearLocalCache()) {
            clearLocalCache(session)
        }
        val nextSession = removeSavedAccount(session.server, session.email)
        clearPushState(session)
        return nextSession
    }
}

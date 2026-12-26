package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.PushMessageTarget

class ResolvePushSessionUseCase {
    operator fun invoke(
        target: PushMessageTarget,
        currentSession: SavedSession?,
        savedAccounts: List<SavedSession>
    ): SavedSession? {
        if (currentSession != null && savedAccounts.contains(currentSession) && matches(target, currentSession)) {
            return currentSession
        }
        return savedAccounts.firstOrNull { matches(target, it) }
    }

    private fun matches(target: PushMessageTarget, session: SavedSession): Boolean {
        return (target.server == null || target.server == session.server) &&
            (target.email == null || target.email == session.email) &&
            (target.accountId == null || target.accountId == session.accountId)
    }
}

package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.util.normalizeServerUrl

class ResolvePushNavigationUseCase {
    data class RootInput(
        val currentRoute: String?,
        val pinLockRoute: String,
        val messagesPatternRoute: String,
        val target: PushMessageTarget,
        val activeSession: SavedSession?,
        val isPinLocked: Boolean = false,
    )

    sealed class RootAction {
        data object NoOp : RootAction()
        data object DiscardTarget : RootAction()
        data class NavigateToMessages(val session: SavedSession) : RootAction()
    }

    data class MessagesInput(
        val target: PushMessageTarget,
        val currentSession: SavedSession,
        val isPinLocked: Boolean = false,
    )

    sealed class MessagesAction {
        data object NoOp : MessagesAction()
        data object DiscardTarget : MessagesAction()
        data class OpenMessage(val messageId: String) : MessagesAction()
    }

    operator fun invoke(input: RootInput): RootAction {
        if (input.isPinLocked) {
            return RootAction.NoOp
        }
        if (input.currentRoute == null ||
            input.currentRoute == input.pinLockRoute ||
            input.currentRoute == input.messagesPatternRoute
        ) {
            return RootAction.NoOp
        }

        val activeSession = input.activeSession ?: return RootAction.NoOp
        return if (!matches(input.target, activeSession)) {
            RootAction.DiscardTarget
        } else {
            RootAction.NavigateToMessages(activeSession)
        }
    }

    fun resolveInMessages(input: MessagesInput): MessagesAction {
        if (input.isPinLocked) {
            return MessagesAction.NoOp
        }
        if (!matches(input.target, input.currentSession)) return MessagesAction.DiscardTarget
        return MessagesAction.OpenMessage(input.target.messageId)
    }

    private fun matches(target: PushMessageTarget, session: SavedSession): Boolean {
        val targetServer = target.server
        return (targetServer == null ||
            targetServer.normalizeServerUrl() == session.server.normalizeServerUrl()) &&
            (target.email == null || target.email == session.email) &&
            (target.accountId == null || target.accountId == session.accountId)
    }
}

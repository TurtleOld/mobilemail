package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.PushMessageTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolvePushNavigationUseCaseTest {
    private val useCase = ResolvePushNavigationUseCase()
    private val current = session("current@example.com", "current")

    @Test
    fun `root returns no-op while app is locked`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "pin-lock",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                activeSession = current
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.RootAction.NoOp)
    }

    @Test
    fun `root returns no-op without an active session`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                activeSession = null
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.RootAction.NoOp)
    }

    @Test
    fun `root navigates to messages for active session from non-message route`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                activeSession = current
            )
        )

        assertEquals(
            ResolvePushNavigationUseCase.RootAction.NavigateToMessages(current),
            action
        )
    }

    @Test
    fun `root discards target when push payload belongs to another account`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(
                    messageId = "m-1",
                    server = "https://mail.example.com",
                    email = "other@example.com",
                    accountId = "other-acc"
                ),
                activeSession = current
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.RootAction.DiscardTarget)
    }

    @Test
    fun `root discards target when push server differs from active session`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(
                    messageId = "m-1",
                    server = "https://other.example.com",
                    email = current.email,
                    accountId = current.accountId
                ),
                activeSession = current
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.RootAction.DiscardTarget)
    }

    @Test
    fun `messages action discards target for another account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(
                    messageId = "m-1",
                    server = current.server,
                    email = "other@example.com",
                    accountId = "other-acc"
                ),
                currentSession = current
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.MessagesAction.DiscardTarget)
    }

    @Test
    fun `messages action opens message for current account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                currentSession = current
            )
        )

        assertEquals(
            ResolvePushNavigationUseCase.MessagesAction.OpenMessage("m-1"),
            action
        )
    }

    private fun session(email: String, accountId: String): SavedSession {
        return SavedSession(
            server = "https://mail.example.com",
            email = email,
            accountId = accountId
        )
    }
}

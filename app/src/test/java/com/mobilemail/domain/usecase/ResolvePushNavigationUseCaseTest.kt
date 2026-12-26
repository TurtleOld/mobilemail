package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNavigationStore
import com.mobilemail.ui.navigation.executeMessagesPushNavigation
import com.mobilemail.ui.navigation.executeRootPushNavigation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolvePushNavigationUseCaseTest {
    private val useCase = ResolvePushNavigationUseCase()
    private val current = session("current@example.com", "current")
    private val other = session("other@example.com", "other")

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
    fun `root returns no-op when isPinLocked is true even on non-pin route`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                activeSession = current,
                isPinLocked = true,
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
    fun `messages action returns no-op while app is locked without opening message`() {
        val otherAccountAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                currentSession = current,
                isPinLocked = true,
            )
        )
        val sameAccountAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                currentSession = current,
                isPinLocked = true,
            )
        )

        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, otherAccountAction)
        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, sameAccountAction)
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
    fun `messages action discards target when target session does not match current account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-42", accountId = "removed-account"),
                currentSession = current,
                isPinLocked = false,
            )
        )

        assertEquals(ResolvePushNavigationUseCase.MessagesAction.DiscardTarget, action)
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

    @Test
    fun `pending target stays in PushNavigationStore while locked and is delivered after unlock`() = runTest {
        val target = PushMessageTarget(messageId = "m-deferred", accountId = current.accountId)
        PushNavigationStore.clear()
        PushNavigationStore.publish(target)
        var locked = true
        val activeSession = current
        val navigated = mutableListOf<SavedSession>()

        val deliveredWhileLocked = executeRootPushNavigation(
            currentRoute = "settings/{server}/{email}",
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            isPinLocked = { locked },
            getActiveSession = { activeSession },
            resolvePushNavigationUseCase = useCase,
            navigateToMessages = { navigated += it },
            clearTarget = PushNavigationStore::clear,
        )

        assertFalse(deliveredWhileLocked)
        assertTrue(navigated.isEmpty())
        assertEquals(target, PushNavigationStore.pendingTarget.value)

        locked = false
        val deliveredAfterUnlock = executeRootPushNavigation(
            currentRoute = "settings/{server}/{email}",
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            isPinLocked = { locked },
            getActiveSession = { activeSession },
            resolvePushNavigationUseCase = useCase,
            navigateToMessages = { navigated += it },
            clearTarget = PushNavigationStore::clear,
        )

        assertTrue(deliveredAfterUnlock)
        assertEquals(listOf(current), navigated)
        assertNull(PushNavigationStore.pendingTarget.value)
    }

    @Test
    fun `root push handler discards target for another account`() = runTest {
        val target = PushMessageTarget(messageId = "m-foreign", accountId = other.accountId)
        PushNavigationStore.clear()
        PushNavigationStore.publish(target)
        val navigated = mutableListOf<SavedSession>()

        val delivered = executeRootPushNavigation(
            currentRoute = "settings/{server}/{email}",
            target = target,
            isPinLocked = { false },
            getActiveSession = { current },
            resolvePushNavigationUseCase = useCase,
            navigateToMessages = { navigated += it },
            clearTarget = PushNavigationStore::clear,
        )

        assertFalse(delivered)
        assertTrue(navigated.isEmpty())
        assertNull(PushNavigationStore.pendingTarget.value)
    }

    @Test
    fun `messages push handler defers opening and clearing target until unlocked`() = runTest {
        val target = PushMessageTarget(messageId = "m-open", accountId = current.accountId)
        PushNavigationStore.clear()
        PushNavigationStore.publish(target)
        var locked = true
        val openedMessages = mutableListOf<Pair<SavedSession, String>>()

        val deliveredWhileLocked = executeMessagesPushNavigation(
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            currentSession = current,
            isPinLocked = { locked },
            resolvePushNavigationUseCase = useCase,
            navigateToMessage = { session, messageId -> openedMessages += session to messageId },
            clearTarget = PushNavigationStore::clear,
        )

        assertFalse(deliveredWhileLocked)
        assertTrue(openedMessages.isEmpty())
        assertEquals(target, PushNavigationStore.pendingTarget.value)

        locked = false
        val deliveredAfterUnlock = executeMessagesPushNavigation(
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            currentSession = current,
            isPinLocked = { locked },
            resolvePushNavigationUseCase = useCase,
            navigateToMessage = { session, messageId -> openedMessages += session to messageId },
            clearTarget = PushNavigationStore::clear,
        )

        assertTrue(deliveredAfterUnlock)
        assertEquals(listOf(current to "m-open"), openedMessages)
        assertNull(PushNavigationStore.pendingTarget.value)
    }

    @Test
    fun `messages push handler discards target for another account`() = runTest {
        val target = PushMessageTarget(messageId = "m-foreign", accountId = other.accountId)
        PushNavigationStore.clear()
        PushNavigationStore.publish(target)
        val openedMessages = mutableListOf<Pair<SavedSession, String>>()

        val delivered = executeMessagesPushNavigation(
            target = target,
            currentSession = current,
            isPinLocked = { false },
            resolvePushNavigationUseCase = useCase,
            navigateToMessage = { session, messageId -> openedMessages += session to messageId },
            clearTarget = PushNavigationStore::clear,
        )

        assertFalse(delivered)
        assertTrue(openedMessages.isEmpty())
        assertNull(PushNavigationStore.pendingTarget.value)
    }

    private fun session(email: String, accountId: String): SavedSession {
        return SavedSession(
            server = "https://mail.example.com",
            email = email,
            accountId = accountId
        )
    }
}

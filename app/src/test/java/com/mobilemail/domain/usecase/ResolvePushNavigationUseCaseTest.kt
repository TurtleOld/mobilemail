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
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                activeSession = current,
                savedAccounts = listOf(other),
                isPinLocked = true,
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
                savedAccounts = listOf(other),
                isPinLocked = true,
            )
        )

        assertTrue(action is ResolvePushNavigationUseCase.RootAction.NoOp)
    }

    @Test
    fun `messages action returns no-op while app is locked without switching account or opening message`() {
        val otherAccountAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                currentSession = current,
                savedAccounts = listOf(other),
                isPinLocked = true,
            )
        )
        val sameAccountAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                currentSession = current,
                savedAccounts = listOf(other),
                isPinLocked = true,
            )
        )

        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, otherAccountAction)
        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, sameAccountAction)
    }

    @Test
    fun `messages action proceeds after unlock for the same target`() {
        val target = PushMessageTarget(messageId = "m-42", accountId = other.accountId)
        val lockedAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = target,
                currentSession = current,
                savedAccounts = listOf(other),
                isPinLocked = true,
            )
        )
        val unlockedAction = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = target,
                currentSession = current,
                savedAccounts = listOf(other),
                isPinLocked = false,
            )
        )

        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, lockedAction)
        assertEquals(
            ResolvePushNavigationUseCase.MessagesAction.SwitchSessionAndOpenInbox(other),
            unlockedAction
        )
    }

    @Test
    fun `messages action returns no-op when target session does not match any saved account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-42", accountId = "removed-account"),
                currentSession = current,
                savedAccounts = listOf(other),
                isPinLocked = false,
            )
        )

        assertEquals(ResolvePushNavigationUseCase.MessagesAction.NoOp, action)
    }

    @Test
    fun `root navigates to messages for resolved push session from non-message route`() {
        val action = useCase(
            ResolvePushNavigationUseCase.RootInput(
                currentRoute = "settings/{server}/{email}",
                pinLockRoute = "pin-lock",
                messagesPatternRoute = "messages/{server}/{email}/{accountId}",
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                activeSession = current,
                savedAccounts = listOf(other)
            )
        )

        assertEquals(
            ResolvePushNavigationUseCase.RootAction.NavigateToMessages(other),
            action
        )
    }

    @Test
    fun `messages action switches session when push belongs to another account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = other.accountId),
                currentSession = current,
                savedAccounts = listOf(other)
            )
        )

        assertEquals(
            ResolvePushNavigationUseCase.MessagesAction.SwitchSessionAndOpenInbox(other),
            action
        )
    }

    @Test
    fun `messages action opens message when push belongs to current saved account`() {
        val action = useCase.resolveInMessages(
            ResolvePushNavigationUseCase.MessagesInput(
                target = PushMessageTarget(messageId = "m-1", accountId = current.accountId),
                currentSession = current,
                savedAccounts = listOf(current, other)
            )
        )

        assertEquals(
            ResolvePushNavigationUseCase.MessagesAction.OpenMessage("m-1"),
            action
        )
    }

    @Test
    fun `pending target stays in PushNavigationStore while locked and is delivered after unlock`() = runTest {
        val target = PushMessageTarget(messageId = "m-deferred", accountId = other.accountId)
        PushNavigationStore.clear()
        PushNavigationStore.publish(target)
        var locked = true
        var activeSession: SavedSession? = current
        val navigated = mutableListOf<SavedSession>()

        val deliveredWhileLocked = executeRootPushNavigation(
            currentRoute = "settings/{server}/{email}",
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            isPinLocked = { locked },
            getActiveSession = { activeSession },
            getSavedAccounts = { listOf(current, other) },
            setActiveSessionIfUnlocked = { session, checkLocked ->
                if (checkLocked()) {
                    false
                } else {
                    activeSession = session
                    true
                }
            },
            resolvePushNavigationUseCase = useCase,
            navigateToMessages = { navigated += it },
            clearTarget = PushNavigationStore::clear,
        )

        assertFalse(deliveredWhileLocked)
        assertEquals(current, activeSession)
        assertTrue(navigated.isEmpty())
        assertEquals(target, PushNavigationStore.pendingTarget.value)

        locked = false
        val deliveredAfterUnlock = executeRootPushNavigation(
            currentRoute = "settings/{server}/{email}",
            target = requireNotNull(PushNavigationStore.pendingTarget.value),
            isPinLocked = { locked },
            getActiveSession = { activeSession },
            getSavedAccounts = { listOf(current, other) },
            setActiveSessionIfUnlocked = { session, checkLocked ->
                if (checkLocked()) {
                    false
                } else {
                    activeSession = session
                    true
                }
            },
            resolvePushNavigationUseCase = useCase,
            navigateToMessages = { navigated += it },
            clearTarget = PushNavigationStore::clear,
        )

        assertTrue(deliveredAfterUnlock)
        assertEquals(other, activeSession)
        assertEquals(listOf(other), navigated)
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
            savedAccounts = listOf(current, other),
            isPinLocked = { locked },
            resolvePushNavigationUseCase = useCase,
            setActiveSessionIfUnlocked = { _, checkLocked -> !checkLocked() },
            navigateToInbox = {},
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
            savedAccounts = listOf(current, other),
            isPinLocked = { locked },
            resolvePushNavigationUseCase = useCase,
            setActiveSessionIfUnlocked = { _, checkLocked -> !checkLocked() },
            navigateToInbox = {},
            navigateToMessage = { session, messageId -> openedMessages += session to messageId },
            clearTarget = PushNavigationStore::clear,
        )

        assertTrue(deliveredAfterUnlock)
        assertEquals(listOf(current to "m-open"), openedMessages)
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

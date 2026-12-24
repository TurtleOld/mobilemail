package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.notifications.FakePushNotificationBoundary
import com.mobilemail.notifications.InMemoryNtfyCursorPreferences
import com.mobilemail.notifications.NtfyCursorStore
import com.mobilemail.notifications.NtfyPushStateCleaner
import com.mobilemail.notifications.NtfyTopics
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNotificationDispatcher
import com.mobilemail.notifications.PushPayload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoutAllUseCaseTest {
    private val useCase = LogoutAllUseCase()

    @Test
    fun `invoke unsubscribes revokes and clears state in order`() = runTest {
        val calls = mutableListOf<String>()
        val accountIds = listOf("acc-1", "acc-2")

        useCase(LogoutAllParams(
            accountIds = accountIds,
            unsubscribeTopic = { id -> calls += "unsubscribe:$id" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
        ))

        assertEquals(
            listOf(
                "unsubscribe:acc-1",
                "unsubscribe:acc-2",
                "revokeAll",
                "clearSessions",
                "clearTokens",
                "clearCaches"
            ),
            calls
        )
    }

    @Test
    fun `invoke clears state even when revokeAllTokens throws`() = runTest {
        val calls = mutableListOf<String>()

        useCase(LogoutAllParams(
            accountIds = listOf("acc-1"),
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { throw java.io.IOException("network error") },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
        ))

        assertEquals(
            listOf("unsubscribe", "clearSessions", "clearTokens", "clearCaches"),
            calls
        )
    }

    @Test
    fun `invoke clears database when cache cleanup preference is enabled`() = runTest {
        val calls = mutableListOf<String>()

        useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
            clearDatabase = { calls += "clearDatabase" },
            shouldClearLocalCache = { true },
        ))

        assertEquals(
            listOf("revokeAll", "clearSessions", "clearTokens", "clearCaches", "clearDatabase"),
            calls
        )
    }

    @Test
    fun `invoke clears all cursors and notifications after removing sessions even when revocation fails`() = runTest {
        val firstTopic = NtfyTopics.forAccount("acc-1")
        val secondTopic = NtfyTopics.forAccount("acc-2")
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(firstTopic, "e-1")
        cursorStore.save(secondTopic, "e-2")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        dispatcher.show(payload("acc-1", "m-1"), null, null, NotificationPrivacyMode.SHOW_DETAILS)
        dispatcher.show(payload("acc-2", "m-2"), null, null, NotificationPrivacyMode.SHOW_DETAILS)
        val cleaner = NtfyPushStateCleaner(cursorStore, dispatcher)
        var pushStatePresentBeforeCleanup = false

        useCase(LogoutAllParams(
            accountIds = listOf("acc-1", "acc-2"),
            unsubscribeTopic = {},
            revokeAllTokens = { throw java.io.IOException("network error") },
            clearAllSessions = {
                pushStatePresentBeforeCleanup =
                    cursorStore.get(firstTopic) != null && boundary.activeMessageIds().isNotEmpty()
            },
            clearAllTokens = {},
            clearJmapCaches = {},
            clearPushState = { cleaner.clearAll() }
        ))

        assertTrue(pushStatePresentBeforeCleanup)
        assertNull(cursorStore.get(firstTopic))
        assertNull(cursorStore.get(secondTopic))
        assertTrue(boundary.activeMessageIds().isEmpty())
    }

    @Test
    fun `invoke clears push state for data reset without accounts`() = runTest {
        val topic = NtfyTopics.forAccount("acc-1")
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-1")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        dispatcher.show(payload("acc-1", "m-1"), null, null, NotificationPrivacyMode.SHOW_DETAILS)
        val cleaner = NtfyPushStateCleaner(cursorStore, dispatcher)

        useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = {},
            revokeAllTokens = {},
            clearAllSessions = {},
            clearAllTokens = {},
            clearJmapCaches = {},
            clearPushState = { cleaner.clearAll() }
        ))

        assertNull(cursorStore.get(topic))
        assertTrue(boundary.activeMessageIds().isEmpty())
    }

    @Test
    fun `invoke clears incoming attachment cache on logout all`() = runTest {
        val calls = mutableListOf<String>()

        useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
            clearIncomingAttachmentCache = { calls += "clearIncoming" },
        ))

        assertEquals(
            listOf("revokeAll", "clearSessions", "clearTokens", "clearCaches", "clearIncoming"),
            calls
        )
    }

    @Test
    fun `invoke stops before clearing mail cache when clearPin fails`() = runTest {
        val calls = mutableListOf<String>()

        val completed = useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearPin = {
                calls += "clearPin"
                false
            },
            clearComposeDrafts = { calls += "clearDrafts" },
            clearJmapCaches = { calls += "clearCaches" },
            clearIncomingAttachmentCache = { calls += "clearIncoming" },
            clearPushState = { calls += "clearPush" },
            clearDatabase = { calls += "clearDatabase" },
            shouldClearLocalCache = { true },
        ))

        assertFalse(completed)
        assertEquals(
            listOf("revokeAll", "clearSessions", "clearTokens", "clearPin"),
            calls
        )
    }

    @Test
    fun `invoke clears compose drafts even when local cache preference is off`() = runTest {
        val calls = mutableListOf<String>()

        useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = {},
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
            clearComposeDrafts = { calls += "clearDrafts" },
            shouldClearLocalCache = { false }
        ))

        assertEquals(
            listOf("revokeAll", "clearSessions", "clearTokens", "clearDrafts", "clearCaches"),
            calls
        )
    }

    private fun payload(accountId: String, messageId: String): PushPayload {
        return PushPayload(
            target = PushMessageTarget(
                messageId = messageId,
                server = "https://mail.example.com",
                email = "user@example.com",
                accountId = accountId
            ),
            subject = "Subject $messageId"
        )
    }
}

package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.FakePushNotificationBoundary
import com.mobilemail.notifications.NtfyCursorStore
import com.mobilemail.notifications.NtfyPushStateCleaner
import com.mobilemail.notifications.NtfyTopics
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNotificationDispatcher
import com.mobilemail.notifications.PushPayload
import com.mobilemail.notifications.InMemoryNtfyCursorPreferences
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogoutAccountUseCaseTest {
    private val useCase = LogoutAccountUseCase()

    @Test
    fun `invoke unsubscribes revokes clears tokens and removes account in order`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()
        val expectedNext = SavedSession("https://mail.example.com", "other@example.com", "acc-2")

        val result = useCase(
            session = session,
            unsubscribeTopic = { accountId ->
                calls += "unsubscribe:$accountId"
            },
            revokeTokens = { server, email ->
                calls += "revoke:$server:$email"
            },
            clearTokens = { server, email ->
                calls += "clear:$server:$email"
            },
            removeSavedAccount = { server, email ->
                calls += "remove:$server:$email"
                expectedNext
            }
        )

        assertEquals(
            listOf(
                "unsubscribe:acc-1",
                "revoke:https://mail.example.com:user@example.com",
                "clear:https://mail.example.com:user@example.com",
                "remove:https://mail.example.com:user@example.com"
            ),
            calls
        )
        assertEquals(expectedNext, result)
    }

    @Test
    fun `invoke clears tokens even when revokeTokens throws`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> throw java.io.IOException("network error") },
            clearTokens = { _, _ -> calls += "clear" },
            removeSavedAccount = { _, _ -> null }
        )

        // revocation failure must not prevent token clearing
        assertEquals(listOf("unsubscribe", "clear"), calls)
    }

    @Test
    fun `invoke clears local cache when preference is enabled`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> calls += "revoke" },
            clearTokens = { _, _ -> calls += "clearTokens" },
            removeSavedAccount = { _, _ ->
                calls += "remove"
                null
            },
            clearLocalCache = { clearedSession ->
                calls += "clearCache:${clearedSession.server}:${clearedSession.email}"
            },
            shouldClearLocalCache = { true }
        )

        assertEquals(
            listOf(
                "unsubscribe",
                "revoke",
                "clearTokens",
                "clearCache:https://mail.example.com:user@example.com",
                "remove"
            ),
            calls
        )
    }

    @Test
    fun `invoke clears account cursor and notifications after removing account even when revocation fails`() = runTest {
        val removedTopic = NtfyTopics.forAccount("acc-1")
        val keptTopic = NtfyTopics.forAccount("acc-2")
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(removedTopic, "e-1")
        cursorStore.save(keptTopic, "e-2")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        dispatcher.show(payload("acc-1", "m-1"), null, null, NotificationPrivacyMode.SHOW_DETAILS)
        dispatcher.show(payload("acc-2", "m-2"), null, null, NotificationPrivacyMode.SHOW_DETAILS)
        val cleaner = NtfyPushStateCleaner(cursorStore, dispatcher)
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")

        useCase(
            session = session,
            unsubscribeTopic = {},
            revokeTokens = { _, _ -> throw java.io.IOException("network error") },
            clearTokens = { _, _ -> },
            removeSavedAccount = { _, _ ->
                assertEquals("e-1", cursorStore.get(removedTopic))
                assertEquals(setOf("m-1", "m-2"), boundary.activeMessageIds().toSet())
                null
            },
            clearPushState = { loggedOutSession -> cleaner.clearAccount(loggedOutSession.accountId) }
        )

        assertNull(cursorStore.get(removedTopic))
        assertEquals("e-2", cursorStore.get(keptTopic))
        assertEquals(listOf("m-2"), boundary.activeMessageIds())
    }

    @Test
    fun `invoke clears incoming attachment cache even when local cache preference is off`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> calls += "revoke" },
            clearTokens = { _, _ -> calls += "clearTokens" },
            removeSavedAccount = { _, _ -> null },
            clearIncomingAttachmentCache = { clearedSession ->
                calls += "clearIncoming:${clearedSession.server}:${clearedSession.email}"
            },
            shouldClearLocalCache = { false }
        )

        assertEquals(
            listOf(
                "unsubscribe",
                "revoke",
                "clearTokens",
                "clearIncoming:https://mail.example.com:user@example.com"
            ),
            calls
        )
    }

    @Test
    fun `invoke clears local draft even when local cache preference is off`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = {},
            revokeTokens = { _, _ -> },
            clearTokens = { _, _ -> },
            removeSavedAccount = { _, _ -> null },
            shouldClearLocalCache = { false },
            clearDraft = { clearedSession ->
                calls += "clearDraft:${clearedSession.server}:${clearedSession.email}"
            }
        )

        assertEquals(listOf("clearDraft:https://mail.example.com:user@example.com"), calls)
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

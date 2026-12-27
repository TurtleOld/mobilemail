@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.FakePushNotificationBoundary
import com.mobilemail.notifications.NtfyCursorStore
import com.mobilemail.notifications.NtfyPushStateCleaner
import com.mobilemail.notifications.NtfyTopicPattern
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNotificationDispatcher
import com.mobilemail.notifications.PushPayload
import com.mobilemail.notifications.InMemoryNtfyCursorPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoutAccountUseCaseTest {
    private val useCase = LogoutAccountUseCase()

    @Test
    fun `invoke unsubscribes revokes clears tokens and clears session in order`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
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
            clearSession = {
                calls += "clearSession"
            }
        )

        assertEquals(
            listOf(
                "unsubscribe:acc-1",
                "revoke:https://mail.example.com:user@example.com",
                "clear:https://mail.example.com:user@example.com",
                "clearSession"
            ),
            calls
        )
    }

    @Test
    fun `invoke completes cleanup when caller is cancelled mid-flight`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var clearedTokens = false
        var clearedSession = false

        val job = launch {
            useCase(
                session = session,
                unsubscribeTopic = {},
                revokeTokens = { _, _ ->
                    started.complete(Unit)
                    release.await()
                },
                clearTokens = { _, _ -> clearedTokens = true },
                clearSession = { clearedSession = true }
            )
        }
        started.await()
        job.cancel()
        release.complete(Unit)
        advanceUntilIdle()

        assertTrue(clearedTokens)
        assertTrue(clearedSession)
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
            clearSession = {}
        )

        // revocation failure must not prevent token clearing
        assertEquals(listOf("unsubscribe", "clear"), calls)
    }

    @Test
    fun `invoke always clears local cache`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> calls += "revoke" },
            clearTokens = { _, _ -> calls += "clearTokens" },
            clearSession = { calls += "remove" },
            clearLocalCache = { clearedSession ->
                calls += "clearCache:${clearedSession.server}:${clearedSession.email}"
            }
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
        val removedTopic = NtfyTopicPattern.forAccount("acc-1")
        val keptTopic = NtfyTopicPattern.forAccount("acc-2")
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
            clearTokens = { _, _ ->
                assertEquals("e-1", cursorStore.get(removedTopic))
                assertEquals(setOf("m-1", "m-2"), boundary.activeMessageIds().toSet())
            },
            clearSession = {},
            clearPushState = { loggedOutSession -> cleaner.clearAccount(loggedOutSession.accountId) }
        )

        assertNull(cursorStore.get(removedTopic))
        assertEquals("e-2", cursorStore.get(keptTopic))
        assertEquals(listOf("m-2"), boundary.activeMessageIds())
    }

    @Test
    fun `invoke clears incoming attachment cache`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> calls += "revoke" },
            clearTokens = { _, _ -> calls += "clearTokens" },
            clearSession = {},
            clearIncomingAttachmentCache = { clearedSession ->
                calls += "clearIncoming:${clearedSession.server}:${clearedSession.email}"
            }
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
    fun `invoke clears local draft`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        useCase(
            session = session,
            unsubscribeTopic = {},
            revokeTokens = { _, _ -> },
            clearTokens = { _, _ -> },
            clearSession = {},
            clearDraft = { clearedSession ->
                calls += "clearDraft:${clearedSession.server}:${clearedSession.email}"
            }
        )

        assertEquals(listOf("clearDraft:https://mail.example.com:user@example.com"), calls)
    }

    @Test
    fun `invoke clears local data before clearing pin and clears session only on success`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        val result = useCase(
            session = session,
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeTokens = { _, _ -> calls += "revoke" },
            clearTokens = { _, _ -> calls += "clearTokens" },
            clearDraft = { calls += "clearDraft" },
            clearIncomingAttachmentCache = { calls += "clearIncoming" },
            clearRemoteContentAllowances = { calls += "clearRemote" },
            clearLocalCache = { calls += "clearLocalCache" },
            clearJmapCache = { calls += "clearJmapCache" },
            clearSession = { calls += "clearSession" },
            clearPushState = { calls += "clearPushState" },
            clearPin = {
                calls += "clearPin"
                true
            }
        )

        assertTrue(result)
        assertEquals(
            listOf(
                "unsubscribe",
                "revoke",
                "clearTokens",
                "clearDraft",
                "clearIncoming",
                "clearRemote",
                "clearLocalCache",
                "clearJmapCache",
                "clearPushState",
                "clearPin",
                "clearSession"
            ),
            calls
        )
    }

    @Test
    fun `invoke returns false and keeps session when pin clear fails after local cleanup`() = runTest {
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")
        val calls = mutableListOf<String>()

        val result = useCase(
            session = session,
            unsubscribeTopic = {},
            revokeTokens = { _, _ -> },
            clearTokens = { _, _ -> },
            clearLocalCache = { calls += "clearLocalCache" },
            clearSession = { calls += "clearSession" },
            clearPin = {
                calls += "clearPin"
                false
            }
        )

        assertFalse(result)
        assertEquals(listOf("clearLocalCache", "clearPin"), calls)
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

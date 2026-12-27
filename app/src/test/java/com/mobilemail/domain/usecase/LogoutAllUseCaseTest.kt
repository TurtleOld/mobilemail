@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.domain.usecase

import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.notifications.FakePushNotificationBoundary
import com.mobilemail.notifications.InMemoryNtfyCursorPreferences
import com.mobilemail.notifications.NtfyCursorStore
import com.mobilemail.notifications.NtfyPushStateCleaner
import com.mobilemail.notifications.NtfyTopicPattern
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNotificationDispatcher
import com.mobilemail.notifications.PushPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoutAllUseCaseTest {
    private val useCase = LogoutAllUseCase()

    @Test
    fun `invoke clears local state before clearPin and runs external cleanup after`() = runTest {
        val calls = mutableListOf<String>()
        val accountIds = listOf("acc-1", "acc-2")

        val completed = useCase(LogoutAllParams(
            accountIds = accountIds,
            unsubscribeTopic = { id -> calls += "unsubscribe:$id" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearComposeDrafts = { calls += "clearDrafts" },
            clearJmapCaches = { calls += "clearCaches" },
            clearIncomingAttachmentCache = { calls += "clearIncoming" },
            clearPushState = { calls += "clearPush" },
            clearDatabase = { calls += "clearDatabase" },
            shouldClearLocalCache = { true },
            clearPin = {
                calls += "clearPin"
                true
            },
        ))

        assertTrue(completed)
        assertEquals(
            listOf(
                "clearSessions",
                "clearTokens",
                "clearDrafts",
                "clearCaches",
                "clearIncoming",
                "clearPush",
                "clearDatabase",
                "clearPin",
                "unsubscribe:acc-1",
                "unsubscribe:acc-2",
                "revokeAll",
            ),
            calls
        )
    }

    @Test
    fun `invoke completes cleanup when caller is cancelled mid-flight`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var clearedPin = false
        var clearedDatabase = false

        val job = launch {
            useCase(LogoutAllParams(
                accountIds = emptyList(),
                unsubscribeTopic = {},
                revokeAllTokens = {},
                clearAllSessions = {},
                clearAllTokens = {
                    started.complete(Unit)
                    release.await()
                },
                clearJmapCaches = {},
                clearDatabase = {
                    clearedDatabase = true
                },
                shouldClearLocalCache = { true },
                clearPin = {
                    clearedPin = true
                    true
                },
            ))
        }
        started.await()
        job.cancel()
        release.complete(Unit)
        advanceUntilIdle()

        assertTrue(clearedPin)
        assertTrue(clearedDatabase)
    }

    @Test
    fun `invoke clears state even when revokeAllTokens throws`() = runTest {
        val calls = mutableListOf<String>()

        val completed = useCase(LogoutAllParams(
            accountIds = listOf("acc-1"),
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { throw java.io.IOException("network error") },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = { calls += "clearTokens" },
            clearJmapCaches = { calls += "clearCaches" },
        ))

        assertTrue(completed)
        assertEquals(
            listOf("clearSessions", "clearTokens", "clearCaches", "unsubscribe"),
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
            listOf("clearSessions", "clearTokens", "clearCaches", "clearDatabase", "revokeAll"),
            calls
        )
    }

    @Test
    fun `invoke clears all cursors and notifications after removing sessions even when revocation fails`() = runTest {
        val firstTopic = NtfyTopicPattern.forAccount("acc-1")
        val secondTopic = NtfyTopicPattern.forAccount("acc-2")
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
        val topic = NtfyTopicPattern.forAccount("acc-1")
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
            listOf("clearSessions", "clearTokens", "clearCaches", "clearIncoming", "revokeAll"),
            calls
        )
    }

    @Test
    fun `invoke clears local data and skips external revocation when clearPin fails`() = runTest {
        val calls = mutableListOf<String>()

        val completed = useCase(LogoutAllParams(
            accountIds = listOf("acc-1"),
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
            listOf(
                "clearSessions",
                "clearTokens",
                "clearDrafts",
                "clearCaches",
                "clearIncoming",
                "clearPush",
                "clearDatabase",
                "clearPin",
            ),
            calls
        )
    }

    @Test
    fun `invoke returns false and does not clearPin when mandatory local cleanup throws`() = runTest {
        val calls = mutableListOf<String>()

        val completed = useCase(LogoutAllParams(
            accountIds = listOf("acc-1"),
            beforeLocalWipe = { calls += "beforeLocalWipe" },
            unsubscribeTopic = { calls += "unsubscribe" },
            revokeAllTokens = { calls += "revokeAll" },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = {
                calls += "clearTokens"
                error("token store clear failed")
            },
            clearComposeDrafts = { calls += "clearDrafts" },
            clearJmapCaches = { calls += "clearCaches" },
            clearIncomingAttachmentCache = { calls += "clearIncoming" },
            clearPushState = { calls += "clearPush" },
            clearDatabase = { calls += "clearDatabase" },
            shouldClearLocalCache = { true },
            clearPin = {
                calls += "clearPin"
                true
            },
        ))

        assertFalse(completed)
        assertEquals(listOf("beforeLocalWipe", "clearSessions", "clearTokens"), calls)
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun `invoke rethrows CancellationException from revokeAllTokens`() = runTest {
        useCase(LogoutAllParams(
            accountIds = emptyList(),
            unsubscribeTopic = {},
            revokeAllTokens = { throw kotlinx.coroutines.CancellationException("cancelled") },
            clearAllSessions = {},
            clearAllTokens = {},
            clearJmapCaches = {},
        ))
    }

    @Test
    fun `invoke runs beforeLocalWipe before local cleanup and invalidates WipeEpoch`() = runTest {
        val calls = mutableListOf<String>()
        val inFlightEpoch = com.mobilemail.data.security.WipeEpoch.current()
        var epochValidDuringTokenClear = true

        val completed = useCase(LogoutAllParams(
            accountIds = listOf("acc-1"),
            beforeLocalWipe = {
                calls += "beforeLocalWipe"
                com.mobilemail.data.security.WipeEpoch.advance()
            },
            clearAllSessions = { calls += "clearSessions" },
            clearAllTokens = {
                epochValidDuringTokenClear = com.mobilemail.data.security.WipeEpoch.isCurrent(inFlightEpoch)
                calls += "clearTokens"
            },
            clearJmapCaches = { calls += "clearCaches" },
            clearPin = {
                calls += "clearPin"
                true
            },
            unsubscribeTopic = { calls += "unsubscribe:$it" },
            revokeAllTokens = { calls += "revokeAll" },
        ))

        assertTrue(completed)
        assertFalse(epochValidDuringTokenClear)
        assertEquals(
            listOf("beforeLocalWipe", "clearSessions", "clearTokens", "clearCaches", "clearPin", "unsubscribe:acc-1", "revokeAll"),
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
            listOf("clearSessions", "clearTokens", "clearDrafts", "clearCaches", "revokeAll"),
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

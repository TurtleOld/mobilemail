package com.mobilemail.notifications

import com.mobilemail.data.preferences.NotificationPrivacyMode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyPushProcessorTest {
    private val topic = NtfyTopicPattern.forAccount("acc-1")

    @Test
    fun `process publishes each event before acknowledging it`() = runTest {
        val calls = mutableListOf<String>()
        val events = listOf(
            envelope(id = "e-1", messageId = "m-1"),
            envelope(id = "e-2", messageId = "m-2")
        )

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { events },
            publish = { resolved ->
                calls += "publish:${resolved.payload.target.messageId}"
                PushPublishResult.PUBLISHED
            },
            acknowledge = { eventId -> calls += "ack:$eventId" },
            isSessionActive = { true }
        )

        assertEquals(
            listOf("publish:m-1", "ack:e-1", "publish:m-2", "ack:e-2"),
            calls
        )
    }

    @Test
    fun `process does not acknowledge event when publication fails`() = runTest {
        val calls = mutableListOf<String>()
        val events = listOf(envelope(id = "e-1", messageId = "m-1"))

        val result = runCatching {
            NtfyPushProcessor.process(
                topic = topic,
                fetchPending = { events },
                publish = {
                    calls += "publish:${it.payload.target.messageId}"
                    error("notification publishing failed")
                },
                acknowledge = { eventId -> calls += "ack:$eventId" },
                isSessionActive = { true }
            )
        }

        assertTrue(result.isFailure)
        assertEquals(listOf("publish:m-1"), calls)
    }

    @Test
    fun `process does not advance cursor when notification permission is denied`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary(hasPermission = false)
        val dispatcher = PushNotificationDispatcher(boundary)
        val events = listOf(
            envelope(id = "e-1", messageId = "m-1"),
            envelope(id = "e-2", messageId = "m-2")
        )

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { events },
            publish = { resolved -> publish(dispatcher, resolved) },
            acknowledge = { eventId -> cursorStore.save(topic, eventId) },
            isSessionActive = { true }
        )

        assertEquals("e-previous", cursorStore.get(topic))
        assertTrue(boundary.postedKeys.isEmpty())
    }

    @Test
    fun `process does not advance cursor when app notifications are disabled`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary(
            hasPermission = true,
            notificationsEnabled = false,
            channelEnabled = true
        )
        val dispatcher = PushNotificationDispatcher(boundary)
        var publishResult: PushPublishResult? = null

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { listOf(envelope(id = "e-1", messageId = "m-1")) },
            publish = { resolved ->
                publish(dispatcher, resolved).also { publishResult = it }
            },
            acknowledge = { eventId -> cursorStore.save(topic, eventId) },
            isSessionActive = { true }
        )

        assertEquals(PushPublishResult.SKIPPED_DISABLED, publishResult)
        assertEquals("e-previous", cursorStore.get(topic))
        assertTrue(boundary.postedKeys.isEmpty())
    }

    @Test
    fun `process does not advance cursor when notification channel is disabled`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary(channelEnabled = false)
        val dispatcher = PushNotificationDispatcher(boundary)
        var publishResult: PushPublishResult? = null

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { listOf(envelope(id = "e-1", messageId = "m-1")) },
            publish = { resolved ->
                publish(dispatcher, resolved).also { publishResult = it }
            },
            acknowledge = { eventId -> cursorStore.save(topic, eventId) },
            isSessionActive = { true }
        )

        assertEquals(PushPublishResult.SKIPPED_DISABLED, publishResult)
        assertEquals("e-previous", cursorStore.get(topic))
        assertTrue(boundary.postedKeys.isEmpty())
    }

    @Test
    fun `process does not notify or acknowledge after session is removed`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { listOf(envelope(id = "e-1", messageId = "m-1")) },
            publish = { resolved -> publish(dispatcher, resolved) },
            acknowledge = { eventId -> cursorStore.save(topic, eventId) },
            isSessionActive = { false }
        )

        assertEquals("e-previous", cursorStore.get(topic))
        assertTrue(boundary.postedKeys.isEmpty())
    }

    @Test
    fun `process does not acknowledge if session disappears between publish and ack`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        var checks = 0

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { listOf(envelope(id = "e-1", messageId = "m-1")) },
            publish = { resolved -> publish(dispatcher, resolved) },
            acknowledge = { eventId -> cursorStore.save(topic, eventId) },
            isSessionActive = { checks++ == 0 }
        )

        assertEquals(1, boundary.activeMessageIds().size)
        assertEquals("e-previous", cursorStore.get(topic))
    }

    @Test
    fun `logout cleanup cancels notification published by in-flight worker and leaves no cursor`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        val cleaner = NtfyPushStateCleaner(cursorStore, dispatcher)
        var sessionActive = true
        val publishStarted = CompletableDeferred<Unit>()
        val continuePublish = CompletableDeferred<Unit>()

        val workerJob = launch(Dispatchers.Default) {
            NtfyPushProcessor.process(
                topic = topic,
                fetchPending = { listOf(envelope(id = "e-1", messageId = "m-1")) },
                publish = { resolved ->
                    publishStarted.complete(Unit)
                    continuePublish.await()
                    sessionActive = false
                    publish(dispatcher, resolved)
                },
                acknowledge = { eventId -> cursorStore.save(topic, eventId) },
                isSessionActive = { sessionActive }
            )
        }
        publishStarted.await()
        val cleanupJob = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            cleaner.clearAccount("acc-1")
        }
        assertFalse("cleanup must wait for the in-flight publish", cleanupJob.isCompleted)
        assertEquals("e-previous", cursorStore.get(topic))
        assertTrue(boundary.activeMessageIds().isEmpty())

        continuePublish.complete(Unit)
        joinAll(workerJob, cleanupJob)

        assertNull(cursorStore.get(topic))
        assertTrue(boundary.activeMessageIds().isEmpty())
        assertTrue("notification must be published before cleanup cancels it", boundary.events.first().startsWith("post:"))
        assertTrue("cleanup must cancel the published notification", boundary.events.last().startsWith("cancel:"))
    }

    @Test
    fun `process acknowledges skipped malformed event`() = runTest {
        val calls = mutableListOf<String>()
        val events = listOf(
            NtfyEnvelope(
                id = "e-bad",
                event = "message",
                topic = topic,
                title = null,
                message = """{"subject":"without message id"}"""
            )
        )

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { events },
            publish = { error("no notification expected") },
            acknowledge = { eventId -> calls += "ack:$eventId" },
            isSessionActive = { true }
        )

        assertEquals(listOf("ack:e-bad"), calls)
    }

    @Test
    fun `process does not acknowledge when there are no events`() = runTest {
        val calls = mutableListOf<String>()

        NtfyPushProcessor.process(
            topic = topic,
            fetchPending = { emptyList() },
            publish = {
                calls += "publish"
                PushPublishResult.PUBLISHED
            },
            acknowledge = { eventId -> calls += "ack:$eventId" },
            isSessionActive = { true }
        )

        assertTrue(calls.isEmpty())
    }

    @Test
    fun `reprocessing same event replaces stable notification instead of duplicating it`() = runTest {
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        val boundary = FakePushNotificationBoundary()
        val dispatcher = PushNotificationDispatcher(boundary)
        val event = envelope(id = "e-1", messageId = "m-1")

        suspend fun processOnce() {
            NtfyPushProcessor.process(
                topic = topic,
                fetchPending = { listOf(event) },
                publish = { resolved -> publish(dispatcher, resolved) },
                acknowledge = { eventId -> cursorStore.save(topic, eventId) },
                isSessionActive = { true }
            )
        }

        processOnce()
        processOnce()

        assertEquals(2, boundary.postedKeys.size)
        assertEquals(1, boundary.activeMessageIds().size)
        assertEquals("m-1", boundary.activeMessageIds().single())
        assertEquals("e-1", cursorStore.get(topic))
    }

    private suspend fun publish(
        dispatcher: PushNotificationDispatcher,
        resolved: ResolvedPushNotification
    ): PushPublishResult {
        return dispatcher.show(
            payload = resolved.payload,
            fallbackTitle = resolved.fallbackTitle,
            fallbackBody = resolved.payload.subject,
            privacyMode = NotificationPrivacyMode.SHOW_DETAILS
        )
    }

    private fun envelope(id: String, messageId: String): NtfyEnvelope {
        return NtfyEnvelope(
            id = id,
            event = "message",
            topic = topic,
            title = "Title $id",
            message = """{"messageId":"$messageId","subject":"Subject $messageId"}"""
        )
    }
}

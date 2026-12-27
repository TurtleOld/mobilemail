package com.mobilemail.notifications

import com.mobilemail.data.preferences.NotificationPrivacyMode
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

class NtfyClientTest {
    private val topic = NtfyTopicPattern.forAccount("acc-1")

    @Test
    fun `fetch does not advance cursor until events are acknowledged`() = runTest {
        val server = TestTls.httpsServer()
        val preferences = InMemoryNtfyCursorPreferences()
        val cursorStore = NtfyCursorStore(preferences)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                ${eventJson("e-1", "m-1")}
                ${eventJson("e-2", "m-2")}
                """.trimIndent()
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.start()
        try {
            val client = newClient(server, cursorStore)
            val events = client.fetchPendingMessages(topic)

            assertEquals(listOf("e-1", "e-2"), events.map { it.id })
            assertNull("Fetching must not confirm events before they are published", cursorStore.get(topic))
            assertTrue("Fetching must not write any cursor state", preferences.snapshot.isEmpty())
            val firstRequest = server.takeRequestOrFail()
            assertTrue(firstRequest.path.orEmpty().contains("/api/mobile/ntfy/poll"))
            assertTrue(firstRequest.path.orEmpty().contains("since=all"))
            assertEquals("Bearer test-token", firstRequest.getHeader("Authorization"))

            client.acknowledge(topic, events.last().id)
            assertEquals("e-2", cursorStore.get(topic))

            client.fetchPendingMessages(topic)
            val secondRequest = server.takeRequestOrFail()
            assertTrue(secondRequest.path.orEmpty().contains("since=e-2"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `first poll interruption returns cached event and new event on retry with since filtering`() = runTest {
        val preferences = InMemoryNtfyCursorPreferences()
        val cursorStore = NtfyCursorStore(preferences)
        val cachedEvents = mutableListOf(
            CachedEvent("e-a", eventJson("e-a", "m-a"))
        )
        val requestedSince = mutableListOf<String>()
        val server = TestTls.httpsServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val since = request.path.orEmpty()
                    .substringAfter("since=", "")
                    .substringBefore("&")
                requestedSince += since
                val events = eventsSince(cachedEvents.toList(), since)
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(events.joinToString("\n") { it.json })
            }
        }
        server.start()
        try {
            val client = newClient(server, cursorStore)
            val boundary = FakePushNotificationBoundary()
            val dispatcher = PushNotificationDispatcher(boundary)

            val firstAttempt = runCatching {
                NtfyPushProcessor.process(
                    topic = topic,
                    fetchPending = { client.fetchPendingMessages(topic) },
                    publish = { error("process interrupted before publishing A") },
                    acknowledge = { eventId -> client.acknowledge(topic, eventId) },
                    isSessionActive = { client.isSessionActive(topic) }
                )
            }

            assertTrue(firstAttempt.isFailure)
            assertNull(cursorStore.get(topic))
            assertTrue("No cursor state may be written before first acknowledgement", preferences.snapshot.isEmpty())
            assertTrue(boundary.activeMessageIds().isEmpty())

            cachedEvents += CachedEvent("e-b", eventJson("e-b", "m-b"))
            NtfyPushProcessor.process(
                topic = topic,
                fetchPending = { client.fetchPendingMessages(topic) },
                publish = { resolved ->
                    dispatcher.show(
                        payload = resolved.payload,
                        fallbackTitle = resolved.fallbackTitle,
                        fallbackBody = resolved.payload.subject,
                        privacyMode = NotificationPrivacyMode.SHOW_DETAILS
                    )
                },
                acknowledge = { eventId -> client.acknowledge(topic, eventId) },
                isSessionActive = { client.isSessionActive(topic) }
            )

            assertEquals(listOf("all", "all"), requestedSince)
            assertEquals(setOf("m-a", "m-b"), boundary.activeMessageIds().toSet())
            assertEquals("e-b", cursorStore.get(topic))

            cachedEvents += CachedEvent("e-c", eventJson("e-c", "m-c"))
            val nextEvents = client.fetchPendingMessages(topic)

            assertEquals(listOf("e-c"), nextEvents.map { it.id })
            assertEquals(listOf("all", "all", "e-b"), requestedSince)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `acknowledge does not save cursor after session is logged out`() = runTest {
        val server = TestTls.httpsServer()
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        server.start()
        try {
            val client = NtfyClient(
                baseUrl = server.url("/").toString(),
                httpClient = TestTls.trustedClient(),
                cursorStore = cursorStore,
                resolveSession = { SavedSession(server.url("/").toString(), "user@example.com", "acc-1") },
                resolveAccessToken = { "test-token" },
                isSessionActive = { false }
            )

            client.acknowledge(topic, "e-late")

            assertNull(cursorStore.get(topic))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `failed fetch keeps previous cursor`() = runTest {
        val server = TestTls.httpsServer()
        val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())
        cursorStore.save(topic, "e-previous")
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        try {
            val client = newClient(server, cursorStore)

            val result = runCatching { client.fetchPendingMessages(topic) }

            assertTrue(result.isFailure)
            assertEquals("e-previous", cursorStore.get(topic))
            assertTrue(server.takeRequestOrFail().path.orEmpty().contains("since=e-previous"))
        } finally {
            server.shutdown()
        }
    }

    private fun newClient(server: MockWebServer, cursorStore: NtfyCursorStore): NtfyClient {
        return NtfyClient(
            baseUrl = server.url("/").toString(),
            httpClient = TestTls.trustedClient(),
            cursorStore = cursorStore,
            resolveSession = { SavedSession(server.url("/").toString(), "user@example.com", "acc-1") },
            resolveAccessToken = { "test-token" },
            isSessionActive = { true }
        )
    }

    private fun eventJson(id: String, messageId: String): String {
        return """{"id":"$id","event":"message","topic":"$topic","title":"Title $id","message":"{\"messageId\":\"$messageId\"}"}"""
    }

    private fun eventsSince(events: List<CachedEvent>, since: String): List<CachedEvent> {
        if (since == "all") return events
        val index = events.indexOfFirst { it.id == since }
        return if (index >= 0) events.drop(index + 1) else events
    }

    private data class CachedEvent(val id: String, val json: String)
}

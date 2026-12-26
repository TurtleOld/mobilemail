package com.mobilemail.data.jmap

import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP transport seam: MockWebServer (HTTPS via TestTls) exercises real OkHttp SSE parsing, origin pinning, and cancellation.
class JmapEventSourceClientTest {

    @Test
    fun `parseEvent extracts StateChange with multiple accounts and types`() {
        val raw = """
            {"@type":"StateChange","changed":{"acc-1":{"Email":"s10","Mailbox":"m4"},"acc-2":{"Thread":"t9"}}}
        """.trimIndent()

        val event = JmapEventSourceParser.parseEvent("state", raw)

        assertTrue("Expected StateChange event, got $event", event is JmapSseEvent.StateChange)
        val change = (event as JmapSseEvent.StateChange).change
        assertEquals("s10", change.changed["acc-1"]?.get("Email"))
        assertEquals("m4", change.changed["acc-1"]?.get("Mailbox"))
        assertEquals("t9", change.changed["acc-2"]?.get("Thread"))
        assertTrue(change.hasChangesForAccount("acc-1"))
        assertTrue(change.hasChangesForAccount("acc-2"))
        assertFalse(change.hasChangesForAccount("acc-missing"))
    }

    @Test
    fun `parseEvent handles ping and ignores malformed or unrelated payloads`() {
        val ping = JmapEventSourceParser.parseEvent("ping", """{"interval":30}""")
        assertEquals(JmapSseEvent.Ping(30), ping)

        assertNull(JmapEventSourceParser.parseEvent("state", "{not-json"))
        assertNull(JmapEventSourceParser.parseEvent("state", """{"@type":"Other","changed":{}}"""))
        assertNull(JmapEventSourceParser.parseEvent("state", """{"@type":"StateChange","changed":{}}"""))
        assertNull(JmapEventSourceParser.parseEvent("state", "   "))
    }

    @Test
    fun `buildEventSourceUrl expands template and pins trusted origin`() {
        val origin = "https://mail.example.com".toHttpUrl()
        val template = "https://mail.example.com/jmap/eventsource/?types={types}&closeafter={closeafter}&ping={ping}"

        val url = JmapEventSourceParser.buildEventSourceUrl(
            templateUrl = template,
            trustedOrigin = origin,
            types = "Mailbox,Email,Thread",
            closeAfter = "no",
            pingSeconds = 45
        )

        assertEquals(
            "https://mail.example.com/jmap/eventsource/?types=Mailbox,Email,Thread&closeafter=no&ping=45",
            url
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildEventSourceUrl rejects cross origin url`() {
        JmapEventSourceParser.buildEventSourceUrl(
            templateUrl = "https://evil.example.net/events?types={types}&closeafter={closeafter}&ping={ping}",
            trustedOrigin = "https://mail.example.com".toHttpUrl()
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildEventSourceUrl rejects cleartext http url`() {
        JmapEventSourceParser.buildEventSourceUrl(
            templateUrl = "http://mail.example.com/events?types={types}&closeafter={closeafter}&ping={ping}",
            trustedOrigin = "https://mail.example.com".toHttpUrl()
        )
    }

    @Test
    fun `backoff policy grows exponentially caps at max and resets`() {
        val policy = EventSourceBackoffPolicy(
            initialDelayMillis = 1_000L,
            maxDelayMillis = 5_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        )

        assertEquals(1_000L, policy.nextDelayMillis())
        assertEquals(2_000L, policy.nextDelayMillis())
        assertEquals(4_000L, policy.nextDelayMillis())
        assertEquals(5_000L, policy.nextDelayMillis())

        policy.reset()
        assertEquals(1_000L, policy.nextDelayMillis())
    }

    @Test
    fun `listen receives SSE StateChange ignores ping and reconnects with backoff after 503`() = runBlocking {
        val server = TestTls.httpsServer()
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    ": keep-alive\n" +
                        "event: ping\n" +
                        "data: {\"interval\":60}\n\n" +
                        "event: state\n" +
                        "data: {\"@type\":\"StateChange\",\"changed\":{\"acc-1\":{\"Email\":\"e42\"}}}\n\n"
                )
        )
        server.start()
        try {
            val recordedDelays = mutableListOf<Long>()
            val receivedChanges = mutableListOf<JmapStateChange>()
            val firstChange = CompletableDeferred<JmapStateChange>()
            val client = JmapEventSourceClient(
                backoffPolicy = EventSourceBackoffPolicy(
                    initialDelayMillis = 1_000L,
                    maxDelayMillis = 8_000L,
                    jitterRatio = 0.0
                ),
                delayFn = { delayMs ->
                    recordedDelays.add(delayMs)
                    if (receivedChanges.isNotEmpty()) {
                        throw CancellationException("done after receiving StateChange")
                    }
                }
            )
            val origin = server.url("/")
            val template = "${origin}events?types={types}&closeafter={closeafter}&ping={ping}"
            val job = launch(Dispatchers.IO) {
                client.listen(
                    eventSourceUrl = template,
                    trustedOrigin = origin,
                    authorizedHttpClient = TestTls.trustedClient(),
                    onStateChange = { change ->
                        receivedChanges.add(change)
                        firstChange.complete(change)
                    }
                )
            }

            val change = withTimeout(5_000L) { firstChange.await() }
            job.cancelAndJoin()

            assertEquals("e42", change.changed["acc-1"]?.get("Email"))
            assertEquals(1, receivedChanges.size)
            assertTrue("Expected backoff delay after 503", recordedDelays.isNotEmpty())
            assertEquals(1_000L, recordedDelays.first())

            val firstReq = server.takeRequestOrFail()
            assertEquals("text/event-stream", firstReq.getHeader("Accept"))
            assertTrue(firstReq.path.orEmpty().contains("types=Mailbox,Email,Thread"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `listen stops on terminal 401 without looping`() = runTest {
        val server = TestTls.httpsServer()
        server.enqueue(MockResponse().setResponseCode(401))
        server.start()
        try {
            val recordedDelays = mutableListOf<Long>()
            val client = JmapEventSourceClient(delayFn = { recordedDelays.add(it) })
            val origin = server.url("/")
            val template = "${origin}events?types={types}&closeafter={closeafter}&ping={ping}"

            client.listen(
                eventSourceUrl = template,
                trustedOrigin = origin,
                authorizedHttpClient = TestTls.trustedClient(),
                onStateChange = {}
            )

            assertEquals(1, server.requestCount)
            assertTrue("Should not schedule reconnect after 401", recordedDelays.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `listen does not follow redirect or hit untrusted origin`() = runTest {
        val server = TestTls.httpsServer()
        val evilServer = TestTls.httpsServer()
        evilServer.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "${evilServer.url("/stolen")}")
        )
        server.start()
        evilServer.start()
        try {
            val delays = mutableListOf<Long>()
            val client = JmapEventSourceClient(delayFn = {
                delays.add(it)
                throw kotlinx.coroutines.CancellationException("stop after first attempt")
            })
            val origin = server.url("/")
            val stopResult = runCatching {
                client.listen(
                    eventSourceUrl = "${origin}events?types={types}&closeafter={closeafter}&ping={ping}",
                    trustedOrigin = origin,
                    authorizedHttpClient = TestTls.trustedClient(),
                    onStateChange = {}
                )
            }
            assertTrue("Expected listen to stop after redirect attempt", stopResult.isFailure)
            assertEquals("Must not follow redirect to untrusted origin", 0, evilServer.requestCount)

            client.listen(
                eventSourceUrl = "${evilServer.url("/events")}?types={types}&closeafter={closeafter}&ping={ping}",
                trustedOrigin = origin,
                authorizedHttpClient = TestTls.trustedClient(),
                onStateChange = {}
            )
            assertEquals("Must refuse untrusted eventSourceUrl before connecting", 0, evilServer.requestCount)
        } finally {
            server.shutdown()
            evilServer.shutdown()
        }
    }
}

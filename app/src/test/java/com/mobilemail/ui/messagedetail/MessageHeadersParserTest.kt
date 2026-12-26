package com.mobilemail.ui.messagedetail

import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP boundary (MockWebServer): verifies RFC 8058 POST body and no-redirect enforcement
class MessageHeadersParserTest {

    @Test
    fun `parseListUnsubscribe accepts https and mailto and enables one click`() {
        val info = MessageHeadersParser.parseListUnsubscribe(
            mapOf(
                "List-Unsubscribe" to "<mailto:unsub@example.com?subject=unsubscribe>, <https://example.com/unsub/123>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"
            )
        )
        assertNotNull(info)
        assertEquals("https://example.com/unsub/123", info?.httpsUrl)
        assertEquals("mailto:unsub@example.com?subject=unsubscribe", info?.mailtoUri)
        assertTrue(info?.isOneClickPost == true)
    }

    @Test
    fun `parseListUnsubscribe rejects insecure and userinfo urls`() {
        val rejected = MessageHeadersParser.parseListUnsubscribe(
            mapOf(
                "List-Unsubscribe" to "<http://insecure.example.com/unsub>, <javascript:alert(1)>, " +
                    "<https://user:pass@example.com/unsub>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"
            )
        )
        assertNull(rejected)
    }

    @Test
    fun `parseAuthResults extracts spf dkim dmarc from Authentication-Results and Received-SPF`() {
        val summary = MessageHeadersParser.parseAuthResults(
            mapOf(
                "Authentication-Results" to "mx.example.com; spf=pass smtp.mailfrom=news.example.com; " +
                    "dkim=pass header.d=example.com; dmarc=pass action=none",
                "Received-SPF" to "fail (fallback should not win)"
            )
        )
        assertEquals("pass", summary.spf)
        assertEquals("pass", summary.dkim)
        assertEquals("pass", summary.dmarc)

        val fallback = MessageHeadersParser.parseAuthResults(
            mapOf(
                "Received-SPF" to "softfail (domain does not designate)",
                "DKIM-Signature" to "v=1; a=rsa-sha256; d=example.com"
            )
        )
        assertEquals("softfail", fallback.spf)
        assertEquals("present", fallback.dkim)
        assertNull(fallback.dmarc)
    }

    @Test
    fun `performOneClickUnsubscribe sends RFC 8058 POST and refuses redirects`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://evil.example.com/redirect")
        )
        try {
            val url = server.url("/unsub").toString()
            val ok = MessageHeadersParser.performOneClickUnsubscribe(url, TestTls.trustedClient())
            assertTrue(ok.isSuccess)
            assertEquals(200, ok.getOrNull())

            val req = server.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("List-Unsubscribe=One-Click", req.body.readUtf8())

            val redirect = MessageHeadersParser.performOneClickUnsubscribe(url, TestTls.trustedClient())
            assertFalse(redirect.isSuccess)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}

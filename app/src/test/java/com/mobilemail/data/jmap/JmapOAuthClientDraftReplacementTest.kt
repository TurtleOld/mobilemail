package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Проверяет безопасную двухшаговую замену черновика: по RFC 8620 §5.3 create и destroy
 * в одном Email/set независимы, поэтому старый черновик удаляется только после создания нового.
 */
class JmapOAuthClientDraftReplacementTest {

    @Test
    fun `saveDraft keeps previous draft when creation of the new version is rejected`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsMailboxResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/set", {"notCreated":{"draft":{"type":"overQuota","description":"quota exceeded"}}}, "d1"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = jmapClient(server)

            try {
                client.saveDraft(
                    from = "user@example.com",
                    to = listOf("rcpt@example.com"),
                    subject = "Subject",
                    body = "Body",
                    attachments = emptyList(),
                    draftId = "oldDraft",
                    accountId = "acc1"
                )
                fail("Expected rejected creation to fail")
            } catch (expected: Exception) {
                val message = expected.message.orEmpty()
                assertTrue("Expected type in error message: $message", message.contains("overQuota"))
                assertTrue("Expected description in error message: $message", message.contains("quota exceeded"))
            }

            val requestBodies = requestBodies(server)
            assertTrue(requestBodies.any { it.contains("\"create\"") })
            assertFalse(
                "Previous draft must not be destroyed when creation failed",
                requestBodies.any { it.contains("\"destroy\"") }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `saveDraft destroys previous draft only after the new version is confirmed`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsMailboxResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"created":{"draft":{"id":"newDraft"}}}, "d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"destroyed":["oldDraft"]}, "d2"]]}"""
            )
        )
        try {
            val client = jmapClient(server)

            val savedId = client.saveDraft(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = "oldDraft",
                accountId = "acc1"
            )

            assertEquals("newDraft", savedId)

            val requestBodies = requestBodies(server)
            val createIndex = requestBodies.indexOfFirst { it.contains("\"create\"") }
            val destroyIndex = requestBodies.indexOfFirst { it.contains("\"destroy\"") }
            assertTrue("Destroy must be a separate request after create", destroyIndex > createIndex)
            assertFalse(requestBodies[createIndex].contains("\"destroy\""))
            assertTrue(requestBodies[destroyIndex].contains("oldDraft"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `saveDraft reports success when the previous draft cannot be destroyed`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsMailboxResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"created":{"draft":{"id":"newDraft"}}}, "d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/set", {"notDestroyed":{"oldDraft":{"type":"forbidden","description":"denied"}}}, "d2"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = jmapClient(server)

            val savedId = client.saveDraft(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = "oldDraft",
                accountId = "acc1"
            )

            assertEquals("newDraft", savedId)
            assertTrue("previous draft must be destroyed", destroyRequested(server, "oldDraft"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `saveDraft reports success when the destroy request itself fails`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsMailboxResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"created":{"draft":{"id":"newDraft"}}}, "d1"]]}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"server_error"}"""))
        try {
            val client = jmapClient(server)

            val savedId = client.saveDraft(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = "oldDraft",
                accountId = "acc1"
            )

            assertEquals("newDraft", savedId)
            assertTrue("previous draft destroy must still be attempted", destroyRequested(server, "oldDraft"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `saveDraft omits destroy when creating a brand new draft`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsMailboxResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"created":{"draft":{"id":"newDraft"}}}, "d1"]]}"""
            )
        )
        try {
            val client = jmapClient(server)

            val savedId = client.saveDraft(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1"
            )

            assertEquals("newDraft", savedId)
            val setJson = JSONObject(requestBodies(server).last())
            val setParams = setJson.getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1)
            assertFalse("New draft must not send destroy", setParams.has("destroy"))
        } finally {
            server.shutdown()
        }
    }

    private fun requestBodies(server: MockWebServer): List<String> =
        (0 until server.requestCount).map { server.takeRequestOrFail(timeoutSeconds = 5).body.readUtf8() }

    private fun destroyRequested(server: MockWebServer, draftId: String): Boolean =
        requestBodies(server).mapNotNull { body ->
            runCatching { JSONObject(body) }.getOrNull()
        }.any { json ->
            val calls = json.optJSONArray("methodCalls") ?: return@any false
            (0 until calls.length()).any { index ->
                val call = calls.getJSONArray(index)
                val args = call.optJSONObject(1) ?: return@any false
                val destroy = args.optJSONArray("destroy") ?: return@any false
                call.optString(0) == "Email/set" &&
                    (0 until destroy.length()).any { destroy.optString(it) == draftId }
            }
        }

    private fun jmapClient(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = DraftTestTokenStore(),
        metadata = OAuthServerMetadata(
            issuer = server.url("/").toString().trimEnd('/'),
            deviceAuthorizationEndpoint = server.url("/device").toString(),
            tokenEndpoint = server.url("/token").toString(),
            authorizationEndpoint = null,
            registrationEndpoint = null,
            introspectionEndpoint = null,
            revocationEndpoint = null,
            grantTypesSupported = emptyList(),
            responseTypesSupported = null,
            scopesSupported = null
        ),
        clientId = "mobilemail-test",
        baseHttpClient = TestTls.trustedClient()
    )

    private fun sessionResponse(server: MockWebServer): String {
        return """
            {
              "apiUrl": "${server.url("/jmap/api")}",
              "downloadUrl": "${server.url("/jmap/download")}",
              "uploadUrl": "${server.url("/jmap/upload")}",
              "accounts": {
                "acc1": {
                  "name": "Personal"
                }
              },
              "primaryAccounts": {
                "urn:ietf:params:jmap:mail": "acc1"
              }
            }
        """.trimIndent()
    }

    private companion object {
        const val draftsMailboxResponse =
            """{"methodResponses":[["Mailbox/get", {"list":[{"id":"drafts","name":"Drafts","role":"drafts"}]}, "0"]]}"""
    }
}

private class DraftTestTokenStore : TokenStoreAccess {
    private val token = StoredToken(
        accessToken = "access",
        tokenType = "Bearer",
        expiresAt = System.currentTimeMillis() + 60_000,
        refreshToken = "refresh"
    )

    override fun getTokens(server: String, email: String): StoredToken = token

    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = Unit

    override fun clearTokens(server: String, email: String) = Unit
}

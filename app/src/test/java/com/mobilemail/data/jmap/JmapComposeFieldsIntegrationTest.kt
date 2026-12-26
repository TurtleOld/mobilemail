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
import org.junit.Assert.assertTrue
import org.junit.Test

class JmapComposeFieldsIntegrationTest {

    @Test
    fun `saveDraft sends cc bcc and reply headers in Email set create`() = runTest {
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
            val savedId = jmapClient(server).saveDraft(
                from = "user@example.com",
                to = listOf("to@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1",
                cc = listOf("cc@example.com"),
                bcc = listOf("bcc@example.com"),
                inReplyTo = listOf("original@example.com"),
                references = listOf("root@example.com", "original@example.com")
            )

            assertEquals("newDraft", savedId)
            val draft = methodCallArgs(requestBodies(server), "Email/set")
                .getJSONObject("create").getJSONObject("draft")
            assertEquals(listOf("cc@example.com"), emailValues(draft, "cc"))
            assertEquals(listOf("bcc@example.com"), emailValues(draft, "bcc"))
            assertEquals(listOf("original@example.com"), stringValues(draft, "inReplyTo"))
            assertEquals(listOf("root@example.com", "original@example.com"), stringValues(draft, "references"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail includes cc bcc headers and all envelope recipients`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(draftsAndSentMailboxesResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set", {"created":{"draft":{"id":"draft1"}}}, "d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Identity/get",{"list":[{"id":"id1","email":"user@example.com"}]},"i1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["EmailSubmission/set",{"created":{"submit":{"id":"sub-1"}}},"c2"]]}"""
            )
        )
        try {
            val submissionId = jmapClient(server).sendEmailWithResult(
                from = "user@example.com",
                to = listOf("to@example.com"),
                subject = "Subject",
                body = "Body",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1",
                cc = listOf("cc@example.com", "shared@example.com"),
                bcc = listOf("bcc@example.com", "SHARED@example.com"),
                inReplyTo = listOf("original@example.com"),
                references = listOf("root@example.com", "original@example.com")
            ).submissionId

            assertEquals("sub-1", submissionId)
            val bodies = requestBodies(server)
            val draft = methodCallArgs(bodies, "Email/set")
                .getJSONObject("create").getJSONObject("draft")
            assertEquals(listOf("cc@example.com", "shared@example.com"), emailValues(draft, "cc"))
            assertEquals(listOf("bcc@example.com", "SHARED@example.com"), emailValues(draft, "bcc"))
            assertEquals(listOf("original@example.com"), stringValues(draft, "inReplyTo"))
            assertEquals(listOf("root@example.com", "original@example.com"), stringValues(draft, "references"))

            val submit = methodCallArgs(bodies, "EmailSubmission/set")
                .getJSONObject("create").getJSONObject("submit")
            val recipients = submit.getJSONObject("envelope").getJSONArray("rcptTo")
            val emails = buildSet {
                for (index in 0 until recipients.length()) {
                    add(recipients.getJSONObject(index).getString("email"))
                }
            }
            assertEquals(
                setOf("to@example.com", "cc@example.com", "shared@example.com", "bcc@example.com"),
                emails
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getEmails requests and parses message id in reply to and references`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Email/get",
                    {"list":[{
                      "id":"e1",
                      "threadId":"t1",
                      "mailboxIds":{"inbox":true},
                      "size":10,
                      "receivedAt":"2026-01-01T00:00:00Z",
                      "messageId":["original@example.com"],
                      "inReplyTo":["previous@example.com"],
                      "references":["root@example.com","previous@example.com"]
                    }]},
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val email = jmapClient(server).getEmails(ids = listOf("e1"), accountId = "acc1").single()

            assertEquals(listOf("original@example.com"), email.messageId)
            assertEquals(listOf("previous@example.com"), email.inReplyTo)
            assertEquals(listOf("root@example.com", "previous@example.com"), email.references)

            val request = JSONObject(requestBodies(server).single { it.isNotBlank() })
            val properties = request.getJSONArray("methodCalls").getJSONArray(0)
                .getJSONObject(1).getJSONArray("properties")
            val propertyNames = (0 until properties.length()).map { properties.getString(it) }.toSet()
            assertTrue(propertyNames.containsAll(setOf("messageId", "inReplyTo", "references")))
        } finally {
            server.shutdown()
        }
    }

    private fun methodCallArgs(bodies: List<String>, method: String): JSONObject =
        bodies.filter { it.isNotBlank() }
            .mapNotNull { body -> runCatching { JSONObject(body) }.getOrNull() }
            .mapNotNull { json -> json.optJSONArray("methodCalls")?.let { calls ->
                (0 until calls.length()).firstNotNullOfOrNull { index ->
                    val call = calls.getJSONArray(index)
                    if (call.optString(0) == method) call.optJSONObject(1) else null
                }
            } }
            .first()

    private fun emailValues(obj: JSONObject, key: String): List<String> {
        val array = obj.getJSONArray(key)
        return (0 until array.length()).map { array.getJSONObject(it).getString("email") }
    }

    private fun stringValues(obj: JSONObject, key: String): List<String> {
        val array = obj.getJSONArray(key)
        return (0 until array.length()).map { array.getString(it) }
    }

    private fun requestBodies(server: MockWebServer): List<String> =
        (0 until server.requestCount).map { server.takeRequestOrFail(timeoutSeconds = 5).body.readUtf8() }

    private fun jmapClient(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = ComposeFieldsTokenStore(),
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

    private fun sessionResponse(server: MockWebServer): String = """
        {
          "apiUrl": "${server.url("/jmap/api")}",
          "downloadUrl": "${server.url("/jmap/download")}",
          "uploadUrl": "${server.url("/jmap/upload")}",
          "accounts": {"acc1": {"name": "Personal"}},
          "primaryAccounts": {"urn:ietf:params:jmap:mail": "acc1"}
        }
    """.trimIndent()

    private companion object {
        const val draftsMailboxResponse =
            """{"methodResponses":[["Mailbox/get", {"list":[{"id":"drafts","name":"Drafts","role":"drafts"}]}, "0"]]}"""
        const val draftsAndSentMailboxesResponse =
            """{"methodResponses":[["Mailbox/get", {"list":[""" +
                """{"id":"drafts","name":"Drafts","role":"drafts"},""" +
                """{"id":"sent","name":"Sent","role":"sent"}]}, "0"]]}"""
    }
}

private class ComposeFieldsTokenStore : TokenStoreAccess {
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

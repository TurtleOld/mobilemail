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

class JmapIdentityIntegrationTest {

    @Test
    fun `getIdentities parses aliases and replyTo with submission capability`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Identity/get",
                    {"list":[
                      {"id":"id-1","name":"Main","email":"user@example.com","replyTo":null},
                      {"id":"id-2","name":"Alias","email":"alias@example.com",
                       "replyTo":[{"name":"Support","email":"support@example.com"}]}
                    ]},
                    "i1"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val identities = jmapClient(server).getIdentities(accountId = "acc1")

            assertEquals(listOf("id-1", "id-2"), identities.map { it.id })
            assertEquals("Main", identities[0].name)
            assertEquals(listOf("support@example.com"), identities[1].replyTo)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val request = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val using = request.getJSONArray("using")
            val capabilities = (0 until using.length()).map { using.getString(it) }.toSet()
            assertTrue(capabilities.contains("urn:ietf:params:jmap:submission"))
            val call = request.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("Identity/get", call.getString(0))
            assertEquals("acc1", call.getJSONObject(1).getString("accountId"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmailWithResult uses selected identityId and replyTo without Identity get`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(mailboxesResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["EmailSubmission/set",{"created":{"submit":{"id":"sub-1"}}},"c2"]]}"""
            )
        )
        try {
            val result = jmapClient(server).sendEmailWithResult(
                from = "alias@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Hello",
                body = "World",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1",
                cc = emptyList(),
                bcc = emptyList(),
                inReplyTo = emptyList(),
                references = emptyList(),
                identityId = "id-2",
                replyTo = listOf("support@example.com", "reply@example.com")
            )

            assertEquals("sub-1", result.submissionId)
            assertEquals(4, server.requestCount)
            server.takeRequestOrFail("GET", "/.well-known/jmap")
            server.takeRequestOrFail("POST", "/jmap/api") // Mailbox/get
            val draftRequest = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val draft = methodCall(draftRequest, "Email/set")
                .getJSONObject("create").getJSONObject("draft")
            assertEquals("alias@example.com", draft.getJSONArray("from").getJSONObject(0).getString("email"))
            val replyTo = draft.getJSONArray("replyTo")
            assertEquals(
                listOf("support@example.com", "reply@example.com"),
                (0 until replyTo.length()).map { replyTo.getJSONObject(it).getString("email") }
            )

            val submissionRequest = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val submit = methodCall(submissionRequest, "EmailSubmission/set")
                .getJSONObject("create").getJSONObject("submit")
            assertEquals("id-2", submit.getString("identityId"))
            assertEquals(
                "alias@example.com",
                submit.getJSONObject("envelope").getJSONObject("mailFrom").getString("email")
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmailWithResult resolves matching identity when identityId is omitted`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(mailboxesResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Identity/get",
                    {"list":[
                      {"id":"id-1","email":"user@example.com"},
                      {"id":"id-2","email":"alias@example.com"}
                    ]},
                    "i1"
                  ]]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["EmailSubmission/set",{"created":{"submit":{"id":"sub-2"}}},"c2"]]}"""
            )
        )
        try {
            val result = jmapClient(server).sendEmailWithResult(
                from = "alias@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Hello",
                body = "World",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1",
                cc = emptyList(),
                bcc = emptyList(),
                inReplyTo = emptyList(),
                references = emptyList()
            )

            assertEquals("sub-2", result.submissionId)
            assertEquals(5, server.requestCount)
            server.takeRequestOrFail("GET", "/.well-known/jmap")
            server.takeRequestOrFail("POST", "/jmap/api") // Mailbox/get
            server.takeRequestOrFail("POST", "/jmap/api") // Email/set
            server.takeRequestOrFail("POST", "/jmap/api") // Identity/get
            val submissionRequest = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val submit = methodCall(submissionRequest, "EmailSubmission/set")
                .getJSONObject("create").getJSONObject("submit")
            assertEquals("id-2", submit.getString("identityId"))
        } finally {
            server.shutdown()
        }
    }

    private fun methodCall(request: JSONObject, method: String): JSONObject {
        val calls = request.getJSONArray("methodCalls")
        return (0 until calls.length()).first { index ->
            calls.getJSONArray(index).getString(0) == method
        }.let { calls.getJSONArray(it).getJSONObject(1) }
    }

    private fun jmapClient(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = IdentityTokenStore(),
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
        const val mailboxesResponse =
            """{"methodResponses":[["Mailbox/get",{"list":[""" +
                """{"id":"drafts","name":"Drafts","role":"drafts"},""" +
                """{"id":"sent","name":"Sent","role":"sent"}]},"0"]]}"""
    }
}

private class IdentityTokenStore : TokenStoreAccess {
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

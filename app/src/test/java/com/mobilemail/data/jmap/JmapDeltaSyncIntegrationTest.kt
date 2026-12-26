package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP seam (MockWebServer): verifies exact JMAP wire format for batch query and /changes
class JmapDeltaSyncIntegrationTest {

    @Test
    fun `queryAndGetEmailsWithState sends single batch request with calculateTotal and back-reference`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/query", {"ids":["m1"],"position":0,"total":1,"queryState":"qs-1"}, "q0"],
                    ["Email/get", {"state":"em-state-9","list":[{"id":"m1","threadId":"t1","mailboxIds":{"inbox":true},"size":10,"receivedAt":"2026-01-01T00:00:00Z","subject":"Hi"}]}, "g0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = createClient(server)
            val batch = client.queryAndGetEmailsWithState(
                mailboxId = "inbox",
                accountId = "acc1",
                position = 0,
                limit = 25,
                properties = listOf("id", "threadId", "mailboxIds", "size", "receivedAt", "subject")
            )

            assertEquals(listOf("m1"), batch.queryResult.ids)
            assertEquals(1, batch.queryResult.total)
            assertEquals("qs-1", batch.queryResult.queryState)
            assertEquals("em-state-9", batch.emailState)
            assertEquals(listOf("m1"), batch.emails.map { it.id })

            server.takeRequest() // session
            val batchRequest = JSONObject(server.takeRequest().body.readUtf8())
            val methodCalls = batchRequest.getJSONArray("methodCalls")
            assertEquals(2, methodCalls.length())
            val queryParams = methodCalls.getJSONArray(0).getJSONObject(1)
            assertTrue(queryParams.getBoolean("calculateTotal"))
            val getParams = methodCalls.getJSONArray(1).getJSONObject(1)
            val backRef = getParams.getJSONObject("#ids")
            assertEquals("q0", backRef.getString("resultOf"))
            assertEquals("Email/query", backRef.getString("name"))
            assertEquals("/ids", backRef.getString("path"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getMailboxChanges and getEmailChanges parse changes and handle cannotCalculateChanges`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Mailbox/changes", {
                      "oldState": "mb-1",
                      "newState": "mb-2",
                      "hasMoreChanges": false,
                      "created": ["f-new"],
                      "updated": ["inbox"],
                      "destroyed": ["f-old"]
                    }, "c0"]
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["error", {"type": "cannotCalculateChanges", "description": "state too old"}, "c0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = createClient(server)

            val mailboxChanges = client.getMailboxChanges(sinceState = "mb-1", accountId = "acc1")
            assertEquals(
                JmapChangesResult.Changes(
                    oldState = "mb-1",
                    newState = "mb-2",
                    hasMoreChanges = false,
                    created = listOf("f-new"),
                    updated = listOf("inbox"),
                    destroyed = listOf("f-old")
                ),
                mailboxChanges
            )

            val emailChanges = client.getEmailChanges(sinceState = "em-0", accountId = "acc1")
            assertSame(JmapChangesResult.CannotCalculateChanges, emailChanges)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getMailboxesWithState parses mailbox state`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Mailbox/get", {
                      "state": "mb-state-77",
                      "list": [{"id":"inbox","name":"Inbox","role":"inbox","unreadEmails":3}]
                    }, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val result = createClient(server).getMailboxesWithState("acc1")
            assertEquals("mb-state-77", result.state)
            assertEquals(listOf("inbox"), result.mailboxes.map { it.id })
        } finally {
            server.shutdown()
        }
    }

    private fun createClient(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = DeltaTokenStoreAccess(
            StoredToken(
                accessToken = "access-token",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() + 60_000,
                refreshToken = "refresh-token"
            )
        ),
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
          "accounts": {
            "acc1": { "name": "Personal" }
          },
          "primaryAccounts": { "mail": "acc1" }
        }
    """.trimIndent()
}

private class DeltaTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
    private var currentToken: StoredToken? = initialToken
    override fun getTokens(server: String, email: String): StoredToken? = currentToken
    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
        currentToken = StoredToken(
            accessToken = tokenResponse.accessToken,
            tokenType = tokenResponse.tokenType,
            expiresAt = tokenResponse.expiresIn?.let { System.currentTimeMillis() + it * 1000L },
            refreshToken = tokenResponse.refreshToken
        )
    }
    override fun clearTokens(server: String, email: String) {
        currentToken = null
    }
}

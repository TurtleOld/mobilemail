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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JmapThreadIntegrationTest {

    @Test
    fun `thread get sends ids and parses email ids`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Thread/get", {"accountId":"acc1","state":"s1","list":[{"id":"t1","emailIds":["m1","m2"]}],"notFound":[]}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = createClient(server)

            val thread = client.getThread("t1", "acc1")

            assertNotNull(thread)
            assertEquals("t1", thread?.id)
            assertEquals(listOf("m1", "m2"), thread?.emailIds)

            server.takeRequestOrFail() // session
            val request = server.takeRequestOrFail()
            val methodCall = JSONObject(request.body.readUtf8())
                .getJSONArray("methodCalls")
                .getJSONArray(0)
            assertEquals("Thread/get", methodCall.getString(0))
            val params = methodCall.getJSONObject(1)
            assertEquals("acc1", params.getString("accountId"))
            assertEquals("t1", params.getJSONArray("ids").getString(0))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `thread get returns null when server reports not found`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Thread/get", {"accountId":"acc1","state":"s1","list":[],"notFound":["missing"]}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = createClient(server)

            val thread = client.getThread("missing", "acc1")

            assertEquals(null, thread)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `query with collapse threads parses rfc attachments property`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/query", {"ids":["m1"],"position":0,"total":1,"queryState":"qs1"}, "q0"],
                    ["Email/get", {"state":"es1","list":[{
                      "id":"m1",
                      "threadId":"t1",
                      "mailboxIds":{"inbox":true},
                      "size":100,
                      "receivedAt":"2026-01-02T03:04:05Z",
                      "subject":"With inline image",
                      "attachments":[
                        {"partId":"2","blobId":"blob-inline","size":12,"name":"logo.png",
                         "type":"image","subtype":"png","disposition":"inline","cid":"logo@cid"},
                        {"partId":"3","blobId":"blob-pdf","size":42,"name":"report.pdf",
                         "type":"application","subtype":"pdf","disposition":"attachment"}
                      ]
                    }]}, "g0"]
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
                filter = null,
                searchText = null,
                properties = listOf("id", "threadId", "attachments"),
                collapseThreads = true
            )

            assertEquals(listOf("m1"), batch.queryResult.ids)
            val attachments = batch.emails.single().attachments
            assertEquals(2, attachments?.size)
            assertEquals("logo@cid", attachments?.get(0)?.cid)
            assertEquals("blob-pdf", attachments?.get(1)?.blobId)

            server.takeRequestOrFail() // session
            val requestBody = server.takeRequestOrFail().body.readUtf8()
            val methodCalls = JSONObject(requestBody).getJSONArray("methodCalls")
            val queryCall = methodCalls.getJSONArray(0)
            assertEquals("Email/query", queryCall.getString(0))
            assertTrue(queryCall.getJSONObject(1).getBoolean("collapseThreads"))
        } finally {
            server.shutdown()
        }
    }

    private fun createClient(server: MockWebServer): JmapOAuthClient {
        val tokenAccess = ThreadTestTokenStoreAccess(
            StoredToken(
                accessToken = "old_access",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() + 60_000,
                refreshToken = "old_refresh"
            )
        )
        return JmapOAuthClient(
            baseUrl = server.url("/").toString(),
            email = "user@example.com",
            accountId = "acc1",
            tokenStoreAccess = tokenAccess,
            metadata = metadata(server),
            clientId = "mobilemail-test",
            baseHttpClient = TestTls.trustedClient()
        )
    }

    private fun metadata(server: MockWebServer): OAuthServerMetadata {
        return OAuthServerMetadata(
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
        )
    }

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
                "mail": "acc1"
              }
            }
        """.trimIndent()
    }
}

private class ThreadTestTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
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

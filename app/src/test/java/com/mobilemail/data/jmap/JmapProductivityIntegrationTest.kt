package com.mobilemail.data.jmap

import com.mobilemail.data.model.JmapVacationResponse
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP boundary (MockWebServer): exercises real JmapOAuthClient JSON serialization and response parsing
class JmapProductivityIntegrationTest {

    @Test
    fun `batchUpdateEmailKeywords sends single Email set request and reports partial failure`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Email/set",
                    {
                      "updated": {"e1": null, "e2": null},
                      "notUpdated": {"e3": {"type": "notFound", "description": "missing"}}
                    },
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val result = jmapClient(server).batchUpdateEmailKeywords(
                emailIds = listOf("e1", "e2", "e3", "e1"),
                keywords = mapOf("\$seen" to true, "\$flagged" to false),
                accountId = "acc1"
            )

            assertEquals(setOf("e1", "e2"), result.succeeded)
            assertEquals(setOf("e3"), result.failed.keys)
            assertFalse(result.allSucceeded)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val body = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val call = body.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("Email/set", call.getString(0))
            val update = call.getJSONObject(1).getJSONObject("update")
            assertEquals(3, update.length())
            assertTrue(update.getJSONObject("e1").getBoolean("keywords/\$seen"))
            assertTrue(update.getJSONObject("e1").isNull("keywords/\$flagged"))
            assertEquals("Exactly 2 HTTP calls (session + 1 batch Email/set)", 2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `batchUpdateEmailKeywords chunks requests by maxObjectsInSet and merges results`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(sessionResponse(server, maxObjectsInSet = 2))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"updated":{"e1":null,"e2":null}},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"updated":{"e3":null},"notUpdated":{"e4":{"type":"notFound"}}},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"updated":{"e5":null}},"0"]]}"""
            )
        )
        try {
            val result = jmapClient(server).batchUpdateEmailKeywords(
                emailIds = listOf("e1", "e2", "e3", "e4", "e5"),
                keywords = mapOf("\$seen" to true),
                accountId = "acc1"
            )

            assertEquals(setOf("e1", "e2", "e3", "e5"), result.succeeded)
            assertEquals(setOf("e4"), result.failed.keys)
            assertEquals("session + 3 chunks of maxObjectsInSet=2", 4, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `batchMoveEmails moves multiple ids in a single Email set request`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"updated":{"m1":null,"m2":null}},"0"]]}"""
            )
        )
        try {
            val result = jmapClient(server).batchMoveEmails(
                emailIds = listOf("m1", "m2"),
                fromMailboxId = "inbox",
                toMailboxId = "archive",
                accountId = "acc1"
            )

            assertTrue(result.allSucceeded)
            assertEquals(setOf("m1", "m2"), result.succeeded)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val body = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val update = body.getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1).getJSONObject("update")
            assertEquals(2, update.length())
            assertTrue(update.getJSONObject("m1").isNull("mailboxIds/inbox"))
            assertTrue(update.getJSONObject("m1").getBoolean("mailboxIds/archive"))
            assertTrue(update.getJSONObject("m2").getBoolean("mailboxIds/archive"))
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `batchDeleteEmails destroys multiple ids in a single Email set request`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Email/set",
                    {"destroyed": ["d1"], "notDestroyed": {"d2": {"type": "forbidden"}}},
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val result = jmapClient(server).batchDeleteEmails(listOf("d1", "d2"), accountId = "acc1")

            assertEquals(setOf("d1"), result.succeeded)
            assertEquals(setOf("d2"), result.failed.keys)
            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val body = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val destroy = body.getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1).getJSONArray("destroy")
            assertEquals(2, destroy.length())
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getSearchSnippets sends SearchSnippet get and parses mark highlights`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "SearchSnippet/get",
                    {
                      "accountId": "acc1",
                      "list": [
                        {
                          "emailId": "e1",
                          "subject": "Weekly <mark>invoice</mark>",
                          "preview": "Total <mark>invoice</mark> due tomorrow"
                        }
                      ]
                    },
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val snippets = jmapClient(server).getSearchSnippets(
                emailIds = listOf("e1"),
                filter = mapOf("text" to "invoice"),
                accountId = "acc1"
            )

            assertEquals(1, snippets.size)
            assertEquals("e1", snippets[0].emailId)
            assertEquals("Weekly <mark>invoice</mark>", snippets[0].subject)
            assertEquals("Total <mark>invoice</mark> due tomorrow", snippets[0].preview)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val body = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val call = body.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("SearchSnippet/get", call.getString(0))
            assertEquals("invoice", call.getJSONObject(1).getJSONObject("filter").getString("text"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `vacation response get and set send capability and full payload`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "VacationResponse/get",
                    {
                      "accountId": "acc1",
                      "list": [{
                        "id": "singleton",
                        "isEnabled": true,
                        "fromDate": "2026-12-26T00:00:00Z",
                        "toDate": "2027-01-05T00:00:00Z",
                        "subject": "OOO",
                        "textBody": "Back in January",
                        "htmlBody": null
                      }]
                    },
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["VacationResponse/set",{"updated":{"singleton":null}},"0"]]}"""
            )
        )
        try {
            val client = jmapClient(server)
            val fetched = client.getVacationResponse(accountId = "acc1")
            assertEquals(true, fetched?.isEnabled)
            assertEquals("OOO", fetched?.subject)
            assertEquals("Back in January", fetched?.textBody)
            assertEquals("2026-12-26T00:00:00Z", fetched?.fromDate)
            assertNull(fetched?.htmlBody)

            val saved = client.setVacationResponse(
                JmapVacationResponse(
                    isEnabled = false,
                    subject = "Returned",
                    textBody = "Available now"
                ),
                accountId = "acc1"
            )
            assertTrue(saved)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val getReq = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val getUsing = getReq.getJSONArray("using").let { arr -> (0 until arr.length()).map { arr.getString(it) } }
            assertTrue("urn:ietf:params:jmap:vacationresponse" in getUsing)

            val setReq = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val setPatch = setReq.getJSONArray("methodCalls")
                .getJSONArray(0)
                .getJSONObject(1)
                .getJSONObject("update")
                .getJSONObject("singleton")
            assertFalse(setPatch.getBoolean("isEnabled"))
            assertEquals("Returned", setPatch.getString("subject"))
            assertTrue(setPatch.isNull("fromDate"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getQuotas sends quota capability and parses used and limits`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Quota/get",
                    {
                      "accountId": "acc1",
                      "list": [{
                        "id": "q-storage",
                        "name": "Storage",
                        "used": 1048576,
                        "hardLimit": 10485760,
                        "warnLimit": 8388608,
                        "resourceType": "octets",
                        "scope": "account"
                      }]
                    },
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val quotas = jmapClient(server).getQuotas(accountId = "acc1")
            assertEquals(1, quotas.size)
            assertEquals("q-storage", quotas[0].id)
            assertEquals("Storage", quotas[0].name)
            assertEquals(1048576L, quotas[0].used)
            assertEquals(10485760L, quotas[0].hardLimit)
            assertEquals(8388608L, quotas[0].warnLimit)
            assertEquals("octets", quotas[0].resourceType)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val req = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val using = req.getJSONArray("using").let { arr -> (0 until arr.length()).map { arr.getString(it) } }
            assertTrue("urn:ietf:params:jmap:quota" in using)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmailWithResult includes sendAt when scheduled`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val scheduledAt = "2026-12-27T09:00:00Z"
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(mailboxesResponse))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["EmailSubmission/set",{"created":{"submit":{"id":"sub-sched"}}},"c2"]]}"""
            )
        )
        try {
            val result = jmapClient(server).sendEmailWithResult(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Later",
                body = "Body",
                identityId = "id-1",
                sendAt = scheduledAt
            )
            assertEquals("sub-sched", result.submissionId)

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            server.takeRequestOrFail("POST", "/jmap/api") // Mailbox/get
            server.takeRequestOrFail("POST", "/jmap/api") // draft Email/set
            val submitReq = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val submitObj = submitReq.getJSONArray("methodCalls")
                .getJSONArray(0)
                .getJSONObject(1)
                .getJSONObject("create")
                .getJSONObject("submit")
            assertEquals(scheduledAt, submitObj.getString("sendAt"))
        } finally {
            server.shutdown()
        }
    }

    private fun jmapClient(server: MockWebServer): JmapOAuthClient {
        val baseUrl = server.url("").toString().trimEnd('/')
        val metadata = OAuthServerMetadata(
            issuer = baseUrl,
            deviceAuthorizationEndpoint = "$baseUrl/oauth/device",
            tokenEndpoint = "$baseUrl/oauth/token",
            authorizationEndpoint = null,
            registrationEndpoint = null,
            introspectionEndpoint = null,
            revocationEndpoint = null,
            grantTypesSupported = emptyList(),
            responseTypesSupported = null,
            scopesSupported = null
        )
        val tokenAccess = object : TokenStoreAccess {
            override fun getTokens(server: String, email: String): StoredToken = StoredToken(
                accessToken = "token-123",
                tokenType = "Bearer",
                refreshToken = null,
                expiresAt = System.currentTimeMillis() + 60_000L
            )
            override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = Unit
            override fun clearTokens(server: String, email: String) = Unit
        }
        return JmapOAuthClient(
            baseUrl = baseUrl,
            email = "user@example.com",
            accountId = "acc1",
            tokenStoreAccess = tokenAccess,
            metadata = metadata,
            clientId = "test-client",
            baseHttpClient = TestTls.trustedClient()
        )
    }

    private fun sessionResponse(server: MockWebServer, maxObjectsInSet: Int = 500): String {
        val baseUrl = server.url("").toString().trimEnd('/')
        return """
            {
              "capabilities": {
                "urn:ietf:params:jmap:core": {
                  "maxObjectsInSet": $maxObjectsInSet
                },
                "urn:ietf:params:jmap:mail": {},
                "urn:ietf:params:jmap:submission": {},
                "urn:ietf:params:jmap:vacationresponse": {},
                "urn:ietf:params:jmap:quota": {}
              },
              "accounts": {
                "acc1": {"name": "user@example.com", "isPersonal": true, "isReadOnly": false}
              },
              "primaryAccounts": {"urn:ietf:params:jmap:mail": "acc1"},
              "username": "user@example.com",
              "apiUrl": "$baseUrl/jmap/api",
              "downloadUrl": "$baseUrl/jmap/download/{accountId}/{blobId}/{name}",
              "uploadUrl": "$baseUrl/jmap/upload/{accountId}/",
              "eventSourceUrl": "$baseUrl/jmap/events",
              "state": "s1"
            }
        """.trimIndent()
    }

    private val mailboxesResponse = """
        {
          "methodResponses": [[
            "Mailbox/get",
            {
              "list": [
                {"id": "drafts", "name": "Drafts", "role": "drafts"},
                {"id": "sent", "name": "Sent", "role": "sent"}
              ]
            },
            "0"
          ]]
        }
    """.trimIndent()
}

package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

class JmapOAuthClientIntegrationTest {

    @Test
    fun `getSession refreshes token and retries after unauthorized`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "new_access",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "new_refresh"
                }
                """.trimIndent()
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )

            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            val session = client.getSession()

            assertEquals(server.url("/jmap/api").toString(), session.apiUrl)
            assertEquals("new_access", tokenAccess.currentToken?.accessToken)
            assertEquals(1, tokenAccess.savedTokens.size)

            val firstRequest = server.takeRequestOrFail()
            assertEquals("/.well-known/jmap", firstRequest.path)
            assertEquals("Bearer old_access", firstRequest.getHeader("Authorization"))

            val refreshRequest = server.takeRequestOrFail()
            assertEquals("/token", refreshRequest.path)
            assertTrue(refreshRequest.body.readUtf8().contains("refresh_token=old_refresh"))

            val retryRequest = server.takeRequestOrFail()
            assertEquals("/.well-known/jmap", retryRequest.path)
            assertEquals("Bearer new_access", retryRequest.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getSession throws when retried request still fails after refresh`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "new_access",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "new_refresh"
                }
                """.trimIndent()
            )
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"server_error"}"""))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )

            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            try {
                client.getSession()
                fail("Expected exception when retry request fails")
            } catch (error: Exception) {
                assertTrue(error.message.orEmpty().contains("JMAP session failed"))
                assertTrue(error.message.orEmpty().contains("500"))
                assertTrue(error is JmapHttpException)
                assertEquals(500, (error as JmapHttpException).statusCode)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getMailboxes refreshes token and retries JMAP api call`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "new_access",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "new_refresh"
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Mailbox/get", {"list":[{"id":"inbox","name":"Inbox"}]}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            val mailboxes = client.getMailboxes("acc1")

            assertEquals(1, mailboxes.size)
            assertEquals("inbox", mailboxes.first().id)
            assertEquals("Inbox", mailboxes.first().name)
            assertEquals("new_access", tokenAccess.currentToken?.accessToken)

            val sessionRequest = server.takeRequestOrFail()
            assertEquals("/.well-known/jmap", sessionRequest.path)
            assertEquals("Bearer old_access", sessionRequest.getHeader("Authorization"))

            val firstApiRequest = server.takeRequestOrFail()
            assertEquals("/jmap/api", firstApiRequest.path)
            assertEquals("Bearer old_access", firstApiRequest.getHeader("Authorization"))

            val refreshRequest = server.takeRequestOrFail()
            assertEquals("/token", refreshRequest.path)
            assertTrue(refreshRequest.body.readUtf8().contains("refresh_token=old_refresh"))

            val retryApiRequest = server.takeRequestOrFail()
            assertEquals("/jmap/api", retryApiRequest.path)
            assertEquals("Bearer new_access", retryApiRequest.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refresh failure from a transient server error keeps the refresh token`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"server_error"}"""))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            try {
                client.getMailboxes("acc1")
                fail("Expected exception when refresh fails")
            } catch (error: Exception) {
                // ожидаемо: транзиентный сбой не даёт восстановить сессию сразу
            }

            assertEquals("old_refresh", tokenAccess.currentToken?.refreshToken)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refresh failure from invalid_grant clears the refresh token`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            try {
                client.getMailboxes("acc1")
                fail("Expected OAuthTokenExpiredException when refresh token is rejected")
            } catch (error: Exception) {
                assertTrue(
                    "Expected OAuthTokenExpiredException, got ${error::class.java.simpleName}: ${error.message}",
                    error is OAuthTokenExpiredException
                )
            }

            assertEquals(null, tokenAccess.currentToken)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getMailboxes throws on JMAP error envelope`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["error", {"type":"serverFail","description":"temporary issue"}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            try {
                client.getMailboxes("acc1")
                fail("Expected JMAP method error")
            } catch (error: Exception) {
                assertTrue(error.message.orEmpty().contains("JMAP method error"))
                assertTrue(error.message.orEmpty().contains("serverFail"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail sends EmailSubmission set only once when the response times out`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Mailbox/get", {"list":[{"id":"drafts","name":"Drafts","role":"drafts"}]}, "0"]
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
                    ["Email/set", {"created":{"draft":{"id":"draft1"}}}, "d1"]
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
                    ["Identity/get", {"list":[{"id":"identity1","email":"user@example.com"}]}, "i1"]
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient().newBuilder()
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .build()
            )

            try {
                client.sendEmail(
                    from = "user@example.com",
                    to = listOf("rcpt@example.com"),
                    subject = "Subject",
                    body = "Body",
                    attachments = emptyList(),
                    draftId = null,
                    accountId = "acc1"
                )
                fail("Expected submission request to fail on response timeout")
            } catch (expected: SendOutcomeUnknownException) {
                // Expected: the server may have accepted the submission, the response never arrived.
            }

            val requests = (0 until server.requestCount).map { server.takeRequestOrFail() }
            val submissionRequests = requests.filter { it.body.readUtf8().contains("EmailSubmission/set") }
            assertEquals(1, submissionRequests.size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `moveEmail sends mailboxIds patch without reading current mailboxes`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/set", {"updated":{"email1":null}}, "0"]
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
                    ["Email/get", {"list":[{"id":"email1","mailboxIds":{"inbox":true,"work":true}}]}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            val moved = client.moveEmail(
                emailId = "email1",
                fromMailboxId = "inbox",
                toMailboxId = "archive",
                accountId = "acc1"
            )

            assertTrue(moved)

            val sessionRequest = server.takeRequestOrFail()
            assertEquals("/.well-known/jmap", sessionRequest.path)

            val setRequest = server.takeRequestOrFail()
            assertEquals("/jmap/api", setRequest.path)
            assertEquals(2, server.requestCount)

            val body = JSONObject(setRequest.body.readUtf8())
            val methodCall = body.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("Email/set", methodCall.getString(0))

            val update = methodCall.getJSONObject(1).getJSONObject("update").getJSONObject("email1")
            assertFalse(update.has("mailboxIds"))
            assertEquals(2, update.length())
            assertTrue(update.isNull("mailboxIds/inbox"))
            assertTrue(update.getBoolean("mailboxIds/archive"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `concurrent token requests with expired access token refresh once`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "new_access",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "new_refresh"
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "expired_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() - 1_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            val tokens = coroutineScope {
                listOf(
                    async { client.getValidAccessToken() },
                    async { client.getValidAccessToken() }
                ).awaitAll()
            }

            assertEquals(listOf("new_access", "new_access"), tokens)
            assertEquals(1, tokenAccess.savedTokens.size)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `email get requests body values only when body properties are asked for`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(emailGetResponse))
        server.enqueue(MockResponse().setResponseCode(200).setBody(emailGetResponse))
        try {
            val tokenAccess = FakeTokenStoreAccess(
                StoredToken(
                    accessToken = "old_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "old_refresh"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            client.getEmails(
                ids = listOf("email1"),
                accountId = "acc1",
                properties = listOf("id", "threadId", "from", "subject", "receivedAt", "preview", "hasAttachment", "size", "keywords")
            )
            client.getEmails(ids = listOf("email1"), accountId = "acc1")

            server.takeRequestOrFail() // session request
            val listParams = emailGetParams(server.takeRequestOrFail().body.readUtf8())
            assertFalse(listParams.has("fetchTextBodyValues"))
            assertFalse(listParams.has("fetchHTMLBodyValues"))

            val detailParams = emailGetParams(server.takeRequestOrFail().body.readUtf8())
            assertTrue(detailParams.getBoolean("fetchTextBodyValues"))
            assertTrue(detailParams.getBoolean("fetchHTMLBodyValues"))
        } finally {
            server.shutdown()
        }
    }

    private fun emailGetParams(body: String): JSONObject =
        JSONObject(body).getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1)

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

    private val emailGetResponse = """
        {
          "methodResponses": [
            ["Email/get", {"list":[{"id":"email1","threadId":"thread1","mailboxIds":{"inbox":true},"size":10,"receivedAt":"2024-01-01T00:00:00Z","subject":"Subject"}]}, "0"]
          ]
        }
    """.trimIndent()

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

private class FakeTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
    var currentToken: StoredToken? = initialToken
    val savedTokens = mutableListOf<TokenResponse>()

    override fun getTokens(server: String, email: String): StoredToken? = currentToken

    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
        savedTokens += tokenResponse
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

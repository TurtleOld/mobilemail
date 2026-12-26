package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthException
import com.mobilemail.data.oauth.OAuthHttpClientFactory
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.oauth.OAuthTransientRefreshException
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

class JmapOAuthRotationIntegrationTest {

    @Test
    fun `refresh failure from proxy 403 keeps the refresh token and does not throw OAuthTokenExpiredException`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("<html><body>403 Forbidden by proxy</body></html>")
        )
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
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
                fail("Expected exception when refresh fails with proxy 403")
            } catch (error: Exception) {
                assertTrue(
                    "Expected OAuthTransientRefreshException, got ${error::class.java.simpleName}: ${error.message}",
                    error is OAuthTransientRefreshException
                )
                val mapped = ErrorMapper.mapException(error)
                assertFalse(
                    "Proxy 403 must not map to AuthError, got $mapped",
                    mapped is AppError.AuthError
                )
            }

            assertEquals("old_refresh", tokenAccess.currentToken?.refreshToken)
            val requests = (0 until server.requestCount).map { server.takeRequestOrFail() }
            assertTrue(
                "Expected refresh request to hit /token",
                requests.any { it.path == "/token" }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refresh does not auto-retry on 503 with Retry-After 0`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Retry-After", "0")
                .setBody("""{"error":"temporarily_unavailable"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "access_token": "should_not_be_reached",
                      "token_type": "Bearer",
                      "expires_in": 3600,
                      "refresh_token": "refresh_2"
                    }
                    """.trimIndent()
                )
        )
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
                StoredToken(
                    accessToken = "expired_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() - 1_000,
                    refreshToken = "refresh_1"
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
                client.getValidAccessToken()
                fail("Expected OAuthException on 503")
            } catch (error: OAuthException) {
                assertEquals(503, error.statusCode)
            }

            assertEquals(1, server.requestCount)
            assertEquals("refresh_1", tokenAccess.currentToken?.refreshToken)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail does not auto-retry EmailSubmission on 503 with Retry-After 0`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/get",{"list":[{"id":"drafts","name":"Drafts","role":"drafts"}]},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Identity/get",{"list":[{"id":"identity1","email":"user@example.com"}]},"i1"]]}"""
            )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Retry-After", "0")
                .setBody("Service Unavailable")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["EmailSubmission/set",{"created":{"submit":{"id":"sub1"}}},"c2"]]}"""
            )
        )
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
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
                baseHttpClient = TestTls.trustedClient()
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
                fail("Expected SendOutcomeUnknownException on 503 submission")
            } catch (_: SendOutcomeUnknownException) {
                // Expected
            }

            val requests = (0 until server.requestCount).map { server.takeRequestOrFail() }
            val submissionRequests = requests.filter { it.body.readUtf8().contains("EmailSubmission/set") }
            assertEquals(1, submissionRequests.size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refresh failure from 404 invalidates metadata cache and keeps refresh token`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))
        var invalidatedEndpoint: String? = null
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
                StoredToken(
                    accessToken = "expired_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() - 1_000,
                    refreshToken = "old_refresh"
                )
            )
            val meta = metadata(server)
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = meta,
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient(),
                onMetadataInvalidated = { failedEndpoint -> invalidatedEndpoint = failedEndpoint }
            )

            try {
                client.getValidAccessToken()
                fail("Expected OAuthException on 404 token endpoint")
            } catch (error: OAuthException) {
                assertEquals(404, error.statusCode)
            }

            assertEquals(meta.tokenEndpoint, invalidatedEndpoint)
            assertEquals("old_refresh", tokenAccess.currentToken?.refreshToken)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refresh rotation stores and uses new refresh token on subsequent refresh`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "access_2",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "refresh_2"
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "access_3",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "refresh_3"
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
                StoredToken(
                    accessToken = "access_1",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() - 1_000,
                    refreshToken = "refresh_1"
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

            assertEquals("access_2", client.getValidAccessToken())
            assertEquals("refresh_2", tokenAccess.currentToken?.refreshToken)

            // Simulate expiry of access_2 and rotate again using refresh_2.
            tokenAccess.currentToken = tokenAccess.currentToken?.copy(
                expiresAt = System.currentTimeMillis() - 1_000
            )
            assertEquals("access_3", client.getValidAccessToken())
            assertEquals("refresh_3", tokenAccess.currentToken?.refreshToken)

            val firstRefresh = server.takeRequestOrFail().body.readUtf8()
            val secondRefresh = server.takeRequestOrFail().body.readUtf8()
            assertTrue(firstRefresh.contains("refresh_token=refresh_1"))
            assertTrue(secondRefresh.contains("refresh_token=refresh_2"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `proactive refresh on proxy 403 throws OAuthTransientRefreshException and keeps tokens`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("<html><body>403 Forbidden by proxy</body></html>")
        )
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
                StoredToken(
                    accessToken = "expired_access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() - 1_000,
                    refreshToken = "keep_me"
                )
            )
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "proactive-403@example.com",
                accountId = "acc1",
                tokenStoreAccess = tokenAccess,
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            try {
                client.getValidAccessToken()
                fail("Expected OAuthTransientRefreshException")
            } catch (error: Exception) {
                assertTrue(error is OAuthTransientRefreshException)
                assertFalse(ErrorMapper.mapException(error) is AppError.AuthError)
            }

            assertEquals("keep_me", tokenAccess.currentToken?.refreshToken)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `http clients for token refresh and send disable retryOnConnectionFailure`() {
        assertFalse(OAuthHttpClientFactory.forTokenRefresh().retryOnConnectionFailure)
        assertFalse(OAuthHttpClientFactory.forSend().retryOnConnectionFailure)
    }

    @Test
    fun `getOrCreate recreates cached client when oauth metadata changes`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val tokenAccess = RotationFakeTokenStoreAccess(
                StoredToken(
                    accessToken = "access",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "refresh"
                )
            )
            val oldMeta = metadata(server).copy(tokenEndpoint = server.url("/old-token").toString())
            val newMeta = metadata(server).copy(tokenEndpoint = server.url("/new-token").toString())

            val first = JmapOAuthClient.getOrCreate(
                serverUrl = server.url("/").toString(),
                email = "meta-change@example.com",
                accountId = "acc1",
                tokenStore = tokenAccess,
                metadata = oldMeta,
                clientId = "mobilemail-test"
            )
            val same = JmapOAuthClient.getOrCreate(
                serverUrl = server.url("/").toString(),
                email = "meta-change@example.com",
                accountId = "acc1",
                tokenStore = tokenAccess,
                metadata = oldMeta,
                clientId = "mobilemail-test"
            )
            val updated = JmapOAuthClient.getOrCreate(
                serverUrl = server.url("/").toString(),
                email = "meta-change@example.com",
                accountId = "acc1",
                tokenStore = tokenAccess,
                metadata = newMeta,
                clientId = "mobilemail-test"
            )

            assertTrue(first === same)
            assertFalse(first === updated)
        } finally {
            JmapOAuthClient.clearCache()
            server.shutdown()
        }
    }

    private fun metadata(server: MockWebServer): OAuthServerMetadata = OAuthServerMetadata(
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

    private fun sessionResponse(server: MockWebServer): String = """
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

private class RotationFakeTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
    var currentToken: StoredToken? = initialToken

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

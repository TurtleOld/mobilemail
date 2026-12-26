package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JmapHttpRetryIntegrationTest {

    @Test
    fun `transient JMAP HTTP errors propagate as retryable JmapHttpException`() = runTest {
        listOf(429, 502, 503, 504).forEach { statusCode ->
            val server = TestTls.httpsServer()
            server.start()
            try {
                server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody("""{"error":"transient"}"""))
                server.enqueue(MockResponse().setResponseCode(statusCode).setBody("""{"error":"transient"}"""))
                val client = JmapOAuthClient(
                    baseUrl = server.url("/").toString(),
                    email = "user@example.com",
                    accountId = "acc1",
                    tokenStoreAccess = FakeHttpRetryTokenStoreAccess(
                        StoredToken(
                            accessToken = "old_access",
                            tokenType = "Bearer",
                            expiresAt = System.currentTimeMillis() + 60_000,
                            refreshToken = "old_refresh"
                        )
                    ),
                    metadata = metadata(server),
                    clientId = "mobilemail-test",
                    baseHttpClient = TestTls.trustedClient()
                )

                val uploadError = runCatching {
                    client.uploadAttachment(byteArrayOf(1), "text/plain", "report.txt", "acc1")
                }.exceptionOrNull()
                assertTrue(
                    "upload must fail with JmapHttpException for $statusCode: $uploadError",
                    uploadError is JmapHttpException
                )
                assertEquals(statusCode, (uploadError as JmapHttpException).statusCode)
                assertTrue("upload $statusCode must be retryable", OfflineQueueManager.shouldQueue(uploadError))

                val emailSetError = runCatching {
                    client.updateEmailKeywords("email1", mapOf("\$seen" to true), "acc1")
                }.exceptionOrNull()
                assertTrue(
                    "Email/set must fail with JmapHttpException for $statusCode: $emailSetError",
                    emailSetError is JmapHttpException
                )
                assertEquals(statusCode, (emailSetError as JmapHttpException).statusCode)
                assertTrue("Email/set $statusCode must be retryable", OfflineQueueManager.shouldQueue(emailSetError))
            } finally {
                server.shutdown()
            }
        }
    }

    private fun metadata(server: MockWebServer): OAuthServerMetadata =
        OAuthServerMetadata(
            issuer = "test",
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

    private fun sessionResponse(server: MockWebServer): String =
        """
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

private class FakeHttpRetryTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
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

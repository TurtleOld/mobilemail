package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class JmapOAuthClientEmailProjectionIntegrationTest {

    @Test
    fun `email get parses id and mailboxIds projection without other fields`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["Email/get", {"list":[{"id":"email1","mailboxIds":{"inbox":true}}]}, "0"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val tokenAccess = ProjectionTokenStoreAccess(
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

            val emails = client.getEmails(
                ids = listOf("email1"),
                accountId = "acc1",
                properties = listOf("id", "mailboxIds")
            )

            assertEquals(1, emails.size)
            assertEquals("email1", emails.single().id)
            assertEquals(mapOf("inbox" to true), emails.single().mailboxIds)
        } finally {
            server.shutdown()
        }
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

private class ProjectionTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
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

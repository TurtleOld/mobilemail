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

class JmapHeaderPropertiesIntegrationTest {

    @Test
    fun `getEmails unfolds RFC 8621 raw header properties`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    [
                      "Email/get",
                      {
                        "list": [
                          {
                            "id": "email1",
                            "threadId": "thread1",
                            "mailboxIds": {"inbox": true},
                            "size": 10,
                            "receivedAt": "2024-01-01T00:00:00Z",
                            "subject": "Newsletter",
                            "header:List-Unsubscribe": " <mailto:unsub@example.com>,\r\n <https://example.com/unsub>",
                            "header:List-Unsubscribe-Post": " List-Unsubscribe=One-Click\r\n",
                            "header:Authentication-Results": " mx.example.com;\r\n\tspf=pass; dkim=pass",
                            "header:Return-Path": " <bounce@example.com>",
                            "header:Reply-To": " reply@example.com"
                          }
                        ]
                      },
                      "0"
                    ]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val client = JmapOAuthClient(
                baseUrl = server.url("/").toString(),
                email = "user@example.com",
                accountId = "acc1",
                tokenStoreAccess = HeaderTestTokenStore(
                    StoredToken(
                        accessToken = "valid_access",
                        tokenType = "Bearer",
                        expiresAt = System.currentTimeMillis() + 60_000,
                        refreshToken = "valid_refresh"
                    )
                ),
                metadata = metadata(server),
                clientId = "mobilemail-test",
                baseHttpClient = TestTls.trustedClient()
            )

            val emails = client.getEmails(
                accountId = "acc1",
                ids = listOf("email1"),
                properties = listOf(
                    "id",
                    "threadId",
                    "mailboxIds",
                    "receivedAt",
                    "header:List-Unsubscribe",
                    "header:List-Unsubscribe-Post",
                    "header:Authentication-Results",
                    "header:Return-Path",
                    "header:Reply-To"
                )
            )

            val headers = emails.single().headers
            assertEquals("<mailto:unsub@example.com>, <https://example.com/unsub>", headers["List-Unsubscribe"])
            assertEquals("List-Unsubscribe=One-Click", headers["List-Unsubscribe-Post"])
            assertEquals("mx.example.com; spf=pass; dkim=pass", headers["Authentication-Results"])
            assertEquals("<bounce@example.com>", headers["Return-Path"])
            assertEquals("reply@example.com", headers["Reply-To"])
        } finally {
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
            "urn:ietf:params:jmap:mail": "acc1"
          }
        }
    """.trimIndent()
}

private class HeaderTestTokenStore(initialToken: StoredToken?) : TokenStoreAccess {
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

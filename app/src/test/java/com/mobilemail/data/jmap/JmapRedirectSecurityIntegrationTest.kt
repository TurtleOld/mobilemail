package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at TestTls MockWebServer seam: exercises real OkHttp redirects, TLS origins, headers, and bodies
class JmapRedirectSecurityIntegrationTest {

    @Test
    fun `authorized JMAP client follows 307 same-origin relative and absolute redirects with bearer token`() = runTest {
        val mailServer = TestTls.httpsServer()
        mailServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val sessionJson = """
                {
                  "apiUrl": "$origin/jmap/api",
                  "downloadUrl": "$origin/jmap/download/{accountId}/{blobId}/{name}",
                  "uploadUrl": "$origin/jmap/upload/{accountId}/",
                  "accounts": { "acc-1": { "name": "Personal" } },
                  "primaryAccounts": { "mail": "acc-1" }
                }
            """.trimIndent()

            val locations = listOf(
                "/jmap/session",
                "$origin/jmap/session"
            )
            for (location in locations) {
                mailServer.enqueue(
                    MockResponse()
                        .setResponseCode(307)
                        .setHeader("Location", location)
                )
                mailServer.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(sessionJson)
                )

                val client = createClient(mailServer)
                val session = client.getSession()
                assertEquals("$origin/jmap/api", session.apiUrl)

                val wellKnownRequest = mailServer.takeRequestOrFail()
                assertEquals("/.well-known/jmap", wellKnownRequest.path)
                assertEquals("Bearer secret-access-token", wellKnownRequest.getHeader("Authorization"))

                val sessionRequest = mailServer.takeRequestOrFail()
                assertEquals("/jmap/session", sessionRequest.path)
                assertEquals("Bearer secret-access-token", sessionRequest.getHeader("Authorization"))
            }
        } finally {
            mailServer.shutdown()
        }
    }

    @Test
    fun `authorized JMAP client blocks 307 cross-origin missing location and http downgrade redirects`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val attackerUrl = attackerServer.url("/jmap/session")
                .newBuilder()
                .host("127.0.0.1")
                .build()
                .toString()
            assertTrue(
                "Test must use distinct hostnames for redirect target",
                mailServer.url("/").host != attackerServer.url("/").newBuilder().host("127.0.0.1").build().host
            )
            attackerServer.enqueue(MockResponse().setResponseCode(200))
            val httpDowngrade = "http://${mailServer.hostName}:${mailServer.port}/jmap/session"
            val blockedResponses = listOf(
                MockResponse()
                    .setResponseCode(307)
                    .setHeader("Location", attackerUrl),
                MockResponse()
                    .setResponseCode(307)
                    .setHeader("Location", httpDowngrade),
                MockResponse()
                    .setResponseCode(307)
            )

            for (response in blockedResponses) {
                mailServer.enqueue(response)
                val client = createClient(mailServer)
                val result = runCatching { client.getSession() }
                assertTrue("Expected blocked redirect to fail session fetch", result.isFailure)
                mailServer.takeRequestOrFail()
            }

            assertEquals(blockedResponses.size, mailServer.requestCount)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `authorized JMAP client stops following same-origin redirects after 5 hops`() = runTest {
        val mailServer = TestTls.httpsServer()
        mailServer.start()
        try {
            repeat(6) { hop ->
                mailServer.enqueue(
                    MockResponse()
                        .setResponseCode(307)
                        .setHeader("Location", "/hop/${hop + 1}")
                )
            }

            val client = createClient(mailServer)
            val result = runCatching { client.getSession() }
            assertTrue("Expected redirect chain longer than 5 hops to fail", result.isFailure)
            assertEquals(6, mailServer.requestCount)
        } finally {
            mailServer.shutdown()
        }
    }

    private fun createClient(server: MockWebServer): JmapOAuthClient {
        val origin = server.url("/").toString().trimEnd('/')
        return JmapOAuthClient(
            baseUrl = origin,
            email = "user@example.com",
            accountId = "acc-1",
            tokenStoreAccess = StaticTokenStore(
                StoredToken(
                    accessToken = "secret-access-token",
                    tokenType = "Bearer",
                    expiresAt = System.currentTimeMillis() + 60_000,
                    refreshToken = "refresh-token"
                )
            ),
            metadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = "$origin/oauth/device",
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = null,
                registrationEndpoint = null,
                introspectionEndpoint = null,
                revocationEndpoint = "$origin/oauth/revoke",
                grantTypesSupported = listOf("urn:ietf:params:oauth:grant-type:device_code", "refresh_token"),
                responseTypesSupported = null,
                scopesSupported = null
            ),
            clientId = "mobilemail-client-123",
            baseHttpClient = TestTls.trustedClient()
        )
    }

    private class StaticTokenStore(private var token: StoredToken?) : TokenStoreAccess {
        override fun getTokens(server: String, email: String): StoredToken? = token
        override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
            token = StoredToken(
                accessToken = tokenResponse.accessToken,
                tokenType = tokenResponse.tokenType,
                expiresAt = tokenResponse.expiresIn?.let { System.currentTimeMillis() + it * 1000L },
                refreshToken = tokenResponse.refreshToken
            )
        }

        override fun clearTokens(server: String, email: String) {
            token = null
        }
    }
}

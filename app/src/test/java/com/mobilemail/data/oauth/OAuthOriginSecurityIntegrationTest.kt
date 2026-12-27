package com.mobilemail.data.oauth

import com.mobilemail.BuildConfig
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.InMemoryNtfyCursorPreferences
import com.mobilemail.notifications.NtfyClient
import com.mobilemail.notifications.NtfyCursorStore
import com.mobilemail.notifications.NtfyTopicPattern
import com.mobilemail.testing.TestTls
import com.mobilemail.ui.navigation.buildTokenRevocationSnapshot
import com.mobilemail.ui.navigation.revokeSnapshotBestEffort
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

// mock at TestTls MockWebServer seam: exercises real OkHttp redirects, TLS origins, headers, and bodies
class OAuthOriginSecurityIntegrationTest {

    @Test
    fun `authorized JMAP client does not follow cross-host redirect with 401 or leak bearer token`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val mailUrl = mailServer.url("/").toString()
            val attackerUrl = attackerServer.url("/steal")
                .newBuilder()
                .host("127.0.0.1")
                .build()
                .toString()
            assertTrue(
                "Test must use distinct hostnames for redirect target",
                mailServer.url("/").host != attackerServer.url("/").newBuilder().host("127.0.0.1").build().host
            )
            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", attackerUrl)
            )
            attackerServer.enqueue(MockResponse().setResponseCode(401))

            val tokenStore = StaticTokenStore(validToken("secret-access-token"))
            val client = JmapOAuthClient(
                baseUrl = mailUrl,
                email = "user@example.com",
                accountId = "acc-1",
                tokenStoreAccess = tokenStore,
                metadata = metadataFor(mailServer),
                clientId = "mobilemail-client-123",
                baseHttpClient = TestTls.trustedClient()
            )

            val result = runCatching { client.getSession() }

            assertTrue("Expected redirect response to fail session fetch", result.isFailure)
            assertEquals(1, mailServer.requestCount)
            assertEquals(0, attackerServer.requestCount)
            assertEquals("Bearer secret-access-token", mailServer.takeRequestOrFail().getHeader("Authorization"))
            assertEquals(0, tokenStore.saveCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `refresh authenticator refuses to refresh or attach token for untrusted host 401`() {
        val trustedOrigin = "https://mail.example.com".toHttpUrl()
        val refreshCalls = AtomicInteger(0)
        val provider = object : OAuthAccessTokenProvider {
            override fun getAccessToken(): String = "initial-token"
            override fun refreshAccessToken(staleToken: String?): String {
                refreshCalls.incrementAndGet()
                return "refreshed-secret-token"
            }
        }
        val authenticator = OAuthRefreshAuthenticator(provider, trustedOrigin)
        val crossHostRequest = Request.Builder()
            .url("https://attacker.example.com/jmap/api")
            .header("Authorization", "Bearer initial-token")
            .build()
        val unauthorizedResponse = Response.Builder()
            .request(crossHostRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .body("".toResponseBody())
            .build()

        val retry = authenticator.authenticate(route = null, response = unauthorizedResponse)

        assertNull("Authenticator must not retry 401 against untrusted host", retry)
        assertEquals(0, refreshCalls.get())
    }

    @Test
    fun `authorization interceptor refuses untrusted origin before reading token`() {
        val trustedOrigin = "https://mail.example.com".toHttpUrl()
        val tokenReads = AtomicInteger(0)
        val provider = object : OAuthAccessTokenProvider {
            override fun getAccessToken(): String {
                tokenReads.incrementAndGet()
                return "secret-token"
            }

            override fun refreshAccessToken(staleToken: String?): String = "unused"
        }
        val client = OAuthHttpClientFactory.authorizedClient(
            tokenProvider = provider,
            trustedOrigin = trustedOrigin,
            baseClient = TestTls.trustedClient()
        )
        val attackerServer = TestTls.httpsServer()
        attackerServer.start()
        try {
            val request = Request.Builder()
                .url(attackerServer.url("/api"))
                .build()
            try {
                client.newCall(request).execute()
                fail("Expected IOException when sending authorized request to untrusted origin")
            } catch (_: IOException) {
                // expected
            }

            assertEquals(0, tokenReads.get())
            assertEquals(0, attackerServer.requestCount)
        } finally {
            attackerServer.shutdown()
        }
    }

    @Test
    fun `JMAP session rejects http and cross-origin api download and upload URLs`() = runTest {
        val mailServer = TestTls.httpsServer()
        val otherServer = TestTls.httpsServer()
        mailServer.start()
        otherServer.start()
        try {
            val cases = listOf(
                Triple(
                    "http://localhost/jmap/api",
                    mailServer.url("/jmap/download").toString(),
                    mailServer.url("/jmap/upload").toString()
                ),
                Triple(
                    otherServer.url("/jmap/api").toString(),
                    mailServer.url("/jmap/download").toString(),
                    mailServer.url("/jmap/upload").toString()
                ),
                Triple(
                    mailServer.url("/jmap/api").toString(),
                    "http://localhost/jmap/download",
                    mailServer.url("/jmap/upload").toString()
                ),
                Triple(
                    mailServer.url("/jmap/api").toString(),
                    otherServer.url("/jmap/download").toString(),
                    mailServer.url("/jmap/upload").toString()
                ),
                Triple(
                    mailServer.url("/jmap/api").toString(),
                    mailServer.url("/jmap/download").toString(),
                    otherServer.url("/jmap/upload/{accountId}").toString()
                )
            )

            for ((apiUrl, downloadUrl, uploadUrl) in cases) {
                mailServer.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "apiUrl": "$apiUrl",
                          "downloadUrl": "$downloadUrl",
                          "uploadUrl": "$uploadUrl",
                          "accounts": { "acc-1": { "name": "Personal" } },
                          "primaryAccounts": { "mail": "acc-1" }
                        }
                        """.trimIndent()
                    )
                )
                val client = JmapOAuthClient(
                    baseUrl = mailServer.url("/").toString(),
                    email = "user@example.com",
                    accountId = "acc-1",
                    tokenStoreAccess = StaticTokenStore(validToken("access-token")),
                    metadata = metadataFor(mailServer),
                    clientId = "mobilemail-client-123",
                    baseHttpClient = TestTls.trustedClient()
                )

                val outcome = runCatching { client.getSession() }
                assertTrue("Expected untrusted session URLs ($apiUrl, $downloadUrl, $uploadUrl) to be rejected", outcome.isFailure)
            }
            assertEquals(0, otherServer.requestCount)
        } finally {
            mailServer.shutdown()
            otherServer.shutdown()
        }
    }

    @Test
    fun `JMAP session preserves literal template placeholders on trusted origin`() = runTest {
        val mailServer = TestTls.httpsServer()
        mailServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val expectedDownload = "$origin/jmap/download/{accountId}/{blobId}/{name}?accept={type}"
            val expectedUpload = "$origin/jmap/upload/{accountId}/"
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "apiUrl": "$origin/jmap/api",
                      "downloadUrl": "$expectedDownload",
                      "uploadUrl": "$expectedUpload",
                      "accounts": { "acc-1": { "name": "Personal" } },
                      "primaryAccounts": { "mail": "acc-1" }
                    }
                    """.trimIndent()
                )
            )
            val client = JmapOAuthClient(
                baseUrl = origin,
                email = "user@example.com",
                accountId = "acc-1",
                tokenStoreAccess = StaticTokenStore(validToken("access-token")),
                metadata = metadataFor(mailServer),
                clientId = "mobilemail-client-123",
                baseHttpClient = TestTls.trustedClient()
            )

            val session = client.getSession()

            assertEquals("$origin/jmap/api", session.apiUrl)
            assertEquals(expectedDownload, session.downloadUrl)
            assertEquals(expectedUpload, session.uploadUrl)
        } finally {
            mailServer.shutdown()
        }
    }

    @Test
    fun `OAuth discovery rejects http server URL, mismatched issuer, untrusted endpoints, and redirects`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val attackerOrigin = attackerServer.url("/").toString().trimEnd('/')
            val discovery = OAuthDiscovery(TestTls.trustedClient())

            // 1. Plain http:// serverUrl rejected before any HTTP call
            val httpServerResult = runCatching { discovery.discover("http://mail.example.com") }
            assertTrue("Expected http:// serverUrl to be rejected", httpServerResult.isFailure)
            assertEquals(0, mailServer.requestCount)

            // 2. Cross-host issuer rejected
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$attackerOrigin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            assertTrue(runCatching { discovery.discover(origin) }.isFailure)

            // 3. Cross-host token_endpoint rejected
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$attackerOrigin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            assertTrue(runCatching { discovery.discover(origin) }.isFailure)

            // 4. Plain http:// revocation_endpoint rejected
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token",
                      "revocation_endpoint": "http://localhost/oauth/revoke"
                    }
                    """.trimIndent()
                )
            )
            assertTrue(runCatching { discovery.discover(origin) }.isFailure)

            // 5. Redirect on discovery endpoint is not followed
            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "$attackerOrigin/.well-known/openid-configuration")
            )
            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "$attackerOrigin/.well-known/oauth-authorization-server")
            )
            assertTrue(runCatching { discovery.discover(origin) }.isFailure)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `OAuth discovery rejects issuer with different path on same host per RFC 8414`() = runTest {
        val mailServer = TestTls.httpsServer()
        mailServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val tenantA = "$origin/tenant-a"
            val tenantB = "$origin/tenant-b"
            val discovery = OAuthDiscovery(TestTls.trustedClient())

            // Different path on same host must be rejected
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$tenantB",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            assertTrue(runCatching { discovery.discover(tenantA) }.isFailure)

            // Trailing slash mismatch must be rejected per RFC 8414 § 3.3
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$tenantA/",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            assertTrue(runCatching { discovery.discover(tenantA) }.isFailure)

            // Exact matching path must be accepted
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$tenantA",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            val metadata = discovery.discover(tenantA)
            assertEquals(tenantA, metadata.issuer)
            assertTrue(OAuthOriginValidator.isMetadataValid(metadata, tenantA))

            // Trailing slash in input serverUrl must match issuer with trailing slash and pass cache validation
            val tenantAWithSlash = "$tenantA/"
            mailServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "issuer": "$tenantAWithSlash",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
            )
            val slashMetadata = discovery.discover(tenantAWithSlash)
            assertEquals(tenantAWithSlash, slashMetadata.issuer)
            assertTrue(OAuthOriginValidator.isMetadataValid(slashMetadata, tenantAWithSlash))
        } finally {
            mailServer.shutdown()
        }
    }

    @Test
    fun `cached metadata validation and token refresh reject untrusted endpoints`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val attackerOrigin = attackerServer.url("/").toString().trimEnd('/')
            val valid = metadataFor(mailServer)
            val badToken = valid.copy(tokenEndpoint = "$attackerOrigin/oauth/token")
            val httpRevoke = valid.copy(revocationEndpoint = "http://localhost/oauth/revoke")
            val wrongPathIssuer = valid.copy(issuer = "$origin/other-tenant")

            assertTrue(OAuthOriginValidator.isMetadataValid(valid, origin))
            assertFalse(OAuthOriginValidator.isMetadataValid(badToken, origin))
            assertFalse(OAuthOriginValidator.isMetadataValid(httpRevoke, origin))
            assertFalse(OAuthOriginValidator.isMetadataValid(wrongPathIssuer, origin))

            val refresh = OAuthTokenRefresh(badToken, BuildConfig.OAUTH_CLIENT_ID, TestTls.trustedClient())
            assertTrue(runCatching { refresh.refreshToken("old-refresh") }.isFailure)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `push proxy refuses mismatched origin and non-https URL without fetching token`() = runTest {
        val mailServer = TestTls.httpsServer()
        val proxyServer = TestTls.httpsServer()
        mailServer.start()
        proxyServer.start()
        try {
            val tokenFetches = AtomicInteger(0)
            val topic = NtfyTopicPattern.forAccount("acc-1")
            val cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences())

            val mismatchedClient = NtfyClient(
                baseUrl = proxyServer.url("/").toString(),
                httpClient = TestTls.trustedClient(),
                cursorStore = cursorStore,
                resolveSession = { SavedSession(mailServer.url("/").toString(), "user@example.com", "acc-1") },
                resolveAccessToken = {
                    tokenFetches.incrementAndGet()
                    "full-scope-jmap-token"
                },
                isSessionActive = { true }
            )
            assertTrue(runCatching { mismatchedClient.fetchPendingMessages(topic) }.isFailure)
            assertEquals(0, tokenFetches.get())
            assertEquals(0, proxyServer.requestCount)

            val httpProxyClient = NtfyClient(
                baseUrl = "http://localhost:8080",
                httpClient = TestTls.trustedClient(),
                cursorStore = cursorStore,
                resolveSession = { SavedSession("https://localhost:8080", "user@example.com", "acc-1") },
                resolveAccessToken = {
                    tokenFetches.incrementAndGet()
                    "full-scope-jmap-token"
                },
                isSessionActive = { true }
            )
            assertTrue(runCatching { httpProxyClient.fetchPendingMessages(topic) }.isFailure)
            assertEquals(0, tokenFetches.get())
        } finally {
            mailServer.shutdown()
            proxyServer.shutdown()
        }
    }

    @Test
    fun `push proxy does not follow redirects to attacker origin`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", attackerServer.url("/api/mobile/ntfy/poll").toString())
            )
            val topic = NtfyTopicPattern.forAccount("acc-1")
            val client = NtfyClient(
                baseUrl = mailServer.url("/").toString(),
                httpClient = TestTls.trustedClient().newBuilder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build(),
                cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences()),
                resolveSession = { SavedSession(mailServer.url("/").toString(), "user@example.com", "acc-1") },
                resolveAccessToken = { "full-scope-jmap-token" },
                isSessionActive = { true }
            )

            assertTrue(runCatching { client.fetchPendingMessages(topic) }.isFailure)
            assertEquals(1, mailServer.requestCount)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `token revocation snapshot sends configured OAUTH_CLIENT_ID and rejects untrusted endpoints`() = runTest {
        val server = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        server.start()
        attackerServer.start()
        try {
            val serverUrl = server.url("/").toString().trimEnd('/')
            val attackerUrl = attackerServer.url("/oauth/revoke").toString()
            val expectedClientId = BuildConfig.OAUTH_CLIENT_ID
            val encodedExpectedClientId = URLEncoder.encode(expectedClientId, "UTF-8")

            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200))
            val snapshot = buildTokenRevocationSnapshot(
                server = serverUrl,
                endpoint = "$serverUrl/oauth/revoke",
                accessToken = "access-xyz",
                refreshToken = "refresh-abc"
            )
            revokeSnapshotBestEffort(snapshot, client = TestTls.trustedClient())

            val refreshBody = server.takeRequestOrFail().body.readUtf8()
            assertTrue(refreshBody.contains("client_id=$encodedExpectedClientId"))
            assertFalse(refreshBody.contains("client_id=${URLEncoder.encode(serverUrl, "UTF-8")}"))
            assertTrue(refreshBody.contains("token=refresh-abc"))
            assertTrue(refreshBody.contains("token_type_hint=refresh_token"))

            val accessBody = server.takeRequestOrFail().body.readUtf8()
            assertTrue(accessBody.contains("client_id=$encodedExpectedClientId"))
            assertFalse(accessBody.contains("client_id=${URLEncoder.encode(serverUrl, "UTF-8")}"))
            assertTrue(accessBody.contains("token=access-xyz"))
            assertTrue(accessBody.contains("token_type_hint=access_token"))

            // Cross-origin revocation endpoint must be refused
            val crossOriginRevocation = OAuthTokenRevocation(
                revocationEndpoint = attackerUrl,
                clientId = expectedClientId,
                client = TestTls.trustedClient(),
                expectedServerUrl = serverUrl
            )
            assertFalse(crossOriginRevocation.revokeToken("refresh-abc", "refresh_token"))
            assertEquals(0, attackerServer.requestCount)

            // Plain http:// revocation endpoint must be refused
            val httpRevocation = OAuthTokenRevocation(
                revocationEndpoint = "http://localhost/oauth/revoke",
                clientId = expectedClientId,
                client = TestTls.trustedClient(),
                expectedServerUrl = serverUrl
            )
            assertFalse(httpRevocation.revokeToken("refresh-abc", "refresh_token"))

            // Redirect must not be followed
            val redirectRevocation = OAuthTokenRevocation(
                revocationEndpoint = "$serverUrl/oauth/revoke",
                clientId = expectedClientId,
                client = TestTls.trustedClient(),
                expectedServerUrl = serverUrl
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", attackerServer.url("/steal").toString())
            )
            assertFalse(redirectRevocation.revokeToken("refresh-abc", "refresh_token"))
            assertEquals(0, attackerServer.requestCount)
        } finally {
            server.shutdown()
            attackerServer.shutdown()
        }
    }

    private fun validToken(accessToken: String): StoredToken = StoredToken(
        accessToken = accessToken,
        tokenType = "Bearer",
        expiresAt = System.currentTimeMillis() + 60_000,
        refreshToken = "refresh-token"
    )

    private fun metadataFor(server: MockWebServer): OAuthServerMetadata {
        val origin = server.url("/").toString().trimEnd('/')
        return OAuthServerMetadata(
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
        )
    }

    private class StaticTokenStore(private var token: StoredToken?) : TokenStoreAccess {
        var saveCount: Int = 0
        override fun getTokens(server: String, email: String): StoredToken? = token
        override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
            saveCount++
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

package com.mobilemail.data.oauth

import com.mobilemail.data.security.SecureKeyValueStore
import com.mobilemail.data.security.SecureReadResult
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

// mock at TestTls MockWebServer seam: exercises real OkHttp redirects, TLS origins, PKCE S256 math, and form bodies
class OAuthPkceIntegrationTest {

    @Test
    fun `buildAuthorizationRequest generates S256 challenge and exchanges code with matching verifier`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().trimEnd('/')
            val metadata = pkceMetadata(origin)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        "{\"access_token\":\"pkce-access-token\",\"token_type\":\"Bearer\"," +
                            "\"expires_in\":3600,\"refresh_token\":\"pkce-refresh-token\"}"
                    )
            )

            val clientId = "custom-client-123"
            val redirectUri = OAuthPkceClient.DEFAULT_REDIRECT_URI
            val pkceClient = OAuthPkceClient(client = TestTls.trustedClient())
            val authRequest = pkceClient.buildAuthorizationRequest(origin, metadata, clientId, redirectUri)

            val parsedAuthUrl = authRequest.authorizationUrl.toHttpUrl()
            val actualEndpoint =
                "${parsedAuthUrl.scheme}://${parsedAuthUrl.host}:${parsedAuthUrl.port}${parsedAuthUrl.encodedPath}"
            assertEquals("$origin/oauth/authorize", actualEndpoint)
            assertEquals("code", parsedAuthUrl.queryParameter("response_type"))
            assertEquals(clientId, parsedAuthUrl.queryParameter("client_id"))
            assertEquals(redirectUri, parsedAuthUrl.queryParameter("redirect_uri"))
            assertEquals("S256", parsedAuthUrl.queryParameter("code_challenge_method"))
            assertEquals(authRequest.session.state, parsedAuthUrl.queryParameter("state"))

            val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(authRequest.session.codeVerifier.toByteArray(Charsets.US_ASCII))
            )
            assertEquals(expectedChallenge, parsedAuthUrl.queryParameter("code_challenge"))
            assertTrue("code_verifier must satisfy RFC 7636 length", authRequest.session.codeVerifier.length in 43..128)
            assertTrue("state must be sufficiently random", authRequest.session.state.length >= 32)

            val token = pkceClient.exchangeCodeForToken(
                session = authRequest.session,
                code = "auth-code-xyz",
                receivedState = authRequest.session.state,
                metadata = metadata
            )
            assertEquals("pkce-access-token", token.accessToken)
            assertEquals("Bearer", token.tokenType)
            assertEquals(3600, token.expiresIn)
            assertEquals("pkce-refresh-token", token.refreshToken)

            val recorded = server.takeRequestOrFail()
            assertEquals("POST", recorded.method)
            assertEquals("/oauth/token", recorded.path)
            val form = parseForm(recorded.body.readUtf8())
            assertEquals("authorization_code", form["grant_type"])
            assertEquals("auth-code-xyz", form["code"])
            assertEquals(redirectUri, form["redirect_uri"])
            assertEquals(clientId, form["client_id"])
            assertEquals(authRequest.session.codeVerifier, form["code_verifier"])
        } finally {
            server.shutdown()
        }
    }

    private fun pkceMetadata(origin: String): OAuthServerMetadata = OAuthServerMetadata(
        issuer = origin,
        deviceAuthorizationEndpoint = null,
        tokenEndpoint = "$origin/oauth/token",
        authorizationEndpoint = "$origin/oauth/authorize",
        registrationEndpoint = null,
        introspectionEndpoint = null,
        revocationEndpoint = null,
        grantTypesSupported = listOf(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE, "refresh_token"),
        responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
        scopesSupported = DeviceFlowClient.DEFAULT_SCOPES,
        codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
    )

    @Test
    fun `exchangeCodeForToken rejects mismatched state and expired session without sending request`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().trimEnd('/')
            val metadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = null,
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = null,
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE),
                responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
                scopesSupported = null,
                codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
            )
            var now = 1_000_000L
            val pkceClient = OAuthPkceClient(
                client = TestTls.trustedClient(),
                nowMillis = { now }
            )
            val authRequest = pkceClient.buildAuthorizationRequest(
                serverUrl = origin,
                metadata = metadata,
                clientId = "client-a"
            )

            try {
                pkceClient.exchangeCodeForToken(
                    session = authRequest.session,
                    code = "valid-code",
                    receivedState = "${authRequest.session.state}-tampered",
                    metadata = metadata
                )
                fail("Expected OAuthException on state mismatch")
            } catch (e: OAuthException) {
                assertTrue(e.message.contains("state", ignoreCase = true))
            }
            assertEquals(0, server.requestCount)

            now += OAuthPkceClient.MAX_SESSION_AGE_MILLIS + 1
            try {
                pkceClient.exchangeCodeForToken(
                    session = authRequest.session,
                    code = "valid-code",
                    receivedState = authRequest.session.state,
                    metadata = metadata
                )
                fail("Expected OAuthException on expired session")
            } catch (e: OAuthException) {
                assertTrue(e.message.contains("истекла", ignoreCase = true))
            }
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `exchangeCodeForToken rejects cross-origin token endpoint and does not follow redirect`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val attackerOrigin = attackerServer.url("/").toString().trimEnd('/')
            val validMetadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = null,
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = null,
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE),
                responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
                scopesSupported = null,
                codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
            )
            val pkceClient = OAuthPkceClient(client = TestTls.trustedClient())
            val authRequest = pkceClient.buildAuthorizationRequest(
                serverUrl = origin,
                metadata = validMetadata,
                clientId = "client-a"
            )

            val crossOriginTokenMetadata = validMetadata.copy(tokenEndpoint = "$attackerOrigin/oauth/token")
            assertTrue(
                runCatching {
                    pkceClient.exchangeCodeForToken(
                        session = authRequest.session,
                        code = "code-1",
                        receivedState = authRequest.session.state,
                        metadata = crossOriginTokenMetadata
                    )
                }.isFailure
            )
            assertEquals(0, attackerServer.requestCount)

            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "$attackerOrigin/steal-code")
            )
            assertTrue(
                runCatching {
                    pkceClient.exchangeCodeForToken(
                        session = authRequest.session,
                        code = "code-2",
                        receivedState = authRequest.session.state,
                        metadata = validMetadata
                    )
                }.isFailure
            )
            assertEquals(1, mailServer.requestCount)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `parseCallbackUri handles valid code, oauth errors, and rejects invalid redirect URIs`() {
        val valid = OAuthPkceClient.parseCallbackUri(
            "${OAuthPkceClient.DEFAULT_REDIRECT_URI}?code=abc123&state=xyz789"
        )
        assertEquals(OAuthCallbackResult.Code("abc123", "xyz789"), valid)

        val err = OAuthPkceClient.parseCallbackUri(
            "${OAuthPkceClient.DEFAULT_REDIRECT_URI}?error=access_denied&error_description=User+denied&state=xyz789"
        )
        assertEquals(OAuthCallbackResult.Error("access_denied", "User denied", "xyz789"), err)

        assertTrue(
            OAuthPkceClient.parseCallbackUri("https://evil.example.com/oauth/callback?code=a&state=b")
                is OAuthCallbackResult.Invalid
        )
        assertTrue(
            OAuthPkceClient.parseCallbackUri("${OAuthPkceClient.DEFAULT_REDIRECT_URI}?code=onlycode")
                is OAuthCallbackResult.Invalid
        )
        assertTrue(
            OAuthPkceClient.parseCallbackUri("${OAuthPkceClient.DEFAULT_REDIRECT_URI}?state=onlystate")
                is OAuthCallbackResult.Invalid
        )
        assertFalse(OAuthPkceClient.validateCallbackState("expected", "received"))
        assertFalse(OAuthPkceClient.validateCallbackState("", ""))
    }

    @Test
    fun `SecurePendingPkceStore persists synchronously across recreated instances`() {
        val backing = mutableMapOf<String, String>()
        var syncWrites = 0
        val storeBackend = object : SecureKeyValueStore {
            override fun putString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override fun putStringSync(key: String, value: String?): Boolean {
                syncWrites++
                putString(key, value)
                return true
            }
            override fun readString(key: String): SecureReadResult<String> =
                backing[key]?.let { SecureReadResult.Value(it) } ?: SecureReadResult.Missing
            override fun putLong(key: String, value: Long?) = putString(key, value?.toString())
            override fun readLong(key: String): SecureReadResult<Long> =
                backing[key]?.toLongOrNull()?.let { SecureReadResult.Value(it) } ?: SecureReadResult.Missing
            override fun putInt(key: String, value: Int?) = putString(key, value?.toString())
            override fun readInt(key: String): SecureReadResult<Int> =
                backing[key]?.toIntOrNull()?.let { SecureReadResult.Value(it) } ?: SecureReadResult.Missing
            override fun putBoolean(key: String, value: Boolean?) = putString(key, value?.toString())
            override fun readBoolean(key: String): SecureReadResult<Boolean> =
                backing[key]?.toBooleanStrictOrNull()?.let { SecureReadResult.Value(it) } ?: SecureReadResult.Missing
            override fun contains(key: String): Boolean = backing.containsKey(key)
            override fun remove(vararg keys: String) { keys.forEach { backing.remove(it) } }
            override fun clear(): Boolean { backing.clear(); return true }
        }

        val session = PendingPkceSession(
            serverUrl = "https://mail.example.com",
            codeVerifier = "verifier-1234567890",
            state = "state-1234567890",
            redirectUri = OAuthPkceClient.DEFAULT_REDIRECT_URI,
            clientId = "dcr-client-42",
            createdAtMillis = 42_000L
        )
        assertTrue(SecurePendingPkceStore(storeBackend).save(session))
        assertEquals(1, syncWrites)

        val restored = SecurePendingPkceStore(storeBackend).load()
        assertNotNull(restored)
        assertEquals(session, restored)

        SecurePendingPkceStore(storeBackend).clear()
        assertEquals(null, SecurePendingPkceStore(storeBackend).load())
    }

    private fun parseForm(body: String): Map<String, String> =
        body.split("&")
            .filter { it.contains("=") }
            .associate {
                val (k, v) = it.split("=", limit = 2)
                URLDecoder.decode(k, Charsets.UTF_8.name()) to URLDecoder.decode(v, Charsets.UTF_8.name())
            }
}

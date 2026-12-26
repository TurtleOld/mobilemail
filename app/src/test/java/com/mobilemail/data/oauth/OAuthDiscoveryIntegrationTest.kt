package com.mobilemail.data.oauth

import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.io.EOFException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

class OAuthDiscoveryIntegrationTest {

    @Test
    fun `discover uses openid configuration when available`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token",
                      "grant_types_supported": ["urn:ietf:params:oauth:grant-type:device_code", "refresh_token"]
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            val metadata = discovery.discover(server.url("/").toString())

            assertEquals(origin, metadata.issuer)
            assertEquals("$origin/oauth/device", metadata.deviceAuthorizationEndpoint)
            assertEquals("$origin/oauth/token", metadata.tokenEndpoint)
            assertEquals("/.well-known/openid-configuration", server.takeRequestOrFail().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover falls back to oauth authorization server endpoint`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token",
                      "grant_types_supported": ["urn:ietf:params:oauth:grant-type:device_code", "refresh_token"]
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            val metadata = discovery.discover(server.url("/").toString())

            assertEquals("$origin/oauth/token", metadata.tokenEndpoint)
            assertEquals("/.well-known/openid-configuration", server.takeRequestOrFail().path)
            assertEquals("/.well-known/openid-configuration", server.takeRequestOrFail().path)
            assertEquals("/.well-known/openid-configuration", server.takeRequestOrFail().path)
            assertEquals("/.well-known/oauth-authorization-server", server.takeRequestOrFail().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover succeeds when grant_types_supported is absent`() = runTest {
        // RFC 8414: grant_types_supported is optional; absence means no server-side restriction declared.
        // We must not reject such servers — older or minimal implementations may omit the field.
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            val metadata = discovery.discover(server.url("/").toString())
            assertEquals("$origin/oauth/token", metadata.tokenEndpoint)
            assertTrue(metadata.grantTypesSupported.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover throws when server supports neither authorization_code nor device_code grant`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token",
                      "grant_types_supported": ["client_credentials"]
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            try {
                discovery.discover(server.url("/").toString())
                fail("Expected OAuthException for unsupported grant types")
            } catch (e: OAuthException) {
                assertTrue(e.message.contains("authorization_code") || e.message.contains("device_code"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover accepts authorization code PKCE metadata without device endpoint and selects flow`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "authorization_endpoint": "$origin/oauth/authorize",
                      "token_endpoint": "$origin/oauth/token",
                      "registration_endpoint": "$origin/oauth/register",
                      "grant_types_supported": ["authorization_code", "refresh_token"],
                      "response_types_supported": ["code"],
                      "code_challenge_methods_supported": ["S256"]
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            val metadata = discovery.discover(server.url("/").toString())

            assertEquals("$origin/oauth/authorize", metadata.authorizationEndpoint)
            assertEquals("$origin/oauth/register", metadata.registrationEndpoint)
            assertEquals(null, metadata.deviceAuthorizationEndpoint)
            assertTrue(metadata.supportsAuthorizationCodePkce)
            assertTrue(metadata.supportsDynamicClientRegistration)
            assertEquals(OAuthFlow.AUTHORIZATION_CODE_PKCE, selectOAuthFlow(metadata))
            assertEquals(OAuthFlow.AUTHORIZATION_CODE_PKCE, selectOAuthFlow(metadata, OAuthFlow.DEVICE_CODE))
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `selectOAuthFlow prefers PKCE S256, honors device preference, and falls back when S256 absent`() {
        val both = OAuthServerMetadata(
            issuer = "https://mail.example.com",
            deviceAuthorizationEndpoint = "https://mail.example.com/oauth/device",
            tokenEndpoint = "https://mail.example.com/oauth/token",
            authorizationEndpoint = "https://mail.example.com/oauth/authorize",
            registrationEndpoint = null,
            introspectionEndpoint = null,
            revocationEndpoint = null,
            grantTypesSupported = listOf("authorization_code", "urn:ietf:params:oauth:grant-type:device_code"),
            responseTypesSupported = listOf("code"),
            scopesSupported = null,
            codeChallengeMethodsSupported = listOf("S256")
        )
        assertEquals(OAuthFlow.AUTHORIZATION_CODE_PKCE, selectOAuthFlow(both))
        assertEquals(OAuthFlow.DEVICE_CODE, selectOAuthFlow(both, OAuthFlow.DEVICE_CODE))

        val plainOnly = both.copy(codeChallengeMethodsSupported = listOf("plain"))
        assertEquals(OAuthFlow.DEVICE_CODE, selectOAuthFlow(plainOnly))
    }

    @Test
    fun `discover throws when response misses required endpoints`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"issuer":"$origin"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"issuer":"$origin"}""")
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            try {
                discovery.discover(server.url("/").toString())
                fail("Expected discovery to fail without required endpoints")
            } catch (error: Exception) {
                assertTrue(error.message.orEmpty().contains("Не удалось выполнить discovery запрос"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover falls back to oauth authorization server when openid configuration lacks oauth endpoints`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "token_endpoint": "$origin/oauth/token"
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "issuer": "$origin",
                      "device_authorization_endpoint": "$origin/oauth/device",
                      "token_endpoint": "$origin/oauth/token",
                      "grant_types_supported": ["urn:ietf:params:oauth:grant-type:device_code", "refresh_token"]
                    }
                    """.trimIndent()
                )
        )
        try {
            val discovery = OAuthDiscovery(TestTls.trustedClient())
            val metadata = discovery.discover(server.url("/").toString())

            assertEquals("$origin/oauth/device", metadata.deviceAuthorizationEndpoint)
            assertEquals("$origin/oauth/token", metadata.tokenEndpoint)
            assertEquals("/.well-known/openid-configuration", server.takeRequestOrFail().path)
            assertEquals("/.well-known/oauth-authorization-server", server.takeRequestOrFail().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `discover throws EOFException directly after exhausting attempts`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        val truncatedBody = "{\"issuer\":\"$origin\",\"device_authorization_endpoint\":\"$origin/d\"}"
        repeat(6) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(truncatedBody)
                    .setHeader("Content-Length", 1000)
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            )
        }
        try {
            val discovery = OAuthDiscovery(
                TestTls.trustedClient().newBuilder()
                    .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
                    .retryOnConnectionFailure(false)
                    .build()
            )
            try {
                discovery.discover(server.url("/").toString())
                fail("Expected discovery to throw EOFException")
            } catch (error: EOFException) {
                assertTrue(error.message.orEmpty().isNotBlank())
            }
        } finally {
            server.shutdown()
        }
    }
}

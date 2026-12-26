package com.mobilemail.data.oauth

import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

// mock at TestTls MockWebServer seam: verifies real RFC 7591 JSON payload, origin validation, and redirect disabling
class OAuthDynamicClientRegistrationIntegrationTest {

    @Test
    fun `registerClient sends RFC 7591 public client metadata and parses client_id`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().trimEnd('/')
            val metadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = "$origin/oauth/device",
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = "$origin/oauth/register",
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf(
                    OAuthServerMetadata.GRANT_AUTHORIZATION_CODE,
                    OAuthServerMetadata.GRANT_DEVICE_CODE,
                    "refresh_token"
                ),
                responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
                scopesSupported = DeviceFlowClient.DEFAULT_SCOPES,
                codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(201)
                    .setBody(
                        """
                        {
                          "client_id": "dynamic-client-789",
                          "registration_client_uri": "$origin/oauth/register/dynamic-client-789"
                        }
                        """.trimIndent()
                    )
            )

            val dcr = OAuthDynamicClientRegistration(TestTls.trustedClient())
            val registered = dcr.registerClient(
                serverUrl = origin,
                metadata = metadata,
                redirectUri = OAuthPkceClient.DEFAULT_REDIRECT_URI
            )

            assertEquals("dynamic-client-789", registered.clientId)
            assertEquals("$origin/oauth/register/dynamic-client-789", registered.registrationClientUri)

            val recorded = server.takeRequestOrFail()
            assertEquals("POST", recorded.method)
            assertEquals("/oauth/register", recorded.path)
            val sent = JSONObject(recorded.body.readUtf8())
            assertEquals("MobileMail", sent.getString("client_name"))
            assertEquals("none", sent.getString("token_endpoint_auth_method"))
            assertEquals(OAuthPkceClient.DEFAULT_REDIRECT_URI, sent.getJSONArray("redirect_uris").getString(0))
            assertEquals("code", sent.getJSONArray("response_types").getString(0))
            val grants = (0 until sent.getJSONArray("grant_types").length())
                .map { sent.getJSONArray("grant_types").getString(it) }
            assertTrue("authorization_code" in grants)
            assertTrue("refresh_token" in grants)
            assertTrue(OAuthServerMetadata.GRANT_DEVICE_CODE in grants)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `registerClient rejects missing client_id, cross-origin endpoint, and redirects`() = runTest {
        val mailServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        mailServer.start()
        attackerServer.start()
        try {
            val origin = mailServer.url("/").toString().trimEnd('/')
            val attackerOrigin = attackerServer.url("/").toString().trimEnd('/')
            val metadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = null,
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = "$origin/oauth/register",
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE),
                responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
                scopesSupported = null,
                codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
            )
            val dcr = OAuthDynamicClientRegistration(TestTls.trustedClient())

            // Cross-origin registration_endpoint rejected without making HTTP call
            try {
                dcr.registerClient(origin, metadata.copy(registrationEndpoint = "$attackerOrigin/oauth/register"))
                fail("Expected cross-origin DCR endpoint to be rejected")
            } catch (_: OAuthException) {
                // expected
            }
            assertEquals(0, attackerServer.requestCount)

            // 302 redirect must not be followed
            mailServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "$attackerOrigin/steal-registration")
            )
            assertTrue(runCatching { dcr.registerClient(origin, metadata) }.isFailure)
            assertEquals(1, mailServer.requestCount)
            assertEquals(0, attackerServer.requestCount)

            // 200 without client_id rejected
            mailServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"client_name":"MobileMail"}"""))
            try {
                dcr.registerClient(origin, metadata)
                fail("Expected missing client_id to be rejected")
            } catch (e: OAuthException) {
                assertTrue(e.message.contains("client_id"))
            }
        } finally {
            mailServer.shutdown()
            attackerServer.shutdown()
        }
    }
}

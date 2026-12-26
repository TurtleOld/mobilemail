package com.mobilemail.data.oauth

import com.mobilemail.testing.TestTls
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

class OAuthTokenRefreshIntegrationTest {

    @Test
    fun `refreshToken parses successful response`() = runTest {
        val server = TestTls.httpsServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "access_token": "new_access",
                      "token_type": "Bearer",
                      "expires_in": 3600
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val metadata = OAuthServerMetadata(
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

            val refresh = OAuthTokenRefresh(metadata, "mobilemail-test", TestTls.trustedClient())
            val token = refresh.refreshToken("old_refresh")

            assertEquals("new_access", token.accessToken)
            assertEquals("Bearer", token.tokenType)
            assertEquals(3600, token.expiresIn)
            // Server did not return refresh_token, so old one must be reused.
            assertEquals("old_refresh", token.refreshToken)

            val request = server.takeRequestOrFail()
            assertEquals("/token", request.path)
            val body = request.body.readUtf8()
            assertTrue(body.contains("grant_type=refresh_token"))
            assertTrue(body.contains("client_id=mobilemail-test"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refreshToken throws OAuthException on server error`() = runTest {
        val server = TestTls.httpsServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"invalid_grant","error_description":"refresh expired"}""")
        )
        server.start()
        try {
            val metadata = OAuthServerMetadata(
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

            val refresh = OAuthTokenRefresh(metadata, "mobilemail-test", TestTls.trustedClient())
            try {
                refresh.refreshToken("expired")
                fail("Expected OAuthException")
            } catch (error: OAuthException) {
                assertEquals(400, error.statusCode)
                assertTrue(error.message.orEmpty().contains("refresh expired"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refreshToken throws parse error when token payload is incomplete`() = runTest {
        val server = TestTls.httpsServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token_type":"Bearer"}""")
        )
        server.start()
        try {
            val metadata = OAuthServerMetadata(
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

            val refresh = OAuthTokenRefresh(metadata, "mobilemail-test", TestTls.trustedClient())
            try {
                refresh.refreshToken("old_refresh")
                fail("Expected OAuthException for malformed token payload")
            } catch (error: OAuthException) {
                assertTrue(error.message.orEmpty().contains("Ошибка парсинга refresh token"))
            }
        } finally {
            server.shutdown()
        }
    }
}

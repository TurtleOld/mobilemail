package com.mobilemail.notifications

import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP transport seam: MockWebServer (HTTPS via TestTls) verifies FcmRelayClient and PushSubscription/set.
class FcmRelayClientTest {

    @Test
    fun `register posts fcmToken without channelId and parses response`() = runTest {
        val server = TestTls.httpsServer()
        val relayUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"channelId":"ch-123","hookUrl":"https://relay.example.com/hook/ch-123"}""")
        )
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            val result = client.register(
                relayBaseUrl = relayUrl,
                accessToken = "bearer-token-1",
                fcmToken = "fcm-tok-abc"
            )

            assertTrue("Expected success, got $result", result.isSuccess)
            val registration = result.getOrThrow()
            assertEquals("ch-123", registration.channelId)
            assertEquals("https://relay.example.com/hook/ch-123", registration.hookUrl)

            val request = server.takeRequestOrFail()
            assertEquals("POST", request.method)
            assertEquals("/api/push/fcm/register", request.path)
            assertEquals("Bearer bearer-token-1", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("fcm-tok-abc", body.getString("fcmToken"))
            assertFalse(body.has("channelId"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `register includes optional channelId when provided`() = runTest {
        val server = TestTls.httpsServer()
        val relayUrl = server.url("/relay").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"channelId":"ch-existing","hookUrl":"https://relay.example.com/hook/ch-existing"}""")
        )
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            val result = client.register(
                relayBaseUrl = relayUrl,
                accessToken = "bearer-token-2",
                fcmToken = "fcm-tok-def",
                channelId = "ch-existing"
            )

            assertTrue("Expected success, got $result", result.isSuccess)
            val request = server.takeRequestOrFail()
            assertEquals("POST", request.method)
            assertEquals("/relay/api/push/fcm/register", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("fcm-tok-def", body.getString("fcmToken"))
            assertEquals("ch-existing", body.getString("channelId"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `updateToken sends PUT with channelId and new fcmToken`() = runTest {
        val server = TestTls.httpsServer()
        val relayUrl = server.url("/").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"channelId":"ch-123","hookUrl":"https://relay.example.com/hook/ch-123"}""")
        )
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            val result = client.updateToken(
                relayBaseUrl = relayUrl,
                accessToken = "bearer-token-3",
                channelId = "ch-123",
                fcmToken = "fcm-tok-rotated"
            )

            assertTrue("Expected success, got $result", result.isSuccess)
            val request = server.takeRequestOrFail()
            assertEquals("PUT", request.method)
            assertEquals("/api/push/fcm/register", request.path)
            assertEquals("Bearer bearer-token-3", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("ch-123", body.getString("channelId"))
            assertEquals("fcm-tok-rotated", body.getString("fcmToken"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `unregister sends DELETE to encoded channelId path`() = runTest {
        val server = TestTls.httpsServer()
        val relayUrl = server.url("/").toString()
        server.enqueue(MockResponse().setResponseCode(200))
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            val result = client.unregister(
                relayBaseUrl = relayUrl,
                accessToken = "bearer-token-4",
                channelId = "ch/123"
            )

            assertTrue("Expected success, got $result", result.isSuccess)
            val request = server.takeRequestOrFail()
            assertEquals("DELETE", request.method)
            assertEquals("/api/push/fcm/register/ch%2F123", request.path)
            assertEquals("Bearer bearer-token-4", request.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `rejects http relay urls and userinfo before making network calls`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            assertTrue(client.register("http://relay.example.com", "tok", "fcm").isFailure)
            assertTrue(client.register("https://user:pass@relay.example.com", "tok", "fcm").isFailure)
            assertTrue(client.updateToken("http://relay.example.com", "tok", "ch", "fcm").isFailure)
            assertTrue(client.updateToken("https://user@relay.example.com", "tok", "ch", "fcm").isFailure)
            assertTrue(client.unregister("http://relay.example.com", "tok", "ch").isFailure)
            assertTrue(client.unregister("https://user:pass@relay.example.com", "tok", "ch").isFailure)

            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `rejects redirects to attacker origin for register updateToken and unregister`() = runTest {
        val relayServer = TestTls.httpsServer()
        val attackerServer = TestTls.httpsServer()
        val attackerLocation = attackerServer.url("/steal").toString()
        repeat(3) {
            relayServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", attackerLocation)
            )
        }
        relayServer.start()
        attackerServer.start()
        try {
            val client = FcmRelayClient(
                httpClient = TestTls.trustedClient().newBuilder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
            )
            val relayUrl = relayServer.url("/").toString()

            assertTrue(client.register(relayUrl, "tok", "fcm").isFailure)
            assertTrue(client.updateToken(relayUrl, "tok", "ch-1", "fcm").isFailure)
            assertTrue(client.unregister(relayUrl, "tok", "ch-1").isFailure)

            assertEquals(3, relayServer.requestCount)
            assertEquals(0, attackerServer.requestCount)
        } finally {
            relayServer.shutdown()
            attackerServer.shutdown()
        }
    }

    @Test
    fun `register rejects non-https hookUrl returned by relay`() = runTest {
        val server = TestTls.httpsServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"channelId":"ch-bad","hookUrl":"http://relay.example.com/hook/ch-bad"}""")
        )
        server.start()
        try {
            val client = FcmRelayClient(httpClient = TestTls.trustedClient())

            val result = client.register(
                relayBaseUrl = server.url("/").toString(),
                accessToken = "tok",
                fcmToken = "fcm"
            )

            assertTrue(result.isFailure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `registerFcmRelay registers channel and creates JMAP PushSubscription with returned hookUrl`() = runTest {
        val server = TestTls.httpsServer()
        val origin = server.url("/").toString().trimEnd('/')
        val expectedHookUrl = "$origin/api/push/fcm/hook/ch-42"

        // 1. FCM relay POST /api/push/fcm/register
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"channelId":"ch-42","hookUrl":"$expectedHookUrl"}""")
        )
        // 2. JMAP .well-known/jmap discovery
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "apiUrl": "$origin/jmap/api",
                  "downloadUrl": "$origin/jmap/download/{accountId}/{blobId}/{name}",
                  "uploadUrl": "$origin/jmap/upload/{accountId}",
                  "eventSourceUrl": "$origin/jmap/events?types={types}&closeafter={closeafter}&ping={ping}",
                  "accounts": { "acc-1": { "name": "user@example.com", "isPersonal": true, "isReadOnly": false } },
                  "primaryAccounts": { "urn:ietf:params:jmap:mail": "acc-1" },
                  "capabilities": { "urn:ietf:params:jmap:core": {}, "urn:ietf:params:jmap:mail": {} }
                }
                """.trimIndent()
            )
        )
        // 3. JMAP PushSubscription/set
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["PushSubscription/set", { "created": { "sub1": { "id": "ps-fcm-42" } } }, "ps0"]
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            var savedChannelId: String? = null
            var savedSubscriptionId: String? = null
            val relayClient = FcmRelayClient(httpClient = TestTls.trustedClient())
            val jmapClient = newJmapClient(origin)

            val result = PushSubscriptionManager.registerFcmRelay(
                jmapApi = jmapClient,
                accountId = "acc-1",
                relayBaseUrl = origin,
                accessToken = "jmap-access-token",
                fcmRelayClient = relayClient,
                fetchFcmToken = { "fcm-device-token" },
                saveChannelId = { savedChannelId = it },
                saveSubscriptionId = { savedSubscriptionId = it }
            )

            assertTrue("Expected success, got $result", result.isSuccess)
            assertEquals("ch-42", savedChannelId)
            assertEquals("ps-fcm-42", savedSubscriptionId)

            val relayReq = server.takeRequestOrFail()
            assertEquals("POST", relayReq.method)
            assertEquals("/api/push/fcm/register", relayReq.path)
            // Skip .well-known/jmap
            server.takeRequestOrFail()
            val jmapReq = server.takeRequestOrFail()
            val methodCall = JSONObject(jmapReq.body.readUtf8())
                .getJSONArray("methodCalls")
                .getJSONArray(0)
            assertEquals("PushSubscription/set", methodCall.getString(0))
            val spec = methodCall.getJSONObject(1).getJSONObject("create").getJSONObject("sub1")
            assertEquals("mobilemail-android-acc-1", spec.getString("deviceClientId"))
            assertEquals(expectedHookUrl, spec.getString("url"))
        } finally {
            server.shutdown()
        }
    }

    private fun newJmapClient(origin: String): JmapOAuthClient {
        val tokenAccess = object : TokenStoreAccess {
            private var stored: StoredToken? = StoredToken(
                accessToken = "jmap-access-token",
                refreshToken = "jmap-refresh-token",
                expiresAt = System.currentTimeMillis() + 3_600_000L,
                tokenType = "Bearer"
            )

            override fun getTokens(server: String, email: String): StoredToken? = stored

            override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
                stored = StoredToken(
                    accessToken = tokenResponse.accessToken,
                    refreshToken = tokenResponse.refreshToken,
                    expiresAt = tokenResponse.expiresIn?.let { System.currentTimeMillis() + it * 1000L },
                    tokenType = tokenResponse.tokenType
                )
            }

            override fun clearTokens(server: String, email: String) {
                stored = null
            }
        }
        return JmapOAuthClient(
            baseUrl = origin,
            email = "user@example.com",
            accountId = "acc-1",
            tokenStoreAccess = tokenAccess,
            metadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = "$origin/oauth/device",
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = null,
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf("urn:ietf:params:oauth:grant-type:device_code", "refresh_token"),
                responseTypesSupported = listOf("code"),
                scopesSupported = listOf("jmap", "offline_access")
            ),
            clientId = "test-client",
            baseHttpClient = TestTls.trustedClient()
        )
    }
}

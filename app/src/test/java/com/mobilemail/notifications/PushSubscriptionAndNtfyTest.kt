package com.mobilemail.notifications

import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at HTTP transport seam: MockWebServer (HTTPS via TestTls) verifies real JMAP PushSubscription/set and direct ntfy requests.
class PushSubscriptionAndNtfyTest {

    @Test
    fun `setPushSubscription creates and destroys subscription via JMAP`() = runTest {
        val server = TestTls.httpsServer()
        val origin = server.url("/").toString().trimEnd('/')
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
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["PushSubscription/set", { "created": { "sub1": { "id": "ps-server-99" } } }, "ps0"]
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["PushSubscription/set", { "destroyed": ["ps-server-99"] }, "ps1"]
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()
        try {
            val client = newJmapClient(origin)

            val createResult = client.setPushSubscription(
                deviceClientId = "mobilemail-android-acc-1",
                url = "https://push.example.com/unifiedpush/endpoint123"
            )
            assertTrue("Expected success, got $createResult", createResult.isSuccess)
            assertEquals("ps-server-99", createResult.getOrNull())

            // Skip .well-known/jmap request
            server.takeRequestOrFail()
            val createReq = server.takeRequestOrFail()
            val createJson = JSONObject(createReq.body.readUtf8())
            val methodCall = createJson.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("PushSubscription/set", methodCall.getString(0))
            val spec = methodCall.getJSONObject(1).getJSONObject("create").getJSONObject("sub1")
            assertEquals("mobilemail-android-acc-1", spec.getString("deviceClientId"))
            assertEquals("https://push.example.com/unifiedpush/endpoint123", spec.getString("url"))

            val destroyResult = client.destroyPushSubscription("ps-server-99")
            assertTrue("Expected destroy success, got $destroyResult", destroyResult.isSuccess)
            val destroyReq = server.takeRequestOrFail()
            val destroyJson = JSONObject(destroyReq.body.readUtf8())
            val destroyCall = destroyJson.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("PushSubscription/set", destroyCall.getString(0))
            assertEquals("ps-server-99", destroyCall.getJSONObject(1).getJSONArray("destroy").getString(0))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `setPushSubscription rejects non-https url before network call`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val client = newJmapClient(server.url("/").toString().trimEnd('/'))
            val result = client.setPushSubscription("dev-1", "http://insecure.example.com/push")
            assertTrue(result.isFailure)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `ntfy client returns empty list safely when proxy url is not configured`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val client = NtfyClient(
                baseUrl = "",
                httpClient = TestTls.trustedClient(),
                cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences()),
                resolveSession = { SavedSession(server.url("/").toString(), "user@example.com", "acc-1") },
                resolveAccessToken = { error("Must not resolve OAuth token without proxy URL") },
                isSessionActive = { true }
            )

            val events = client.fetchPendingMessages("homemail-user-acc-1")
            assertTrue(events.isEmpty())
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `direct ntfy fetch uses separate push token and never leaks mail OAuth token`() = runTest {
        val ntfyServer = TestTls.httpsServer()
        val topic = PushSubscriptionManager.generateHighEntropyTopic()
        ntfyServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"evt-1","event":"message","topic":"$topic","title":"Mail","message":"{\"messageId\":\"m-7\"}"}"""
            )
        )
        ntfyServer.start()
        try {
            val client = NtfyClient(
                baseUrl = "",
                httpClient = TestTls.trustedClient(),
                cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences()),
                resolveSession = { error("Direct ntfy must not touch mail session") },
                resolveAccessToken = { error("Direct ntfy must never send mail OAuth token") },
                isSessionActive = { true }
            )

            val events = client.fetchDirectNtfyMessages(
                ntfyServerUrl = ntfyServer.url("/").toString(),
                topic = topic,
                pushToken = "ntfy-separate-token"
            )

            assertEquals(1, events.size)
            assertEquals("evt-1", events.first().id)
            val request = ntfyServer.takeRequestOrFail()
            assertEquals("Bearer ntfy-separate-token", request.getHeader("Authorization"))
            assertTrue(request.path.orEmpty().startsWith("/$topic/json?poll=1&since=all"))
        } finally {
            ntfyServer.shutdown()
        }
    }

    @Test
    fun `direct ntfy fetch without token omits Authorization header`() = runTest {
        val ntfyServer = TestTls.httpsServer()
        val topic = PushSubscriptionManager.generateHighEntropyTopic()
        ntfyServer.enqueue(MockResponse().setResponseCode(200).setBody(""))
        ntfyServer.start()
        try {
            val client = NtfyClient(
                baseUrl = "",
                httpClient = TestTls.trustedClient(),
                cursorStore = NtfyCursorStore(InMemoryNtfyCursorPreferences()),
                resolveSession = { error("unused") },
                resolveAccessToken = { error("unused") },
                isSessionActive = { true }
            )

            val events = client.fetchDirectNtfyMessages(
                ntfyServerUrl = ntfyServer.url("/").toString(),
                topic = topic,
                pushToken = null
            )

            assertTrue(events.isEmpty())
            val request = ntfyServer.takeRequestOrFail()
            assertNull(request.getHeader("Authorization"))
        } finally {
            ntfyServer.shutdown()
        }
    }

    @Test
    fun `generateHighEntropyTopic creates unique unpredictable prefixed topics`() {
        val first = PushSubscriptionManager.generateHighEntropyTopic()
        val second = PushSubscriptionManager.generateHighEntropyTopic()

        assertTrue(first.startsWith("mm-"))
        assertTrue(second.startsWith("mm-"))
        assertTrue("Expected at least 40 chars for 256-bit base64url topic", first.length >= 40)
        assertNotEquals(first, second)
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

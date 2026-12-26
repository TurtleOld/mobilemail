package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JmapMailboxSetIntegrationTest {

    @Test
    fun `createMailbox sends name and parentId and returns created id`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"created":{"new1":{"id":"folder-9"}}},"0"]]}"""
            )
        )
        try {
            val id = jmapClient(server).createMailbox("Projects", parentId = "inbox", accountId = "acc1")

            assertEquals("folder-9", id)
            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val request = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val using = request.getJSONArray("using")
            val capabilities = (0 until using.length()).map { using.getString(it) }.toSet()
            assertTrue(capabilities.contains("urn:ietf:params:jmap:mail"))
            val call = request.getJSONArray("methodCalls").getJSONArray(0)
            assertEquals("Mailbox/set", call.getString(0))
            val args = call.getJSONObject(1)
            assertEquals("acc1", args.getString("accountId"))
            val created = args.getJSONObject("create").getJSONObject("new1")
            assertEquals("Projects", created.getString("name"))
            assertEquals("inbox", created.getString("parentId"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `createMailbox surfaces server rejection reason`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"notCreated":{"new1":""" +
                    """{"type":"invalidArguments","description":"Duplicate folder name"}}},"0"]]}"""
            )
        )
        try {
            val error = failWithMessage {
                jmapClient(server).createMailbox("Duplicate", accountId = "acc1")
            }
            assertTrue(error.message.orEmpty().contains("Duplicate folder name"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `updateMailbox sends new name and surfaces server rejection`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"updated":{"folder-9":null}},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"notUpdated":{"inbox":""" +
                    """{"type":"forbidden","description":"System mailbox"}}},"0"]]}"""
            )
        )
        try {
            val client = jmapClient(server)
            assertTrue(client.updateMailbox("folder-9", "Renamed", accountId = "acc1"))

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val request = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val args = request.getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1)
            val update = args.getJSONObject("update").getJSONObject("folder-9")
            assertEquals("Renamed", update.getString("name"))

            val error = failWithMessage {
                client.updateMailbox("inbox", "Nope", accountId = "acc1")
            }
            assertTrue(error.message.orEmpty().contains("System mailbox"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `deleteMailbox sends destroy and surfaces notDestroyed reason`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"destroyed":["folder-9"]},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/set",{"notDestroyed":{"folder-busy":""" +
                    """{"type":"mailboxHasEmail","description":"Folder is not empty"}}},"0"]]}"""
            )
        )
        try {
            val client = jmapClient(server)
            assertTrue(client.deleteMailbox("folder-9", accountId = "acc1"))

            server.takeRequestOrFail("GET", "/.well-known/jmap")
            val request = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val args = request.getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1)
            val destroy = args.getJSONArray("destroy")
            assertEquals(listOf("folder-9"), (0 until destroy.length()).map { destroy.getString(it) })

            val error = failWithMessage {
                client.deleteMailbox("folder-busy", accountId = "acc1")
            }
            assertTrue(error.message.orEmpty().contains("Folder is not empty"))
        } finally {
            server.shutdown()
        }
    }

    private suspend fun failWithMessage(block: suspend () -> Unit): IllegalStateException {
        try {
            block()
        } catch (e: IllegalStateException) {
            return e
        }
        fail("Expected server rejection")
        error("unreachable")
    }

    private fun jmapClient(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = MailboxTokenStore(),
        metadata = OAuthServerMetadata(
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
        ),
        clientId = "mobilemail-test",
        baseHttpClient = TestTls.trustedClient()
    )

    private fun sessionResponse(server: MockWebServer): String = """
        {
          "apiUrl": "${server.url("/jmap/api")}",
          "downloadUrl": "${server.url("/jmap/download")}",
          "uploadUrl": "${server.url("/jmap/upload")}",
          "accounts": {"acc1": {"name": "Personal"}},
          "primaryAccounts": {"urn:ietf:params:jmap:mail": "acc1"}
        }
    """.trimIndent()
}

private class MailboxTokenStore : TokenStoreAccess {
    private val token = StoredToken(
        accessToken = "access",
        tokenType = "Bearer",
        expiresAt = System.currentTimeMillis() + 60_000,
        refreshToken = "refresh"
    )

    override fun getTokens(server: String, email: String): StoredToken = token

    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = Unit

    override fun clearTokens(server: String, email: String) = Unit
}

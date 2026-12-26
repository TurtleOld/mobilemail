package com.mobilemail.data.jmap

import com.mobilemail.data.model.Attachment
import com.mobilemail.data.oauth.DeviceFlowClient
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.repository.ComposeRepository
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.data.repository.Mappers.toMessageDetail
import com.mobilemail.testing.TestTls
import com.mobilemail.testing.takeRequestOrFail
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Интеграционные тесты на MockWebServer для контрактов RFC 8620/8621 и OAuth-скоупов (тикет #193).
 */
@Suppress("LargeClass")
class JmapRfcComplianceIntegrationTest {

    // mock at HTTPS transport seam (MockWebServer + TestTls): verifies real wire JSON/URLs/headers

    @Test
    fun `getSession reads primaryAccounts mail URI, top-level username, state, capabilities and core limits`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "capabilities": {
                    "urn:ietf:params:jmap:core": {
                      "maxSizeUpload": 50000000,
                      "maxConcurrentUpload": 4,
                      "maxSizeRequest": 10000000,
                      "maxConcurrentRequests": 8,
                      "maxCallsInRequest": 16,
                      "maxObjectsInGet": 500,
                      "maxObjectsInSet": 250
                    },
                    "urn:ietf:params:jmap:mail": {},
                    "urn:ietf:params:jmap:submission": {}
                  },
                  "accounts": {
                    "acc-mail": {
                      "name": "Primary Mail",
                      "isPersonal": true,
                      "isReadOnly": false,
                      "accountCapabilities": {
                        "urn:ietf:params:jmap:mail": { "maxMailboxesPerEmail": 10 }
                      }
                    }
                  },
                  "primaryAccounts": {
                    "urn:ietf:params:jmap:mail": "acc-mail",
                    "mail": "legacy-wrong"
                  },
                  "username": "alice@example.org",
                  "apiUrl": "${server.url("/jmap/api")}",
                  "downloadUrl": "${server.url("/custom/dl/{accountId}/{blobId}/{name}?accept={type}")}",
                  "uploadUrl": "${server.url("/custom/ul/{accountId}/{name}?type={type}")}",
                  "state": "s-42"
                }
                """.trimIndent()
            )
        )
        try {
            val session = client(server).getSession()

            assertEquals("acc-mail", session.primaryAccounts?.mail)
            assertEquals("alice@example.org", session.username)
            assertEquals("s-42", session.state)
            assertTrue(session.capabilities?.containsKey("urn:ietf:params:jmap:core") == true)
            assertTrue(session.capabilities?.containsKey("urn:ietf:params:jmap:submission") == true)
            assertEquals(50_000_000L, session.coreLimits?.maxSizeUpload)
            assertEquals(4, session.coreLimits?.maxConcurrentUpload)
            assertEquals(10_000_000L, session.coreLimits?.maxSizeRequest)
            assertEquals(8, session.coreLimits?.maxConcurrentRequests)
            assertEquals(16, session.coreLimits?.maxCallsInRequest)
            assertEquals(500, session.coreLimits?.maxObjectsInGet)
            assertEquals(250, session.coreLimits?.maxObjectsInSet)
            assertTrue(
                session.accounts["acc-mail"]?.accountCapabilities?.containsKey("urn:ietf:params:jmap:mail") == true
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `device flow requests core, mail, submission and offline_access scopes`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "device_code": "dev-123",
                  "user_code": "ABCD-EFGH",
                  "verification_uri": "${server.url("/verify")}",
                  "expires_in": 600,
                  "interval": 5
                }
                """.trimIndent()
            )
        )
        try {
            val deviceClient = DeviceFlowClient(
                metadata = metadata(server),
                clientId = "mobilemail-test",
                client = TestTls.trustedClient()
            )

            deviceClient.requestDeviceCode()

            val body = URLDecoder.decode(
                server.takeRequestOrFail("POST", "/device").body.readUtf8(),
                StandardCharsets.UTF_8.name()
            )
            val scopeParam = body.split("&")
                .first { it.startsWith("scope=") }
                .removePrefix("scope=")
                .split(" ")
                .toSet()

            assertEquals(
                setOf(
                    "urn:ietf:params:jmap:core",
                    "urn:ietf:params:jmap:mail",
                    "urn:ietf:params:jmap:submission",
                    "offline_access"
                ),
                scopeParam
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloadAttachment uses session downloadUrl template with percent-encoded parameters`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        val downloadTemplate = "$origin/custom/dl/{accountId}/{blobId}/{name}?accept={type}"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                sessionResponse(server, downloadUrl = downloadTemplate)
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("file-bytes"))
        val tempFile = File.createTempFile("jmap-dl-", ".bin")
        try {
            client(server).downloadAttachment(
                blobId = "b/1 2?x",
                accountId = "a~1/2",
                destination = tempFile
            )

            assertEquals("file-bytes", tempFile.readText())
            server.takeRequestOrFail("GET", "/.well-known/jmap") // session
            val downloadRequest = server.takeRequestOrFail("GET", "/custom/dl/")
            val path = downloadRequest.path.orEmpty()
            assertTrue("Expected custom download template path, got: $path", path.startsWith("/custom/dl/"))
            assertTrue("Expected encoded accountId, got: $path", path.contains("a~1%2F2"))
            assertTrue("Expected encoded blobId, got: $path", path.contains("b%2F1%202%3Fx"))
            assertTrue(
                "Expected encoded accept type, got: $path",
                path.contains("accept=application%2Foctet-stream")
            )
        } finally {
            tempFile.delete()
            server.shutdown()
        }
    }

    @Test
    fun `uploadAttachment encodes template parameters in session uploadUrl`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        val origin = server.url("/").toString().trimEnd('/')
        val uploadTemplate = "$origin/custom/ul/{accountId}/{name}?type={type}"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                sessionResponse(server, uploadUrl = uploadTemplate)
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"blobId":"blob-99","type":"application/pdf","size":4}"""
            )
        )
        try {
            val uploaded = client(server).uploadAttachment(
                data = byteArrayOf(1, 2, 3, 4),
                mimeType = "application/pdf",
                filename = "my report*.pdf",
                accountId = "acc/1"
            )

            assertEquals("blob-99", uploaded.id)
            server.takeRequestOrFail("GET", "/.well-known/jmap") // session
            val uploadRequest = server.takeRequestOrFail("POST", "/custom/ul/")
            val path = uploadRequest.path.orEmpty()
            assertTrue("Expected encoded accountId, got: $path", path.contains("/custom/ul/acc%2F1/"))
            assertTrue("Expected %20 and %2A encoding, got: $path", path.contains("my%20report%2A.pdf"))
            assertFalse("Must not use '+' for spaces in URI path, got: $path", path.contains("my+report"))
            assertTrue("Expected encoded mime type, got: $path", path.contains("type=application%2Fpdf"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getEmailSubmission determines delivery status from deliveryStatus map, not undoStatus failed`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            submissionGetResponse(
                id = "sub-1",
                emailId = "e1",
                undoStatus = "final",
                deliveryStatusJson = """
                    "ok@example.com": { "smtpReply": "250 2.0.0 Ok", "delivered": "yes" },
                    "bad@example.com": { "smtpReply": "550 5.1.1 User unknown", "delivered": "no" }
                """.trimIndent()
            )
        )
        server.enqueue(
            submissionGetResponse(
                id = "sub-2",
                emailId = "e2",
                undoStatus = "failed",
                deliveryStatusJson = """"rcpt@example.com": { "smtpReply": "250 2.0.0 Queued", "delivered": "queued" }"""
            )
        )
        server.enqueue(
            submissionGetResponse(
                id = "sub-3",
                emailId = "e3",
                undoStatus = "final",
                deliveryStatusJson = """"rcpt@example.com": { "smtpReply": "250 2.0.0 Delivered", "delivered": "yes" }"""
            )
        )
        try {
            val jmap = client(server)

            val failedStatus = jmap.getEmailSubmission("sub-1", "acc1")
            assertEquals(true, failedStatus.failed)
            assertEquals(false, failedStatus.delivered)
            assertEquals("550 5.1.1 User unknown", failedStatus.lastStatusText)

            val queuedStatus = jmap.getEmailSubmission("sub-2", "acc1")
            assertNull("Must not infer failure from non-RFC undoStatus=failed", queuedStatus.failed)
            assertNull("Queued delivery must not be marked delivered", queuedStatus.delivered)
            assertEquals("250 2.0.0 Queued", queuedStatus.lastStatusText)

            val deliveredStatus = jmap.getEmailSubmission("sub-3", "acc1")
            assertEquals(true, deliveredStatus.delivered)
            assertEquals(false, deliveredStatus.failed)
            assertEquals("250 2.0.0 Delivered", deliveredStatus.lastStatusText)
        } finally {
            server.shutdown()
        }
    }

    private fun submissionGetResponse(
        id: String,
        emailId: String,
        undoStatus: String,
        deliveryStatusJson: String
    ): MockResponse = MockResponse().setResponseCode(200).setBody(
        """
        {
          "methodResponses": [[
            "EmailSubmission/get",
            {
              "list": [{
                "id": "$id",
                "emailId": "$emailId",
                "undoStatus": "$undoStatus",
                "deliveryStatus": { $deliveryStatusJson }
              }]
            },
            "s1"
          ]]
        }
        """.trimIndent()
    )

    @Test
    fun `saveDraft sets draft keyword, omits read-only size, and refuses INBOX fallback`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        // Case 1: Only INBOX exists — must fail instead of saving draft into INBOX.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/get",{"list":[{"id":"inbox","name":"Inbox","role":"inbox"}]},"0"]]}"""
            )
        )
        // Case 2: Drafts exists — verify $draft: true and no read-only size field.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Mailbox/get",{"list":[{"id":"drafts","name":"Drafts","role":"drafts"}]},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"d-1"}}},"d1"]]}"""
            )
        )
        try {
            val jmap = client(server)

            try {
                jmap.saveDraft(
                    from = "user@example.com",
                    to = listOf("rcpt@example.com"),
                    subject = "Subj",
                    body = "Body",
                    attachments = emptyList(),
                    accountId = "acc1"
                )
                fail("Expected error when drafts mailbox is missing")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message.orEmpty().contains("Drafts mailbox"))
            }

            jmap.saveDraft(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Subj",
                body = "Body",
                attachments = listOf(Attachment(id = "blob-1", filename = "a.txt", mime = "text/plain", size = 123)),
                accountId = "acc1"
            )

            server.takeRequestOrFail("GET", "/.well-known/jmap") // session
            server.takeRequestOrFail("POST", "/jmap/api") // inbox-only Mailbox/get
            server.takeRequestOrFail("POST", "/jmap/api") // drafts Mailbox/get
            val createJson = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val draftObj = createJson
                .getJSONArray("methodCalls").getJSONArray(0)
                .getJSONObject(1).getJSONObject("create").getJSONObject("draft")

            assertTrue(draftObj.getJSONObject("keywords").getBoolean("\$draft"))
            val subParts = draftObj.getJSONObject("bodyStructure").getJSONArray("subParts")
            val attachmentPart = subParts.getJSONObject(1)
            assertFalse("Must not send read-only size field", attachmentPart.has("size"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail uses submission capability on Identity get and onSuccessUpdateEmail in EmailSubmission set`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Mailbox/get",
                    {"list":[
                      {"id":"drafts/1~a","name":"Drafts","role":"drafts"},
                      {"id":"sent/2~b","name":"Sent","role":"sent"}
                    ]},
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Identity/get",{"list":[{"id":"id1","email":"user@example.com"}]},"i1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["EmailSubmission/set",{"created":{"submit":{"id":"sub-1"}}},"c2"],
                    ["Email/set",{"updated":{"draft1":null}},"c2"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val submissionId = client(server).sendEmail(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Hello",
                body = "World",
                attachments = emptyList(),
                draftId = null,
                accountId = "acc1"
            )

            assertEquals("sub-1", submissionId)
            // session + Mailbox/get + Email/set(create) + Identity/get + EmailSubmission/set (no 2nd Mailbox/get or move)
            assertEquals(5, server.requestCount)

            server.takeRequestOrFail("GET", "/.well-known/jmap") // session
            server.takeRequestOrFail("POST", "/jmap/api") // Mailbox/get
            server.takeRequestOrFail("POST", "/jmap/api") // Email/set (create draft)

            val identityRequest = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val identityUsing = identityRequest.getJSONArray("using").let { arr ->
                (0 until arr.length()).map { arr.getString(it) }.toSet()
            }
            assertTrue(
                "Identity/get must declare urn:ietf:params:jmap:submission",
                "urn:ietf:params:jmap:submission" in identityUsing
            )

            val submissionRequest = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
            val submissionParams = submissionRequest
                .getJSONArray("methodCalls").getJSONArray(0).getJSONObject(1)
            val onSuccess = submissionParams.getJSONObject("onSuccessUpdateEmail").getJSONObject("#submit")
            assertTrue(onSuccess.has("keywords/\$draft") && onSuccess.isNull("keywords/\$draft"))
            assertTrue(onSuccess.getBoolean("keywords/\$seen"))
            assertTrue(onSuccess.has("mailboxIds/drafts~11~0a") && onSuccess.isNull("mailboxIds/drafts~11~0a"))
            assertTrue(onSuccess.getBoolean("mailboxIds/sent~12~0b"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `moveEmail escapes tilde and slash in mailboxIds per RFC 6901`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"updated":{"e1":null}},"0"]]}"""
            )
        )
        try {
            val moved = client(server).moveEmail(
                emailId = "e1",
                fromMailboxId = "box/a~1",
                toMailboxId = "archive/2026~b",
                accountId = "acc1"
            )

            assertTrue(moved)
            server.takeRequestOrFail("GET", "/.well-known/jmap") // session
            val update = JSONObject(server.takeRequestOrFail("POST", "/jmap/api").body.readUtf8())
                .getJSONArray("methodCalls").getJSONArray(0)
                .getJSONObject(1).getJSONObject("update").getJSONObject("e1")

            assertTrue(update.isNull("mailboxIds/box~1a~01"))
            assertTrue(update.getBoolean("mailboxIds/archive~12026~0b"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail returns confirmed submissionId when implicit Email set returns method error`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        enqueueMinimalSendPrefix(server)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [
                    ["EmailSubmission/set",{"created":{"submit":{"id":"sub-confirmed"}}},"c2"],
                    ["error",{"type":"serverFail","description":"post-send update failed"},"c2"]
                  ]
                }
                """.trimIndent()
            )
        )
        try {
            val result = ComposeRepository(client(server)).sendMessageWithResult(
                from = "user@example.com",
                to = listOf("rcpt@example.com"),
                subject = "Hello",
                body = "World",
                attachments = emptyList(),
                draftId = null
            ).getOrThrow()

            assertEquals("sub-confirmed", result.submissionId)
            val warning = result.updateWarning.orEmpty()
            assertTrue("Expected non-empty updateWarning with serverFail, got: $warning", warning.contains("serverFail"))
            assertTrue("Expected reason in updateWarning, got: $warning", warning.contains("post-send update failed"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `sendEmail 5xx with problem json preserves reason in SendOutcomeUnknownException`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        enqueueMinimalSendPrefix(server)
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Content-Type", "application/problem+json")
                .setBody("""{"type":"urn:ietf:params:jmap:error:serverUnavailable","status":503,"detail":"SMTP backend down"}""")
        )
        try {
            try {
                client(server).sendEmail(
                    from = "user@example.com",
                    to = listOf("rcpt@example.com"),
                    subject = "Hello",
                    body = "World",
                    attachments = emptyList(),
                    draftId = null,
                    accountId = "acc1"
                )
                fail("Expected SendOutcomeUnknownException")
            } catch (expected: SendOutcomeUnknownException) {
                val message = expected.message.orEmpty()
                assertTrue("Expected problem type in $message", message.contains("urn:ietf:params:jmap:error:serverUnavailable"))
                assertTrue("Expected problem detail in $message", message.contains("SMTP backend down"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getAccount uses top-level session username when account has no email`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "username": "alice@example.org",
                  "apiUrl": "${server.url("/jmap/api")}",
                  "downloadUrl": "${server.url("/").toString().trimEnd('/')}/jmap/download/{accountId}/{blobId}/{name}?accept={type}",
                  "uploadUrl": "${server.url("/").toString().trimEnd('/')}/jmap/upload/{accountId}/",
                  "accounts": {
                    "acc-opaque-id": {
                      "name": "Personal Mailbox"
                    }
                  },
                  "primaryAccounts": {
                    "urn:ietf:params:jmap:mail": "acc-opaque-id"
                  }
                }
                """.trimIndent()
            )
        )
        try {
            val account = MailRepository(client(server)).getAccount().getOrThrow()

            assertEquals("acc-opaque-id", account.id)
            assertEquals("alice@example.org", account.email)
            assertEquals("Personal Mailbox", account.displayName)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `multipart text and html bodies from Email get are concatenated without losing previous parts`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Email/get",
                    {
                      "list": [{
                        "id": "e1",
                        "threadId": "t1",
                        "mailboxIds": { "inbox": true },
                        "size": 100,
                        "receivedAt": "2026-12-26T10:00:00Z",
                        "textBody": [
                          { "partId": "t1", "type": "text/plain" },
                          { "partId": "t2", "type": "text/plain" }
                        ],
                        "htmlBody": [
                          { "partId": "h1", "type": "text/html" },
                          { "partId": "h2", "type": "text/html" }
                        ],
                        "bodyValues": {
                          "t1": { "value": "First text" },
                          "t2": { "value": "Second text" },
                          "h1": { "value": "<p>First</p>" },
                          "h2": { "value": "<p>Second</p>" }
                        }
                      }]
                    },
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        try {
            val email = client(server).getEmails(listOf("e1"), "acc1").single()
            val detail = email.toMessageDetail(parseAttachments = { emptyList() })

            assertEquals("First text\nSecond text", detail.body.text)
            assertEquals("<p>First</p>\n<p>Second</p>", detail.body.html)
        } finally {
            server.shutdown()
        }
    }

    private fun enqueueMinimalSendPrefix(server: MockWebServer) {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "methodResponses": [[
                    "Mailbox/get",
                    {"list":[
                      {"id":"drafts","name":"Drafts","role":"drafts"},
                      {"id":"sent","name":"Sent","role":"sent"}
                    ]},
                    "0"
                  ]]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"created":{"draft":{"id":"draft1"}}},"d1"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Identity/get",{"list":[{"id":"id1","email":"user@example.com"}]},"i1"]]}"""
            )
        )
    }

    @Test
    fun `problem json HTTP error and notUpdated notDestroyed errors preserve reason`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
        server.enqueue(
            MockResponse()
                .setResponseCode(413)
                .setHeader("Content-Type", "application/problem+json")
                .setBody("""{"type":"urn:ietf:params:jmap:error:limit","status":413,"detail":"Request too large"}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"notUpdated":{"e1":{"type":"invalidPatch","description":"bad path"}}},"0"]]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"methodResponses":[["Email/set",{"notDestroyed":{"e1":{"type":"forbidden","description":"cannot delete"}}},"0"]]}"""
            )
        )
        try {
            val jmap = client(server)

            try {
                jmap.getMailboxes("acc1")
                fail("Expected JmapHttpException with problem+json detail")
            } catch (expected: JmapHttpException) {
                assertEquals(413, expected.statusCode)
                assertTrue(expected.message.orEmpty().contains("urn:ietf:params:jmap:error:limit"))
                assertTrue(expected.message.orEmpty().contains("Request too large"))
            }

            try {
                jmap.updateEmailKeywords("e1", mapOf("\$seen" to true), "acc1")
                fail("Expected notUpdated error")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message.orEmpty().contains("invalidPatch"))
                assertTrue(expected.message.orEmpty().contains("bad path"))
            }

            try {
                jmap.deleteEmail("e1", "acc1")
                fail("Expected notDestroyed error")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message.orEmpty().contains("forbidden"))
                assertTrue(expected.message.orEmpty().contains("cannot delete"))
            }
        } finally {
            server.shutdown()
        }
    }

    private fun client(server: MockWebServer): JmapOAuthClient = JmapOAuthClient(
        baseUrl = server.url("/").toString(),
        email = "user@example.com",
        accountId = "acc1",
        tokenStoreAccess = RfcTestTokenStore(),
        metadata = metadata(server),
        clientId = "mobilemail-test",
        baseHttpClient = TestTls.trustedClient()
    )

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

    private fun sessionResponse(
        server: MockWebServer,
        downloadUrl: String = "${server.url("/").toString().trimEnd('/')}/jmap/download/{accountId}/{blobId}/{name}?accept={type}",
        uploadUrl: String = "${server.url("/").toString().trimEnd('/')}/jmap/upload/{accountId}/"
    ): String = """
        {
          "username": "user@example.com",
          "apiUrl": "${server.url("/jmap/api")}",
          "downloadUrl": "$downloadUrl",
          "uploadUrl": "$uploadUrl",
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

private class RfcTestTokenStore : TokenStoreAccess {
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

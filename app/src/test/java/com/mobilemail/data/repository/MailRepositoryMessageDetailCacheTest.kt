package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.BodyPart
import com.mobilemail.data.model.BodyValue
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Date

class MailRepositoryMessageDetailCacheTest {

    @Test
    fun `opened message keeps body recipients and attachments offline after restart`() = runTest {
        val dao = FakeStoredMessageDao()
        val api = FakeDetailJmapApi(listOf("m1"), mapOf("m1" to serverMessage("m1")))
        val online = MailRepository(api, dao, localAccountId = ACCOUNT)

        online.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()
        online.getMessage("m1").getOrThrow()

        api.offline = true
        val restarted = MailRepository(api, dao, localAccountId = ACCOUNT)

        val restored = restarted.getMessage("m1").getOrThrow()

        assertEquals("body m1", restored.body.text)
        assertEquals("<p>html m1</p>", restored.body.html)
        assertEquals(listOf("Recipient" to "to@example.test"), restored.to.map { it.name to it.email })
        assertEquals(listOf("cc@example.test"), restored.cc?.map { it.email })
        assertEquals(listOf("bcc@example.test"), restored.bcc?.map { it.email })
        val attachment = restored.attachments.single()
        assertEquals("blob-1", attachment.id)
        assertEquals("file.pdf", attachment.filename)
        assertEquals("application/pdf", attachment.mime)
        assertEquals(42L, attachment.size)
        assertEquals(listOf("msg-m1@example.test"), restored.messageId)
        assertEquals(listOf("parent-m1@example.test"), restored.inReplyTo)
        assertEquals(
            listOf("root@example.test", "parent-m1@example.test"),
            restored.references
        )
    }

    @Test
    fun `list row is not returned as an opened message offline after restart`() = runTest {
        val dao = FakeStoredMessageDao()
        val api = FakeDetailJmapApi(listOf("m1"), mapOf("m1" to serverMessage("m1")))
        val online = MailRepository(api, dao, localAccountId = ACCOUNT)

        online.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()

        api.offline = true
        val restarted = MailRepository(api, dao, localAccountId = ACCOUNT)

        val result = restarted.getMessage("m1")

        assertTrue(result is Result.Error)
        assertTrue((result as Result.Error).exception is MessageContentUnavailableOfflineException)
    }

    @Test
    fun `loaded empty message stays distinct from unloaded list row offline`() = runTest {
        val dao = FakeStoredMessageDao()
        val emptyEmail = serverMessage(
            id = "m1",
            bodyText = null,
            htmlBody = null,
            bodyStructure = null
        ).copy(
            to = emptyList(),
            cc = null,
            bcc = null,
            bodyValues = emptyMap(),
            textBody = emptyList(),
            htmlBody = emptyList()
        )
        val api = FakeDetailJmapApi(listOf("m1"), mapOf("m1" to emptyEmail))
        val online = MailRepository(api, dao, localAccountId = ACCOUNT)

        online.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()
        online.getMessage("m1").getOrThrow()

        api.offline = true
        val restarted = MailRepository(api, dao, localAccountId = ACCOUNT)

        val restored = restarted.getMessage("m1").getOrThrow()

        assertNull(restored.body.text)
        assertNull(restored.body.html)
        assertTrue(restored.to.isEmpty())
        assertTrue(restored.attachments.isEmpty())
    }

    @Test
    fun `list refresh does not overwrite saved body recipients and attachments`() = runTest {
        val dao = FakeStoredMessageDao()
        val api = FakeDetailJmapApi(listOf("m1"), mapOf("m1" to serverMessage("m1")))
        val online = MailRepository(api, dao, localAccountId = ACCOUNT)

        online.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()
        online.getMessage("m1").getOrThrow()
        online.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()

        api.offline = true
        val restarted = MailRepository(api, dao, localAccountId = ACCOUNT)

        val restored = restarted.getMessage("m1").getOrThrow()

        assertEquals("body m1", restored.body.text)
        assertEquals("<p>html m1</p>", restored.body.html)
        assertEquals(listOf("to@example.test"), restored.to.map { it.email })
        assertEquals(listOf("file.pdf"), restored.attachments.map { it.filename })
        assertEquals(listOf("msg-m1@example.test"), restored.messageId)
        assertEquals(listOf("parent-m1@example.test"), restored.inReplyTo)
        assertEquals(
            listOf("root@example.test", "parent-m1@example.test"),
            restored.references
        )
    }

    @Test
    fun `list refresh copies details from full folder copy after source copy is deleted`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessageCopy(folderId = INBOX, contentLoaded = false),
                cachedMessageCopy(folderId = ARCHIVE, contentLoaded = true)
            )
        )
        val api = FakeDetailJmapApi(
            listOf("m1"),
            mapOf(
                "m1" to serverMessage("m1").copy(
                    mailboxIds = mapOf(INBOX to true, ARCHIVE to true)
                )
            )
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, position = 0, limit = PAGE_SIZE, forceRefresh = true).getOrThrow()

        val archiveCopy = dao.messages.single { it.folderId == ARCHIVE }
        dao.deleteMessage(archiveCopy)

        api.offline = true
        val restarted = MailRepository(api, dao, localAccountId = ACCOUNT)

        val restored = restarted.getMessage("m1").getOrThrow()

        assertEquals("body m1", restored.body.text)
        assertEquals("<p>html m1</p>", restored.body.html)
        assertEquals(listOf("to@example.test"), restored.to.map { it.email })
        assertEquals(listOf("file.pdf"), restored.attachments.map { it.filename })
        assertEquals(listOf("msg-m1@example.test"), restored.messageId)
        assertEquals(listOf("parent-m1@example.test"), restored.inReplyTo)
        assertEquals(
            listOf("root@example.test", "parent-m1@example.test"),
            restored.references
        )
    }

    private fun cachedMessageCopy(folderId: String, contentLoaded: Boolean) = MessageEntity(
        localAccountId = ACCOUNT,
        id = "m1",
        threadId = "thread-m1",
        folderId = folderId,
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = "Subject m1",
        snippet = "preview m1",
        date = Date(1_767_261_600_000),
        isUnread = false,
        isStarred = false,
        isImportant = false,
        hasAttachments = contentLoaded,
        size = 100,
        textBody = if (contentLoaded) "body m1" else null,
        htmlBody = if (contentLoaded) "<p>html m1</p>" else null,
        syncedAt = 1,
        toAddresses = if (contentLoaded) """[{"name":"Recipient","email":"to@example.test"}]""" else null,
        attachments = if (contentLoaded) {
            """[{"id":"blob-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]"""
        } else {
            null
        },
        mailboxIds = if (contentLoaded) """["inbox","archive"]""" else null,
        messageIdHeaders = if (contentLoaded) """["msg-m1@example.test"]""" else null,
        inReplyToHeaders = if (contentLoaded) """["parent-m1@example.test"]""" else null,
        referenceHeaders = if (contentLoaded) {
            """["root@example.test","parent-m1@example.test"]"""
        } else {
            null
        },
        contentLoaded = contentLoaded
    )

    private fun serverMessage(
        id: String,
        bodyText: String? = "body $id",
        htmlBody: String? = "<p>html $id</p>",
        bodyStructure: JSONObject? = attachmentStructure
    ): JmapEmail {
        val bodyValues = buildMap {
            bodyText?.let { put("text-part", BodyValue(it)) }
            htmlBody?.let { put("html-part", BodyValue(it)) }
        }
        val textParts = bodyText?.let { listOf(BodyPart("text-part", "text/plain")) }.orEmpty()
        val htmlParts = htmlBody?.let { listOf(BodyPart("html-part", "text/html")) }.orEmpty()
        return JmapEmail(
            id = id,
            threadId = "thread-$id",
            mailboxIds = mapOf(INBOX to true),
            keywords = mapOf("\$seen" to true),
            size = 100,
            receivedAt = "2026-01-01T10:00:00Z",
            hasAttachment = bodyStructure != null,
            preview = "preview $id",
            subject = "Subject $id",
            from = listOf(EmailAddress(name = "Sender", email = "sender@example.test")),
            to = listOf(EmailAddress(name = "Recipient", email = "to@example.test")),
            cc = listOf(EmailAddress(email = "cc@example.test")),
            bcc = listOf(EmailAddress(email = "bcc@example.test")),
            bodyStructure = bodyStructure,
            bodyValues = bodyValues,
            textBody = textParts,
            htmlBody = htmlParts,
            messageId = listOf("msg-$id@example.test"),
            inReplyTo = listOf("parent-$id@example.test"),
            references = listOf("root@example.test", "parent-$id@example.test")
        )
    }

    private class FakeDetailJmapApi(
        private val ids: List<String>,
        private val emails: Map<String, JmapEmail>
    ) : JmapApi {
        var offline = false

        override suspend fun getSession() = JmapSession(
            apiUrl = "https://example.test/api",
            downloadUrl = "https://example.test/download",
            uploadUrl = "https://example.test/upload",
            accounts = mapOf(ACCOUNT to JmapAccount(ACCOUNT, "Test", isPersonal = true, isReadOnly = false)),
            primaryAccounts = PrimaryAccounts(mail = ACCOUNT)
        )

        override suspend fun getMailboxes(accountId: String?) = emptyList<JmapMailbox>()

        override suspend fun queryEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?
        ): EmailQueryResult {
            if (offline) throw IOException("offline")
            return EmailQueryResult(ids = ids, position = position)
        }

        override suspend fun getEmails(
            ids: List<String>,
            accountId: String?,
            properties: List<String>?
        ): List<JmapEmail> {
            if (offline) throw IOException("offline")
            val detailRequested = properties.orEmpty().any { it in DETAIL_PROPERTIES }
            return ids.mapNotNull { id ->
                val email = emails[id] ?: return@mapNotNull null
                if (detailRequested) {
                    email
                } else {
                    email.copy(
                        bodyStructure = null,
                        bodyValues = null,
                        textBody = null,
                        htmlBody = null
                    )
                }
            }
        }

        override suspend fun queryAndGetEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?,
            properties: List<String>?
        ): Pair<EmailQueryResult, List<JmapEmail>> {
            val query = queryEmails(mailboxId, accountId, position, limit, filter, searchText)
            val emails = if (query.ids.isEmpty()) emptyList() else getEmails(query.ids, accountId, properties)
            return query to emails
        }

        override suspend fun updateEmailKeywords(emailId: String, keywords: Map<String, Boolean>, accountId: String?) =
            error("not used")

        override suspend fun deleteEmail(emailId: String, accountId: String?) = error("not used")

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ) = error("not used")

        override suspend fun downloadAttachment(
            blobId: String,
            accountId: String?,
            destination: java.io.File,
            onProgress: (Long, Long?) -> Unit
        ) = error("not used")

        override suspend fun uploadAttachment(data: ByteArray, mimeType: String, filename: String, accountId: String?) =
            error("not used")

        override suspend fun sendEmail(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            onBeforeSubmission: (suspend () -> Unit)?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ) = error("not used")

        override suspend fun getEmailSubmission(submissionId: String, accountId: String?) = error("not used")

        override suspend fun saveDraft(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ) = error("not used")

        private companion object {
            val DETAIL_PROPERTIES = setOf("bodyStructure", "bodyValues", "textBody", "htmlBody")
        }
    }

    private companion object {
        const val ACCOUNT = "https://example.test|user@example.test"
        const val INBOX = "inbox"
        const val ARCHIVE = "archive"
        const val PAGE_SIZE = 50
        val attachmentStructure = JSONObject()
            .put("type", "application")
            .put("subtype", "pdf")
            .put("disposition", "attachment")
            .put("name", "file.pdf")
            .put("blobId", "blob-1")
            .put("size", 42)
    }
}

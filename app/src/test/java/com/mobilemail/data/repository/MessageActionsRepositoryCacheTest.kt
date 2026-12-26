package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class MessageActionsRepositoryCacheTest {

    @Test
    fun `successful delete removes cached message from all folders`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(cachedMessage("m1", INBOX), cachedMessage("m1", ARCHIVE), cachedMessage("m2", INBOX))
        )
        val repository = actionsRepository(dao)

        assertTrue(repository.deleteMessage("m1").getOrThrow())

        assertEquals(listOf("m2"), dao.messages.map { it.id })
    }

    @Test
    fun `successful move moves only source folder copy in cache`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", INBOX),
                cachedMessage("m1", ARCHIVE),
                cachedMessage("m2", INBOX)
            )
        )
        val repository = actionsRepository(dao)

        assertTrue(repository.moveMessage("m1", INBOX, TRASH).getOrThrow())

        assertEquals(setOf(ARCHIVE to "m1", TRASH to "m1", INBOX to "m2"), dao.messages.map { it.folderId to it.id }.toSet())
    }

    @Test
    fun `successful star change updates cached message in all folders`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", INBOX), cachedMessage("m1", ARCHIVE)))
        val repository = actionsRepository(dao)

        assertTrue(repository.toggleStarred("m1", true).getOrThrow())

        assertTrue(dao.messages.all { it.isStarred })
        assertTrue(repository.toggleStarred("m1", false).getOrThrow())
        assertTrue(dao.messages.none { it.isStarred })
    }

    @Test
    fun `failed server action leaves cache unchanged`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", INBOX)))
        val repository = actionsRepository(dao, serverSucceeds = false)

        assertTrue(repository.deleteMessage("m1") is Result.Error)

        assertEquals(1, dao.messages.size)
        assertEquals("m1", dao.messages.single().id)
        assertFalse(dao.messages.single().isStarred)
    }

    private fun actionsRepository(dao: FakeStoredMessageDao, serverSucceeds: Boolean = true) =
        MessageActionsRepository(
            jmapClient = FakeActionsJmapApi(serverSucceeds),
            messageDao = dao,
            localAccountId = ACCOUNT
        )

    private fun cachedMessage(id: String, folderId: String) = MessageEntity(
        localAccountId = ACCOUNT,
        id = id,
        threadId = "thread-$id",
        folderId = folderId,
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = "Subject",
        snippet = "Snippet",
        date = Date(300),
        isUnread = false,
        isStarred = false,
        isImportant = false,
        hasAttachments = false,
        size = 10,
        textBody = null,
        htmlBody = null,
        syncedAt = 1
    )

    private class FakeActionsJmapApi(private val succeeds: Boolean) : JmapApi {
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
        ) = error("not used")

        override suspend fun getEmails(ids: List<String>, accountId: String?, properties: List<String>?) =
            emptyList<JmapEmail>()

        override suspend fun queryAndGetEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?,
            properties: List<String>?
        ) = error("not used")

        override suspend fun updateEmailKeywords(emailId: String, keywords: Map<String, Boolean>, accountId: String?) =
            succeeds

        override suspend fun deleteEmail(emailId: String, accountId: String?) = succeeds

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ) = succeeds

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

        override suspend fun getEmailSubmission(submissionId: String, accountId: String?): EmailSubmissionStatus =
            error("not used")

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
    }

    private companion object {
        const val ACCOUNT = "account-1"
        const val INBOX = "inbox"
        const val ARCHIVE = "archive"
        const val TRASH = "trash"
    }
}

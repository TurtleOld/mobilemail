package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.domain.repository.SearchQuery
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Date

class SearchRepositoryPendingTest {

    @Test
    fun `offline cached search hides deleted message and applies pending star`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", subject = "invoice one", isStarred = false),
                cachedMessage("m2", subject = "invoice two", isStarred = true)
            )
        )
        val pending = FakeLocalPendingOperationDao(
            listOf(
                operation(id = 1, type = "delete", payload = """{"messageId":"m2"}"""),
                operation(id = 2, type = "toggle_star", payload = """{"messageId":"m1","isStarred":true}""")
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            pendingOperationDao = pending
        )

        val page = repository.searchMessagesPage(
            SearchQuery(query = "", starredOnly = true),
            position = 0,
            limit = 50
        ).getOrThrow()

        assertEquals(listOf("m1"), page.items.map { it.id })
        assertTrue(page.items.single().flags.starred)
    }

    @Test
    fun `offline cached folder search applies pending move`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", folderId = INBOX, subject = "move me")))
        val pending = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            pendingOperationDao = pending
        )

        val sourceResult = repository.searchMessagesPage(
            SearchQuery(query = "", folderId = INBOX),
            position = 0,
            limit = 50
        )
        val destinationPage = repository.searchMessagesPage(
            SearchQuery(query = "", folderId = ARCHIVE),
            position = 0,
            limit = 50
        ).getOrThrow()

        assertTrue("пустой кэш не скрывает сетевую ошибку", sourceResult is Result.Error)
        assertEquals(listOf("m1"), destinationPage.items.map { it.id })
    }

    @Test
    fun `offline cached search applies all filters to pending moved message`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage(
                    "m1",
                    folderId = INBOX,
                    subject = "invoice report",
                    textBody = "hidden needle"
                )
            )
        )
        val pending = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            pendingOperationDao = pending
        )

        val matching = repository.searchMessagesPage(
            SearchQuery(query = "invoice", folderId = ARCHIVE),
            position = 0,
            limit = 50
        ).getOrThrow()
        val textMismatch = repository.searchMessagesPage(
            SearchQuery(query = "other", folderId = ARCHIVE),
            position = 0,
            limit = 50
        )
        val attachmentsOnly = repository.searchMessagesPage(
            SearchQuery(query = "invoice", folderId = ARCHIVE, hasAttachments = true),
            position = 0,
            limit = 50
        )
        val starredOnly = repository.searchMessagesPage(
            SearchQuery(query = "invoice", folderId = ARCHIVE, starredOnly = true),
            position = 0,
            limit = 50
        )
        val recentOnly = repository.searchMessagesPage(
            SearchQuery(query = "invoice", folderId = ARCHIVE, dateRange = DateRange.LAST_7_DAYS),
            position = 0,
            limit = 50
        )
        val bodyMatch = repository.searchMessagesPage(
            SearchQuery(query = "needle", folderId = ARCHIVE),
            position = 0,
            limit = 50
        ).getOrThrow()
        val prefixMismatch = repository.searchMessagesPage(
            SearchQuery(query = "voice", folderId = ARCHIVE),
            position = 0,
            limit = 50
        )

        assertEquals(listOf("m1"), matching.items.map { it.id })
        assertTrue(textMismatch is Result.Error)
        assertTrue(attachmentsOnly is Result.Error)
        assertTrue(starredOnly is Result.Error)
        assertTrue(recentOnly is Result.Error)
        assertEquals(listOf("m1"), bodyMatch.items.map { it.id })
        assertTrue(prefixMismatch is Result.Error)
    }

    @Test
    fun `offline search does not duplicate pending moved message between pages`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(cachedMessage("m1", folderId = INBOX, subject = "invoice report"))
        )
        dao.searchPages = { folderId, offset, _ ->
            if (folderId == ARCHIVE && offset > 0) {
                dao.messages.filter { it.id == "m1" }
            } else {
                emptyList()
            }
        }
        val pending = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            pendingOperationDao = pending
        )

        val firstPage = repository.searchMessagesPage(
            SearchQuery(query = "", folderId = ARCHIVE),
            position = 0,
            limit = 50
        ).getOrThrow()
        val secondPage = repository.searchMessagesPage(
            SearchQuery(query = "", folderId = ARCHIVE),
            position = 1,
            limit = 50
        )

        assertEquals(listOf("m1"), firstPage.items.map { it.id })
        assertTrue(secondPage is Result.Error)
    }

    @Test
    fun `offline cached search with punctuation-only query does not return entire cache`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", subject = "Invoice one"),
                cachedMessage("m2", subject = "Invoice two")
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT
        )

        listOf("!!!", "---", "...", "@@@").forEach { query ->
            val result = repository.searchMessagesPage(
                SearchQuery(query = query),
                position = 0,
                limit = 50
            )
            assertTrue("Query '$query' must not return full cache", result is Result.Error)
        }
    }

    @Test
    fun `offline cached unread search applies pending read and unread overrides`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", subject = "first").copy(isUnread = true),
                cachedMessage("m2", subject = "second").copy(isUnread = false)
            )
        )
        val pending = FakeLocalPendingOperationDao(
            listOf(
                operation(id = 1, type = "mark_read", payload = """{"messageId":"m1","isRead":true}"""),
                operation(id = 2, type = "mark_read", payload = """{"messageId":"m2","isRead":false}""")
            )
        )
        val repository = SearchRepository(
            jmapClient = OfflineSearchJmapApi(),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            pendingOperationDao = pending
        )

        val page = repository.searchMessagesPage(
            SearchQuery(query = "", unreadOnly = true),
            position = 0,
            limit = 50
        ).getOrThrow()

        assertEquals(listOf("m2"), page.items.map { it.id })
        assertTrue(page.items.single().flags.unread)
    }

    private fun operation(id: Long, type: String, payload: String) = PendingOperationEntity(
        id = id,
        type = type,
        server = SERVER,
        email = EMAIL,
        accountId = ACCOUNT,
        payload = payload,
        status = "pending",
        attemptCount = 0,
        lastError = null,
        createdAt = id,
        updatedAt = id
    )

    private fun cachedMessage(
        id: String,
        folderId: String = INBOX,
        subject: String,
        isStarred: Boolean = false,
        textBody: String? = null
    ) = MessageEntity(
        localAccountId = ACCOUNT,
        id = id,
        threadId = "thread-$id",
        folderId = folderId,
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = subject,
        snippet = subject,
        date = Date(300),
        isUnread = false,
        isStarred = isStarred,
        isImportant = false,
        hasAttachments = false,
        size = 10,
        textBody = textBody,
        htmlBody = null,
        syncedAt = 1
    )

    private class OfflineSearchJmapApi : JmapApi {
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
        ) = error("unused")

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
        ): Pair<com.mobilemail.data.model.EmailQueryResult, List<JmapEmail>> {
            throw IOException("offline")
        }

        override suspend fun updateEmailKeywords(emailId: String, keywords: Map<String, Boolean>, accountId: String?) =
            error("unused")

        override suspend fun deleteEmail(emailId: String, accountId: String?) = error("unused")

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ) = error("unused")

        override suspend fun downloadAttachment(
            blobId: String,
            accountId: String?,
            destination: java.io.File,
            onProgress: (Long, Long?) -> Unit
        ) = error("unused")

        override suspend fun uploadAttachment(data: ByteArray, mimeType: String, filename: String, accountId: String?) =
            error("unused")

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
        ) = error("unused")

        override suspend fun getEmailSubmission(submissionId: String, accountId: String?): EmailSubmissionStatus =
            error("unused")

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
        ) = error("unused")
    }

    private companion object {
        const val ACCOUNT = "https://example.test|user@example.test"
        const val SERVER = "https://example.test"
        const val EMAIL = "user@example.test"
        const val INBOX = "inbox"
        const val ARCHIVE = "archive"
    }
}

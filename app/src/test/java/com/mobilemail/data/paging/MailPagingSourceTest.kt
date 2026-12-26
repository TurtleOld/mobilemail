package com.mobilemail.data.paging

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant

// mock at JmapApi seam: exercises real MailPagingSource + MailRepository paging behavior
class MailPagingSourceTest {

    @Test
    fun `getRefreshKey returns 0 on first page when initialLoadSize exceeds pageSize`() {
        val source = MailPagingSource(MailRepository(EmptyPagingApi()), "inbox")
        val items = List(50) { index -> sampleItem("m$index") }
        val state = PagingState(
            pages = listOf(PagingSource.LoadResult.Page(data = items, prevKey = null, nextKey = 50)),
            anchorPosition = 5,
            config = PagingConfig(pageSize = 25, initialLoadSize = 50),
            leadingPlaceholderCount = 0
        )

        assertEquals(0, source.getRefreshKey(state))
    }

    @Test
    fun `getRefreshKey returns 0 on subsequent pages to avoid duplicate prepend ranges`() {
        val source = MailPagingSource(MailRepository(EmptyPagingApi()), "inbox")
        val items = List(25) { index -> sampleItem("m${index + 50}") }
        val state = PagingState(
            pages = listOf(PagingSource.LoadResult.Page(data = items, prevKey = 25, nextKey = 75)),
            anchorPosition = 60,
            config = PagingConfig(pageSize = 25, initialLoadSize = 50),
            leadingPlaceholderCount = 0
        )

        assertEquals(0, source.getRefreshKey(state))
    }

    @Test
    fun `getRefreshKey returns null when anchorPosition is null`() {
        val source = MailPagingSource(MailRepository(EmptyPagingApi()), "inbox")
        val state = PagingState<Int, MessageListItem>(
            pages = emptyList(),
            anchorPosition = null,
            config = PagingConfig(pageSize = 25, initialLoadSize = 50),
            leadingPlaceholderCount = 0
        )

        assertNull(source.getRefreshKey(state))
    }

    @Test
    fun `load omits trailing nextKey when server total equals loaded count`() = runTest {
        val emails = List(25) { index ->
            JmapEmail(
                id = "m$index",
                threadId = "t$index",
                mailboxIds = mapOf("inbox" to true),
                keywords = emptyMap(),
                size = 10L,
                receivedAt = Instant.ofEpochMilli(1000L - index).toString(),
                subject = "Subject $index",
                from = listOf(EmailAddress(email = "s@example.com"))
            )
        }
        val source = MailPagingSource(MailRepository(EmptyPagingApi(emails = emails, total = 25)), "inbox")

        val result = source.load(PagingSource.LoadParams.Refresh(key = 0, loadSize = 25, placeholdersEnabled = false))

        assertTrue(result is PagingSource.LoadResult.Page)
        val page = result as PagingSource.LoadResult.Page
        assertEquals(25, page.data.size)
        assertNull(page.prevKey)
        assertNull(page.nextKey)
    }

    @Test
    fun `first page returns items and next key when page is full`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                if (position == 0) {
                    EmailQueryResult(listOf("m1", "m2"), position = 0)
                } else {
                    EmailQueryResult(emptyList(), position = position)
                }
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it) } }
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(refreshParams(key = null, loadSize = 2))

        result as PagingSource.LoadResult.Page
        assertEquals(listOf("m1", "m2"), result.data.map { it.id })
        assertNull(result.prevKey)
        assertEquals(2, result.nextKey)
    }

    @Test
    fun `last page exposes previous key and no next key`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                EmailQueryResult(listOf("m3"), position = position)
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it) } }
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(
            PagingSource.LoadParams.Append(key = 2, loadSize = 2, placeholdersEnabled = false)
        )

        result as PagingSource.LoadResult.Page
        assertEquals(listOf("m3"), result.data.map { it.id })
        assertEquals(0, result.prevKey)
        assertNull(result.nextKey)
    }

    @Test
    fun `network failure returns LoadResult Error`() = runTest {
        val api = FakeJmapApiStub().apply {
            sessionFailure = IOException("offline")
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(refreshParams(key = null))

        assertTrue(result is PagingSource.LoadResult.Error)
    }

    private fun refreshParams(key: Int?, loadSize: Int = 25) = PagingSource.LoadParams.Refresh(
        key = key,
        loadSize = loadSize,
        placeholdersEnabled = false
    )

    private fun sampleItem(id: String): MessageListItem = MessageListItem(
        id = id,
        threadId = "t-$id",
        from = com.mobilemail.domain.model.EmailAddress(email = "sender@example.com"),
        subject = "Subject $id",
        snippet = "",
        date = java.util.Date(1_000L),
        flags = com.mobilemail.domain.model.MessageFlags(
            unread = false,
            starred = false,
            important = false,
            hasAttachments = false
        ),
        size = 10L
    )
}

private class EmptyPagingApi(
    private val emails: List<JmapEmail> = emptyList(),
    private val total: Int? = emails.size
) : JmapApi {
    private val session = JmapSession(
        apiUrl = "https://mail.example.com/jmap",
        downloadUrl = "",
        uploadUrl = "",
        accounts = mapOf("acc1" to JmapAccount("acc1", "Main", isPersonal = true, isReadOnly = false)),
        primaryAccounts = PrimaryAccounts(mail = "acc1")
    )

    override suspend fun getSession(): JmapSession = session
    override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> = emptyList()
    override suspend fun queryEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?
    ) = EmailQueryResult(ids = emails.map { it.id }, position = position, total = total)

    override suspend fun getEmails(
        ids: List<String>,
        accountId: String?,
        properties: List<String>?
    ) = emails

    override suspend fun queryAndGetEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?
    ) = EmailQueryResult(ids = emails.map { it.id }, position = position, total = total) to emails

    override suspend fun updateEmailKeywords(
        emailId: String,
        keywords: Map<String, Boolean>,
        accountId: String?
    ) = error("unused")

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
        destination: File,
        onProgress: (Long, Long?) -> Unit
    ) = error("unused")

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String,
        accountId: String?
    ): Attachment = error("unused")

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

    override suspend fun getEmailSubmission(
        submissionId: String,
        accountId: String?
    ): EmailSubmissionStatus = error("unused")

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

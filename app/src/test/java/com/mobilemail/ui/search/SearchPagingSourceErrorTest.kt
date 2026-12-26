package com.mobilemail.ui.search

import androidx.paging.PagingSource
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.jmap.OAuthTokenExpiredException
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.data.paging.SearchPagingSource
import com.mobilemail.data.repository.FakeStoredMessageDao
import com.mobilemail.data.repository.SearchRepository
import com.mobilemail.domain.repository.SearchQuery
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Date

class SearchPagingSourceErrorTest {

    @Test
    fun `network failure with empty room cache is returned as NetworkError paging error`() = runTest {
        val repository = SearchRepository(
            jmapClient = FailingSearchJmapApi(IOException("network unavailable")),
            messageDao = FakeStoredMessageDao(emptyList()),
            cachedLocalAccountId = ACCOUNT
        )
        val source = SearchPagingSource(repository, SearchQuery(query = "invoice"))

        val result = source.load(refreshParams())

        assertTrue(result is PagingSource.LoadResult.Error)
        val error = ErrorMapper.mapException((result as PagingSource.LoadResult.Error).throwable)
        assertTrue(error is AppError.NetworkError)
    }

    @Test
    fun `network failure with cached room matches returns page and reports server error`() = runTest {
        val repository = SearchRepository(
            jmapClient = FailingSearchJmapApi(IOException("network unavailable")),
            messageDao = FakeStoredMessageDao(listOf(cachedMessage())),
            cachedLocalAccountId = ACCOUNT
        )
        var capturedError: Throwable? = null
        val source = SearchPagingSource(
            repository,
            SearchQuery(query = "invoice"),
            onServerError = { capturedError = it }
        )

        val result = source.load(refreshParams())

        assertTrue(result is PagingSource.LoadResult.Page)
        assertEquals(listOf("m1"), (result as PagingSource.LoadResult.Page).data.map { it.id })
        val error = ErrorMapper.mapException(requireNotNull(capturedError))
        assertTrue(error is AppError.NetworkError)
    }

    @Test
    fun `auth expiry with cached room matches returns page and reports auth error`() = runTest {
        val repository = SearchRepository(
            jmapClient = FailingSearchJmapApi(OAuthTokenExpiredException("Сессия истекла")),
            messageDao = FakeStoredMessageDao(listOf(cachedMessage())),
            cachedLocalAccountId = ACCOUNT
        )
        var capturedError: Throwable? = null
        val source = SearchPagingSource(
            repository,
            SearchQuery(query = "invoice"),
            onServerError = { capturedError = it }
        )

        val result = source.load(refreshParams())

        assertTrue(result is PagingSource.LoadResult.Page)
        assertEquals(listOf("m1"), (result as PagingSource.LoadResult.Page).data.map { it.id })
        val error = ErrorMapper.mapException(requireNotNull(capturedError))
        assertTrue(error is AppError.AuthError)
    }

    private fun cachedMessage() = MessageEntity(
        localAccountId = ACCOUNT,
        id = "m1",
        threadId = "t1",
        folderId = "inbox",
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = "invoice",
        snippet = "invoice",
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

    private fun refreshParams() = PagingSource.LoadParams.Refresh(
        key = 0,
        loadSize = 25,
        placeholdersEnabled = false
    )

    private companion object {
        const val ACCOUNT = "https://example.test|user@example.test"
    }
}

internal class FailingSearchJmapApi(private val failure: Throwable) : JmapApi {
    override suspend fun getSession(): JmapSession = JmapSession(
        apiUrl = "https://mail.example.test/api",
        downloadUrl = "https://mail.example.test/download",
        uploadUrl = "https://mail.example.test/upload",
        accounts = mapOf("acc-1" to JmapAccount("acc-1", "Test", isPersonal = true, isReadOnly = false)),
        primaryAccounts = PrimaryAccounts(mail = "acc-1")
    )

    override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> = error("unused")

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
        throw failure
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

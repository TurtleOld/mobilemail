package com.mobilemail.testing

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.JmapThread
import com.mobilemail.data.model.PrimaryAccounts
import java.io.File

internal fun defaultJmapSession(): JmapSession = JmapSession(
    apiUrl = "https://mail.example.test/api",
    downloadUrl = "https://mail.example.test/download",
    uploadUrl = "https://mail.example.test/upload",
    accounts = mapOf(
        "acc-1" to JmapAccount(
            id = "acc-1",
            name = "user@example.test",
            username = "user@example.test",
            isPersonal = true,
            isReadOnly = false
        )
    ),
    primaryAccounts = PrimaryAccounts(mail = "acc-1")
)

internal fun sampleJmapEmail(
    id: String,
    unread: Boolean = false,
    subject: String = "Subject $id",
    mailboxIds: Map<String, Boolean> = mapOf("inbox" to true),
    receivedAt: String = "2026-01-02T03:04:05Z"
): JmapEmail = JmapEmail(
    id = id,
    threadId = "thread-$id",
    mailboxIds = mailboxIds,
    keywords = mapOf("\$seen" to !unread),
    size = 100,
    receivedAt = receivedAt,
    hasAttachment = false,
    preview = "preview-$id",
    subject = subject,
    from = listOf(EmailAddress(name = "Sender", email = "sender@example.test")),
    to = listOf(EmailAddress(name = null, email = "user@example.test"))
)

internal open class FakeJmapApiStub : JmapApi {
    var sessionFailure: Throwable? = null
    var mailboxes: List<JmapMailbox> = emptyList()
    var mailboxesFailure: Throwable? = null
    var emailsFailure: Throwable? = null
    var queryEmailsHandler: suspend (position: Int, limit: Int, mailboxId: String?) ->
        com.mobilemail.data.model.EmailQueryResult = { position, _, _ ->
            com.mobilemail.data.model.EmailQueryResult(ids = emptyList(), position = position)
        }
    var getEmailsHandler: suspend (ids: List<String>, properties: List<String>?) -> List<JmapEmail> = { ids, _ ->
        ids.map { sampleJmapEmail(it) }
    }
    var threads: Map<String, JmapThread> = emptyMap()
    val collapseThreadsRequests = mutableListOf<Boolean>()
    var downloadAttachmentHandler: suspend (blobId: String, destination: File) -> Unit = { _, _ ->
        error("unused")
    }

    override suspend fun getSession(): JmapSession {
        sessionFailure?.let { throw it }
        return defaultJmapSession()
    }

    override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> {
        mailboxesFailure?.let { throw it }
        return mailboxes
    }

    override suspend fun queryEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?
    ) = queryEmailsHandler(position, limit, mailboxId)

    override suspend fun getEmails(
        ids: List<String>,
        accountId: String?,
        properties: List<String>?
    ): List<JmapEmail> {
        emailsFailure?.let { throw it }
        return getEmailsHandler(ids, properties)
    }

    override suspend fun queryAndGetEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?
    ): Pair<com.mobilemail.data.model.EmailQueryResult, List<JmapEmail>> {
        val queryResult = queryEmails(mailboxId, accountId, position, limit, filter, searchText)
        val emails = if (queryResult.ids.isEmpty()) {
            emptyList()
        } else {
            getEmails(queryResult.ids, accountId, properties)
        }
        return queryResult to emails
    }

    override suspend fun queryAndGetEmailsWithState(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?,
        collapseThreads: Boolean
    ): com.mobilemail.data.jmap.JmapEmailBatchResult {
        collapseThreadsRequests += collapseThreads
        return super<JmapApi>.queryAndGetEmailsWithState(
            mailboxId = mailboxId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = filter,
            searchText = searchText,
            properties = properties
        )
    }

    override suspend fun getThread(threadId: String, accountId: String?): JmapThread? =
        threads[threadId]

    override suspend fun getThreads(ids: List<String>, accountId: String?): List<JmapThread> =
        ids.mapNotNull { threads[it] }

    override suspend fun updateEmailKeywords(
        emailId: String,
        keywords: Map<String, Boolean>,
        accountId: String?
    ): Boolean = error("unused")

    override suspend fun deleteEmail(emailId: String, accountId: String?): Boolean = error("unused")

    override suspend fun moveEmail(
        emailId: String,
        fromMailboxId: String,
        toMailboxId: String,
        accountId: String?
    ): Boolean = error("unused")

    override suspend fun downloadAttachment(
        blobId: String,
        accountId: String?,
        destination: File,
        onProgress: (Long, Long?) -> Unit
    ) {
        downloadAttachmentHandler(blobId, destination)
        val length = destination.length()
        onProgress(length, length)
    }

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
    ): String = error("unused")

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
    ): String = error("unused")
}

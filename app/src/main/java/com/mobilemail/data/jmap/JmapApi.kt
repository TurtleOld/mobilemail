package com.mobilemail.data.jmap

import com.mobilemail.data.model.BatchEmailSetResult
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapIdentity
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapQuota
import com.mobilemail.data.model.JmapSearchSnippet
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.JmapThread
import com.mobilemail.data.model.JmapVacationResponse
import java.io.File

@Suppress("TooManyFunctions")
interface JmapApi {
    suspend fun getSession(): JmapSession

    suspend fun getMailboxes(accountId: String? = null): List<JmapMailbox>

    suspend fun getMailboxesWithState(accountId: String? = null): JmapMailboxListResult =
        JmapMailboxListResult(mailboxes = getMailboxes(accountId), state = null)

    suspend fun getMailboxesByIds(
        ids: List<String>,
        accountId: String? = null
    ): JmapMailboxListResult {
        val result = getMailboxesWithState(accountId)
        val wanted = ids.toSet()
        return result.copy(mailboxes = result.mailboxes.filter { it.id in wanted })
    }

    suspend fun getMailboxChanges(
        sinceState: String,
        accountId: String? = null,
        maxChanges: Int? = null
    ): JmapChangesResult = JmapChangesResult.CannotCalculateChanges

    suspend fun createMailbox(
        name: String,
        parentId: String? = null,
        accountId: String? = null
    ): String = error("Mailbox/set не поддерживается")

    suspend fun updateMailbox(
        mailboxId: String,
        name: String,
        accountId: String? = null
    ): Boolean = error("Mailbox/set не поддерживается")

    suspend fun deleteMailbox(mailboxId: String, accountId: String? = null): Boolean =
        error("Mailbox/set не поддерживается")

    suspend fun getIdentities(accountId: String? = null): List<JmapIdentity> = emptyList()

    suspend fun getEmailChanges(
        sinceState: String,
        accountId: String? = null,
        maxChanges: Int? = null
    ): JmapChangesResult = JmapChangesResult.CannotCalculateChanges

    suspend fun queryEmails(
        mailboxId: String? = null,
        accountId: String? = null,
        position: Int = 0,
        limit: Int = 50,
        filter: Map<String, Any>? = null,
        searchText: String? = null
    ): EmailQueryResult

    suspend fun getEmails(
        ids: List<String>,
        accountId: String? = null,
        properties: List<String>? = null
    ): List<JmapEmail>

    /**
     * Загружает тред через JMAP `Thread/get`.
     * Возвращает null, если сервер не вернул тред (или реализация не поддерживает метод).
     */
    suspend fun getThread(threadId: String, accountId: String? = null): JmapThread? = null

    /** Загружает несколько тредов одним запросом `Thread/get`. */
    suspend fun getThreads(ids: List<String>, accountId: String? = null): List<JmapThread> =
        ids.mapNotNull { getThread(it, accountId) }

    /**
     * Email/query + Email/get в одном batch-запросе с back-reference #ids.
     * Эквивалентен паре queryEmails + getEmails, но делает один round-trip.
     */
    suspend fun queryAndGetEmails(
        mailboxId: String? = null,
        accountId: String? = null,
        position: Int = 0,
        limit: Int = 50,
        filter: Map<String, Any>? = null,
        searchText: String? = null,
        properties: List<String>? = null
    ): Pair<EmailQueryResult, List<JmapEmail>>

    /**
     * То же, что [queryAndGetEmails], но также возвращает `state` из ответа `Email/get`
     * для последующей дельта-синхронизации через `Email/changes`.
     */
    suspend fun queryAndGetEmailsWithState(
        mailboxId: String? = null,
        accountId: String? = null,
        position: Int = 0,
        limit: Int = 50,
        filter: Map<String, Any>? = null,
        searchText: String? = null,
        properties: List<String>? = null
    ): JmapEmailBatchResult {
        val (queryResult, emails) = queryAndGetEmails(
            mailboxId = mailboxId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = filter,
            searchText = searchText,
            properties = properties
        )
        return JmapEmailBatchResult(queryResult = queryResult, emails = emails, emailState = null)
    }

    /**
     * Вариант [queryAndGetEmailsWithState] с флагом JMAP `collapseThreads`.
     * Реализации без поддержки группировки работают как обычно.
     */
    @Suppress("LongParameterList")
    suspend fun queryAndGetEmailsWithState(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?,
        collapseThreads: Boolean
    ): JmapEmailBatchResult = queryAndGetEmailsWithState(
        mailboxId = mailboxId,
        accountId = accountId,
        position = position,
        limit = limit,
        filter = filter,
        searchText = searchText,
        properties = properties
    )

    /**
     * Sets keywords whose value is true and removes those whose value is false,
     * without touching other keywords already stored on the server.
     */
    suspend fun updateEmailKeywords(
        emailId: String,
        keywords: Map<String, Boolean>,
        accountId: String? = null
    ): Boolean

    suspend fun batchUpdateEmailKeywords(
        emailIds: List<String>,
        keywords: Map<String, Boolean>,
        accountId: String? = null
    ): BatchEmailSetResult {
        val succeeded = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()
        emailIds.distinct().forEach { id ->
            runCatching { updateEmailKeywords(id, keywords, accountId) }
                .onSuccess { ok -> if (ok) succeeded += id else failed[id] = "update failed" }
                .onFailure { e -> failed[id] = e.message ?: "update failed" }
        }
        return BatchEmailSetResult(succeeded = succeeded, failed = failed)
    }

    suspend fun deleteEmail(
        emailId: String,
        accountId: String? = null
    ): Boolean

    suspend fun batchDeleteEmails(
        emailIds: List<String>,
        accountId: String? = null
    ): BatchEmailSetResult {
        val succeeded = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()
        emailIds.distinct().forEach { id ->
            runCatching { deleteEmail(id, accountId) }
                .onSuccess { ok -> if (ok) succeeded += id else failed[id] = "delete failed" }
                .onFailure { e -> failed[id] = e.message ?: "delete failed" }
        }
        return BatchEmailSetResult(succeeded = succeeded, failed = failed)
    }

    suspend fun moveEmail(
        emailId: String,
        fromMailboxId: String,
        toMailboxId: String,
        accountId: String? = null
    ): Boolean

    suspend fun batchMoveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        toMailboxId: String,
        accountId: String? = null
    ): BatchEmailSetResult {
        val succeeded = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()
        emailIds.distinct().forEach { id ->
            runCatching { moveEmail(id, fromMailboxId, toMailboxId, accountId) }
                .onSuccess { ok -> if (ok) succeeded += id else failed[id] = "move failed" }
                .onFailure { e -> failed[id] = e.message ?: "move failed" }
        }
        return BatchEmailSetResult(succeeded = succeeded, failed = failed)
    }

    suspend fun getSearchSnippets(
        emailIds: List<String>,
        filter: Map<String, Any>,
        accountId: String? = null
    ): List<JmapSearchSnippet> = emptyList()

    suspend fun getVacationResponse(accountId: String? = null): JmapVacationResponse? = null

    suspend fun setVacationResponse(
        vacation: JmapVacationResponse,
        accountId: String? = null
    ): Boolean = false

    suspend fun getQuotas(accountId: String? = null): List<JmapQuota> = emptyList()

    suspend fun downloadAttachment(
        blobId: String,
        accountId: String? = null,
        destination: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    )

    suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String,
        accountId: String? = null
    ): com.mobilemail.data.model.Attachment

    /**
     * Отправляет письмо через JMAP EmailSubmission/set.
     *
     * @param onBeforeSubmission вызывается непосредственно перед запросом создания
     *   EmailSubmission; офлайн-очередь использует его, чтобы сохранить точку восстановления
     *   на случай завершения процесса.
     * @return submissionId, по которому можно запросить статус доставки через [getEmailSubmission].
     * @throws com.mobilemail.data.jmap.SendOutcomeUnknownException если запрос мог быть принят
     *   сервером, а подтверждение потеряно.
     */
    @Suppress("LongParameterList")
    suspend fun sendEmail(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<com.mobilemail.data.model.Attachment> = emptyList(),
        draftId: String? = null,
        accountId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList()
    ): String

    /**
     * Отправляет письмо и возвращает [JmapSendResult] вместе с необязательным предупреждением,
     * если сервер принял отправку, но неявный `onSuccessUpdateEmail` не обновил письмо.
     */
    @Suppress("LongParameterList")
    suspend fun sendEmailWithResult(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<com.mobilemail.data.model.Attachment> = emptyList(),
        draftId: String? = null,
        accountId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        identityId: String? = null,
        replyTo: List<String> = emptyList(),
        sendAt: String? = null
    ): JmapSendResult = JmapSendResult(
        submissionId = sendEmail(
            from = from,
            to = to,
            subject = subject,
            body = body,
            attachments = attachments,
            draftId = draftId,
            accountId = accountId,
            onBeforeSubmission = onBeforeSubmission,
            cc = cc,
            bcc = bcc,
            inReplyTo = inReplyTo,
            references = references
        )
    )

    /**
     * Возвращает информацию о доставке для submissionId (если сервер поддерживает EmailSubmission/get).
     */
    suspend fun getEmailSubmission(
        submissionId: String,
        accountId: String? = null
    ): com.mobilemail.data.model.EmailSubmissionStatus

    @Suppress("LongParameterList")
    suspend fun saveDraft(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<com.mobilemail.data.model.Attachment> = emptyList(),
        draftId: String? = null,
        accountId: String? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList()
    ): String

    /**
     * Создаёт подписку JMAP `PushSubscription/set` (RFC 8620 Section 7.2).
     * Возвращает идентификатор подписки, назначенный сервером.
     */
    suspend fun setPushSubscription(
        deviceClientId: String,
        url: String,
        types: List<String> = listOf("Mailbox", "Email", "Thread")
    ): Result<String> = Result.failure(UnsupportedOperationException("PushSubscription/set is not supported"))

    /**
     * Удаляет подписку JMAP `PushSubscription/set` (RFC 8620 Section 7.2).
     */
    suspend fun destroyPushSubscription(subscriptionId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("PushSubscription/set is not supported"))
}

data class JmapSendResult(
    val submissionId: String,
    val updateWarning: String? = null
)

data class JmapMailboxListResult(
    val mailboxes: List<JmapMailbox>,
    val state: String? = null
)

data class JmapEmailBatchResult(
    val queryResult: EmailQueryResult,
    val emails: List<JmapEmail>,
    val emailState: String? = null
)

sealed class JmapChangesResult {
    data class Changes(
        val oldState: String,
        val newState: String,
        val hasMoreChanges: Boolean,
        val created: List<String>,
        val updated: List<String>,
        val destroyed: List<String>
    ) : JmapChangesResult()

    data object CannotCalculateChanges : JmapChangesResult()
}

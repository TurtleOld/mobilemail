package com.mobilemail.domain.repository

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.model.Identity
import com.mobilemail.domain.model.MessageDetail

interface IComposeRepository {
    @Suppress("LongParameterList")
    suspend fun sendMessage(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        identityId: String? = null,
        replyTo: List<String> = emptyList()
    ): Result<String>

    @Suppress("LongParameterList")
    suspend fun sendMessageWithResult(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        identityId: String? = null,
        replyTo: List<String> = emptyList(),
        sendAt: String? = null
    ): Result<SendMessageResult> = when (
        val result = sendMessage(
            from, to, subject, body, attachments, draftId, onBeforeSubmission,
            cc, bcc, inReplyTo, references, identityId, replyTo
        )
    ) {
        is Result.Success -> Result.Success(SendMessageResult(submissionId = result.data))
        is Result.Error -> result
    }

    @Suppress("LongParameterList")
    suspend fun saveDraft(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList()
    ): Result<String>

    suspend fun getIdentities(): Result<List<Identity>> = Result.Success(emptyList())

    suspend fun loadDraft(draftId: String): Result<MessageDetail>

    suspend fun deleteDraft(draftId: String): Result<Unit>

    suspend fun getEmailSubmissionStatus(submissionId: String): Result<EmailSubmissionStatus>

    suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String
    ): Result<Attachment>
}

data class SendMessageResult(
    val submissionId: String,
    val updateWarning: String? = null
)

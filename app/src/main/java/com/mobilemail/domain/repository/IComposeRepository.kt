package com.mobilemail.domain.repository

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailSubmissionStatus

interface IComposeRepository {
    suspend fun sendMessage(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null
    ): Result<String>

    suspend fun sendMessageWithResult(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null,
        onBeforeSubmission: (suspend () -> Unit)? = null
    ): Result<SendMessageResult> = when (
        val result = sendMessage(from, to, subject, body, attachments, draftId, onBeforeSubmission)
    ) {
        is Result.Success -> Result.Success(SendMessageResult(submissionId = result.data))
        is Result.Error -> result
    }

    suspend fun saveDraft(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment> = emptyList(),
        draftId: String? = null
    ): Result<String>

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

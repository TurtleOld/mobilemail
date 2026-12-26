package com.mobilemail.data.model

data class JmapEmail(
    val id: String,
    val threadId: String,
    val mailboxIds: Map<String, Boolean>,
    val keywords: Map<String, Boolean>? = null,
    val size: Long,
    val receivedAt: String,
    val hasAttachment: Boolean? = null,
    val preview: String? = null,
    val subject: String? = null,
    val from: List<EmailAddress>? = null,
    val to: List<EmailAddress>? = null,
    val cc: List<EmailAddress>? = null,
    val bcc: List<EmailAddress>? = null,
    val bodyStructure: Any? = null,
    val bodyValues: Map<String, BodyValue>? = null,
    val textBody: List<BodyPart>? = null,
    val htmlBody: List<BodyPart>? = null,
    val messageId: List<String> = emptyList(),
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val attachments: List<JmapBodyPart>? = null,
    val headers: Map<String, String> = emptyMap()
)

data class JmapBodyPart(
    val partId: String? = null,
    val blobId: String? = null,
    val size: Long = 0,
    val name: String? = null,
    val type: String = "",
    val subtype: String = "",
    val disposition: String? = null,
    val cid: String? = null
)

data class JmapThread(
    val id: String,
    val emailIds: List<String> = emptyList()
)

data class EmailAddress(
    val name: String? = null,
    val email: String
)

data class BodyValue(
    val value: String,
    val isEncodingProblem: Boolean? = null,
    val isTruncated: Boolean? = null
)

data class BodyPart(
    val partId: String,
    val type: String
)

data class EmailQueryResult(
    val ids: List<String>,
    val position: Int,
    val total: Int? = null,
    val queryState: String? = null
)

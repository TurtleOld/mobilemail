package com.mobilemail.ui.newmessage

import android.content.Context
import android.net.Uri
import com.mobilemail.R
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageDetail
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ComposePrefill(
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val cc: String = "",
    val bcc: String = "",
    val attachments: List<Attachment> = emptyList(),
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val pendingAttachmentUris: List<Uri> = emptyList()
)

data class ComposePrefillText(
    val replyPrefix: String,
    val forwardPrefix: String,
    val forwardedHeader: String,
    val fromLabel: String,
    val dateLabel: String,
    val subjectLabel: String,
    val toLabel: String,
    val ccLabel: String,
    val quotedHeaderFormat: String
)

fun composePrefillText(context: Context): ComposePrefillText = ComposePrefillText(
    replyPrefix = context.getString(R.string.compose_prefill_reply_prefix),
    forwardPrefix = context.getString(R.string.compose_prefill_forward_prefix),
    forwardedHeader = context.getString(R.string.compose_prefill_forwarded_header),
    fromLabel = context.getString(R.string.compose_prefill_from),
    dateLabel = context.getString(R.string.compose_prefill_date),
    subjectLabel = context.getString(R.string.compose_prefill_subject),
    toLabel = context.getString(R.string.compose_prefill_to),
    ccLabel = context.getString(R.string.compose_prefill_cc),
    quotedHeaderFormat = context.getString(R.string.compose_prefill_quoted_header)
)

enum class ReplyAction {
    REPLY,
    REPLY_ALL,
    FORWARD
}

object ComposePrefillStore {
    private const val DRAFT_EDIT_PREFIX = "draft:"
    private val drafts = ConcurrentHashMap<String, ComposePrefill>()

    /** Детерминированный ключ локального черновика для ответа/пересылки на письмо. */
    fun draftKey(action: ReplyAction, messageId: String): String = when (action) {
        ReplyAction.REPLY -> "reply:$messageId"
        ReplyAction.REPLY_ALL -> "reply_all:$messageId"
        ReplyAction.FORWARD -> "forward:$messageId"
    }

    fun draftKeyForToken(token: String?): String =
        if (token.isNullOrBlank() || token == "-") DEFAULT_COMPOSE_DRAFT_KEY else token

    /** Токен маршрута редактора для существующего серверного черновика. */
    fun draftEditToken(draftId: String): String = "$DRAFT_EDIT_PREFIX$draftId"

    fun draftEditIdFromToken(token: String?): String? =
        token?.takeIf { it.startsWith(DRAFT_EDIT_PREFIX) }?.removePrefix(DRAFT_EDIT_PREFIX)?.takeIf { it.isNotBlank() }

    fun createReplyDraft(
        message: MessageDetail,
        currentUserEmail: String,
        action: ReplyAction,
        text: ComposePrefillText
    ): String {
        val token = draftKey(action, message.id)
        val (inReplyTo, references) = threadHeaders(message, action)
        drafts[token] = when (action) {
            ReplyAction.REPLY -> ComposePrefill(
                to = message.from.email,
                subject = withReplyPrefix(message.subject, text.replyPrefix),
                body = quotedBody(message, text),
                inReplyTo = inReplyTo,
                references = references
            )
            ReplyAction.REPLY_ALL -> {
                val (to, cc) = buildReplyAllRecipients(message, currentUserEmail)
                ComposePrefill(
                    to = to.joinToString(", "),
                    cc = cc.joinToString(", "),
                    subject = withReplyPrefix(message.subject, text.replyPrefix),
                    body = quotedBody(message, text),
                    inReplyTo = inReplyTo,
                    references = references
                )
            }
            ReplyAction.FORWARD -> ComposePrefill(
                to = "",
                subject = withForwardPrefix(message.subject, text.forwardPrefix),
                body = forwardedBody(message, text),
                attachments = forwardableAttachments(message)
            )
        }
        return token
    }

    fun createExternalDraft(draft: ExternalComposeDraft): String {
        val token = "external:${System.currentTimeMillis()}"
        drafts[token] = ComposePrefill(
            to = draft.to.joinToString(", "),
            cc = draft.cc.joinToString(", "),
            bcc = draft.bcc.joinToString(", "),
            subject = draft.subject,
            body = draft.body,
            pendingAttachmentUris = draft.attachmentUris
        )
        return token
    }

    fun consume(token: String?): ComposePrefill? {
        if (token.isNullOrBlank() || token == "-") return null
        return drafts.remove(token)
    }

    internal fun messagePlainBody(message: MessageDetail): String =
        message.body.text?.takeIf { it.isNotBlank() } ?: stripHtml(message.body.html)

    private fun threadHeaders(message: MessageDetail, action: ReplyAction): Pair<List<String>, List<String>> {
        if (action == ReplyAction.FORWARD) return emptyList<String>() to emptyList()
        val ownIds = message.messageId.map { it.trim() }.filter { it.isNotBlank() }
        val existingReferences = message.references.map { it.trim() }.filter { it.isNotBlank() }
        // RFC 5322 §3.6.4: когда у исходного письма нет References, но есть In-Reply-To,
        // цепочка продолжается от In-Reply-To, иначе ответ оборвал бы её.
        val inheritedReferences = existingReferences.ifEmpty {
            message.inReplyTo.map { it.trim() }.filter { it.isNotBlank() }
        }
        val references = (inheritedReferences + ownIds).distinct()
        return ownIds to references
    }

    private fun forwardableAttachments(message: MessageDetail): List<Attachment> =
        message.attachments.filter { it.isBlobId && it.id.isNotBlank() }

    private fun withReplyPrefix(subject: String, prefix: String): String {
        return if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"
    }

    private fun withForwardPrefix(subject: String, prefix: String): String {
        return if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"
    }

    private data class RecipientSplit(val to: List<String>, val cc: List<String>)

    private fun buildReplyAllRecipients(message: MessageDetail, currentUserEmail: String): RecipientSplit {
        val self = currentUserEmail.trim().lowercase()
        val seen = mutableSetOf<String>()
        val to = mutableListOf<String>()
        val cc = mutableListOf<String>()

        fun addIfNeeded(target: MutableList<String>, address: EmailAddress) {
            val normalized = address.email.trim().lowercase()
            if (normalized.isBlank() || normalized == self || !seen.add(normalized)) return
            target += address.email.trim()
        }

        addIfNeeded(to, message.from)
        message.to.forEach { address ->
            if (to.isEmpty()) addIfNeeded(to, address) else addIfNeeded(cc, address)
        }
        message.cc.orEmpty().forEach { address ->
            if (to.isEmpty()) addIfNeeded(to, address) else addIfNeeded(cc, address)
        }
        if (to.isEmpty() && cc.isNotEmpty()) {
            to += cc.removeAt(0)
        }
        return RecipientSplit(to = to, cc = cc)
    }

    private fun quotedBody(message: MessageDetail, text: ComposePrefillText): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val header = String.format(
            Locale.getDefault(),
            text.quotedHeaderFormat,
            formatter.format(message.date),
            message.from.name ?: message.from.email
        )
        val quoted = messagePlainBody(message)
            .lines()
            .joinToString("\n") { line -> "> $line" }
            .trim()
        return "\n\n$header\n$quoted"
    }

    private fun forwardedBody(message: MessageDetail, text: ComposePrefillText): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val plainBody = messagePlainBody(message)
        return buildString {
            append("\n\n")
            append(text.forwardedHeader)
            append("\n")
            append(text.fromLabel).append(" ")
            append(message.from.name ?: message.from.email)
            append(" <")
            append(message.from.email)
            append(">\n")
            append(text.dateLabel).append(" ")
            append(formatter.format(message.date))
            append("\n")
            append(text.subjectLabel).append(" ")
            append(message.subject)
            append("\n")
            append(text.toLabel).append(" ")
            append(message.to.joinToString(", ") { it.email })
            append("\n")
            val cc = message.cc.orEmpty().map { it.email }.filter { it.isNotBlank() }
            if (cc.isNotEmpty()) {
                append(text.ccLabel).append(" ")
                append(cc.joinToString(", "))
                append("\n")
            }
            append("\n")
            append(plainBody)
        }
    }

    private fun stripHtml(html: String?): String {
        if (html.isNullOrBlank()) return ""
        return html
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }
}

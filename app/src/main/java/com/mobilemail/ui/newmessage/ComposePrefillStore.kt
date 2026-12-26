package com.mobilemail.ui.newmessage

import android.content.Context
import com.mobilemail.R
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageDetail
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ComposePrefill(
    val to: String = "",
    val subject: String = "",
    val body: String = ""
)

data class ComposePrefillText(
    val replyPrefix: String,
    val forwardPrefix: String,
    val forwardedHeader: String,
    val fromLabel: String,
    val dateLabel: String,
    val subjectLabel: String,
    val toLabel: String,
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
    quotedHeaderFormat = context.getString(R.string.compose_prefill_quoted_header)
)

enum class ReplyAction {
    REPLY,
    REPLY_ALL,
    FORWARD
}

object ComposePrefillStore {
    private val drafts = ConcurrentHashMap<String, ComposePrefill>()

    /** Детерминированный ключ локального черновика для ответа/пересылки на письмо. */
    fun draftKey(action: ReplyAction, messageId: String): String = when (action) {
        ReplyAction.REPLY -> "reply:$messageId"
        ReplyAction.REPLY_ALL -> "reply_all:$messageId"
        ReplyAction.FORWARD -> "forward:$messageId"
    }

    fun draftKeyForToken(token: String?): String =
        if (token.isNullOrBlank() || token == "-") DEFAULT_COMPOSE_DRAFT_KEY else token

    fun createReplyDraft(
        message: MessageDetail,
        currentUserEmail: String,
        action: ReplyAction,
        text: ComposePrefillText
    ): String {
        val token = draftKey(action, message.id)
        drafts[token] = when (action) {
            ReplyAction.REPLY -> ComposePrefill(
                to = message.from.email,
                subject = withReplyPrefix(message.subject, text.replyPrefix),
                body = quotedBody(message, text)
            )
            ReplyAction.REPLY_ALL -> ComposePrefill(
                to = buildReplyAllRecipients(message, currentUserEmail).joinToString(", "),
                subject = withReplyPrefix(message.subject, text.replyPrefix),
                body = quotedBody(message, text)
            )
            ReplyAction.FORWARD -> ComposePrefill(
                to = "",
                subject = withForwardPrefix(message.subject, text.forwardPrefix),
                body = forwardedBody(message, text)
            )
        }
        return token
    }

    fun consume(token: String?): ComposePrefill? {
        if (token.isNullOrBlank() || token == "-") return null
        return drafts.remove(token)
    }

    private fun withReplyPrefix(subject: String, prefix: String): String {
        return if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"
    }

    private fun withForwardPrefix(subject: String, prefix: String): String {
        return if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject"
    }

    private fun buildReplyAllRecipients(message: MessageDetail, currentUserEmail: String): List<String> {
        val normalizedCurrentUser = currentUserEmail.trim().lowercase()
        return buildList {
            addIfNeeded(message.from, normalizedCurrentUser)
            message.to.forEach { addIfNeeded(it, normalizedCurrentUser) }
            message.cc.orEmpty().forEach { addIfNeeded(it, normalizedCurrentUser) }
        }.distinct()
    }

    private fun MutableList<String>.addIfNeeded(address: EmailAddress, currentUserEmail: String) {
        val normalized = address.email.trim().lowercase()
        if (normalized.isNotBlank() && normalized != currentUserEmail && normalized !in this) {
            add(address.email)
        }
    }

    private fun quotedBody(message: MessageDetail, text: ComposePrefillText): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val header = String.format(
            Locale.getDefault(),
            text.quotedHeaderFormat,
            formatter.format(message.date),
            message.from.name ?: message.from.email
        )
        val plainBody = message.body.text?.takeIf { it.isNotBlank() }
            ?: stripHtml(message.body.html)
        val quoted = plainBody
            .lines()
            .joinToString("\n") { line -> "> $line" }
            .trim()
        return "\n\n$header\n$quoted"
    }

    private fun forwardedBody(message: MessageDetail, text: ComposePrefillText): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        val plainBody = message.body.text?.takeIf { it.isNotBlank() }
            ?: stripHtml(message.body.html)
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
            append("\n\n")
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

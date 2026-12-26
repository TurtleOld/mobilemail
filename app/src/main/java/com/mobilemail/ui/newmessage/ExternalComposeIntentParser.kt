package com.mobilemail.ui.newmessage

import android.content.Intent
import android.net.Uri
import android.os.Build
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ExternalComposeDraft(
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
    val attachmentUris: List<Uri> = emptyList()
)

object ExternalComposeIntentParser {
    private val ADDRESS_SPLIT_REGEX = Regex("[,;]")

    fun parseIntent(intent: Intent?, ownPackageName: String? = null): ExternalComposeDraft? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> {
                val dataString = intent.dataString ?: return null
                if (!dataString.startsWith("mailto:", ignoreCase = true)) return null
                parseMailtoUri(dataString)
            }
            Intent.ACTION_SEND -> parseSendIntent(intent, multiple = false, ownPackageName = ownPackageName)
            Intent.ACTION_SEND_MULTIPLE -> parseSendIntent(intent, multiple = true, ownPackageName = ownPackageName)
            else -> null
        }
    }

    internal fun parseMailtoUri(rawUri: String): ExternalComposeDraft? {
        if (!rawUri.startsWith("mailto:", ignoreCase = true)) return null
        val withoutScheme = rawUri.substring("mailto:".length)
        val questionIndex = withoutScheme.indexOf('?')
        val recipientPart = if (questionIndex >= 0) withoutScheme.substring(0, questionIndex) else withoutScheme
        val queryPart = if (questionIndex >= 0) withoutScheme.substring(questionIndex + 1) else ""

        val toList = splitAddresses(decodeComponent(recipientPart)).toMutableList()
        val ccList = mutableListOf<String>()
        val bccList = mutableListOf<String>()
        var subject = ""
        var body = ""

        if (queryPart.isNotBlank()) {
            queryPart.split('&').forEach { pair ->
                val eqIndex = pair.indexOf('=')
                if (eqIndex <= 0) return@forEach
                val key = decodeComponent(pair.substring(0, eqIndex)).lowercase()
                val value = decodeComponent(pair.substring(eqIndex + 1))
                when (key) {
                    "to" -> toList += splitAddresses(value)
                    "cc" -> ccList += splitAddresses(value)
                    "bcc" -> bccList += splitAddresses(value)
                    "subject" -> subject = value
                    "body" -> body = value
                }
            }
        }

        return ExternalComposeDraft(
            to = toList.distinct(),
            cc = ccList.distinct(),
            bcc = bccList.distinct(),
            subject = subject,
            body = body
        )
    }

    private fun parseSendIntent(
        intent: Intent,
        multiple: Boolean,
        ownPackageName: String? = null
    ): ExternalComposeDraft {
        val to = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)
            ?.flatMap { splitAddresses(it) }
            .orEmpty()
        val cc = intent.getStringArrayExtra(Intent.EXTRA_CC)
            ?.flatMap { splitAddresses(it) }
            .orEmpty()
        val bcc = intent.getStringArrayExtra(Intent.EXTRA_BCC)
            ?.flatMap { splitAddresses(it) }
            .orEmpty()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        val rawAttachments = if (multiple) {
            getParcelableUriList(intent, Intent.EXTRA_STREAM)
        } else {
            listOfNotNull(getParcelableUri(intent, Intent.EXTRA_STREAM))
        }
        val safeAttachments = rawAttachments.filter { isSafeAttachmentUri(it, ownPackageName) }
        return ExternalComposeDraft(
            to = to.distinct(),
            cc = cc.distinct(),
            bcc = bcc.distinct(),
            subject = subject,
            body = body,
            attachmentUris = safeAttachments
        )
    }

    fun isSafeAttachmentUri(uri: Uri, ownPackageName: String? = null): Boolean {
        val scheme = uri.scheme
        val authority = uri.authority
        val isOwnFileProvider = !ownPackageName.isNullOrBlank() &&
            authority?.equals("$ownPackageName.fileprovider", ignoreCase = true) == true
        return scheme?.equals("content", ignoreCase = true) == true &&
            !authority.isNullOrBlank() &&
            !isOwnFileProvider
    }

    @Suppress("DEPRECATION")
    private fun getParcelableUri(intent: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }

    @Suppress("DEPRECATION")
    private fun getParcelableUriList(intent: Intent, key: String): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }

    private fun splitAddresses(raw: String): List<String> =
        raw.split(ADDRESS_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

    private fun decodeComponent(raw: String): String =
        runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
}

/**
 * Хранит входящий системный интент (mailto:, ACTION_SEND, ACTION_SEND_MULTIPLE)
 * до момента разблокировки приложения (инвариант #188: не обходит PIN).
 */
object ExternalComposeIntentStore {
    private val _pendingDraft = MutableStateFlow<ExternalComposeDraft?>(null)
    val pendingDraft: StateFlow<ExternalComposeDraft?> = _pendingDraft.asStateFlow()

    fun publish(draft: ExternalComposeDraft) {
        _pendingDraft.value = draft
    }

    fun publishFromIntent(intent: Intent?, ownPackageName: String? = null): Boolean {
        val parsed = ExternalComposeIntentParser.parseIntent(intent, ownPackageName) ?: return false
        publish(parsed)
        return true
    }

    fun consumeIfUnlocked(isPinLocked: Boolean): ExternalComposeDraft? {
        if (isPinLocked) return null
        val current = _pendingDraft.value ?: return null
        _pendingDraft.value = null
        return current
    }

    fun clear() {
        _pendingDraft.value = null
    }
}

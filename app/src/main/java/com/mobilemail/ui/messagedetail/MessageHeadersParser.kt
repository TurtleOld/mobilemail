package com.mobilemail.ui.messagedetail

import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class ListUnsubscribeInfo(
    val httpsUrl: String? = null,
    val mailtoUri: String? = null,
    val isOneClickPost: Boolean = false
) {
    val hasAction: Boolean
        get() = httpsUrl != null || mailtoUri != null
}

data class AuthVerificationSummary(
    val spf: String? = null,
    val dkim: String? = null,
    val dmarc: String? = null
) {
    val hasAny: Boolean
        get() = spf != null || dkim != null || dmarc != null
}

object MessageHeadersParser {
    private val BRACKET_ENTRY_REGEX = Regex("<([^>]+)>")
    private val SPF_RESULT_REGEX = Regex("""\bspf=([a-zA-Z]+)""", RegexOption.IGNORE_CASE)
    private val DKIM_RESULT_REGEX = Regex("""\bdkim=([a-zA-Z]+)""", RegexOption.IGNORE_CASE)
    private val DMARC_RESULT_REGEX = Regex("""\bdmarc=([a-zA-Z]+)""", RegexOption.IGNORE_CASE)
    private val RECEIVED_SPF_REGEX = Regex("""^\s*([a-zA-Z]+)\b""")

    private const val ONE_CLICK_MARKER = "list-unsubscribe=one-click"
    private const val CONNECT_TIMEOUT_SECONDS = 10L
    private const val READ_TIMEOUT_SECONDS = 15L

    fun parseListUnsubscribe(headers: Map<String, String>): ListUnsubscribeInfo? {
        val raw = headers.entryIgnoreCase("List-Unsubscribe")?.trim() ?: return null
        if (raw.isEmpty()) return null

        var httpsUrl: String? = null
        var mailtoUri: String? = null

        BRACKET_ENTRY_REGEX.findAll(raw).forEach { match ->
            val candidate = match.groupValues[1].trim()
            val scheme = runCatching { URI(candidate).scheme?.lowercase() }.getOrNull()
            when (scheme) {
                "https" -> if (httpsUrl == null && isValidHttpsUrl(candidate)) httpsUrl = candidate
                "mailto" -> if (mailtoUri == null) mailtoUri = candidate
            }
        }

        if (httpsUrl == null && mailtoUri == null) return null

        val postHeader = headers.entryIgnoreCase("List-Unsubscribe-Post").orEmpty()
        val isOneClick = httpsUrl != null &&
            postHeader.contains(ONE_CLICK_MARKER, ignoreCase = true)

        return ListUnsubscribeInfo(
            httpsUrl = httpsUrl,
            mailtoUri = mailtoUri,
            isOneClickPost = isOneClick
        )
    }

    fun parseAuthResults(headers: Map<String, String>): AuthVerificationSummary {
        val authResults = headers.entryIgnoreCase("Authentication-Results").orEmpty()
        val receivedSpf = headers.entryIgnoreCase("Received-SPF").orEmpty()
        val dkimSignature = headers.entryIgnoreCase("DKIM-Signature")

        val spf = SPF_RESULT_REGEX.find(authResults)?.groupValues?.get(1)?.lowercase()
            ?: RECEIVED_SPF_REGEX.find(receivedSpf)?.groupValues?.get(1)?.lowercase()
        val dkim = DKIM_RESULT_REGEX.find(authResults)?.groupValues?.get(1)?.lowercase()
            ?: if (!dkimSignature.isNullOrBlank()) "present" else null
        val dmarc = DMARC_RESULT_REGEX.find(authResults)?.groupValues?.get(1)?.lowercase()

        return AuthVerificationSummary(
            spf = spf,
            dkim = dkim,
            dmarc = dmarc
        )
    }

    fun isValidHttpsUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.equals("https", ignoreCase = true) == true &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null
    }

    private fun Map<String, String>.entryIgnoreCase(name: String): String? =
        entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    suspend fun performOneClickUnsubscribe(
        httpsUrl: String,
        client: OkHttpClient = defaultClient
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (!isValidHttpsUrl(httpsUrl)) {
            return@withContext Result.failure(IllegalArgumentException("Only https URLs without userinfo are allowed"))
        }
        val noRedirectClient = if (client.followRedirects || client.followSslRedirects) {
            client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        } else {
            client
        }
        val body = "List-Unsubscribe=One-Click"
            .toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val request = Request.Builder()
            .url(httpsUrl)
            .post(body)
            .build()
        runCatching {
            noRedirectClient.newCall(request).execute().use { response ->
                val code = response.code
                if (code in 200..299) {
                    code
                } else {
                    error("Unsubscribe request rejected with HTTP $code")
                }
            }
        }
    }
}

package com.mobilemail.notifications

import android.content.Context
import com.mobilemail.BuildConfig
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.oauth.OAuthHttpClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class NtfyEnvelope(
    val id: String,
    val event: String,
    val topic: String,
    val title: String?,
    val message: String?
)

private data class NtfyClientDependencies(
    val baseUrl: String,
    val httpClient: OkHttpClient,
    val cursorStore: NtfyCursorStore,
    val resolveSession: suspend (String) -> SavedSession,
    val resolveAccessToken: suspend (SavedSession) -> String,
    val isSessionActive: suspend (String) -> Boolean
)

class NtfyClient private constructor(
    private val dependencies: NtfyClientDependencies
) {
    constructor(context: Context) : this(defaultDependencies(context))

    internal constructor(
        baseUrl: String,
        httpClient: OkHttpClient,
        cursorStore: NtfyCursorStore,
        resolveSession: suspend (String) -> SavedSession,
        resolveAccessToken: suspend (SavedSession) -> String,
        isSessionActive: suspend (String) -> Boolean
    ) : this(
        NtfyClientDependencies(
            baseUrl = baseUrl,
            httpClient = httpClient,
            cursorStore = cursorStore,
            resolveSession = resolveSession,
            resolveAccessToken = resolveAccessToken,
            isSessionActive = isSessionActive
        )
    )

    suspend fun fetchPendingMessages(topic: String): List<NtfyEnvelope> = withContext(Dispatchers.IO) {
        if (dependencies.baseUrl.isBlank()) {
            return@withContext emptyList()
        }
        val since = dependencies.cursorStore.get(topic) ?: INITIAL_SINCE
        val session = dependencies.resolveSession(topic)
        val pollUrl = buildUrl(topic, since)
        validatePollTarget(pollUrl, session.server)
        val accessToken = dependencies.resolveAccessToken(session)
        val request = Request.Builder()
            .url(pollUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        val httpClient = dependencies.httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("ntfy fetch failed: ${response.code}")
            }

            val body = response.body.string()
            NtfyEnvelopeParser.parse(body)
        }
    }

    /**
     * Прямой опрос пользовательского ntfy-сервера с отдельным push-токеном
     * (никогда не отправляет основной OAuth access token почтового сервера).
     */
    suspend fun fetchDirectNtfyMessages(
        ntfyServerUrl: String,
        topic: String,
        pushToken: String?
    ): List<NtfyEnvelope> = withContext(Dispatchers.IO) {
        val baseUrl = ntfyServerUrl.trim().trimEnd('/')
        if (baseUrl.isEmpty() || topic.isBlank()) {
            return@withContext emptyList()
        }
        val validatedBase = OAuthOriginValidator.requireHttpsOrigin(baseUrl, "ntfyServerUrl")
        val since = dependencies.cursorStore.get(topic) ?: INITIAL_SINCE
        val encodedTopic = encodeQueryComponent(topic)
        val encodedSince = encodeQueryComponent(since)
        val pollUrl = "${validatedBase.scheme}://${validatedBase.host}" +
            (if (validatedBase.port != okhttp3.HttpUrl.defaultPort(validatedBase.scheme)) ":${validatedBase.port}" else "") +
            "${validatedBase.encodedPath.trimEnd('/')}/$encodedTopic/json?poll=1&since=$encodedSince"
        OAuthOriginValidator.requireSameOriginHttps(pollUrl, validatedBase, "ntfyPollUrl")

        val requestBuilder = Request.Builder()
            .url(pollUrl)
            .get()
        if (!pushToken.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer ${pushToken.trim()}")
        }

        val httpClient = dependencies.httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                error("Direct ntfy fetch failed: ${response.code}")
            }
            val body = response.body.string()
            NtfyEnvelopeParser.parse(body)
        }
    }

    private fun validatePollTarget(pollUrl: String, serverUrl: String) {
        val expectedOrigin = OAuthOriginValidator.requireHttpsOrigin(serverUrl, "session.server")
        OAuthOriginValidator.requireSameOriginHttps(pollUrl, expectedOrigin, "MOBILE_PUSH_PROXY_URL")
    }

    suspend fun acknowledge(topic: String, messageId: String) {
        if (!isSessionActive(topic)) return
        dependencies.cursorStore.save(topic, messageId)
    }

    /**
     * Сохраняет курсор `since` для прямого высокоэнтропийного ntfy-топика
     * (не привязанного к шаблону `NTFY_TOPIC_PATTERN`).
     */
    fun acknowledgeDirect(topic: String, messageId: String) {
        if (topic.isBlank() || messageId.isBlank()) return
        dependencies.cursorStore.save(topic, messageId)
    }

    suspend fun isSessionActive(topic: String): Boolean {
        return dependencies.isSessionActive(topic)
    }

    private fun buildUrl(topic: String, since: String): String {
        val baseUrl = dependencies.baseUrl.trimEnd('/')
        if (baseUrl.isBlank()) {
            error("MOBILE_PUSH_PROXY_URL is not configured")
        }
        val encodedTopic = encodeQueryComponent(topic)
        val encodedSince = encodeQueryComponent(since)
        return "$baseUrl/api/mobile/ntfy/poll?topic=$encodedTopic&since=$encodedSince"
    }

    companion object {
        private const val INITIAL_SINCE = "all"

        private fun defaultDependencies(context: Context): NtfyClientDependencies {
            val appContext = context.applicationContext
            val preferencesManager = PreferencesManager(appContext)
            val tokenStore = TokenStore(appContext)
            return NtfyClientDependencies(
                baseUrl = BuildConfig.MOBILE_PUSH_PROXY_URL,
                httpClient = OAuthHttpClientFactory.sharedClient,
                cursorStore = NtfyCursorStore(SharedPreferencesNtfyCursorPreferences.forContext(appContext)),
                resolveSession = { topic ->
                    val accountId = NtfyTopicPattern.accountIdFromTopic(topic)
                        ?: error("Cannot resolve accountId from push topic")
                    val session = preferencesManager.getSavedSession()
                        ?: error("No saved account for push topic")
                    if (session.accountId != accountId) {
                        error("No saved account for push topic")
                    }
                    session
                },
                resolveAccessToken = { session ->
                    MailClientFactory.create(
                        application = appContext,
                        server = session.server,
                        email = session.email,
                        accountId = session.accountId
                    ).getValidAccessToken()
                },
                isSessionActive = { topic ->
                    val accountId = NtfyTopicPattern.accountIdFromTopic(topic)
                    val session = preferencesManager.getSavedSession()
                    if (accountId == null || session == null || session.accountId != accountId) {
                        false
                    } else {
                        tokenStore.getTokens(session.server, session.email)?.canRestoreSession() == true
                    }
                }
            )
        }

        private fun encodeQueryComponent(value: String): String {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        }
    }
}

internal object NtfyEnvelopeParser {
    fun parse(body: String): List<NtfyEnvelope> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()

        return when {
            trimmed.startsWith("[") -> runCatching { parseArray(JSONArray(trimmed)) }.getOrElse { parseJsonLines(body) }
            isJsonLines(trimmed) -> parseJsonLines(body)
            trimmed.startsWith("{") -> runCatching { parseObjectBody(JSONObject(trimmed)) }
                .getOrElse { parseJsonLines(body) }
                .ifEmpty { parseJsonLines(body) }
            else -> parseJsonLines(body)
        }.filter { it.event == "message" }
    }

    private fun isJsonLines(trimmed: String): Boolean {
        val firstLine = trimmed.lineSequence().firstOrNull()?.trim().orEmpty()
        return trimmed.contains('\n') && firstLine.startsWith("{") && firstLine != "{"
    }

    private fun parseObjectBody(json: JSONObject): List<NtfyEnvelope> {
        val events = json.optJSONArray("events") ?: return parseEnvelope(json)?.let(::listOf).orEmpty()
        return parseArray(events)
    }

    private fun parseArray(array: JSONArray): List<NtfyEnvelope> {
        return buildList {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                parseEnvelope(json)?.let(::add)
            }
        }
    }

    private fun parseJsonLines(body: String): List<NtfyEnvelope> {
        return body
            .lineSequence()
            .mapNotNull { line ->
                if (line.isBlank()) null else runCatching { JSONObject(line) }.getOrNull()
            }
            .mapNotNull { parseEnvelope(it) }
            .toList()
    }

    private fun parseEnvelope(json: JSONObject): NtfyEnvelope? {
        return NtfyEnvelope(
            id = json.optString("id").trim(),
            event = json.optString("event").trim(),
            topic = json.optString("topic").trim(),
            title = json.optString("title").trim().takeIf { it.isNotEmpty() },
            message = json.optString("message").trim().takeIf { it.isNotEmpty() }
        ).takeIf { it.id.isNotBlank() && it.event.isNotBlank() }
    }

}

internal object NtfyTopicPattern {
    private val topicPattern = BuildConfig.NTFY_TOPIC_PATTERN.ifBlank { "homemail-user-{accountId}" }
    private val supportedMarkers = listOf("{accountId}", "{user}")

    fun forAccount(accountId: String): String {
        val marker = topicMarker() ?: return topicPattern
        return topicPattern.replace(marker, accountId)
    }

    fun accountIdFromTopic(topic: String): String? {
        val marker = topicMarker() ?: return null
        val markerIndex = topicPattern.indexOf(marker)
        if (markerIndex < 0) return null

        val prefix = topicPattern.substring(0, markerIndex)
        val suffix = topicPattern.substring(markerIndex + marker.length)
        if (!topic.startsWith(prefix) || !topic.endsWith(suffix)) {
            return null
        }

        return topic.removePrefix(prefix).removeSuffix(suffix).takeIf { it.isNotBlank() }
    }

    private fun topicMarker(): String? {
        return supportedMarkers.firstOrNull { topicPattern.contains(it) }
    }
}

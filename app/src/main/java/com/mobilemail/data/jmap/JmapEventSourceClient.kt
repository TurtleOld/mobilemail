package com.mobilemail.data.jmap

import android.util.Log
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.util.LogRedactor
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/**
 * Представляет событие JMAP `StateChange` (RFC 8620 Section 7.1 / 7.3).
 */
data class JmapStateChange(
    val changed: Map<String, Map<String, String>>
) {
    fun hasChangesForAccount(
        accountId: String,
        types: Set<String> = DEFAULT_MONITORED_TYPES
    ): Boolean {
        val accountChanges = changed[accountId] ?: return false
        return accountChanges.keys.any { it in types }
    }

    companion object {
        val DEFAULT_MONITORED_TYPES: Set<String> = setOf("Mailbox", "Email", "Thread")
    }
}

sealed interface JmapSseEvent {
    data class StateChange(val change: JmapStateChange) : JmapSseEvent
    data class Ping(val intervalSeconds: Int?) : JmapSseEvent
    data class Other(val eventType: String, val data: String) : JmapSseEvent
}

object JmapEventSourceParser {
    private const val TYPE_STATE_CHANGE = "StateChange"
    private const val EVENT_STATE = "state"
    private const val EVENT_PING = "ping"

    fun parseEvent(eventType: String?, rawData: String): JmapSseEvent? {
        val trimmedData = rawData.trim()
        if (trimmedData.isEmpty()) return null
        val normalizedEvent = eventType?.trim().orEmpty()
        return if (normalizedEvent.equals(EVENT_PING, ignoreCase = true)) {
            val interval = runCatching { JSONObject(trimmedData).optInt("interval", -1) }
                .getOrNull()
                ?.takeIf { it > 0 }
            JmapSseEvent.Ping(interval)
        } else {
            val stateChange = parseStateChangeJson(trimmedData)
            when {
                stateChange != null -> JmapSseEvent.StateChange(stateChange)
                normalizedEvent.equals(EVENT_STATE, ignoreCase = true) -> null
                else -> JmapSseEvent.Other(normalizedEvent, trimmedData)
            }
        }
    }

    fun parseStateChangeJson(jsonString: String): JmapStateChange? {
        val json = runCatching { JSONObject(jsonString) }.getOrNull() ?: return null
        if (json.optString("@type") != TYPE_STATE_CHANGE) return null
        val changedJson = json.optJSONObject("changed") ?: return null
        val changed = buildMap<String, Map<String, String>> {
            val accountKeys = changedJson.keys()
            while (accountKeys.hasNext()) {
                val accountId = accountKeys.next()
                val typeStatesJson = changedJson.optJSONObject(accountId) ?: continue
                val typeStates = buildMap<String, String> {
                    val typeKeys = typeStatesJson.keys()
                    while (typeKeys.hasNext()) {
                        val typeName = typeKeys.next()
                        val stateValue = typeStatesJson.optString(typeName, "").trim()
                        if (stateValue.isNotEmpty()) {
                            put(typeName, stateValue)
                        }
                    }
                }
                if (typeStates.isNotEmpty()) {
                    put(accountId, typeStates)
                }
            }
        }
        return if (changed.isNotEmpty()) JmapStateChange(changed) else null
    }

    fun buildEventSourceUrl(
        templateUrl: String,
        trustedOrigin: HttpUrl,
        types: String = "Mailbox,Email,Thread",
        closeAfter: String = "no",
        pingSeconds: Int = DEFAULT_PING_SECONDS
    ): String {
        val encodedTypes = URLEncoder.encode(types, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%2C", ",")
        val encodedCloseAfter = URLEncoder.encode(closeAfter, StandardCharsets.UTF_8.name())
        val resolved = templateUrl.trim()
            .replace("{types}", encodedTypes)
            .replace("{closeafter}", encodedCloseAfter)
            .replace("{ping}", pingSeconds.coerceAtLeast(0).toString())
        return OAuthOriginValidator.requireSameOriginHttps(resolved, trustedOrigin, "eventSourceUrl")
    }

    const val DEFAULT_PING_SECONDS = 60
}

class EventSourceBackoffPolicy(
    private val initialDelayMillis: Long = DEFAULT_INITIAL_DELAY_MILLIS,
    private val maxDelayMillis: Long = DEFAULT_MAX_DELAY_MILLIS,
    private val multiplier: Double = DEFAULT_MULTIPLIER,
    private val jitterRatio: Double = DEFAULT_JITTER_RATIO,
    private val randomDouble: () -> Double = { Random.nextDouble() }
) {
    private var attempt = 0

    fun nextDelayMillis(): Long {
        val exponential = (initialDelayMillis * Math.pow(multiplier, attempt.toDouble()))
            .toLong()
            .coerceAtMost(maxDelayMillis)
        attempt = (attempt + 1).coerceAtMost(MAX_EXPONENT)
        if (jitterRatio <= 0.0) return exponential
        val spread = (exponential * jitterRatio).toLong()
        val offset = ((randomDouble() * 2.0 - 1.0) * spread).toLong()
        return (exponential + offset).coerceIn(0L, maxDelayMillis)
    }

    fun reset() {
        attempt = 0
    }

    companion object {
        const val DEFAULT_INITIAL_DELAY_MILLIS = 2_000L
        const val DEFAULT_MAX_DELAY_MILLIS = 5 * 60 * 1_000L
        const val DEFAULT_MULTIPLIER = 2.0
        const val DEFAULT_JITTER_RATIO = 0.2
        private const val MAX_EXPONENT = 20
    }
}

sealed interface EventSourceConnectionOutcome {
    data object CompletedCleanly : EventSourceConnectionOutcome
    data object TerminalAuthFailure : EventSourceConnectionOutcome
    data class TransientFailure(val error: Throwable, val receivedValidData: Boolean) : EventSourceConnectionOutcome
}

/**
 * Клиент нативного JMAP EventSource (SSE, RFC 8620 Section 7.3).
 *
 * Гарантии безопасности:
 * - Проверяет доверенный origin через [OAuthOriginValidator.requireSameOriginHttps] (#186).
 * - Отключает редиректы (`followRedirects(false)`, `followSslRedirects(false)`).
 * - Отключает автоповтор OkHttp (`retryOnConnectionFailure(false)`), сохраняя безопасность ротации токенов (#194).
 * - Переиспользует авторизованный [OkHttpClient] с token mutex.
 */
class JmapEventSourceClient(
    private val backoffPolicy: EventSourceBackoffPolicy = EventSourceBackoffPolicy(),
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val pingSeconds: Int = JmapEventSourceParser.DEFAULT_PING_SECONDS,
    private val onConnectionEvent: ((String) -> Unit)? = null
) {
    suspend fun listen(
        eventSourceUrl: String?,
        trustedOrigin: HttpUrl,
        authorizedHttpClient: OkHttpClient,
        onStateChange: suspend (JmapStateChange) -> Unit
    ) {
        val resolvedUrl = resolveTrustedEventSourceUrl(eventSourceUrl, trustedOrigin) ?: return
        val sseClient = authorizedHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        while (currentCoroutineContext().isActive) {
            val outcome = openStreamOnce(
                url = resolvedUrl,
                sseClient = sseClient,
                onStateChange = onStateChange
            )
            if (!shouldReconnectAfter(outcome)) {
                return
            }
        }
    }

    private fun resolveTrustedEventSourceUrl(
        eventSourceUrl: String?,
        trustedOrigin: HttpUrl
    ): String? {
        if (eventSourceUrl.isNullOrBlank()) {
            Log.d(TAG, "eventSourceUrl is not provided by server; skipping SSE")
            return null
        }
        return try {
            JmapEventSourceParser.buildEventSourceUrl(
                templateUrl = eventSourceUrl,
                trustedOrigin = trustedOrigin,
                pingSeconds = pingSeconds
            )
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Refusing untrusted eventSourceUrl: ${LogRedactor.redact(error.message)}")
            null
        }
    }

    private suspend fun shouldReconnectAfter(outcome: EventSourceConnectionOutcome): Boolean {
        return when (outcome) {
            EventSourceConnectionOutcome.TerminalAuthFailure -> {
                Log.w(TAG, "Stopping JMAP EventSource due to terminal auth failure")
                false
            }
            EventSourceConnectionOutcome.CompletedCleanly -> {
                backoffPolicy.reset()
                if (!currentCoroutineContext().isActive) return false
                delayFn(backoffPolicy.nextDelayMillis())
                true
            }
            is EventSourceConnectionOutcome.TransientFailure -> {
                if (outcome.receivedValidData) {
                    backoffPolicy.reset()
                }
                if (!currentCoroutineContext().isActive) return false
                val waitMillis = backoffPolicy.nextDelayMillis()
                Log.d(TAG, "JMAP EventSource disconnected; reconnecting in ${waitMillis}ms")
                delayFn(waitMillis)
                true
            }
        }
    }

    internal suspend fun openStreamOnce(
        url: String,
        sseClient: OkHttpClient,
        onStateChange: suspend (JmapStateChange) -> Unit
    ): EventSourceConnectionOutcome {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        var receivedValidData = false
        val response = try {
            executeCancellable(sseClient, request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OAuthTokenExpiredException) {
            return EventSourceConnectionOutcome.TerminalAuthFailure
        } catch (e: Exception) {
            return EventSourceConnectionOutcome.TransientFailure(e, receivedValidData = false)
        }

        return response.use { res ->
            if (res.code == HTTP_UNAUTHORIZED || res.code == HTTP_FORBIDDEN) {
                return@use EventSourceConnectionOutcome.TerminalAuthFailure
            }
            if (!res.isSuccessful) {
                return@use EventSourceConnectionOutcome.TransientFailure(
                    IOException("EventSource HTTP ${res.code}"),
                    receivedValidData = false
                )
            }
            onConnectionEvent?.invoke("connected")
            try {
                readSseStream(res, onStateChange) {
                    receivedValidData = true
                }
                EventSourceConnectionOutcome.CompletedCleanly
            } catch (e: CancellationException) {
                throw e
            } catch (e: OAuthTokenExpiredException) {
                EventSourceConnectionOutcome.TerminalAuthFailure
            } catch (e: Exception) {
                EventSourceConnectionOutcome.TransientFailure(e, receivedValidData = receivedValidData)
            }
        }
    }

    private suspend fun readSseStream(
        response: Response,
        onStateChange: suspend (JmapStateChange) -> Unit,
        onValidFrame: () -> Unit
    ) {
        val source = response.body.source()
        var currentEvent: String? = null
        val dataLines = mutableListOf<String>()

        suspend fun dispatchIfPresent() {
            if (dataLines.isEmpty()) {
                currentEvent = null
                return
            }
            val payload = dataLines.joinToString("\n")
            val eventType = currentEvent
            currentEvent = null
            dataLines.clear()
            when (val parsed = JmapEventSourceParser.parseEvent(eventType, payload)) {
                is JmapSseEvent.StateChange -> {
                    onValidFrame()
                    onStateChange(parsed.change)
                }
                is JmapSseEvent.Ping -> {
                    onValidFrame()
                    onConnectionEvent?.invoke("ping")
                }
                is JmapSseEvent.Other, null -> Unit
            }
        }

        withContext(Dispatchers.IO) {
            while (coroutineContext.isActive) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.isEmpty() -> dispatchIfPresent()
                    line.startsWith(":") -> Unit // SSE comment / keep-alive
                    line.startsWith("event:") -> {
                        currentEvent = line.removePrefix("event:").trim()
                    }
                    line.startsWith("data:") -> {
                        dataLines.add(line.removePrefix("data:").removePrefix(" "))
                    }
                    // Ignore id:, retry:, and unknown fields per SSE spec
                }
            }
            dispatchIfPresent()
        }
    }

    private suspend fun executeCancellable(client: OkHttpClient, request: Request): Response {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.success(response))
                    } else {
                        response.close()
                    }
                }
            })
        }
    }

    private companion object {
        const val TAG = "JmapEventSourceClient"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
    }
}

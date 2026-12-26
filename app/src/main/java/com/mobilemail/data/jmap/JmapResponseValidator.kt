package com.mobilemail.data.jmap

import com.mobilemail.util.LogRedactor
import org.json.JSONObject

internal object JmapResponseValidator {
    fun ensureNoMethodError(response: JSONObject): JSONObject {
        val methodResponses = response.optJSONArray("methodResponses") ?: return response
        for (index in 0 until methodResponses.length()) {
            val methodResponse = methodResponses.optJSONArray(index) ?: continue
            val methodName = methodResponse.optString(0)
            if (methodName == "error") {
                val errorPayload = methodResponse.optJSONObject(1)
                val type = errorPayload?.optString("type").orEmpty().ifBlank { "unknown" }
                val description =
                    errorPayload?.optString("description").orEmpty().ifBlank { "JMAP method error" }
                error("JMAP method error [$type]: $description")
            }
        }
        return response
    }

    /**
     * Извлекает причину ошибки из HTTP-ответа `application/problem+json` (RFC 7807 / RFC 8620 §3.6.1).
     */
    fun extractProblemDetail(contentType: String?, body: String): String? {
        val isProblemJson = contentType?.contains("application/problem+json", ignoreCase = true) == true
        val trimmed = body.trim()
        if (!isProblemJson || !trimmed.startsWith("{")) return null
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val type = json.optNonBlank("type")
        val title = json.optNonBlank("title")
        val detail = json.optNonBlank("detail")
        val message = detail ?: title
        val raw = when {
            type != null && message != null -> "[$type] $message"
            message != null -> message
            type != null -> "[$type]"
            else -> null
        }
        return raw?.let { LogRedactor.redact(it) }
    }

    /**
     * Извлекает причину отказа из объекта `notCreated` / `notUpdated` / `notDestroyed` (RFC 8620 §5.3).
     */
    fun extractSetErrorReason(errorObj: JSONObject?): String? {
        if (errorObj == null) return null
        val type = errorObj.optNonBlank("type")
        val description = errorObj.optNonBlank("description")
        return when {
            type != null && description != null -> "[$type] $description"
            description != null -> description
            type != null -> "[$type]"
            else -> null
        }
    }

    private fun JSONObject.optNonBlank(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").trim().takeIf { it.isNotEmpty() && it != "null" }
    }
}

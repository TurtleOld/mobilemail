package com.mobilemail.util

object LogRedactor {
    private val bearerOrBasicAuthRegex = Regex(
        pattern = "(?i)(\\b(?:Bearer|Basic)\\s+)([^\\s,;]+)"
    )
    private val urlRegex = Regex(
        pattern = "(?i)\\b(?:https?|mailto|content|file|mobilemail)://[^\\s\"'<>),;\\]}]+|\\bmailto:[^\\s\"'<>),;\\]}]+"
    )
    private val responseSnippetRegex = Regex(
        pattern = "(?is)(\\b(?:body|response|response[_-]?body|snippet|payload|ответ)\\s*[:=]\\s*)(.+)$"
    )
    private val sensitiveQuotedKeyValueRegex = Regex(
        pattern = "(?i)([\"']?\\b(?:access[_-]?token|refresh[_-]?token|id[_-]?token|" +
            "device[_-]?code|user[_-]?code|auth[_-]?code|authorization[_-]?code|" +
            "code[_-]?verifier|code[_-]?challenge|verification[_-]?code|otp|pin|nonce|state|" +
            "client[_-]?secret|api[_-]?key|apikey|secret|password|passwd|pwd|passphrase|pass|" +
            "authorization|cookie|set[_-]?cookie|fcm[_-]?token|token|code|" +
            "message[_-]?id|messageId|email[_-]?id|emailId|draft[_-]?id|draftId)" +
            "\\b[\"']?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*')"
    )
    private val sensitiveKeyValueRegex = Regex(
        pattern = "(?i)([\"']?\\b(?:access[_-]?token|refresh[_-]?token|id[_-]?token|" +
            "device[_-]?code|user[_-]?code|auth[_-]?code|authorization[_-]?code|" +
            "code[_-]?verifier|code[_-]?challenge|verification[_-]?code|otp|pin|nonce|state|" +
            "client[_-]?secret|api[_-]?key|apikey|secret|password|passwd|pwd|passphrase|pass|" +
            "authorization|cookie|set[_-]?cookie|fcm[_-]?token|token|code|" +
            "message[_-]?id|messageId|email[_-]?id|emailId|draft[_-]?id|draftId)" +
            "\\b[\"']?\\s*[:=]\\s*)(?!(?:Bearer|Basic)\\s)([^\"'\\s,&}\\]]+)"
    )
    private val emailRegex = Regex(
        pattern = "\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b",
        option = RegexOption.IGNORE_CASE
    )

    fun redact(value: String?): String {
        val raw = value ?: return ""
        if (raw.isBlank()) return raw

        return raw
            .replace(bearerOrBasicAuthRegex) { match ->
                match.groupValues[1] + "[REDACTED]"
            }
            .replace(urlRegex, "[URL_REDACTED]")
            .replace(responseSnippetRegex) { match ->
                match.groupValues[1] + "[REDACTED]"
            }
            .replace(sensitiveQuotedKeyValueRegex) { match ->
                val quote = match.groupValues[2].first()
                "${match.groupValues[1]}${quote}[REDACTED]${quote}"
            }
            .replace(sensitiveKeyValueRegex) { match ->
                match.groupValues[1] + "[REDACTED]"
            }
            .replace(emailRegex, "[EMAIL_REDACTED]")
    }
}

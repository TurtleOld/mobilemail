package com.mobilemail.ui.newmessage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mobilemail.util.isValidEmail

/** Разбирает строку получателей, введённую через запятую, точку с запятой или перенос строки. */
internal fun parseRecipients(raw: String): List<String> =
    raw.split(',', ';', '\n')
        .map { it.trim() }
        .filter { it.isNotBlank() }

internal fun appendRecipient(raw: String, email: String): String {
    val recipients = parseRecipients(raw)
    val trimmed = email.trim()
    if (trimmed.isBlank() || recipients.any { it.equals(trimmed, ignoreCase = true) }) {
        return recipients.joinToString(", ")
    }
    return (recipients + trimmed).joinToString(", ")
}

internal fun removeRecipient(raw: String, email: String): String =
    parseRecipients(raw)
        .filterNot { it.equals(email.trim(), ignoreCase = true) }
        .joinToString(", ")

internal fun invalidRecipients(raw: String): List<String> =
    parseRecipients(raw).filterNot { it.isValidEmail() }

/** Локальное состояние поля получателей: текст, который ещё не превращён в чип. */
internal class RecipientFieldController {
    var input by mutableStateOf("")
    var error by mutableStateOf<String?>(null)

    /** Превращает введённый адрес в чип; возвращает текст ошибки, если адрес некорректен. */
    fun commit(value: String, onValueChange: (String) -> Unit): String? {
        val raw = input.trim()
        if (raw.isEmpty()) return null
        val tokens = parseRecipients(raw)
        val invalid = tokens.firstOrNull { !it.isValidEmail() }
        if (invalid != null) {
            error = "Некорректный адрес: $invalid"
            return error
        }
        var updated = value
        tokens.forEach { token ->
            updated = appendRecipient(updated, token)
        }
        if (updated != value) onValueChange(updated)
        input = ""
        error = null
        return null
    }
}

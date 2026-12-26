package com.mobilemail.ui.common
import android.util.Log
import com.mobilemail.data.jmap.OAuthTokenExpiredException
import com.mobilemail.data.oauth.OAuthTransientRefreshException
import com.mobilemail.data.repository.MessageContentUnavailableOfflineException
import com.mobilemail.util.LogRedactor
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

object ErrorMapper {

    fun mapException(exception: Throwable): AppError {
        // OAuthTokenExpiredException уже прошёл классификацию в
        // OAuthRefreshFailureClassifier (transient vs. terminal) в момент
        // обновления токена — здесь не нужно заново угадывать причину по
        // тексту сообщения через rootCause/regex.
        if (exception is OAuthTokenExpiredException) {
            return AppError.AuthError(
                errorMessage = exception.message ?: "Сессия истекла. Требуется повторный вход.",
                errorCause = exception
            )
        }

        if (exception is OAuthTransientRefreshException) {
            return AppError.NetworkError(
                errorMessage = exception.message ?: "Временная ошибка обновления токена.",
                errorCause = exception,
                isConnectionError = true
            )
        }

        if (exception is MessageContentUnavailableOfflineException) {
            return AppError.NetworkError(
                errorMessage = exception.message
                    ?: "Содержимое письма недоступно без подключения к сети",
                errorCause = exception
            )
        }

        val root = rootCause(exception)
        val rootMessage = (root.message ?: root.javaClass.simpleName).orEmpty()
        val fullMessage = (exception.message ?: exception.javaClass.simpleName).orEmpty()

        val messageForUi = chooseBestMessage(rootMessage, fullMessage)
        val rootMessageForLog = LogRedactor.redact(rootMessage)
        val fullMessageForLog = LogRedactor.redact(fullMessage)
        val messageForLog = LogRedactor.redact(messageForUi)

        Log.e("ErrorMapper", "Mapping exception to AppError:")
        Log.e("ErrorMapper", "  Root cause: ${root.javaClass.simpleName}: $rootMessageForLog")
        Log.e("ErrorMapper", "  Full exception: ${exception.javaClass.simpleName}: $fullMessageForLog")
        Log.e("ErrorMapper", "  Selected message for UI: $messageForLog")

        return when (root) {
            is SocketTimeoutException -> AppError.NetworkError(
                errorMessage = if (messageForUi.isBlank()) "Превышено время ожидания" else messageForUi,
                errorCause = exception,
                isTimeout = true
            )
            is UnknownHostException -> AppError.NetworkError(
                errorMessage = "Сервер не найден. Проверьте адрес сервера и подключение к интернету.",
                errorCause = exception,
                isConnectionError = true
            )
            is ConnectException -> AppError.NetworkError(
                errorMessage = "Не удалось подключиться к серверу. Проверьте адрес/порт и доступность сервера.",
                errorCause = exception,
                isConnectionError = true
            )
            is UnknownServiceException -> mapUnknownServiceException(rootMessage, messageForUi, exception)
            is SSLHandshakeException, is SSLPeerUnverifiedException -> AppError.NetworkError(
                errorMessage = "Ошибка проверки сертификата сервера: ${shorten(rootMessage)}",
                errorCause = exception,
                isConnectionError = true
            )
            is IOException -> mapIOException(rootMessage, messageForUi, exception)
            else -> mapGenericException(rootMessage, fullMessage, messageForUi, exception)
        }
    }

    private fun mapUnknownServiceException(
        rootMessage: String,
        messageForUi: String,
        exception: Throwable
    ): AppError {
        return if (rootMessage.contains("CLEARTEXT", ignoreCase = true) ||
            rootMessage.contains("cleartext", ignoreCase = true)
        ) {
            AppError.NetworkError(
                errorMessage = "Незашифрованное соединение запрещено. Используйте HTTPS или настройте политику сетевой безопасности.",
                errorCause = exception,
                isConnectionError = true
            )
        } else {
            AppError.NetworkError(
                errorMessage = if (messageForUi.isBlank()) "Ошибка сетевого сервиса" else messageForUi,
                errorCause = exception,
                isConnectionError = true
            )
        }
    }

    private fun mapIOException(
        rootMessage: String,
        messageForUi: String,
        exception: Throwable
    ): AppError {
        val m = rootMessage.lowercase()
        return when {
            m.contains("timeout") -> AppError.NetworkError(
                errorMessage = "Превышено время ожидания подключения к серверу.",
                errorCause = exception,
                isTimeout = true
            )
            m.contains("refused") || m.contains("connection refused") -> AppError.NetworkError(
                errorMessage = "Сервер отказал в соединении. Проверьте порт, файрвол и прокси.",
                errorCause = exception,
                isConnectionError = true
            )
            m.contains("reset") || m.contains("connection reset") -> AppError.NetworkError(
                errorMessage = "Соединение сброшено сервером.",
                errorCause = exception,
                isConnectionError = true
            )
            else -> AppError.NetworkError(
                errorMessage = if (messageForUi.isBlank()) "Сетевая ошибка: ${shorten(rootMessage)}" else messageForUi,
                errorCause = exception,
                isConnectionError = true
            )
        }
    }

    private fun mapGenericException(
        rootMessage: String,
        fullMessage: String,
        messageForUi: String,
        exception: Throwable
    ): AppError {
        val combined = (rootMessage + " " + fullMessage).lowercase()
        val statusCode = extractStatusCode(combined)
        return mapByStatusCodeOrContent(statusCode, combined, messageForUi, exception)
    }

    private fun mapByStatusCodeOrContent(
        statusCode: Int?,
        combined: String,
        messageForUi: String,
        exception: Throwable
    ): AppError {
        return when {
            statusCode == 401 || statusCode == 403 -> AppError.AuthError(
                errorMessage = if (messageForUi.isBlank()) "Ошибка авторизации ($statusCode)" else messageForUi,
                errorCause = exception
            )
            statusCode == 404 -> AppError.ServerError(
                errorMessage = if (messageForUi.isBlank()) "Сервер не найден. Проверьте адрес сервера." else messageForUi,
                errorCause = exception,
                statusCode = 404
            )
            statusCode != null && statusCode in 500..599 -> AppError.ServerError(
                errorMessage = if (messageForUi.isBlank()) "Ошибка сервера ($statusCode)" else messageForUi,
                errorCause = exception,
                statusCode = statusCode
            )
            combined.contains("parse") || combined.contains("json") -> AppError.ParseError(
                errorMessage = if (messageForUi.isBlank()) "Ошибка обработки данных." else messageForUi,
                errorCause = exception
            )
            combined.contains("timeout") -> AppError.NetworkError(
                errorMessage = if (messageForUi.isBlank()) "Превышено время ожидания" else messageForUi,
                errorCause = exception,
                isTimeout = true
            )
            combined.contains("connect") -> AppError.NetworkError(
                errorMessage = if (messageForUi.isBlank()) "Ошибка соединения" else messageForUi,
                errorCause = exception,
                isConnectionError = true
            )
            else -> AppError.UnknownError(
                errorMessage = if (messageForUi.isBlank()) shorten(rootMessage(exception)) else messageForUi,
                errorCause = exception
            )
        }
    }

    private fun rootCause(t: Throwable): Throwable {
        var cur = t
        // Ограничим глубину на всякий случай
        repeat(12) {
            val next = cur.cause ?: return cur
            if (next === cur) return cur
            cur = next
        }
        return cur
    }

    private fun rootMessage(t: Throwable): String {
        val root = rootCause(t)
        return (root.message ?: root.javaClass.simpleName).orEmpty()
    }

    private fun chooseBestMessage(rootMessage: String, outerMessage: String): String {
        val root = rootMessage.trim()
        val outer = outerMessage.trim()

        val rootLooksUseful = root.contains("cleartest", ignoreCase = true) ||
                root.contains("cleartext", ignoreCase = true) ||
                root.contains("ssl", ignoreCase = true) ||
                root.contains("cert", ignoreCase = true) ||
                root.contains("trust", ignoreCase = true) ||
                root.contains("handshake", ignoreCase = true) ||
                root.contains("unknownhost", ignoreCase = true) ||
                root.contains("refused", ignoreCase = true) ||
                root.contains("timeout", ignoreCase = true)

        return when {
            rootLooksUseful -> root
            outer.isNotBlank() -> outer
            else -> root
        }
    }

    private fun extractStatusCode(message: String): Int? {
        val regex = Regex("\\b(\\d{3})\\b")
        val code = regex.find(message)?.value?.toIntOrNull()
        return if (code != null && code in 100..599) code else null
    }

    private fun shorten(s: String, max: Int = 180): String {
        val t = s.trim()
        return if (t.length <= max) t else t.take(max) + "…"
    }
}

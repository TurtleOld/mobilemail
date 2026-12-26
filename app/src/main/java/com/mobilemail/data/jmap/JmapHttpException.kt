package com.mobilemail.data.jmap

/**
 * Ответ JMAP-сервера с HTTP-кодом ошибки.
 *
 * @param statusCode HTTP-код ответа, например 429 или 503.
 */
class JmapHttpException(
    val statusCode: Int,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

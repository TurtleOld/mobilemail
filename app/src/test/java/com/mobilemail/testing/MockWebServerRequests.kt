package com.mobilemail.testing

import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

fun MockWebServer.takeRequestOrFail(
    method: String? = null,
    pathPrefix: String? = null,
    timeoutSeconds: Long = 5
): RecordedRequest {
    val request = checkNotNull(takeRequest(timeoutSeconds, TimeUnit.SECONDS)) {
        "Ожидаемый HTTP-запрос не получен: ${method ?: "*"} ${pathPrefix ?: "*"}"
    }
    if (method != null) {
        assertEquals("Метод HTTP-запроса", method, request.method)
    }
    if (pathPrefix != null) {
        val path = request.path.orEmpty()
        assertTrue("Путь HTTP-запроса $path должен начинаться с $pathPrefix", path.startsWith(pathPrefix))
    }
    return request
}

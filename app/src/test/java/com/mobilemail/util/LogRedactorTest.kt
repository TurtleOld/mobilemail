package com.mobilemail.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {

    @Test
    fun `redact removes token style key value pairs`() {
        val source = """{"access_token":"access-123","refresh_token":"refresh-456","device_code":"device-789"}"""

        val redacted = LogRedactor.redact(source)

        assertFalse(redacted.contains("access-123"))
        assertFalse(redacted.contains("refresh-456"))
        assertFalse(redacted.contains("device-789"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `redact removes bearer tokens and email addresses`() {
        val source = "Authorization: Bearer secret-token for user@example.com"

        val redacted = LogRedactor.redact(source)

        assertFalse(redacted.contains("secret-token"))
        assertFalse(redacted.contains("user@example.com"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("[EMAIL_REDACTED]"))
    }

    @Test
    fun `redact removes urls basic auth codes passwords and response snippets`() {
        val url = "https://mail.example.com/jmap/download/secret?token=abc"
        val auth = "Basic dXNlcjpwYXNz"
        val userCode = "ABCD-EFGH"
        val password = "super-secret-password"
        val pin = "123456"
        val responseSnippet = """{"error":"invalid_grant","email":"victim@example.com"}"""

        val redactedUrl = LogRedactor.redact("Failed to open $url")
        val redactedAuth = LogRedactor.redact("Authorization: $auth")
        val redactedSecrets = LogRedactor.redact("user_code=$userCode password=$password pin=$pin")
        val redactedResponse = LogRedactor.redact("Server failed, response=$responseSnippet")

        assertFalse(redactedUrl.contains(url))
        assertTrue(redactedUrl.contains("[URL_REDACTED]"))

        assertFalse(redactedAuth.contains("dXNlcjpwYXNz"))
        assertTrue(redactedAuth.contains("Basic [REDACTED]"))

        assertFalse(redactedSecrets.contains(userCode))
        assertFalse(redactedSecrets.contains(password))
        assertFalse(redactedSecrets.contains(pin))

        assertFalse(redactedResponse.contains("invalid_grant"))
        assertFalse(redactedResponse.contains("victim@example.com"))
        assertTrue(redactedResponse.contains("response=[REDACTED]"))
    }

    @Test
    fun `redact removes multiline response bodies and quoted passwords with spaces`() {
        val multilineBody = "Request failed\nbody={\n  \"error\": \"secret_error\",\n  \"detail\": \"private line\"\n}"
        val quotedPassword = """password="correct horse battery staple" client_secret='my space secret'"""

        val redactedBody = LogRedactor.redact(multilineBody)
        val redactedSecrets = LogRedactor.redact(quotedPassword)

        assertFalse(redactedBody.contains("secret_error"))
        assertFalse(redactedBody.contains("private line"))
        assertTrue(redactedBody.contains("body=[REDACTED]"))

        assertFalse(redactedSecrets.contains("correct horse battery staple"))
        assertFalse(redactedSecrets.contains("horse"))
        assertFalse(redactedSecrets.contains("my space secret"))
        assertTrue(redactedSecrets.contains("""password="[REDACTED]""""))
        assertTrue(redactedSecrets.contains("client_secret='[REDACTED]'"))
    }
}

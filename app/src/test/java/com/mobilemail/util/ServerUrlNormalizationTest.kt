package com.mobilemail.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerUrlNormalizationTest {

    @Test
    fun `adds https scheme when server has no scheme`() {
        assertEquals("https://mail.example.com", "mail.example.com".normalizeServerUrl())
    }

    @Test
    fun `trims whitespace and trailing slashes`() {
        assertEquals(
            "https://mail.example.com",
            "  https://mail.example.com///  ".normalizeServerUrl()
        )
    }

    @Test
    fun `normalizes host without scheme surrounded by spaces and slash`() {
        assertEquals("https://mail.example.com", " mail.example.com/ ".normalizeServerUrl())
    }

    @Test
    fun `keeps explicit http scheme for local test servers`() {
        assertEquals("http://localhost:8080", " http://localhost:8080/ ".normalizeServerUrl())
    }

    @Test
    fun `blank input stays blank`() {
        assertEquals("", "   ".normalizeServerUrl())
    }

    @Test
    fun `normalizeUrl delegates to server url normalization`() {
        assertEquals(
            "https://mail.example.com",
            "mail.example.com/".normalizeUrl()
        )
    }
}

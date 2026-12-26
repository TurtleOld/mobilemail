package com.mobilemail.data.oauth

import com.mobilemail.data.jmap.OAuthTokenExpiredException
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class OAuthRefreshFailureClassifierTest {

    @Test
    fun `classifies socket timeout as transient`() {
        val outcome = OAuthRefreshFailureClassifier.classify(SocketTimeoutException("timeout"))
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies 400 invalid_grant as terminal`() {
        val error = OAuthException("invalid_grant", statusCode = 400, errorBody = """{"error":"invalid_grant"}""")
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.TerminalAuthFailure)
    }

    @Test
    fun `classifies 403 unauthorized_client as terminal`() {
        val error = OAuthException(
            "unauthorized_client",
            statusCode = 403,
            errorBody = """{"error":"unauthorized_client"}"""
        )
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.TerminalAuthFailure)
    }

    @Test
    fun `classifies 401 invalid_client as terminal`() {
        val error = OAuthException(
            "invalid_client",
            statusCode = 401,
            errorBody = """{"error":"invalid_client"}"""
        )
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.TerminalAuthFailure)
    }

    @Test
    fun `classifies bare 401 without oauth error body as transient`() {
        val error = OAuthException("unauthorized", statusCode = 401)
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies proxy 403 html error as transient`() {
        val error = OAuthException(
            "Forbidden",
            statusCode = 403,
            errorBody = "<html><body>403 Forbidden by proxy</body></html>"
        )
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies proxy 400 without oauth error code as transient`() {
        val error = OAuthException("Bad Request", statusCode = 400, errorBody = "Bad Request")
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies 400 temporarily_unavailable as transient`() {
        val error = OAuthException(
            "temporarily_unavailable",
            statusCode = 400,
            errorBody = """{"error":"temporarily_unavailable"}"""
        )
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies OAuthTokenExpiredException as terminal`() {
        val outcome = OAuthRefreshFailureClassifier.classify(OAuthTokenExpiredException("expired"))
        assertTrue(outcome is OAuthRefreshFailure.TerminalAuthFailure)
    }

    @Test
    fun `classifies 429 rate limit as transient`() {
        val error = OAuthException("rate limited", statusCode = 429)
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies 408 request timeout as transient`() {
        val error = OAuthException("request timeout", statusCode = 408)
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies 5xx as transient`() {
        val error = OAuthException("server error", statusCode = 503)
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }

    @Test
    fun `classifies oauth exception without status code as transient`() {
        val error = OAuthException("parse error", statusCode = null)
        val outcome = OAuthRefreshFailureClassifier.classify(error)
        assertTrue(outcome is OAuthRefreshFailure.Transient)
    }
}

package com.mobilemail.data.sync

import androidx.work.ListenableWorker
import com.mobilemail.data.oauth.StoredToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class TokenRefreshWorkerTest {

    @Test
    fun `shouldRefresh returns true when token expires inside refresh window`() {
        val now = 1_000L
        val stored = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = now + TimeUnit.MINUTES.toMillis(TokenRefreshWorkPolicy.REFRESH_WINDOW_MINUTES),
            refreshToken = "refresh"
        )

        assertTrue(TokenRefreshWorker.shouldRefresh(stored, now))
    }

    @Test
    fun `shouldRefresh returns false when token expires outside refresh window`() {
        val now = 1_000L
        val stored = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = now + TimeUnit.MINUTES.toMillis(TokenRefreshWorkPolicy.REFRESH_WINDOW_MINUTES) + 1L,
            refreshToken = "refresh"
        )

        assertFalse(TokenRefreshWorker.shouldRefresh(stored, now))
    }

    @Test
    fun `shouldRefresh returns true for expired token with refresh token`() {
        val now = 1_000L
        val stored = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = now - 1,
            refreshToken = "refresh"
        )

        assertTrue(TokenRefreshWorker.shouldRefresh(stored, now))
    }

    @Test
    fun `shouldRefresh returns true when expires_in is absent and refresh token is present`() {
        val now = 1_000L
        val stored = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = null,
            refreshToken = "refresh"
        )

        assertTrue(TokenRefreshWorker.shouldRefresh(stored, now))
    }

    @Test
    fun `shouldRefresh returns false without refresh token`() {
        val now = 1_000L

        assertFalse(
            TokenRefreshWorker.shouldRefresh(
                StoredToken("access", "Bearer", expiresAt = now + 1, refreshToken = null),
                now
            )
        )
        assertFalse(
            TokenRefreshWorker.shouldRefresh(
                StoredToken("access", "Bearer", expiresAt = null, refreshToken = "  "),
                now
            )
        )
    }

    @Test
    fun `stored token expiry accounts for clock skew`() {
        val now = 100_000L
        val expiringSoon = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = now + StoredToken.DEFAULT_CLOCK_SKEW_MILLIS - 1L,
            refreshToken = "refresh"
        )
        val stillValid = StoredToken(
            accessToken = "access",
            tokenType = "Bearer",
            expiresAt = now + StoredToken.DEFAULT_CLOCK_SKEW_MILLIS + 1L,
            refreshToken = "refresh"
        )

        assertTrue(expiringSoon.isExpired(nowMillis = now))
        assertFalse(expiringSoon.isValid(nowMillis = now))
        assertFalse(stillValid.isExpired(nowMillis = now))
        assertTrue(stillValid.isValid(nowMillis = now))
    }

    @Test
    fun `isAmbiguousRefreshFailure distinguishes lost response from connect failure`() {
        assertTrue(TokenRefreshWorker.isAmbiguousRefreshFailure(java.net.SocketTimeoutException("read timed out")))
        assertTrue(TokenRefreshWorker.isAmbiguousRefreshFailure(java.io.EOFException("eof")))
        assertFalse(TokenRefreshWorker.isAmbiguousRefreshFailure(java.net.ConnectException("refused")))
        assertFalse(TokenRefreshWorker.isAmbiguousRefreshFailure(java.net.UnknownHostException("dns")))
    }

    @Test
    fun `resolveResult retries when at least one refresh fails`() {
        val result = TokenRefreshWorker.resolveResult(
            TokenRefreshSummary(refreshedCount = 1, failedCount = 1, skippedCount = 0)
        )

        assertEquals(ListenableWorker.Result.retry(), result)
    }

    @Test
    fun `resolveResult succeeds when refreshes or skips without failures`() {
        val result = TokenRefreshWorker.resolveResult(
            TokenRefreshSummary(refreshedCount = 1, failedCount = 0, skippedCount = 1)
        )

        assertEquals(ListenableWorker.Result.success(), result)
    }
}

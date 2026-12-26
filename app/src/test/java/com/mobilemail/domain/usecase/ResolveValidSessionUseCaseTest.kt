package com.mobilemail.domain.usecase

import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.preferences.SavedSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResolveValidSessionUseCaseTest {
    private val useCase = ResolveValidSessionUseCase()

    @Test
    fun `returns session when it has usable token`() {
        val session = session("user@example.com")

        val result = useCase(session) { true }

        assertEquals(session, result)
    }

    @Test
    fun `returns null when session has no usable token`() {
        val session = session("user@example.com")

        val result = useCase(session) { false }

        assertNull(result)
    }

    @Test
    fun `returns session when access token expired but refresh token is valid`() {
        val session = session("user@example.com")
        val tokens = mapOf(
            session to StoredToken(
                accessToken = "expired-access",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() - 60_000,
                refreshToken = "valid-refresh"
            )
        )

        val result = useCase(session) { candidate ->
            tokens[candidate]?.canRestoreSession() == true
        }

        assertEquals(session, result)
    }

    @Test
    fun `returns null when access token expired and refresh token is missing`() {
        val session = session("user@example.com")
        val tokens = mapOf(
            session to StoredToken(
                accessToken = "expired-access",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() - 60_000,
                refreshToken = null
            )
        )

        val result = useCase(session) { candidate ->
            tokens[candidate]?.canRestoreSession() == true
        }

        assertNull(result)
    }

    @Test
    fun `returns null when access token expired and refresh token is blank`() {
        val session = session("user@example.com")
        val tokens = mapOf(
            session to StoredToken(
                accessToken = "expired-access",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() - 60_000,
                refreshToken = "   "
            )
        )

        val result = useCase(session) { candidate ->
            tokens[candidate]?.canRestoreSession() == true
        }

        assertNull(result)
    }

    @Test
    fun `returns null when there is no saved session`() {
        val result = useCase(null) { true }

        assertNull(result)
    }

    private fun session(email: String): SavedSession {
        return SavedSession(
            server = "https://mail.example.com",
            email = email,
            accountId = email.substringBefore("@")
        )
    }
}

package com.mobilemail.data.oauth

import com.mobilemail.data.security.InMemorySecureKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenStoreTest {

    private val store = InMemorySecureKeyValueStore()
    private val tokenStore = TokenStore(store)
    private val server = "https://mail.example.com"
    private val email = "user@example.com"

    @Test
    fun `saveTokens round trips server email and token fields`() {
        val before = System.currentTimeMillis()

        tokenStore.saveTokens(
            server + "/",
            email,
            TokenResponse(accessToken = "access-1", tokenType = "Bearer", expiresIn = 3600, refreshToken = "refresh-1")
        )

        val tokens = tokenStore.getTokens(server, email)
        assertNotNull(tokens)
        assertEquals("access-1", tokens?.accessToken)
        assertEquals("Bearer", tokens?.tokenType)
        assertEquals("refresh-1", tokens?.refreshToken)
        assertTrue(tokens!!.expiresAt!! >= before + 3_600_000L)
        assertTrue(tokenStore.hasValidTokens(server, email))
    }

    @Test
    fun `expired token is not valid`() {
        tokenStore.saveTokens(
            server,
            email,
            TokenResponse(accessToken = "access-1", tokenType = "Bearer", expiresIn = 0, refreshToken = null)
        )

        assertFalse(tokenStore.hasValidTokens(server, email))
    }

    @Test
    fun `legacy key without scheme is still readable for normalized server`() {
        store.putString("access_token_mail.example.com_$email", "legacy-access")

        val tokens = tokenStore.getTokens(server, email)

        assertEquals("legacy-access", tokens?.accessToken)
    }

    @Test
    fun `unknown refresh outcome is marked only for matching refresh token`() {
        tokenStore.saveTokens(server, email, TokenResponse("access-1", "Bearer", 3600, "refresh-1"))

        assertFalse(tokenStore.markRefreshOutcomeUnknown(server, email, "other-refresh"))
        assertFalse(tokenStore.getTokens(server, email)?.refreshOutcomeUnknown == true)
        assertTrue(tokenStore.markRefreshOutcomeUnknown(server, email, "refresh-1"))
        assertTrue(tokenStore.getTokens(server, email)?.refreshOutcomeUnknown == true)
        assertTrue(tokenStore.clearRefreshOutcomeUnknown(server, email, "refresh-1"))
        assertFalse(tokenStore.getTokens(server, email)?.refreshOutcomeUnknown == true)
    }

    @Test
    fun `clearTokensIfRefreshTokenMatches keeps tokens on mismatch and removes them on match`() {
        tokenStore.saveTokens(server, email, TokenResponse("access-1", "Bearer", 3600, "refresh-1"))

        assertFalse(tokenStore.clearTokensIfRefreshTokenMatches(server, email, "refresh-2"))
        assertEquals("access-1", tokenStore.getTokens(server, email)?.accessToken)

        assertTrue(tokenStore.clearTokensIfRefreshTokenMatches(server, email, "refresh-1"))
        assertNull(tokenStore.getTokens(server, email))
    }

    @Test
    fun `clearTokens removes every key variant`() {
        store.putString("access_token_mail.example.com_$email", "legacy-access")
        store.putString("refresh_token_mail.example.com_$email", "legacy-refresh")

        tokenStore.clearTokens(server, email)

        assertNull(tokenStore.getTokens(server, email))
        assertFalse(store.contains("access_token_mail.example.com_$email"))
        assertFalse(store.contains("refresh_token_mail.example.com_$email"))
    }

    @Test
    fun `clearAllTokens empties the secure store`() {
        tokenStore.saveTokens(server, email, TokenResponse("access-1", "Bearer", 3600, "refresh-1"))

        assertTrue(tokenStore.clearAllTokens())
        assertNull(tokenStore.getTokens(server, email))
    }
}

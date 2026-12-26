package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.oauth.TokenStore

interface TokenStoreAccess {
    fun getTokens(server: String, email: String): StoredToken?
    fun saveTokens(server: String, email: String, tokenResponse: TokenResponse)
    fun clearTokens(server: String, email: String)
    fun clearTokensIfRefreshTokenMatches(
        server: String,
        email: String,
        rejectedRefreshToken: String
    ): Boolean {
        val current = getTokens(server, email) ?: return false
        if (current.refreshToken != rejectedRefreshToken) return false
        clearTokens(server, email)
        return true
    }
    fun markRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean = true

    fun clearRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean = true
}

class AndroidTokenStoreAccess(
    private val tokenStore: TokenStore
) : TokenStoreAccess {
    override fun getTokens(server: String, email: String): StoredToken? {
        return tokenStore.getTokens(server, email)
    }

    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
        tokenStore.saveTokens(server, email, tokenResponse)
    }

    override fun clearTokens(server: String, email: String) {
        tokenStore.clearTokens(server, email)
    }

    override fun clearTokensIfRefreshTokenMatches(
        server: String,
        email: String,
        rejectedRefreshToken: String
    ): Boolean {
        return tokenStore.clearTokensIfRefreshTokenMatches(server, email, rejectedRefreshToken)
    }

    override fun markRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean {
        return tokenStore.markRefreshOutcomeUnknown(server, email, refreshToken)
    }

    override fun clearRefreshOutcomeUnknown(
        server: String,
        email: String,
        refreshToken: String
    ): Boolean {
        return tokenStore.clearRefreshOutcomeUnknown(server, email, refreshToken)
    }
}

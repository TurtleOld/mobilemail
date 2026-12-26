package com.mobilemail.data.jmap

import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class JmapOAuthClientCacheTest {

    private val metadata = OAuthServerMetadata(
        issuer = "https://mail.example.com",
        deviceAuthorizationEndpoint = "https://mail.example.com/oauth/device",
        tokenEndpoint = "https://mail.example.com/oauth/token",
        authorizationEndpoint = null,
        registrationEndpoint = null,
        introspectionEndpoint = null,
        revocationEndpoint = null,
        grantTypesSupported = emptyList(),
        responseTypesSupported = null,
        scopesSupported = null
    )

    private val tokenStore = object : TokenStoreAccess {
        override fun getTokens(server: String, email: String): StoredToken? = null
        override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = Unit
        override fun clearTokens(server: String, email: String) = Unit
    }

    @After
    fun tearDown() {
        JmapOAuthClient.clearCache()
    }

    @Test
    fun `cache key is built from normalized server url`() {
        val first = JmapOAuthClient.getOrCreate(
            serverUrl = "mail.example.com/",
            email = "user@example.com",
            accountId = "acc-1",
            tokenStore = tokenStore,
            metadata = metadata,
            clientId = "client"
        )
        val second = JmapOAuthClient.getOrCreate(
            serverUrl = " https://mail.example.com ",
            email = "user@example.com",
            accountId = "acc-1",
            tokenStore = tokenStore,
            metadata = metadata,
            clientId = "client"
        )

        assertSame(first, second)
    }

    @Test
    fun `evict removes temporary login client from cache`() {
        val temporary = JmapOAuthClient.getOrCreate(
            serverUrl = "mail.example.com/",
            email = "mail.example.com",
            accountId = "mail.example.com",
            tokenStore = tokenStore,
            metadata = metadata,
            clientId = "client"
        )

        JmapOAuthClient.evict("https://mail.example.com", "mail.example.com")

        val fresh = JmapOAuthClient.getOrCreate(
            serverUrl = "https://mail.example.com",
            email = "mail.example.com",
            accountId = "acc-1",
            tokenStore = tokenStore,
            metadata = metadata,
            clientId = "client"
        )
        assertNotSame(temporary, fresh)
    }
}

package com.mobilemail.data.jmap

import android.content.Context
import com.mobilemail.BuildConfig
import com.mobilemail.data.oauth.OAuthDiscovery
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.util.normalizeServerUrl

object MailClientFactory {
    suspend fun create(
        application: Context,
        server: String,
        email: String,
        accountId: String
    ): JmapOAuthClient {
        val normalizedServer = server.normalizeServerUrl()
        val tokenStore = TokenStore(application)
        tokenStore.getTokens(normalizedServer, email)
            ?: throw OAuthTokenExpiredException("Сессия истекла. Выполните вход заново.")

        val preferencesManager = PreferencesManager(application)
        val metadata = preferencesManager.getOAuthMetadata(normalizedServer) ?: run {
            val httpClient = OAuthDiscovery.createClient()
            val discovery = OAuthDiscovery(httpClient)
            val discovered = discovery.discover(normalizedServer)
            preferencesManager.saveOAuthMetadata(normalizedServer, discovered)
            discovered
        }

        return JmapOAuthClient.getOrCreate(
            serverUrl = normalizedServer,
            email = email,
            accountId = accountId,
            tokenStore = tokenStore,
            metadata = metadata,
            clientId = BuildConfig.OAUTH_CLIENT_ID,
            onMetadataInvalidated = { failedTokenEndpoint ->
                preferencesManager.clearOAuthMetadata(normalizedServer, failedTokenEndpoint)
            }
        )
    }
}

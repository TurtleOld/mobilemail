package com.mobilemail.ui.login

import android.app.Application
import com.mobilemail.BuildConfig
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Account
import com.mobilemail.testing.TestTls
import com.mobilemail.ui.navigation.AppRoutes
import com.mobilemail.util.normalizeServerUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.mobilemail.testing.takeRequestOrFail

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        JmapOAuthClient.clearCache()
    }

    @After
    fun tearDown() {
        JmapOAuthClient.clearCache()
        Dispatchers.resetMain()
    }

    @Test
    fun `auto login refreshes expired access token through real jmap client and saves refreshed tokens`() {
        val server = TestTls.httpsServer()
        val trustedClient = TestTls.trustedClient()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "new_access",
                  "token_type": "Bearer",
                  "expires_in": 3600,
                  "refresh_token": "new_refresh"
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(sessionResponse(server))
        )
        server.start()
        try {
            val normalizedServer = server.url("/").toString().normalizeServerUrl()
            val tokenStore = FakeTokenStore(
                mutableMapOf(
                    "$normalizedServer|user@example.com" to StoredToken(
                        accessToken = "expired-access",
                        tokenType = "Bearer",
                        expiresAt = System.currentTimeMillis() - 60_000,
                        refreshToken = "valid-refresh"
                    )
                )
            )
            val sessionStore = FakeLoginSessionStore(
                savedSession = SavedSession(
                    server.url("/").toString(),
                    "user@example.com",
                    "acc-1"
                ),
                metadata = metadata(server)
            )

            val viewModel = LoginViewModel(
                application = Application(),
                autoLoginEnabled = true,
                sessionStore = sessionStore,
                tokenStore = tokenStore,
                accountLoader = realAccountLoader(trustedClient)
            )

            runBlocking {
                withTimeout(5_000) {
                    viewModel.uiState.first { it.account != null || it.error != null }
                }
            }

            assertNull(viewModel.uiState.value.error)
            assertEquals("user@example.com", viewModel.uiState.value.account?.email)
            assertEquals("acc-1", viewModel.uiState.value.loggedInSession?.accountId)
            assertEquals(normalizedServer, viewModel.uiState.value.loggedInSession?.server)
            assertFalse(viewModel.uiState.value.isLoading)

            val refreshed = tokenStore.tokens["$normalizedServer|user@example.com"]
            assertEquals("new_access", refreshed?.accessToken)
            assertEquals("new_refresh", refreshed?.refreshToken)

            val requestPaths = (0 until server.requestCount).map { server.takeRequestOrFail().path }
            assertTrue(requestPaths.contains("/token"))
            assertTrue(requestPaths.contains("/.well-known/jmap"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `auto login does not start without refresh token for expired access token`() {
        val server = MockWebServer()
        server.start()
        try {
            val normalizedServer = server.url("/").toString().normalizeServerUrl()
            val tokenStore = FakeTokenStore(
                mutableMapOf(
                    "$normalizedServer|user@example.com" to StoredToken(
                        accessToken = "expired-access",
                        tokenType = "Bearer",
                        expiresAt = System.currentTimeMillis() - 60_000,
                        refreshToken = null
                    )
                )
            )
            val sessionStore = FakeLoginSessionStore(
                savedSession = SavedSession(normalizedServer, "user@example.com", "acc-1"),
                metadata = metadata(server)
            )

            val viewModel = LoginViewModel(
                application = Application(),
                autoLoginEnabled = true,
                sessionStore = sessionStore,
                tokenStore = tokenStore
            )

            assertEquals(0, server.requestCount)
            assertEquals(normalizedServer, viewModel.uiState.value.server)
            assertNull(viewModel.uiState.value.account)
            assertFalse(viewModel.uiState.value.isLoading)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `oauth completion saves normalized tokens session and navigation route`() = runBlocking {
        val tokenStore = FakeTokenStore()
        val sessionStore = FakeLoginSessionStore()
        var loggedOutCallbackAccount: Account? = null
        var preparedBeforeSessionSave: Boolean? = null
        var tokensSavedWhenPrepared: Boolean? = null
        val viewModel = LoginViewModel(
            application = Application(),
            autoLoginEnabled = false,
            sessionStore = sessionStore,
            tokenStore = tokenStore,
            accountLoader = LoginAccountLoader { _, _, _, _, _ ->
                Result.Success(Account(id = "acc-1", email = "user@example.com", displayName = "User"))
            },
            beforeSaveSession = {
                preparedBeforeSessionSave = sessionStore.lastSavedSession == null
                tokensSavedWhenPrepared = tokenStore.tokens.isNotEmpty()
                true
            }
        )

        viewModel.handleOAuthTokenSuccess(
            server = "  mail.example.com/  ",
            metadata = metadata(),
            tokenResponse = TokenResponse(
                accessToken = "access",
                tokenType = "Bearer",
                expiresIn = 3600,
                refreshToken = "refresh"
            ),
            onSuccess = { loggedOutCallbackAccount = it }
        )

        val expectedSession = SavedSession(
            server = "https://mail.example.com",
            email = "user@example.com",
            accountId = "acc-1"
        )
        assertEquals(true, preparedBeforeSessionSave)
        assertEquals(false, tokensSavedWhenPrepared)
        assertEquals(expectedSession, sessionStore.lastSavedSession)
        assertEquals(expectedSession, viewModel.uiState.value.loggedInSession)
        assertEquals(expectedSession.accountId, loggedOutCallbackAccount?.id)
        assertEquals(
            setOf("https://mail.example.com|user@example.com"),
            tokenStore.tokens.keys
        )
        assertEquals(
            "messages/https%3A%2F%2Fmail.example.com/user%40example.com/acc-1",
            AppRoutes.messages(expectedSession)
        )
    }

    @Test
    fun `oauth completion does not save session or expose login when clearing old pin fails`() = runBlocking {
        val tokenStore = FakeTokenStore()
        val sessionStore = FakeLoginSessionStore()
        var callbackAccount: Account? = null
        val viewModel = LoginViewModel(
            application = Application(),
            autoLoginEnabled = false,
            sessionStore = sessionStore,
            tokenStore = tokenStore,
            accountLoader = LoginAccountLoader { _, _, _, _, _ ->
                Result.Success(Account(id = "acc-1", email = "user@example.com", displayName = "User"))
            },
            beforeSaveSession = { false }
        )

        viewModel.handleOAuthTokenSuccess(
            server = "mail.example.com",
            metadata = metadata(),
            tokenResponse = TokenResponse(
                accessToken = "access",
                tokenType = "Bearer",
                expiresIn = 3600,
                refreshToken = "refresh"
            ),
            onSuccess = { callbackAccount = it }
        )

        assertNull(sessionStore.lastSavedSession)
        assertNull(viewModel.uiState.value.loggedInSession)
        assertNull(callbackAccount)
        assertTrue(tokenStore.tokens.isEmpty())
        assertTrue(viewModel.uiState.value.error != null)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `updateServer stores normalized server url`() {
        val sessionStore = FakeLoginSessionStore()

        val viewModel = LoginViewModel(
            application = Application(),
            autoLoginEnabled = false,
            sessionStore = sessionStore,
            tokenStore = FakeTokenStore(),
            accountLoader = LoginAccountLoader { _, _, _, _, _ ->
                error("auto login must not run")
            }
        )

        viewModel.updateServer("  mail.example.com/  ")

        assertEquals(listOf("https://mail.example.com"), sessionStore.savedServerUrls)
    }

    private fun realAccountLoader(client: OkHttpClient): LoginAccountLoader =
        LoginAccountLoader { serverUrl, email, accountId, tokens, metadata ->
            val jmapClient = JmapOAuthClient(
                baseUrl = serverUrl,
                email = email,
                accountId = accountId,
                tokenStoreAccess = tokens,
                metadata = metadata,
                clientId = BuildConfig.OAUTH_CLIENT_ID,
                baseHttpClient = client
            )
            MailRepository(jmapClient).getAccount()
        }

    private fun metadata(server: MockWebServer? = null): OAuthServerMetadata {
        val issuer = server?.url("/")?.toString()?.normalizeServerUrl() ?: "https://mail.example.com"
        return OAuthServerMetadata(
            issuer = issuer,
            deviceAuthorizationEndpoint = server?.url("/device")?.toString()
                ?: "https://mail.example.com/oauth/device",
            tokenEndpoint = server?.url("/token")?.toString()
                ?: "https://mail.example.com/oauth/token",
            authorizationEndpoint = null,
            registrationEndpoint = null,
            introspectionEndpoint = null,
            revocationEndpoint = null,
            grantTypesSupported = listOf("urn:ietf:params:oauth:grant-type:device_code", "refresh_token"),
            responseTypesSupported = null,
            scopesSupported = null
        )
    }

    private fun sessionResponse(server: MockWebServer): String {
        return """
            {
              "apiUrl": "${server.url("/jmap/api")}",
              "downloadUrl": "${server.url("/jmap/download")}",
              "uploadUrl": "${server.url("/jmap/upload")}",
              "accounts": {
                "acc-1": {
                  "name": "Personal",
                  "username": "user@example.com"
                }
              },
              "primaryAccounts": {
                "mail": "acc-1"
              }
            }
        """.trimIndent()
    }

    private class FakeLoginSessionStore(
        private var savedSession: SavedSession? = null,
        private var serverUrl: String? = null,
        private val metadata: OAuthServerMetadata? = null
    ) : LoginSessionStore {
        val savedServerUrls = mutableListOf<String>()
        var lastSavedSession: SavedSession? = null

        override suspend fun getServerUrl(): String? = serverUrl

        override suspend fun saveServerUrl(url: String) {
            serverUrl = url
            savedServerUrls += url
        }

        override suspend fun getSavedSession(): SavedSession? = savedSession

        override suspend fun saveSession(server: String, email: String, accountId: String) {
            val session = SavedSession(server, email, accountId)
            savedSession = session
            lastSavedSession = session
        }

        override suspend fun clearSession() {
            savedSession = null
        }

        override suspend fun getOAuthMetadata(server: String): OAuthServerMetadata? = metadata

        override suspend fun saveOAuthMetadata(server: String, metadata: OAuthServerMetadata) = Unit
    }

    private class FakeTokenStore(
        val tokens: MutableMap<String, StoredToken> = mutableMapOf()
    ) : TokenStoreAccess {
        override fun getTokens(server: String, email: String): StoredToken? =
            tokens["$server|$email"]

        override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
            tokens["$server|$email"] = StoredToken(
                accessToken = tokenResponse.accessToken,
                tokenType = tokenResponse.tokenType,
                expiresAt = tokenResponse.expiresIn?.let { System.currentTimeMillis() + it * 1000L },
                refreshToken = tokenResponse.refreshToken
            )
        }

        override fun clearTokens(server: String, email: String) {
            tokens.remove("$server|$email")
        }
    }
}

package com.mobilemail.ui.login

import android.app.Application
import com.mobilemail.BuildConfig
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.oauth.OAuthDiscovery
import com.mobilemail.data.oauth.OAuthDynamicClientRegistration
import com.mobilemail.data.oauth.OAuthFlow
import com.mobilemail.data.oauth.OAuthPkceClient
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.PendingPkceSession
import com.mobilemail.data.oauth.PendingPkceStore
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Account
import com.mobilemail.testing.TestTls
import com.mobilemail.ui.navigation.AppRoutes
import com.mobilemail.util.normalizeServerUrl
import java.net.URLDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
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
                accountLoader = realAccountLoader(trustedClient),
                pkceStore = InMemoryPendingPkceStore()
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
                tokenStore = tokenStore,
                pkceStore = InMemoryPendingPkceStore()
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
            },
            pkceStore = InMemoryPendingPkceStore()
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
            beforeSaveSession = { false },
            pkceStore = InMemoryPendingPkceStore()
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
            },
            pkceStore = InMemoryPendingPkceStore()
        )

        viewModel.updateServer("  mail.example.com/  ")

        assertEquals(listOf("https://mail.example.com"), sessionStore.savedServerUrls)
    }

    @Test
    fun `pkce login uses DCR, survives recreated viewmodel, exchanges valid code and saves session`() = runBlocking {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().normalizeServerUrl()
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"client_id":"dcr-generated-id"}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token":"pkce-access","token_type":"Bearer","expires_in":3600,"refresh_token":"pkce-refresh"}"""
                )
            )
            val sessionStore = FakeLoginSessionStore(metadata = pkceMetadata(origin))
            val tokenStore = FakeTokenStore()
            val pkceStore = InMemoryPendingPkceStore()
            val trustedClient = TestTls.trustedClient()

            val vmBeforeKill = createPkceViewModel(sessionStore, tokenStore, pkceStore, trustedClient)
            vmBeforeKill.updateServer(origin)
            vmBeforeKill.startOAuthLogin { }

            withTimeout(5_000) {
                vmBeforeKill.uiState.first { it.oauthAuthorizationUrl != null || it.error != null }
            }
            val authUrl = vmBeforeKill.uiState.value.oauthAuthorizationUrl!!.toHttpUrl()
            assertEquals("dcr-generated-id", authUrl.queryParameter("client_id"))
            assertEquals("dcr-generated-id", sessionStore.getOAuthClientId(origin))
            val savedState = authUrl.queryParameter("state")!!
            assertEquals(savedState, pkceStore.session?.state)

            // Simulate process death: create a brand new ViewModel sharing only the persisted pkceStore.
            val vmAfterRecreate = createPkceViewModel(sessionStore, tokenStore, pkceStore, trustedClient)
            assertTrue(vmAfterRecreate.uiState.value.isWaitingForBrowserCallback)

            vmAfterRecreate.processAuthorizationCallback(
                "${OAuthPkceClient.DEFAULT_REDIRECT_URI}?code=code-ok&state=$savedState"
            )

            assertNull(vmAfterRecreate.uiState.value.error)
            assertEquals("acc-pkce", vmAfterRecreate.uiState.value.loggedInSession?.accountId)
            assertEquals("pkce-access", tokenStore.tokens["$origin|user@example.com"]?.accessToken)
            assertNull(pkceStore.session)

            assertEquals("/oauth/register", server.takeRequestOrFail().path)
            val tokenReq = server.takeRequestOrFail()
            assertEquals("/oauth/token", tokenReq.path)
            val tokenForm = tokenReq.body.readUtf8()
            assertTrue(tokenForm.contains("grant_type=authorization_code"))
            assertTrue(tokenForm.contains("client_id=dcr-generated-id"))
            val decodedVerifier = URLDecoder.decode(
                tokenForm.substringAfter("code_verifier=").substringBefore("&"),
                Charsets.UTF_8.name()
            )
            assertTrue(decodedVerifier.length in 43..128)
        } finally {
            server.shutdown()
        }
    }

    private fun pkceMetadata(origin: String): OAuthServerMetadata = OAuthServerMetadata(
        issuer = origin,
        deviceAuthorizationEndpoint = null,
        tokenEndpoint = "$origin/oauth/token",
        authorizationEndpoint = "$origin/oauth/authorize",
        registrationEndpoint = "$origin/oauth/register",
        introspectionEndpoint = null,
        revocationEndpoint = null,
        grantTypesSupported = listOf(OAuthServerMetadata.GRANT_AUTHORIZATION_CODE, "refresh_token"),
        responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
        scopesSupported = null,
        codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
    )

    private fun createPkceViewModel(
        sessionStore: LoginSessionStore,
        tokenStore: TokenStoreAccess,
        pkceStore: PendingPkceStore,
        trustedClient: OkHttpClient
    ): LoginViewModel = LoginViewModel(
        application = Application(),
        autoLoginEnabled = false,
        sessionStore = sessionStore,
        tokenStore = tokenStore,
        accountLoader = LoginAccountLoader { _, _, _, _, _ ->
            Result.Success(Account(id = "acc-pkce", email = "user@example.com", displayName = "User"))
        },
        pkceStore = pkceStore,
        pkceClient = OAuthPkceClient(trustedClient),
        dcrClient = OAuthDynamicClientRegistration(trustedClient),
        discoveryClientProvider = { OAuthDiscovery(trustedClient) }
    )

    @Test
    fun `pkce callback with mismatched state is rejected without calling token endpoint`() = runBlocking {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().normalizeServerUrl()
            val pkceStore = InMemoryPendingPkceStore(
                PendingPkceSession(
                    serverUrl = origin,
                    codeVerifier = "verifier-secret-value-12345678901234567890123",
                    state = "expected-state-value",
                    redirectUri = OAuthPkceClient.DEFAULT_REDIRECT_URI,
                    clientId = "custom-id"
                )
            )
            val viewModel = LoginViewModel(
                application = Application(),
                autoLoginEnabled = false,
                sessionStore = FakeLoginSessionStore(),
                tokenStore = FakeTokenStore(),
                pkceStore = pkceStore,
                pkceClient = OAuthPkceClient(TestTls.trustedClient())
            )

            viewModel.processAuthorizationCallback(
                "${OAuthPkceClient.DEFAULT_REDIRECT_URI}?code=stolen-code&state=attacker-state"
            )

            assertEquals(0, server.requestCount)
            assertTrue(viewModel.uiState.value.error != null)
            assertFalse(viewModel.uiState.value.isWaitingForBrowserCallback)
            assertNull(pkceStore.session)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `custom client_id overrides DCR and is saved per server`() = runBlocking {
        val server = TestTls.httpsServer()
        server.start()
        try {
            val origin = server.url("/").toString().normalizeServerUrl()
            val pkceMetadata = OAuthServerMetadata(
                issuer = origin,
                deviceAuthorizationEndpoint = "$origin/oauth/device",
                tokenEndpoint = "$origin/oauth/token",
                authorizationEndpoint = "$origin/oauth/authorize",
                registrationEndpoint = "$origin/oauth/register",
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = listOf(
                    OAuthServerMetadata.GRANT_AUTHORIZATION_CODE,
                    OAuthServerMetadata.GRANT_DEVICE_CODE
                ),
                responseTypesSupported = listOf(OAuthServerMetadata.RESPONSE_CODE),
                scopesSupported = null,
                codeChallengeMethodsSupported = listOf(OAuthServerMetadata.PKCE_METHOD_S256)
            )
            val sessionStore = FakeLoginSessionStore(metadata = pkceMetadata)
            val viewModel = LoginViewModel(
                application = Application(),
                autoLoginEnabled = false,
                sessionStore = sessionStore,
                tokenStore = FakeTokenStore(),
                pkceStore = InMemoryPendingPkceStore(),
                pkceClient = OAuthPkceClient(TestTls.trustedClient()),
                dcrClient = OAuthDynamicClientRegistration(TestTls.trustedClient())
            )
            viewModel.updateServer(origin)
            viewModel.updateCustomClientId("my-keycloak-client")
            viewModel.selectOAuthFlow(OAuthFlow.AUTHORIZATION_CODE_PKCE)
            viewModel.startOAuthLogin { }

            withTimeout(5_000) {
                viewModel.uiState.first { it.oauthAuthorizationUrl != null || it.error != null }
            }
            val authUrl = viewModel.uiState.value.oauthAuthorizationUrl!!.toHttpUrl()
            assertEquals("my-keycloak-client", authUrl.queryParameter("client_id"))
            assertEquals("my-keycloak-client", sessionStore.getOAuthClientId(origin))
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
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
        private val clientIds = mutableMapOf<String, String>()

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

        override suspend fun getOAuthClientId(server: String): String? = clientIds[server]

        override suspend fun saveOAuthClientId(server: String, clientId: String) {
            clientIds[server] = clientId
        }

        override suspend fun clearOAuthClientId(server: String) {
            clientIds.remove(server)
        }
    }

    private class InMemoryPendingPkceStore(
        var session: PendingPkceSession? = null
    ) : PendingPkceStore {
        override fun save(session: PendingPkceSession): Boolean {
            this.session = session
            return true
        }

        override fun load(): PendingPkceSession? = session

        override fun clear() {
            session = null
        }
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

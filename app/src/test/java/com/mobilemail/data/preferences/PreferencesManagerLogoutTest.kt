package com.mobilemail.data.preferences

import android.app.Application
import android.content.Context
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.PendingPkceSession
import com.mobilemail.data.oauth.PendingPkceStore
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.domain.usecase.LogoutAccountUseCase
import com.mobilemail.ui.login.LoginAccountLoader
import com.mobilemail.ui.login.LoginSessionStore
import com.mobilemail.ui.login.LoginViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class PreferencesManagerLogoutTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // mock at Context boundary: real PreferencesManager + DataStore run against a temp filesDir
    @Test
    fun `normal logout preserves server url and login screen prefills it`() = runBlocking {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.filesDir).thenReturn(tempFolder.newFolder("files"))
        val preferencesManager = PreferencesManager(context)
        val server = "https://mail.example.com"
        val session = SavedSession(
            server = server,
            email = "user@example.com",
            accountId = "acc-1"
        )
        preferencesManager.saveSession(session.server, session.email, session.accountId)

        LogoutAccountUseCase()(
            session = session,
            unsubscribeTopic = {},
            revokeTokens = { _, _ -> },
            clearTokens = { _, _ -> },
            clearSession = { preferencesManager.clearSession() },
            clearPin = { true }
        )

        assertNull(preferencesManager.getSavedSession())
        assertEquals(server, preferencesManager.getServerUrl())

        val viewModel = LoginViewModel(
            application = Application(),
            autoLoginEnabled = true,
            sessionStore = PreferencesManagerLoginSessionStore(preferencesManager),
            tokenStore = EmptyTokenStoreAccess(),
            accountLoader = LoginAccountLoader { _, _, _, _, _ ->
                error("auto login must not run after logout")
            },
            pkceStore = EmptyPendingPkceStore()
        )

        val prefilled = withTimeout(5_000) {
            viewModel.uiState.first { it.server.isNotBlank() }
        }
        assertEquals(server, prefilled.server)
        assertNull(prefilled.account)
    }

    private class PreferencesManagerLoginSessionStore(
        private val preferencesManager: PreferencesManager
    ) : LoginSessionStore {
        override suspend fun getServerUrl(): String? = preferencesManager.getServerUrl()
        override suspend fun saveServerUrl(url: String) = preferencesManager.saveServerUrl(url)
        override suspend fun getSavedSession(): SavedSession? = preferencesManager.getSavedSession()
        override suspend fun saveSession(server: String, email: String, accountId: String) =
            preferencesManager.saveSession(server, email, accountId)
        override suspend fun clearSession() = preferencesManager.clearSession()
        override suspend fun getOAuthMetadata(server: String): OAuthServerMetadata? =
            preferencesManager.getOAuthMetadata(server)
        override suspend fun saveOAuthMetadata(server: String, metadata: OAuthServerMetadata) =
            preferencesManager.saveOAuthMetadata(server, metadata)
        override suspend fun clearOAuthMetadata(server: String, expectedTokenEndpoint: String?) =
            preferencesManager.clearOAuthMetadata(server, expectedTokenEndpoint)
    }

    private class EmptyTokenStoreAccess : TokenStoreAccess {
        override fun getTokens(server: String, email: String): StoredToken? = null
        override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) = Unit
        override fun clearTokens(server: String, email: String) = Unit
    }

    private class EmptyPendingPkceStore : PendingPkceStore {
        override fun save(session: PendingPkceSession): Boolean = true
        override fun load(): PendingPkceSession? = null
        override fun clear() = Unit
    }
}

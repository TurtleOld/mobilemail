package com.mobilemail.data.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.mobilemail.data.oauth.OAuthServerMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreferencesManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var manager: PreferencesManager

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun createManager(name: String): PreferencesManager =
        PreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope) {
                File(tempFolder.root, "$name.preferences_pb")
            }
        )

    @Test
    fun `defaults are enabled privacy and archive or delete swipes`() = runTest {
        manager = createManager("defaults")

        assertTrue(manager.isBlockRemoteContentEnabled())
        assertTrue(manager.isClearCacheOnLogoutEnabled())
        assertEquals(SwipeAction.ARCHIVE, manager.swipeRightAction.first())
        assertEquals(SwipeAction.DELETE, manager.swipeLeftAction.first())
        assertEquals(
            NotificationPrivacyMode.PRIVATE_CONTENT,
            manager.getNotificationPrivacyMode { true }
        )
        assertEquals(
            NotificationPrivacyMode.SHOW_DETAILS,
            manager.getNotificationPrivacyMode { false }
        )
    }

    @Test
    fun `saveServerUrl normalizes server and invalidates cached metadata`() = runTest {
        manager = createManager("server")
        val original = "https://mail.example.com"
        manager.saveServerUrl("mail.example.com/")
        manager.saveOAuthMetadata(original, metadata(original), nowMillis = 1_000L)
        assertNotNull(manager.getOAuthMetadata(original, nowMillis = 2_000L))

        manager.saveServerUrl("https://other.example.com")

        assertEquals("https://other.example.com", manager.getServerUrl())
        manager.saveServerUrl(original)
        assertNull(manager.getOAuthMetadata(original, nowMillis = 3_000L))
    }

    @Test
    fun `session is single account and active session respects lock state`() = runTest {
        manager = createManager("session")
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")

        manager.saveSession(session.server, session.email, session.accountId)

        assertEquals(session, manager.getSavedSession())
        assertEquals(listOf(session), manager.getLegacySavedAccounts())
        assertFalse(manager.setActiveSessionIfUnlocked(session.copy(accountId = "acc-2")) { true })
        assertEquals(session, manager.getSavedSession())
        assertTrue(manager.setActiveSessionIfUnlocked(session.copy(accountId = "acc-2")) { false })
        assertEquals("acc-2", manager.getSavedSession()?.accountId)

        manager.clearSession()
        assertNull(manager.getSavedSession())
        assertTrue(manager.getLegacySavedAccounts().isEmpty())
    }

    @Test
    fun `savedSession flow follows save and clear`() = runTest {
        manager = createManager("session-flow")
        val session = SavedSession("https://mail.example.com", "user@example.com", "acc-1")

        assertNull(manager.savedSession.first())
        manager.saveSession(session.server, session.email, session.accountId)
        assertEquals(session, manager.savedSession.first())
        manager.clearSession()
        assertNull(manager.savedSession.first())
    }

    @Test
    fun `signatures are isolated per server and account`() = runTest {
        manager = createManager("signature")

        manager.saveSignature("https://a.example.com", "a@example.com", "A signature")
        manager.saveSignature("https://b.example.com", "b@example.com", "B signature")

        assertEquals("A signature", manager.getSignature("https://a.example.com", "a@example.com"))
        assertEquals("B signature", manager.getSignature("https://b.example.com", "b@example.com"))
        assertNull(manager.getSignature("https://a.example.com", "b@example.com"))
    }

    @Test
    fun `identity signature overrides account default and inherits it otherwise`() = runTest {
        manager = createManager("identity-signature")
        manager.saveSignature("https://a.example.com", "a@example.com", "Account signature")

        assertEquals(
            "Account signature",
            manager.getSignature("https://a.example.com", "a@example.com", "identity-1")
        )

        manager.saveSignature("https://a.example.com", "a@example.com", "Alias signature", "identity-1")

        assertEquals(
            "Alias signature",
            manager.getSignature("https://a.example.com", "a@example.com", "identity-1")
        )
        assertEquals(
            "Account signature",
            manager.getSignature("https://a.example.com", "a@example.com", "identity-2")
        )
        assertEquals(
            "Account signature",
            manager.getSignature("https://a.example.com", "a@example.com")
        )
    }

    @Test
    fun `oauth metadata is cleared only when token endpoint matches expectation`() = runTest {
        manager = createManager("metadata")
        val server = "https://mail.example.com"
        manager.saveOAuthMetadata(server, metadata(server), nowMillis = 1_000L)

        manager.clearOAuthMetadata(server, expectedTokenEndpoint = "$server/other-token")
        assertNotNull(manager.getOAuthMetadata(server, nowMillis = 2_000L))

        manager.clearOAuthMetadata(server, expectedTokenEndpoint = "$server/oauth/token")
        assertNull(manager.getOAuthMetadata(server, nowMillis = 2_000L))
    }

    @Test
    fun `notification privacy mode and swipe actions persist`() = runTest {
        manager = createManager("settings")

        manager.setNotificationPrivacyMode(NotificationPrivacyMode.HIDE_ON_LOCK_SCREEN)
        manager.setClearCacheOnLogout(false)
        manager.setSwipeRightAction(SwipeAction.MARK_READ)
        manager.setSwipeLeftAction(SwipeAction.NONE)

        assertEquals(
            NotificationPrivacyMode.HIDE_ON_LOCK_SCREEN,
            manager.getNotificationPrivacyMode { true }
        )
        assertFalse(manager.isClearCacheOnLogoutEnabled())
        assertEquals(SwipeAction.MARK_READ, manager.swipeRightAction.first())
        assertEquals(SwipeAction.NONE, manager.swipeLeftAction.first())
    }

    private fun metadata(server: String) = OAuthServerMetadata(
        issuer = server,
        deviceAuthorizationEndpoint = "$server/oauth/device",
        tokenEndpoint = "$server/oauth/token",
        authorizationEndpoint = "$server/oauth/auth",
        registrationEndpoint = null,
        introspectionEndpoint = null,
        revocationEndpoint = "$server/oauth/revoke",
        grantTypesSupported = listOf("urn:ietf:params:oauth:grant-type:device_code"),
        responseTypesSupported = listOf("code"),
        scopesSupported = listOf("openid")
    )
}

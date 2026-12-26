package com.mobilemail.ui.navigation

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.MainActivity
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinManager
import com.mobilemail.notifications.PushIntentTokenStore
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushNavigationStore
import com.mobilemail.notifications.PushNotificationParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PushColdStartNavigationTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val session = SavedSession(
        server = "https://mail.example.com",
        email = "user@example.com",
        accountId = "acc-1"
    )

    private var previousSession: SavedSession? = null

    @Before
    fun setUp() {
        PinManager(context).clearPin()
        PinLockState.update(false)
        PushNavigationStore.clear()
        JmapOAuthClient.clearCache()
        runBlocking {
            val preferencesManager = PreferencesManager(context)
            previousSession = preferencesManager.getSavedSession()
            preferencesManager.saveSession(
                server = session.server,
                email = session.email,
                accountId = session.accountId
            )
        }
    }

    @After
    fun tearDown() {
        PushNavigationStore.clear()
        JmapOAuthClient.clearCache()
        PinLockState.update(false)
        runBlocking {
            val preferencesManager = PreferencesManager(context)
            preferencesManager.clearSession()
            previousSession?.let { previous ->
                preferencesManager.saveSession(
                    server = previous.server,
                    email = previous.email,
                    accountId = previous.accountId
                )
            }
        }
    }

    @Test
    fun trustedPushIntentFromMainActivityOpensSavedAccountMessagesFolder() {
        val target = PushMessageTarget(
            messageId = "m-push-1",
            server = session.server,
            email = session.email,
            accountId = session.accountId
        )
        val token = PushIntentTokenStore.issue(target, nowMillis = System.currentTimeMillis())
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(PushIntentTokenStore.EXTRA_TOKEN, token)
        }

        val tokenStore = TokenStore(context)
        tokenStore.saveTokens(
            session.server,
            session.email,
            TokenResponse(
                accessToken = "access",
                tokenType = "Bearer",
                expiresIn = 3600,
                refreshToken = "refresh"
            )
        )
        try {
            ActivityScenario.launch<MainActivity>(intent).use {
                composeRule.waitUntil(timeoutMillis = 15_000) {
                    composeRule.onAllNodesWithContentDescription("Выход")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithText("Почта").assertExists()
                if (composeRule.onAllNodesWithContentDescription("Меню").fetchSemanticsNodes().isNotEmpty()) {
                    composeRule.onNodeWithContentDescription("Меню").performClick()
                }
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithText(session.email).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithText(session.email).assertExists()
                assertEquals(session, runBlocking { PreferencesManager(context).getSavedSession() })
            }
        } finally {
            tokenStore.clearTokens(session.server, session.email)
        }
    }

    @Test
    fun forgedPushIntentFromMainActivityStaysOnLoginAndPublishesNothing() {
        val forged = Intent(context, MainActivity::class.java).apply {
            putExtra(PushNotificationParser.EXTRA_MESSAGE_ID, "m-forged")
            putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, session.accountId)
            putExtra(PushNotificationParser.EXTRA_SERVER, session.server)
            putExtra(PushNotificationParser.EXTRA_EMAIL, session.email)
        }

        ActivityScenario.launch<MainActivity>(forged).use {
            composeRule.waitUntil(timeoutMillis = 15_000) {
                composeRule.onAllNodesWithText("Войти через OAuth")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Войти через OAuth").assertExists()
            assertNull(PushNavigationStore.pendingTarget.value)
            assertTrue(
                "Messages screen must not open for forged extras",
                composeRule.onAllNodesWithContentDescription("Выход").fetchSemanticsNodes().isEmpty()
            )
        }
    }
}

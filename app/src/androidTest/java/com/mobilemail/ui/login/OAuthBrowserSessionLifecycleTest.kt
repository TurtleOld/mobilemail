package com.mobilemail.ui.login

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.MainActivity
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinLockPolicy
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OAuthBrowserSessionLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        OAuthBrowserSession.clear()
    }

    @Test
    fun leavingLoginScreenDisposesOAuthSessionAndRestoresBackgroundLock() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = LoginViewModel(application, autoLoginEnabled = false)
        val showLogin = mutableStateOf(true)

        composeRule.setContent {
            if (showLogin.value) {
                LoginScreen(
                    viewModel = viewModel,
                    onLoginSuccess = { _, _, _, _ -> }
                )
            }
        }

        OAuthBrowserSession.markActive()
        assertFalse(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Enabled,
                isOAuthBrowserSessionActive = OAuthBrowserSession.isActive()
            )
        )

        composeRule.runOnIdle {
            showLogin.value = false
        }
        composeRule.waitForIdle()

        assertFalse(OAuthBrowserSession.isActive())
        assertTrue(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Enabled,
                isOAuthBrowserSessionActive = OAuthBrowserSession.isActive()
            )
        )
    }

    @Test
    fun clearingLoginViewModelStoreResetsOAuthSessionAndRestoresBackgroundLock() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val viewModelStore = ViewModelStore()
        val viewModel = LoginViewModel(application, autoLoginEnabled = false)
        viewModelStore.put("login", viewModel)

        OAuthBrowserSession.markActive()
        assertTrue(OAuthBrowserSession.isActive())

        viewModelStore.clear()

        assertFalse(OAuthBrowserSession.isActive())
        assertTrue(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Enabled,
                isOAuthBrowserSessionActive = OAuthBrowserSession.isActive()
            )
        )
    }

    @Test
    fun mainActivityResumeClearsOAuthSessionAndNextStopLocksApp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val pinManager = PinManager(application)
        pinManager.savePin("123456")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.RESUMED)
                PinLockState.update(false)
                assertFalse(PinLockState.isLocked.value)

                OAuthBrowserSession.markActive()
                assertTrue(OAuthBrowserSession.isActive())

                // Returning from browser triggers MainActivity.onResume()
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertFalse(OAuthBrowserSession.isActive())

                // Subsequent backgrounding triggers MainActivity.onStop() and must lock
                scenario.moveToState(Lifecycle.State.CREATED)
                assertTrue(PinLockState.isLocked.value)
            }
        } finally {
            pinManager.clearPin()
            PinLockState.update(false)
        }
    }
}

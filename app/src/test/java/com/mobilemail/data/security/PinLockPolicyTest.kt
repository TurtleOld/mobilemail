package com.mobilemail.data.security

import com.mobilemail.ui.login.OAuthBrowserSession
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinLockPolicyTest {

    @After
    fun tearDown() {
        OAuthBrowserSession.clear()
    }

    @Test
    fun `pin gate does not activate without restorable session`() {
        assertFalse(
            PinLockPolicy.shouldActivatePinGate(
                pinConfigState = PinConfigState.Enabled,
                hasRestorableSession = false,
            )
        )
        assertFalse(
            PinLockPolicy.shouldActivatePinGate(
                pinConfigState = PinConfigState.Unreadable(reason = "Corrupted"),
                hasRestorableSession = false,
            )
        )
        assertFalse(
            PinLockPolicy.shouldActivatePinGate(
                pinConfigState = PinConfigState.Disabled,
                hasRestorableSession = true,
            )
        )
    }

    @Test
    fun `pin gate activates for restorable session with configured or unreadable pin`() {
        assertTrue(
            PinLockPolicy.shouldActivatePinGate(
                pinConfigState = PinConfigState.Enabled,
                hasRestorableSession = true,
            )
        )
        assertTrue(
            PinLockPolicy.shouldActivatePinGate(
                pinConfigState = PinConfigState.Unreadable(reason = "Keystore error"),
                hasRestorableSession = true,
            )
        )
    }

    @Test
    fun `disabled pin does not lock on background`() {
        assertFalse(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Disabled,
                isOAuthBrowserSessionActive = false
            )
        )
    }

    @Test
    fun `unreadable pin always locks on background even if oauth flag is active`() {
        assertTrue(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Unreadable(reason = "Keystore error"),
                isOAuthBrowserSessionActive = true
            )
        )
    }

    @Test
    fun `returning to app via onAppResumed clears oauth session flag and restores background lock`() {
        OAuthBrowserSession.markActive()

        assertFalse(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = false,
                pinConfigState = PinConfigState.Enabled,
                isOAuthBrowserSessionActive = OAuthBrowserSession.isActive()
            )
        )

        OAuthBrowserSession.onAppResumed()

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
    fun `leaving login screen clears oauth flag except on configuration change`() {
        OAuthBrowserSession.markActive()

        OAuthBrowserSession.onLoginDisposed(isChangingConfigurations = true)
        assertTrue(OAuthBrowserSession.isActive())

        OAuthBrowserSession.onLoginDisposed(isChangingConfigurations = false)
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
    fun `clearing login viewmodel resets oauth flag and restores background lock`() {
        OAuthBrowserSession.markActive()

        OAuthBrowserSession.onLoginCleared()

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
    fun `configuration change does not trigger background lock`() {
        assertFalse(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = true,
                pinConfigState = PinConfigState.Enabled,
                isOAuthBrowserSessionActive = false
            )
        )
        assertFalse(
            PinLockPolicy.shouldLockOnBackground(
                isChangingConfigurations = true,
                pinConfigState = PinConfigState.Unreadable(reason = "Corrupted"),
                isOAuthBrowserSessionActive = false
            )
        )
    }

    @Test
    fun `shouldRedirectToPinLock does not bounce back to pin lock after lock state is cleared`() {
        assertFalse(
            PinLockPolicy.shouldRedirectToPinLock(
                isPinLocked = true,
                isLockStateActive = false,
                currentRoute = "login",
                pinLockRoute = "pin_lock",
            )
        )
        assertFalse(
            PinLockPolicy.shouldRedirectToPinLock(
                isPinLocked = false,
                isLockStateActive = true,
                currentRoute = "login",
                pinLockRoute = "pin_lock",
            )
        )
        assertFalse(
            PinLockPolicy.shouldRedirectToPinLock(
                isPinLocked = true,
                isLockStateActive = true,
                currentRoute = "pin_lock",
                pinLockRoute = "pin_lock",
            )
        )
        assertTrue(
            PinLockPolicy.shouldRedirectToPinLock(
                isPinLocked = true,
                isLockStateActive = true,
                currentRoute = "messages",
                pinLockRoute = "pin_lock",
            )
        )
    }
}

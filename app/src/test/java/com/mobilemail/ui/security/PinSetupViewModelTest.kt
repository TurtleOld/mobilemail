package com.mobilemail.ui.security

import android.app.Application
import com.mobilemail.data.security.InMemorySecureKeyValueStore
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinLockoutPolicy
import com.mobilemail.data.security.PinManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Use real PinManager with InMemorySecureKeyValueStore instead of mocks.
@OptIn(ExperimentalCoroutinesApi::class)
class PinSetupViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        PinLockState.updatePinEnabled(false)
        Dispatchers.resetMain()
    }

    @Test
    fun `disabling saved pin requires current pin confirmation`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 10_000L }).apply {
            savePin("123456")
            setBiometricEnabled(true)
        }
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)

        assertTrue(viewModel.uiState.value.isPinEnabled)
        assertTrue(viewModel.uiState.value.isPinSaved)
        assertTrue(viewModel.uiState.value.isConfirmingDisable)
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(pinManager.isBiometricEnabled())
    }

    @Test
    fun `disabling pin with wrong pin keeps pin enabled and records failed attempt`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 10_000L }).apply {
            savePin("123456")
        }
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        viewModel.onDisablePinChanged("000000")
        viewModel.confirmDisablePin()

        assertTrue(viewModel.uiState.value.isPinEnabled)
        assertTrue(viewModel.uiState.value.isPinSaved)
        assertTrue(viewModel.uiState.value.isConfirmingDisable)
        assertEquals("", viewModel.uiState.value.disablePin)
        assertNotNull(viewModel.uiState.value.disablePinError)
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertEquals(1, pinManager.getFailedAttempts())
    }

    @Test
    fun `disabling pin with correct pin clears pin biometrics and notifies flag sync`() {
        var monotonicNow = 10_000L
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { monotonicNow }).apply {
            savePin("123456")
            setBiometricEnabled(true)
            incrementFailedAttempts()
        }
        monotonicNow += 5_000L
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        viewModel.onDisablePinChanged("123456")
        viewModel.confirmDisablePin()

        assertFalse(viewModel.uiState.value.isPinEnabled)
        assertFalse(viewModel.uiState.value.isPinSaved)
        assertFalse(viewModel.uiState.value.isBiometricEnabled)
        assertFalse(viewModel.uiState.value.isConfirmingDisable)
        assertFalse(PinLockState.isPinEnabled.value)
        assertEquals(PinConfigState.Disabled, pinManager.readConfigState())
        assertFalse(pinManager.isBiometricEnabled())
        assertEquals(0, pinManager.getFailedAttempts())
    }

    @Test
    fun `disabling pin is blocked during active lockout`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 10_000L }).apply {
            savePin("123456")
            incrementFailedAttempts()
        }
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        viewModel.onDisablePinChanged("123456")
        viewModel.confirmDisablePin()

        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(viewModel.uiState.value.isConfirmingDisable)
        assertEquals("", viewModel.uiState.value.disablePin)
        assertNotNull(viewModel.uiState.value.disablePinError)
    }

    @Test
    fun `saving matching pin enables protection clears inputs and notifies flag sync`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 0L })
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(true)
        viewModel.onPinChanged("246810")
        viewModel.onPinEntered()
        viewModel.onConfirmPinChanged("246810")
        viewModel.onConfirmPinEntered()

        assertTrue(viewModel.uiState.value.isPinSaved)
        assertTrue(viewModel.uiState.value.showSavedMessage)
        assertTrue(PinLockState.isPinEnabled.value)
        assertEquals("", viewModel.uiState.value.pin)
        assertEquals("", viewModel.uiState.value.confirmPin)
        assertNull(viewModel.uiState.value.error)
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
    }

    @Test
    fun `cancelling unsaved pin setup does not ask for current pin`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 0L })
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(true)
        viewModel.onPinEnabledChanged(false)

        assertFalse(viewModel.uiState.value.isPinEnabled)
        assertFalse(viewModel.uiState.value.isConfirmingDisable)
    }

    @Test
    fun `biometric toggle updates setting and persists preference`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 0L }).apply {
            savePin("123456")
        }
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onBiometricToggleRequested(true)
        assertTrue(viewModel.uiState.value.showBiometricPrompt)

        viewModel.onBiometricSuccess()
        assertTrue(viewModel.uiState.value.isBiometricEnabled)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(pinManager.isBiometricEnabled())

        viewModel.onBiometricToggleRequested(false)
        assertFalse(viewModel.uiState.value.isBiometricEnabled)
        assertFalse(pinManager.isBiometricEnabled())
    }

    @Test
    fun `unreadable pin config stays fail-closed when attempting disable`() {
        val store = InMemorySecureKeyValueStore()
        store.putFailure("pin_hash", reason = "Key invalidated")
        val pinManager = PinManager(store, monotonicTimeMillis = { 0L })
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        viewModel.onDisablePinChanged("123456")
        viewModel.confirmDisablePin()

        assertTrue(viewModel.uiState.value.isPinEnabled)
        assertTrue(viewModel.uiState.value.isPinSaved)
        assertNotNull(viewModel.uiState.value.disablePinError)
        assertTrue(pinManager.readConfigState() is PinConfigState.Unreadable)
    }

    @Test
    fun `disabling pin is rejected when max failed attempts are already exceeded`() {
        var monotonicNow = 0L
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { monotonicNow }).apply {
            savePin("123456")
            repeat(PinManager.MAX_FAILED_ATTEMPTS) { incrementFailedAttempts() }
        }
        monotonicNow += PinLockoutPolicy.MAX_DELAY_MILLIS
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        assertFalse(viewModel.uiState.value.isConfirmingDisable)
        assertNotNull(viewModel.uiState.value.error)

        viewModel.onDisablePinChanged("123456")
        assertEquals("", viewModel.uiState.value.disablePin)
        assertNotNull(viewModel.uiState.value.disablePinError)

        viewModel.confirmDisablePin()
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(viewModel.uiState.value.isPinSaved)
    }

    @Test
    fun `max attempts reached while disable verification is queued blocks disable without clearing pin`() {
        var monotonicNow = 10_000L
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { monotonicNow }).apply {
            savePin("123456")
        }
        val backgroundDispatcher = StandardTestDispatcher()
        val viewModel = PinSetupViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = backgroundDispatcher,
        )

        viewModel.onPinEnabledChanged(false)
        viewModel.onDisablePinChanged("123456")
        viewModel.confirmDisablePin()
        // Max attempts are reached before the queued background check executes.
        repeat(PinManager.MAX_FAILED_ATTEMPTS) {
            pinManager.incrementFailedAttempts()
        }
        monotonicNow += PinLockoutPolicy.MAX_DELAY_MILLIS

        backgroundDispatcher.scheduler.advanceUntilIdle()

        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(viewModel.uiState.value.isPinSaved)
        assertNotNull(viewModel.uiState.value.disablePinError)
        assertTrue(pinManager.hasExceededMaxAttempts())
    }
}

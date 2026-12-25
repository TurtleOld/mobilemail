package com.mobilemail.ui.security

import android.app.Application
import androidx.lifecycle.ViewModelStore
import com.mobilemail.data.security.InMemorySecureKeyValueStore
import com.mobilemail.data.security.PinConfigState
import com.mobilemail.data.security.PinLockPolicy
import com.mobilemail.data.security.PinLockState
import com.mobilemail.data.security.PinLockoutPolicy
import com.mobilemail.data.security.PinManager
import com.mobilemail.data.security.SecureKeyValueStore
import com.mobilemail.data.security.SecureReadResult
import com.mobilemail.data.security.WipeEpoch
import com.mobilemail.domain.usecase.LogoutAllParams
import com.mobilemail.domain.usecase.LogoutAllUseCase
import com.mobilemail.ui.navigation.AppRoutes
import com.mobilemail.ui.navigation.PinLockWipeCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

// Use real PinManager, WipeEpoch, and PinLockWipeCoordinator with in-memory stores instead of mocks.
@OptIn(ExperimentalCoroutinesApi::class)
class PinLockViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        PinLockState.update(false)
    }

    @Test
    fun `reaching max failed attempts triggers full wipe logout without deleting pin first`() {
        var monotonicNow = 0L
        val store = InMemorySecureKeyValueStore()
        val pinManager = PinManager(secureStore = store, monotonicTimeMillis = { monotonicNow })
        pinManager.savePin("123456")
        repeat(PinManager.MAX_FAILED_ATTEMPTS - 1) {
            pinManager.incrementFailedAttempts()
        }
        monotonicNow += PinLockoutPolicy.MAX_DELAY_MILLIS

        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.onPinChanged("000000")

        assertTrue(viewModel.uiState.value.shouldLogout)
        assertTrue(viewModel.uiState.value.isMaxAttemptsExceeded)
        assertFalse(viewModel.uiState.value.isBiometricEnabled)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(pinManager.hasExceededMaxAttempts())
    }

    @Test
    fun `pending max attempts wipe ignores biometric callback and pin input`() {
        val store = InMemorySecureKeyValueStore()
        val pinManager = PinManager(store)
        pinManager.savePin("123456")
        repeat(PinManager.MAX_FAILED_ATTEMPTS) {
            pinManager.incrementFailedAttempts(nowMillis = 0L)
        }

        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        viewModel.requestBiometric()
        viewModel.onBiometricSuccess()
        viewModel.onPinChanged("123456")
        viewModel.onPinDigitEntered("1")

        assertFalse(viewModel.uiState.value.isUnlocked)
        assertFalse(viewModel.uiState.value.isBiometricEnabled)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.isMaxAttemptsExceeded)
        assertTrue(pinManager.hasExceededMaxAttempts())
        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())

        viewModel.onLogoutResetFailed()
        assertFalse(viewModel.uiState.value.isWiping)
        assertTrue(viewModel.uiState.value.hasWipeFailed)
        viewModel.onBiometricSuccess()
        assertFalse(viewModel.uiState.value.isUnlocked)
        assertTrue(viewModel.uiState.value.isMaxAttemptsExceeded)
    }

    @Test
    fun `wipe start is single flight and retry is allowed only after failure`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore()).apply {
            savePin("123456")
            repeat(PinManager.MAX_FAILED_ATTEMPTS) { incrementFailedAttempts(nowMillis = 0L) }
        }
        val viewModel = PinLockViewModel(Application(), pinManager, canUseBiometric = { true }, ioDispatcher = testDispatcher)

        assertFalse(viewModel.uiState.value.isWiping)
        assertFalse(viewModel.uiState.value.hasWipeFailed)

        assertTrue(viewModel.onWipeStarted())
        assertTrue(viewModel.uiState.value.isWiping)
        assertFalse(viewModel.uiState.value.hasWipeFailed)
        assertFalse(viewModel.onWipeStarted())

        viewModel.onLogoutResetFailed()
        assertFalse(viewModel.uiState.value.isWiping)
        assertTrue(viewModel.uiState.value.hasWipeFailed)

        assertTrue(viewModel.onWipeStarted())
        assertTrue(viewModel.uiState.value.isWiping)
        assertFalse(viewModel.uiState.value.hasWipeFailed)
    }

    @Test
    fun `reopening lock screen after kill before wipe completes keeps pin and retries full wipe`() {
        val store = InMemorySecureKeyValueStore()
        val pinManager = PinManager(store)
        pinManager.savePin("123456")
        repeat(PinManager.MAX_FAILED_ATTEMPTS) {
            pinManager.incrementFailedAttempts(nowMillis = 0L)
        }

        val restartedViewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
        )

        assertEquals(PinConfigState.Enabled, pinManager.readConfigState())
        assertTrue(restartedViewModel.uiState.value.shouldLogout)
        assertTrue(restartedViewModel.uiState.value.isMaxAttemptsExceeded)
        assertFalse(restartedViewModel.uiState.value.isBiometricEnabled)
        assertFalse(restartedViewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `coordinator clears local data and navigates to login before suspended failing revocation finishes`() = runTest {
        var monotonicNow = 0L
        val pinManager = PinManager(
            secureStore = InMemorySecureKeyValueStore(),
            monotonicTimeMillis = { monotonicNow },
        ).apply {
            savePin("123456")
            repeat(PinManager.MAX_FAILED_ATTEMPTS - 1) { incrementFailedAttempts() }
        }
        monotonicNow += PinLockoutPolicy.MAX_DELAY_MILLIS
        PinLockState.update(true)
        val viewModel = PinLockViewModel(Application(), pinManager, canUseBiometric = { true }, ioDispatcher = testDispatcher)
        viewModel.onPinChanged("000000")

        val revocationGate = CompletableDeferred<Unit>()
        var revocationFailed = false
        var navigatedRoute: String? = null
        val events = mutableListOf<String>()
        val result = PinLockWipeCoordinator(LogoutAllUseCase()).execute(
            forceFullWipe = viewModel.uiState.value.isMaxAttemptsExceeded,
            params = recordingWipeParams(events, pinManager, clearCacheOnLogout = false),
            onUnlocked = {
                events += "onUnlocked"
                PinLockState.update(false)
            },
            onNavigateToLogin = {
                events += "navigateLogin"
                navigatedRoute = AppRoutes.Login
            },
            onLogoutFailed = { viewModel.onLogoutResetFailed() },
            launchPostWipeNetworkCleanup = {
                events += "launchPostWipeNetwork"
                launch {
                    revocationGate.await()
                    revocationFailed = runCatching { throw IOException("offline") }.isFailure
                }
            },
        )

        assertTrue(result.completed && result.postWipeCleanupStarted)
        assertEquals(PinConfigState.Disabled, pinManager.readConfigState())
        assertEquals(AppRoutes.Login, navigatedRoute)
        assertFalse(PinLockState.isLocked.value)
        assertFalse(revocationFailed)
        assertFalse(PinLockPolicy.shouldRedirectToPinLock(true, PinLockState.isLocked.value, navigatedRoute, AppRoutes.PinLock))
        assertEquals(
            listOf(
                "beforeLocalWipe", "clearSessions", "clearTokens", "clearDrafts", "clearCaches",
                "clearIncoming", "clearPush", "clearDatabase", "clearPin",
                "onUnlocked", "navigateLogin", "launchPostWipeNetwork",
            ),
            events
        )
        revocationGate.complete(Unit)
    }

    @Test
    fun `wipe lock rejects stale write epoch`() {
        val inFlightEpoch = WipeEpoch.current()
        var staleAllowedInsideWipe: Boolean? = null

        WipeEpoch.withWipeLock {
            staleAllowedInsideWipe = WipeEpoch.withWriteGuard(inFlightEpoch) { true } != null
        }

        assertEquals(false, staleAllowedInsideWipe)
        assertNull(WipeEpoch.withWriteGuard(inFlightEpoch) { "stale-write" })
    }

    private fun recordingWipeParams(
        events: MutableList<String>,
        pinManager: PinManager,
        clearCacheOnLogout: Boolean,
    ) = LogoutAllParams(
        accountIds = listOf("acc-1"),
        beforeLocalWipe = { events += "beforeLocalWipe" },
        unsubscribeTopic = { events += "syncUnsubscribe" },
        revokeAllTokens = { events += "syncRevoke" },
        clearAllSessions = { events += "clearSessions" },
        clearAllTokens = { WipeEpoch.withWipeLock { events += "clearTokens" } },
        clearComposeDrafts = { events += "clearDrafts" },
        clearJmapCaches = { events += "clearCaches" },
        clearIncomingAttachmentCache = { events += "clearIncoming" },
        clearPushState = { events += "clearPush" },
        clearDatabase = { events += "clearDatabase" },
        shouldClearLocalCache = { clearCacheOnLogout },
        clearPin = {
            events += "clearPin"
            pinManager.clearPin()
        },
    )

    @Test
    fun `manual reset from recovery screen requests logout without forcing full wipe`() {
        val store = InMemorySecureKeyValueStore()
        store.putFailure("pin_hash", reason = "Key invalidated")
        val pinManager = PinManager(secureStore = store, monotonicTimeMillis = { 0L })

        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = testDispatcher,
        )

        viewModel.requestResetAndLogout()
        viewModel.confirmResetAndLogout()

        assertTrue(viewModel.uiState.value.shouldLogout)
        assertFalse(viewModel.uiState.value.isMaxAttemptsExceeded)
        assertEquals(PinConfigState.Unreadable::class, pinManager.readConfigState()::class)
    }

    @Test
    fun `disabled biometric setting does not offer or launch biometric unlock`() {
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { 10_000L }).apply {
            savePin("123456")
            setBiometricEnabled(false)
        }

        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )

        assertFalse(viewModel.uiState.value.isBiometricEnabled)
        assertTrue(viewModel.uiState.value.isBiometricAvailable)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)

        viewModel.requestBiometric()
        assertFalse(viewModel.uiState.value.showBiometricPrompt)

        viewModel.onBiometricSuccess()
        assertFalse(viewModel.uiState.value.isUnlocked)
    }

    @Test
    fun `enabled strong biometric offers prompt only when no lockout is active`() {
        var monotonicNow = 10_000L
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { monotonicNow }).apply {
            savePin("123456")
            setBiometricEnabled(true)
        }

        val unlockedViewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { true },
            ioDispatcher = testDispatcher,
        )
        assertTrue(unlockedViewModel.uiState.value.isBiometricEnabled)
        assertTrue(unlockedViewModel.uiState.value.showBiometricPrompt)

        // Trigger active lockout and verify biometric cannot bypass it.
        unlockedViewModel.onPinChanged("000000")
        assertFalse(unlockedViewModel.uiState.value.showBiometricPrompt)
        assertTrue(unlockedViewModel.uiState.value.remainingLockoutMillis > 0L)

        unlockedViewModel.requestBiometric()
        assertFalse(unlockedViewModel.uiState.value.showBiometricPrompt)

        unlockedViewModel.onBiometricSuccess()
        assertFalse(unlockedViewModel.uiState.value.isUnlocked)
        assertEquals(1, pinManager.getFailedAttempts())

        // After monotonic lockout expires, biometric unlock works without resetting failed attempts.
        monotonicNow += 3_000L
        unlockedViewModel.requestBiometric()
        assertTrue(unlockedViewModel.uiState.value.showBiometricPrompt)
        unlockedViewModel.onBiometricSuccess()
        assertTrue(unlockedViewModel.uiState.value.isUnlocked)
        assertEquals(1, pinManager.getFailedAttempts())
    }

    @Test
    fun `pin verification waits for injected background dispatcher and resets attempts on success`() {
        var monotonicNow = 5_000L
        val pinManager = PinManager(InMemorySecureKeyValueStore(), monotonicTimeMillis = { monotonicNow }).apply {
            savePin("654321")
            incrementFailedAttempts()
        }
        monotonicNow += 5_000L
        val backgroundDispatcher = StandardTestDispatcher()
        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = backgroundDispatcher,
        )

        viewModel.onPinChanged("654321")

        // Before the background dispatcher executes, verification has not completed.
        assertTrue(viewModel.uiState.value.isVerifying)
        assertFalse(viewModel.uiState.value.isUnlocked)
        assertEquals(1, pinManager.getFailedAttempts())

        backgroundDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isUnlocked)
        assertFalse(viewModel.uiState.value.isVerifying)
        assertEquals(0, pinManager.getFailedAttempts())
    }

    @Test
    fun `cancelling viewModelScope during verification still records failed attempt`() {
        val delegate = InMemorySecureKeyValueStore()
        var cancelOnce: (() -> Unit)? = null
        val store = object : SecureKeyValueStore by delegate {
            override fun readString(key: String): SecureReadResult<String> {
                if (key == "pin_hash") {
                    cancelOnce?.let { callback ->
                        cancelOnce = null
                        callback()
                    }
                }
                return delegate.readString(key)
            }
        }
        val pinManager = PinManager(secureStore = store, monotonicTimeMillis = { 10_000L }).apply {
            savePin("123456")
        }
        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = testDispatcher,
        )
        val viewModelStore = ViewModelStore().apply { put("pin_lock", viewModel) }
        cancelOnce = { viewModelStore.clear() }

        viewModel.onPinChanged("000000")

        assertEquals(1, pinManager.getFailedAttempts())
    }

    @Test
    fun `max attempts reached while verification is queued triggers wipe without unlocking`() {
        var monotonicNow = 10_000L
        val store = InMemorySecureKeyValueStore()
        val pinManager = PinManager(secureStore = store, monotonicTimeMillis = { monotonicNow }).apply {
            savePin("123456")
        }
        val backgroundDispatcher = StandardTestDispatcher()
        val viewModel = PinLockViewModel(
            application = Application(),
            pinManager = pinManager,
            canUseBiometric = { false },
            ioDispatcher = backgroundDispatcher,
        )

        viewModel.onPinChanged("123456")
        // Max attempts are reached before the queued background check executes.
        repeat(PinManager.MAX_FAILED_ATTEMPTS) {
            pinManager.incrementFailedAttempts()
        }
        monotonicNow += PinLockoutPolicy.MAX_DELAY_MILLIS

        backgroundDispatcher.scheduler.advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isUnlocked)
        assertTrue(viewModel.uiState.value.isMaxAttemptsExceeded)
        assertTrue(viewModel.uiState.value.shouldLogout)
        assertTrue(pinManager.hasExceededMaxAttempts())
    }
}

package com.mobilemail.data.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.UnrecoverableKeyException

class PinManagerFailClosedTest {

    // In-memory fake at the SecureKeyValueStore boundary: tests real PinManager logic without mocking Android APIs.

    @Test
    fun `missing pin setting reports disabled`() {
        val store = InMemorySecureKeyValueStore()
        val manager = PinManager(store)

        assertEquals(PinConfigState.Disabled, manager.readConfigState())
        assertFalse(manager.isPinEnabled())
    }

    @Test
    fun `valid pin setting reports enabled`() {
        val store = InMemorySecureKeyValueStore()
        store.putString("pin_hash", "stored-hash")
        val manager = PinManager(store)

        assertEquals(PinConfigState.Enabled, manager.readConfigState())
        assertTrue(manager.isPinEnabled())
    }

    @Test
    fun `corrupted pin entry stays fail-closed without deleting data`() {
        val store = InMemorySecureKeyValueStore()
        store.putFailure("pin_hash", reason = "Malformed encrypted entry")
        val manager = PinManager(store)

        val state = manager.readConfigState()

        assertTrue("Expected Unreadable state for corrupted pin_hash", state is PinConfigState.Unreadable)
        assertEquals("Malformed encrypted entry", (state as PinConfigState.Unreadable).reason)
        assertTrue("Corrupted pin entry must keep lock enabled", manager.isPinEnabled())
        assertFalse("Corrupted pin entry must reject PIN verification", manager.verifyPin("123456"))
        assertTrue("Corrupted pin entry must not be deleted automatically", store.contains("pin_hash"))
    }

    @Test
    fun `keystore access error stays fail-closed until explicit clear`() {
        val cause = UnrecoverableKeyException("Key invalidated")
        val store = InMemorySecureKeyValueStore()
        store.putFailure("pin_hash", reason = "Encryption key is missing", error = cause)
        val manager = PinManager(store)

        val state = manager.readConfigState()

        assertTrue("Expected Unreadable state on keystore error", state is PinConfigState.Unreadable)
        assertEquals(cause, (state as PinConfigState.Unreadable).error)
        assertTrue(manager.isPinEnabled())
        assertFalse(manager.verifyPin("000000"))
        assertTrue("Keystore error must preserve existing entry", store.contains("pin_hash"))

        manager.clearPin()

        assertEquals(PinConfigState.Disabled, manager.readConfigState())
        assertFalse(manager.isPinEnabled())
        assertFalse(store.contains("pin_hash"))
    }

    @Test
    fun `unreadable pin version reports unreadable state and rejects verification`() {
        val store = InMemorySecureKeyValueStore()
        val legacyPin = "123456"
        val legacySha256 = "8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92"
        store.putString("pin_hash", legacySha256)
        store.putFailure("pin_version", reason = "AEADBadTagException")
        val manager = PinManager(store)

        val configState = manager.readConfigState()
        val verifyResult = manager.verifyPinResult(legacyPin)

        assertTrue("Expected Unreadable config state for corrupted pin_version", configState is PinConfigState.Unreadable)
        assertTrue("Expected Unreadable verify result for corrupted pin_version", verifyResult is PinVerificationResult.Unreadable)
        assertFalse(manager.verifyPin(legacyPin))
    }

    @Test
    fun `unreadable or missing pin salt for v2 reports unreadable state without failing attempts`() {
        val corruptedStore = InMemorySecureKeyValueStore()
        corruptedStore.putString("pin_hash", "stored-hash")
        corruptedStore.putInt("pin_version", 2)
        corruptedStore.putFailure("pin_salt", reason = "Malformed encrypted entry")
        val corruptedManager = PinManager(corruptedStore)

        assertTrue(corruptedManager.readConfigState() is PinConfigState.Unreadable)
        assertTrue(corruptedManager.verifyPinResult("123456") is PinVerificationResult.Unreadable)
        assertEquals(0, corruptedManager.getFailedAttempts())

        val missingSaltStore = InMemorySecureKeyValueStore()
        missingSaltStore.putString("pin_hash", "stored-hash")
        missingSaltStore.putInt("pin_version", 2)
        val missingSaltManager = PinManager(missingSaltStore)

        assertTrue(missingSaltManager.readConfigState() is PinConfigState.Unreadable)
        assertTrue(missingSaltManager.verifyPinResult("123456") is PinVerificationResult.Unreadable)
        assertEquals(0, missingSaltManager.getFailedAttempts())
    }

    @Test
    fun `wrong length pin salt for v2 reports unreadable without failing attempts`() {
        val shortSaltStore = InMemorySecureKeyValueStore()
        shortSaltStore.putString("pin_hash", "stored-hash")
        shortSaltStore.putInt("pin_version", 2)
        // Valid Base64 encoding of 8 bytes instead of required 16 bytes
        shortSaltStore.putString("pin_salt", "AQIDBAUGBwg=")
        val manager = PinManager(shortSaltStore)

        val configState = manager.readConfigState()
        val verifyResult = manager.verifyPinResult("123456")

        assertTrue(configState is PinConfigState.Unreadable)
        assertEquals("Invalid PIN salt length", (configState as PinConfigState.Unreadable).reason)
        assertTrue(verifyResult is PinVerificationResult.Unreadable)
        assertEquals("Invalid PIN salt length", (verifyResult as PinVerificationResult.Unreadable).reason)
        assertEquals(0, manager.getFailedAttempts())
    }

    @Test
    fun `clearPin returns false when unreadable backing store fails to clear`() {
        val store = InMemorySecureKeyValueStore(failClear = true)
        store.putFailure("pin_hash", reason = "Corrupted SharedPreferences XML")
        val manager = PinManager(store)

        assertFalse(manager.clearPin())
    }
}

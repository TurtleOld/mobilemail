package com.mobilemail.data.security

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.SecretKey

class KeystoreSecureStoreFailClosedTest {

    // Fakes at the SharedPreferences and SecureKeyProvider boundaries:
    // exercises real KeystoreSecureStore format parsing, key lookup, and XML integrity checks on the JVM.

    private val validFormattedCiphertext: String = run {
        val iv = Base64.getEncoder().encodeToString(ByteArray(12) { 1 })
        val payload = Base64.getEncoder().encodeToString(ByteArray(24) { 2 })
        "$iv:$payload"
    }

    @Test
    fun `missing keystore key on valid ciphertext fails closed`() {
        val prefs = InMemorySharedPreferences(mutableMapOf("pin_hash" to validFormattedCiphertext))
        var keyLookups = 0
        val keyProvider = object : SecureKeyProvider {
            override fun getExistingKey(): SecretKey? {
                keyLookups++
                return null
            }

            override fun getOrCreateKey(): SecretKey = error("Must not create key during read")
        }
        val store = KeystoreSecureStore(prefs = prefs, keyProvider = keyProvider)
        val manager = PinManager(store)

        val readResult = store.readString("pin_hash")
        val configState = manager.readConfigState()

        assertEquals(2, keyLookups)
        assertTrue(readResult is SecureReadResult.Failure)
        assertEquals("Encryption key is missing", (readResult as SecureReadResult.Failure).reason)
        assertTrue(configState is PinConfigState.Unreadable)
        assertTrue(manager.isPinEnabled())
    }

    @Test
    fun `keystore exception on valid ciphertext preserves cause and fails closed`() {
        val cause = UnrecoverableKeyException("Keystore key invalidated")
        val prefs = InMemorySharedPreferences(mutableMapOf("pin_hash" to validFormattedCiphertext))
        val keyProvider = object : SecureKeyProvider {
            override fun getExistingKey(): SecretKey? = throw cause
            override fun getOrCreateKey(): SecretKey = error("Must not create key during read")
        }
        val store = KeystoreSecureStore(prefs = prefs, keyProvider = keyProvider)
        val manager = PinManager(store)

        val readResult = store.readString("pin_hash")
        val configState = manager.readConfigState()

        assertTrue(readResult is SecureReadResult.Failure)
        assertEquals(cause, (readResult as SecureReadResult.Failure).error)
        assertTrue(configState is PinConfigState.Unreadable)
        assertEquals(cause, (configState as PinConfigState.Unreadable).error)
        assertTrue(manager.isPinEnabled())
    }

    @Test
    fun `corrupted shared prefs xml with empty map fails closed`() {
        val tempFile = Files.createTempFile("pin_prefs_corrupted", ".xml").toFile()
        try {
            tempFile.writeText("<map><string name=\"pin_hash\">broken")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                integrityCheck = { verifySharedPrefsXmlIntegrity(tempFile) }
            )
            val manager = PinManager(store)

            assertTrue(store.readString("pin_hash") is SecureReadResult.Failure)
            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)
            assertTrue(manager.isPinEnabled())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `corrupted shared prefs xml cleared via clearPin reports disabled`() {
        val tempFile = Files.createTempFile("pin_prefs_reset", ".xml").toFile()
        try {
            tempFile.writeText("<map><string name=\"pin_hash\">broken")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                backingFile = tempFile
            )
            val manager = PinManager(store)

            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)

            assertTrue(manager.clearPin())

            assertEquals(PinConfigState.Disabled, manager.readConfigState())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `unknown xml tag inside map fails closed`() {
        val tempFile = Files.createTempFile("pin_prefs_unknown_tag", ".xml").toFile()
        try {
            tempFile.writeText("<map><unknown name=\"x\" /></map>")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                backingFile = tempFile
            )
            val manager = PinManager(store)

            val result = store.readString("pin_hash")
            assertTrue(result is SecureReadResult.Failure)
            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `non-empty valid xml with empty loaded prefs map fails closed`() {
        val tempFile = Files.createTempFile("pin_prefs_not_loaded", ".xml").toFile()
        try {
            tempFile.writeText("<map><string name=\"pin_hash\">abc</string></map>")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                backingFile = tempFile
            )
            val manager = PinManager(store)

            val result = store.readString("pin_hash")
            assertTrue(result is SecureReadResult.Failure)
            assertEquals("SharedPreferences failed to load XML entries", (result as SecureReadResult.Failure).reason)
            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `empty existing shared prefs xml fails closed`() {
        val tempFile = Files.createTempFile("pin_prefs_empty", ".xml").toFile()
        try {
            tempFile.writeText("")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                integrityCheck = { verifySharedPrefsXmlIntegrity(tempFile) }
            )
            val manager = PinManager(store)

            assertTrue(store.readString("pin_hash") is SecureReadResult.Failure)
            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)
            assertTrue(manager.isPinEnabled())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `unexpected xml root tag fails closed`() {
        val tempFile = Files.createTempFile("pin_prefs_wrong_root", ".xml").toFile()
        try {
            tempFile.writeText("<not-a-map />")
            val store = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                integrityCheck = { verifySharedPrefsXmlIntegrity(tempFile) }
            )
            val manager = PinManager(store)

            val result = store.readString("pin_hash")
            assertTrue(result is SecureReadResult.Failure)
            assertEquals("Unexpected SharedPreferences XML format", (result as SecureReadResult.Failure).reason)
            assertTrue(manager.readConfigState() is PinConfigState.Unreadable)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `missing xml file and valid empty map report disabled`() {
        val missingFile = File(Files.createTempDirectory("pin_prefs_missing").toFile(), "absent.xml")
        val missingStore = KeystoreSecureStore(
            prefs = InMemorySharedPreferences(),
            keyProvider = UnusedKeyProvider,
            integrityCheck = { verifySharedPrefsXmlIntegrity(missingFile) }
        )
        assertEquals(SecureReadResult.Missing, missingStore.readString("pin_hash"))
        assertEquals(PinConfigState.Disabled, PinManager(missingStore).readConfigState())

        val validEmptyFile = Files.createTempFile("pin_prefs_valid_empty", ".xml").toFile()
        try {
            validEmptyFile.writeText("<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map />")
            val validStore = KeystoreSecureStore(
                prefs = InMemorySharedPreferences(),
                keyProvider = UnusedKeyProvider,
                integrityCheck = { verifySharedPrefsXmlIntegrity(validEmptyFile) }
            )
            assertEquals(SecureReadResult.Missing, validStore.readString("pin_hash"))
            assertEquals(PinConfigState.Disabled, PinManager(validStore).readConfigState())
        } finally {
            validEmptyFile.delete()
            missingFile.parentFile?.delete()
        }
    }

    private object UnusedKeyProvider : SecureKeyProvider {
        override fun getExistingKey(): SecretKey? = error("Key provider should not be called")
        override fun getOrCreateKey(): SecretKey = error("Key provider should not be called")
    }

    private class InMemorySharedPreferences(
        private val data: MutableMap<String, Any?> = mutableMapOf()
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = InMemoryEditor(data)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private class InMemoryEditor(
        private val data: MutableMap<String, Any?>
    ) : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) removals.add(key)
        }

        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) data.clear()
            removals.forEach { data.remove(it) }
            data.putAll(pending)
        }
    }
}

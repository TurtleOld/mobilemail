package com.mobilemail.data.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class KeystoreSecureStoreTest {

    private lateinit var context: Context
    private lateinit var prefsName: String
    private lateinit var keyAlias: String
    private lateinit var store: KeystoreSecureStore

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        prefsName = "keystore_store_test_${UUID.randomUUID()}"
        keyAlias = "keystore_alias_test_${UUID.randomUUID()}"
        store = KeystoreSecureStore(
            context = context,
            prefsName = prefsName,
            keyAlias = keyAlias
        )
    }

    @Test
    fun putAndGetString_roundTrip() {
        store.putString("token", "secret-value")

        assertEquals("secret-value", store.getString("token"))
        assertTrue(store.contains("token"))
    }

    @Test
    fun putNull_removesValue() {
        store.putString("token", "secret-value")
        store.putString("token", null)

        assertNull(store.getString("token"))
        assertFalse(store.contains("token"))
    }

    @Test
    fun primitiveAccessors_roundTrip() {
        store.putInt("attempts", 5)
        store.putLong("expiresAt", 123456789L)
        store.putBoolean("enabled", true)

        assertEquals(5, store.getInt("attempts"))
        assertEquals(123456789L, store.getLong("expiresAt"))
        assertEquals(true, store.getBoolean("enabled"))
    }

    @Test
    fun getString_returnsNullOnCorruptedCiphertext() {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putString("broken", "invalid-payload")
            .apply()

        assertNull(store.getString("broken"))
    }

    @Test
    fun readString_distinguishesMissingFromCorruptedCiphertext() {
        assertTrue(store.readString("absent") is SecureReadResult.Missing)

        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putString("broken", "invalid-payload")
            .apply()

        assertTrue(store.readString("broken") is SecureReadResult.Failure)
    }

    @Test
    fun readString_returnsFailureWhenKeystoreKeyIsDeleted() {
        store.putString("pin_hash", "secret-hash")

        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry(keyAlias)

        val result = store.readString("pin_hash")
        assertTrue(result is SecureReadResult.Failure)
        assertEquals("Encryption key is missing", (result as SecureReadResult.Failure).reason)
    }

    @Test
    fun readString_returnsMissingForValidEmptyXmlAndAfterRemovingKey() {
        val prefsFile = File(context.applicationInfo.dataDir, "shared_prefs/$prefsName.xml")
        prefsFile.parentFile?.mkdirs()
        prefsFile.writeText("<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map />")

        assertTrue(store.readString("pin_hash") is SecureReadResult.Missing)

        store.putString("pin_hash", "secret-hash")
        assertEquals("secret-hash", store.getString("pin_hash"))

        store.remove("pin_hash")
        assertTrue(store.readString("pin_hash") is SecureReadResult.Missing)
    }
}

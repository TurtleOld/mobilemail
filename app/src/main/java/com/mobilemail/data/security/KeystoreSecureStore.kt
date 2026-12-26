package com.mobilemail.data.security

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

sealed interface SecureReadResult<out T> {
    data class Value<T>(val value: T) : SecureReadResult<T>
    data object Missing : SecureReadResult<Nothing>
    data class Failure(val reason: String, val error: Throwable? = null) : SecureReadResult<Nothing>
}

interface SecureKeyValueStore {
    fun putString(key: String, value: String?)
    fun readString(key: String): SecureReadResult<String>
    fun putLong(key: String, value: Long?)
    fun readLong(key: String): SecureReadResult<Long>
    fun putInt(key: String, value: Int?)
    fun readInt(key: String): SecureReadResult<Int>
    fun putBoolean(key: String, value: Boolean?)
    fun readBoolean(key: String): SecureReadResult<Boolean>
    fun contains(key: String): Boolean
    fun remove(vararg keys: String)
    fun clear(): Boolean
    fun getString(key: String): String? = (readString(key) as? SecureReadResult.Value)?.value
    fun getLong(key: String): Long? = (readLong(key) as? SecureReadResult.Value)?.value
    fun getBoolean(key: String): Boolean? = (readBoolean(key) as? SecureReadResult.Value)?.value
    fun putBooleanSync(key: String, value: Boolean?): Boolean {
        putBoolean(key, value)
        return true
    }
    fun putStringSync(key: String, value: String?): Boolean {
        putString(key, value)
        return true
    }
}

interface SecureKeyProvider {
    fun getExistingKey(): SecretKey?
    fun getOrCreateKey(): SecretKey
}

private class AndroidKeystoreKeyProvider(
    private val keyAlias: String
) : SecureKeyProvider {
    override fun getExistingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(keyAlias, null) as? SecretKey
    }

    override fun getOrCreateKey(): SecretKey {
        val existing = getExistingKey()
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
    try {
        setFeature(name, value)
    } catch (_: Exception) {
        // Feature not supported by this XML parser implementation.
    }
}

private val ALLOWED_PREFS_TAGS = setOf("string", "int", "long", "float", "boolean", "set")

private fun validateSharedPrefsElement(element: Element): SecureReadResult<Unit> {
    val tag = element.tagName
    if (tag !in ALLOWED_PREFS_TAGS) {
        return SecureReadResult.Failure(reason = "Unexpected SharedPreferences XML tag: $tag")
    }
    if (!element.hasAttribute("name") || element.getAttribute("name").isBlank()) {
        return SecureReadResult.Failure(reason = "Missing SharedPreferences entry name")
    }
    val valueValid = when (tag) {
        "int" -> element.hasAttribute("value") && element.getAttribute("value").toIntOrNull() != null
        "long" -> element.hasAttribute("value") && element.getAttribute("value").toLongOrNull() != null
        "float" -> element.hasAttribute("value") && element.getAttribute("value").toFloatOrNull() != null
        "boolean" -> element.hasAttribute("value") && element.getAttribute("value").toBooleanStrictOrNull() != null
        else -> true
    }
    return if (valueValid) {
        SecureReadResult.Value(Unit)
    } else {
        SecureReadResult.Failure(reason = "Invalid SharedPreferences XML value for tag: $tag")
    }
}

private fun validateSharedPrefsRoot(
    root: Element?,
    prefsIsEmpty: Boolean
): SecureReadResult<Unit> {
    if (root?.tagName != "map") {
        return SecureReadResult.Failure(reason = "Unexpected SharedPreferences XML format")
    }
    val children = root.childNodes
    var elementCount = 0
    for (i in 0 until children.length) {
        val node = children.item(i)
        if (node.nodeType != Node.ELEMENT_NODE) continue
        elementCount++
        val validation = validateSharedPrefsElement(node as Element)
        if (validation is SecureReadResult.Failure) return validation
    }
    return if (elementCount > 0 && prefsIsEmpty) {
        SecureReadResult.Failure(reason = "SharedPreferences failed to load XML entries")
    } else {
        SecureReadResult.Value(Unit)
    }
}

internal fun verifySharedPrefsXmlIntegrity(
    prefsFile: File,
    prefsIsEmpty: Boolean = false
): SecureReadResult<Unit> {
    if (!prefsFile.exists()) {
        return SecureReadResult.Value(Unit)
    }
    if (!prefsFile.canRead()) {
        return SecureReadResult.Failure(reason = "SharedPreferences file is unreadable")
    }
    return try {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isExpandEntityReferences = false
            trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            trySetFeature("http://xml.org/sax/features/external-general-entities", false)
            trySetFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        validateSharedPrefsRoot(
            root = factory.newDocumentBuilder().parse(prefsFile).documentElement,
            prefsIsEmpty = prefsIsEmpty
        )
    } catch (e: Exception) {
        SecureReadResult.Failure(
            reason = e.message ?: "Corrupted SharedPreferences XML",
            error = e
        )
    }
}

class KeystoreSecureStore(
    private val prefs: SharedPreferences,
    private val keyProvider: SecureKeyProvider,
    private val backingFile: File? = null,
    private val integrityCheck: () -> SecureReadResult<Unit> = {
        backingFile?.let { verifySharedPrefsXmlIntegrity(it, prefsIsEmpty = prefs.all.isEmpty()) }
            ?: SecureReadResult.Value(Unit)
    }
) : SecureKeyValueStore, SecureStringStore {

    constructor(
        context: Context,
        prefsName: String,
        keyAlias: String
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
        keyProvider = AndroidKeystoreKeyProvider(keyAlias),
        backingFile = File(context.applicationContext.applicationInfo.dataDir, "shared_prefs/$prefsName.xml")
    )

    override fun putString(key: String, value: String?) {
        if (value == null) {
            prefs.edit { remove(key) }
            return
        }
        prefs.edit { putString(key, encrypt(value)) }
    }

    override fun putStringSync(key: String, value: String?): Boolean {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(key)
        } else {
            editor.putString(key, encrypt(value))
        }
        return editor.commit()
    }

    override fun readString(key: String): SecureReadResult<String> {
        val raw = try {
            if (!prefs.contains(key)) {
                return when (val integrity = integrityCheck()) {
                    is SecureReadResult.Value -> SecureReadResult.Missing
                    is SecureReadResult.Missing -> SecureReadResult.Missing
                    is SecureReadResult.Failure -> integrity
                }
            }
            prefs.getString(key, null)
                ?: return SecureReadResult.Failure(reason = "Encrypted entry is empty")
        } catch (e: Exception) {
            return SecureReadResult.Failure(
                reason = e.message ?: e.javaClass.simpleName,
                error = e
            )
        }
        return decryptResult(raw)
    }

    override fun getString(key: String): String? {
        return (readString(key) as? SecureReadResult.Value)?.value
    }

    override fun putLong(key: String, value: Long?) {
        putString(key, value?.toString())
    }

    override fun readLong(key: String): SecureReadResult<Long> =
        readString(key).mapValue("Invalid long value") { it.toLongOrNull() }

    override fun getLong(key: String): Long? {
        return (readLong(key) as? SecureReadResult.Value)?.value
    }

    override fun putInt(key: String, value: Int?) {
        putString(key, value?.toString())
    }

    override fun readInt(key: String): SecureReadResult<Int> =
        readString(key).mapValue("Invalid integer value") { it.toIntOrNull() }

    fun getInt(key: String): Int? {
        return (readInt(key) as? SecureReadResult.Value)?.value
    }

    override fun putBoolean(key: String, value: Boolean?) {
        putBooleanSync(key, value)
    }

    override fun putBooleanSync(key: String, value: Boolean?): Boolean {
        val editor = prefs.edit()
        if (value == null) {
            editor.remove(key)
        } else {
            editor.putString(key, encrypt(value.toString()))
        }
        return editor.commit()
    }

    override fun readBoolean(key: String): SecureReadResult<Boolean> =
        readString(key).mapValue("Invalid boolean value") { it.toBooleanStrictOrNull() }

    override fun getBoolean(key: String): Boolean? {
        return (readBoolean(key) as? SecureReadResult.Value)?.value
    }

    override fun contains(key: String): Boolean = prefs.contains(key)

    override fun remove(vararg keys: String) {
        prefs.edit { keys.forEach { remove(it) } }
    }

    override fun clear(): Boolean {
        val committed = try {
            prefs.edit().clear().commit()
        } catch (_: Exception) {
            false
        }
        val file = backingFile ?: return committed
        if (!file.exists()) return committed
        val integrity = verifySharedPrefsXmlIntegrity(file, prefsIsEmpty = prefs.all.isEmpty())
        if (integrity is SecureReadResult.Value) return committed
        return file.delete()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        val ivBase64 = Base64.getEncoder().encodeToString(iv)
        val payloadBase64 = Base64.getEncoder().encodeToString(encrypted)
        return "$ivBase64:$payloadBase64"
    }

    private fun decryptResult(encryptedValue: String): SecureReadResult<String> {
        val parts = encryptedValue.split(":", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return SecureReadResult.Failure(reason = "Malformed encrypted entry")
        }
        return try {
            val key = keyProvider.getExistingKey()
                ?: return SecureReadResult.Failure(reason = "Encryption key is missing")
            val iv = Base64.getMimeDecoder().decode(parts[0])
            val payload = Base64.getMimeDecoder().decode(parts[1])
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)
            SecureReadResult.Value(String(cipher.doFinal(payload), StandardCharsets.UTF_8))
        } catch (e: Exception) {
            SecureReadResult.Failure(
                reason = e.message ?: e.javaClass.simpleName,
                error = e
            )
        }
    }

    private inline fun <T> SecureReadResult<String>.mapValue(
        invalidReason: String,
        parse: (String) -> T?
    ): SecureReadResult<T> = when (this) {
        is SecureReadResult.Missing -> SecureReadResult.Missing
        is SecureReadResult.Failure -> this
        is SecureReadResult.Value -> parse(value)?.let { SecureReadResult.Value(it) }
            ?: SecureReadResult.Failure(reason = invalidReason)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_LENGTH_BITS = 128
    }
}

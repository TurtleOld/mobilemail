package com.mobilemail.data.security

import java.io.File
import org.json.JSONObject

/**
 * Файловое строковое хранилище для тестов: новый экземпляр читает те же данные с диска,
 * поэтому проверяет реальную границу перезапуска [SecureComposeDraftStore].
 */
class FileBackedSecureStringStore(private val file: File) : SecureStringStore {
    override fun putString(key: String, value: String?) {
        if (value == null) {
            remove(key)
            return
        }
        val values = read().toMutableMap()
        values[key] = value
        write(values)
    }

    override fun getString(key: String): String? = read()[key]

    override fun remove(vararg keys: String) {
        val values = read().toMutableMap()
        var changed = false
        keys.forEach { key ->
            if (values.remove(key) != null) changed = true
        }
        if (changed) write(values)
    }

    override fun clear(): Boolean {
        return !file.exists() || file.delete()
    }

    private fun read(): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return runCatching {
            val json = JSONObject(file.readText())
            val result = linkedMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                result[key] = json.getString(key)
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun write(values: Map<String, String>) {
        file.parentFile?.mkdirs()
        val json = JSONObject()
        values.forEach { (key, value) -> json.put(key, value) }
        file.writeText(json.toString())
    }
}

package com.mobilemail.data.security

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/**
 * Файловое строковое хранилище для тестов: новый экземпляр читает те же данные с диска,
 * поэтому проверяет реальную границу перезапуска [SecureComposeDraftStore].
 */
class FileBackedSecureStringStore(private val file: File) : SecureStringStore {
    // Новые экземпляры открывают тот же файл при имитации перезапуска, поэтому
    // чтение и запись должны быть сериализованы по пути файла, а не по экземпляру.
    private val lock: Any = lockFor(file)

    override fun putString(key: String, value: String?) {
        synchronized(lock) {
            if (value == null) {
                remove(key)
                return
            }
            val values = read().toMutableMap()
            values[key] = value
            write(values)
        }
    }

    override fun getString(key: String): String? = synchronized(lock) { read()[key] }

    override fun remove(vararg keys: String) {
        synchronized(lock) {
            val values = read().toMutableMap()
            var changed = false
            keys.forEach { key ->
                if (values.remove(key) != null) changed = true
            }
            if (changed) write(values)
        }
    }

    override fun clear(): Boolean =
        synchronized(lock) { !file.exists() || file.delete() }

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
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json.toString())
        Files.move(
            temp.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    }

    private companion object {
        private val locks = HashMap<String, Any>()

        private fun lockFor(file: File): Any = synchronized(locks) {
            locks.getOrPut(file.absoluteFile.normalize().path) { Any() }
        }
    }
}

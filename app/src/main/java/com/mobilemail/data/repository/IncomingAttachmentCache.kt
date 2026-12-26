package com.mobilemail.data.repository

import android.content.Context
import com.mobilemail.util.isPathInsideDirectory
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Локальный кэш входящих вложений по паре аккаунт + blobId.
 *
 * Каждый аккаунт хранит файлы в собственном каталоге. Загрузка идёт во временный
 * файл и попадает в кэш только после атомарного переименования, поэтому
 * оборванная загрузка не оставляет в кэше недописанный файл.
 */
class IncomingAttachmentCache(
    private val root: File,
    private val legacyRoot: File? = null
) {

    data class PendingDownload(val target: File, val temporary: File)

    private val lock = rootLocks.computeIfAbsent(root.pathKey()) { ReentrantLock() }

    fun cachedFile(accountKey: String, blobId: String): File? = lock.withLock {
        val dir = blobDir(accountKey, blobId)
        dir.listFiles { file -> file.isFile && !isTemporary(file) }?.firstOrNull()
    }

    fun beginDownload(accountKey: String, blobId: String, filename: String): PendingDownload = lock.withLock {
        val dir = blobDir(accountKey, blobId).apply { mkdirs() }
        val staleBefore = System.currentTimeMillis() - STALE_TEMP_MILLIS
        dir.listFiles { file -> isTemporary(file) && file.lastModified() < staleBefore }?.forEach { it.delete() }
        val target = File(dir, safeFilename(filename))
        val temporary = File(dir, "$TEMP_PREFIX${UUID.randomUUID()}$TEMP_SUFFIX")
        check(isPathInsideDirectory(dir, target)) { "Path traversal detected for attachment target" }
        check(isPathInsideDirectory(dir, temporary)) { "Path traversal detected for attachment temp file" }
        PendingDownload(target, temporary)
    }

    fun commit(pending: PendingDownload) = lock.withLock {
        check(isPathInsideDirectory(root, pending.target)) { "Path traversal detected for attachment target" }
        check(isPathInsideDirectory(root, pending.temporary)) { "Path traversal detected for attachment temp file" }
        try {
            Files.move(
                pending.temporary.toPath(),
                pending.target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                pending.temporary.toPath(),
                pending.target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    fun discard(pending: PendingDownload) = lock.withLock {
        pending.temporary.delete()
        pending.temporary.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
    }

    fun clearAccount(accountKey: String) = lock.withLock {
        val dir = accountDir(accountKey)
        dir.deleteRecursively()
        check(!dir.exists()) { "Не удалось очистить кэш вложений" }
        deleteLegacyRootFiles()
    }

    fun clearAll() = lock.withLock {
        root.deleteRecursively()
        check(!root.exists()) { "Не удалось очистить кэш вложений" }
        deleteLegacyRootFiles()
    }

    private fun deleteLegacyRootFiles() {
        legacyRoot?.listFiles { file -> file.isFile }?.forEach { file ->
            file.delete()
            check(!file.exists()) { "Не удалось очистить кэш вложений" }
        }
    }

    private fun isTemporary(file: File): Boolean =
        file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX)

    private fun blobDir(accountKey: String, blobId: String): File {
        val dir = File(accountDir(accountKey), sha256(blobId))
        check(isPathInsideDirectory(root, dir)) { "Path traversal detected for attachment directory" }
        return dir
    }

    private fun accountDir(accountKey: String): File = File(root, sha256(accountKey))

    private fun File.pathKey(): String = runCatching { canonicalPath }.getOrElse { absolutePath }

    internal fun sanitizeFilename(filename: String): String = safeFilename(filename)

    private fun safeFilename(filename: String): String {
        val withoutControls = filename.replace(CONTROL_CHARS, "")
        val baseName = withoutControls.substringAfterLast('/').substringAfterLast('\\').trim()
        val replaced = baseName
            .replace(DOUBLE_DOT_REGEX, "_")
            .replace(INVALID_NAME_CHARS, "_")
            .trim('.')
            .take(MAX_FILENAME_LENGTH)
        if (replaced.isBlank()) return DEFAULT_FILENAME

        val dotIndex = replaced.lastIndexOf('.')
        return if (dotIndex > 0 && dotIndex < replaced.lastIndex) {
            val stem = replaced.substring(0, dotIndex).trim('.').ifBlank { DEFAULT_STEM }
            val ext = replaced.substring(dotIndex + 1)
                .replace(INVALID_EXT_CHARS, "")
                .take(MAX_EXTENSION_LENGTH)
            if (ext.isBlank()) stem else "$stem.$ext"
        } else {
            replaced.trim('.').ifBlank { DEFAULT_FILENAME }
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }

    private companion object {
        val rootLocks = ConcurrentHashMap<String, ReentrantLock>()
        val CONTROL_CHARS = Regex("[\\u0000-\\u001F\\u007F]")
        val DOUBLE_DOT_REGEX = Regex("\\.{2,}")
        val INVALID_NAME_CHARS = Regex("[^A-Za-z0-9._-]")
        val INVALID_EXT_CHARS = Regex("[^A-Za-z0-9]")
        const val DEFAULT_STEM = "attachment"
        const val DEFAULT_FILENAME = "attachment.bin"
        const val TEMP_PREFIX = ".download-"
        const val TEMP_SUFFIX = ".tmp"
        const val STALE_TEMP_MILLIS = 60 * 60 * 1000L
        const val MAX_FILENAME_LENGTH = 120
        const val MAX_EXTENSION_LENGTH = 16
    }
}

object IncomingAttachmentStorage {
    internal const val DIRECTORY = "incoming_attachments"

    fun forContext(context: Context): IncomingAttachmentCache =
        IncomingAttachmentCache(
            root = File(context.cacheDir, DIRECTORY),
            legacyRoot = context.cacheDir
        )
}

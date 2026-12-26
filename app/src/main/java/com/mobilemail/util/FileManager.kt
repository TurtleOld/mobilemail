package com.mobilemail.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object FileManager {
    suspend fun saveToDownloads(
        context: Context,
        filename: String,
        sourceFile: File,
        mimeType: String = "application/octet-stream"
    ): com.mobilemail.domain.common.Result<Uri> = withContext(Dispatchers.IO) {
        com.mobilemail.domain.common.runCatchingSuspend {
            val uri = saveToDownloadsApi29Plus(context, filename, sourceFile, mimeType)
            Log.d("FileManager", "Файл сохранен: $uri")
            uri
        }
    }

    private suspend fun saveToDownloadsApi29Plus(
        context: Context,
        filename: String,
        sourceFile: File,
        mimeType: String
    ): Uri = saveToDownloadsWithStorage(
        storage = AndroidDownloadsStorage(context),
        filename = filename,
        sourceFile = sourceFile,
        mimeType = mimeType
    )

    fun getFilePath(context: Context, uri: Uri): String {
        return getFilePathApi29Plus(context, uri)
    }

    private fun getFilePathApi29Plus(context: Context, uri: Uri): String {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
        return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val filename = cursor.getString(nameIndex)
                "${Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)}/$filename"
            } else {
                uri.toString()
            }
        } ?: uri.toString()
    }

    suspend fun getCacheUri(
        context: Context,
        cachedFile: File
    ): com.mobilemail.domain.common.Result<Uri> = withContext(Dispatchers.IO) {
        com.mobilemail.domain.common.runCatchingSuspend {
            val attachmentsDir = File(context.cacheDir, com.mobilemail.data.repository.IncomingAttachmentStorage.DIRECTORY)
            check(isPathInsideDirectory(attachmentsDir, cachedFile)) {
                "Path traversal detected"
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cachedFile
            )
        }
    }
}

internal fun isPathInsideDirectory(baseDir: File, targetFile: File): Boolean {
    val canonicalBase = baseDir.canonicalFile
    val canonicalTarget = targetFile.canonicalFile
    val prefix = canonicalBase.path.let {
        if (it.endsWith(File.separator)) it else it + File.separator
    }
    return canonicalTarget.path.startsWith(prefix)
}

internal interface DownloadsStorage<T> {
    fun insert(displayName: String, mimeType: String): T?
    fun openOutputStream(target: T): OutputStream?
    fun publish(target: T): Int
    fun delete(target: T)
}

internal suspend fun <T> saveToDownloadsWithStorage(
    storage: DownloadsStorage<T>,
    filename: String,
    sourceFile: File,
    mimeType: String
): T {
    val target = storage.insert(filename, mimeType)
        ?: error("Не удалось создать файл в Downloads")
    try {
        val output = storage.openOutputStream(target)
            ?: error("Не удалось открыть файл в Downloads")
        output.use { out ->
            sourceFile.inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val updated = storage.publish(target)
        check(updated > 0) { "Не удалось опубликовать файл в Downloads" }
    } catch (e: Throwable) {
        try {
            storage.delete(target)
        } catch (cleanupError: Throwable) {
            e.addSuppressed(cleanupError)
            Log.w("FileManager", "Не удалось удалить файл в Downloads", cleanupError)
        }
        throw e
    }
    return target
}

private class AndroidDownloadsStorage(private val context: Context) : DownloadsStorage<Uri> {
    override fun insert(displayName: String, mimeType: String): Uri? {
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        var uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
        if (uri == null) {
            val nameWithoutExt = displayName.substringBeforeLast(".")
            val ext = displayName.substringAfterLast(".", "")
            var counter = 1
            do {
                contentValues.put(MediaStore.MediaColumns.DISPLAY_NAME, "$nameWithoutExt ($counter).$ext")
                uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                counter++
            } while (uri == null && counter < MAX_DOWNLOAD_NAME_ATTEMPTS)
        }
        return uri
    }

    override fun openOutputStream(target: Uri): OutputStream? =
        context.contentResolver.openOutputStream(target)

    override fun publish(target: Uri): Int {
        val publishValues = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        return context.contentResolver.update(target, publishValues, null, null)
    }

    override fun delete(target: Uri) {
        val deleted = context.contentResolver.delete(target, null, null)
        if (deleted == 0) {
            Log.w("FileManager", "Не удалось удалить файл в Downloads: $target")
        }
    }

    private companion object {
        const val MAX_DOWNLOAD_NAME_ATTEMPTS = 100
    }
}

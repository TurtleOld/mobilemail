package com.mobilemail.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `publishes complete file after source is copied`() = runBlocking {
        val expected = "attachment-content".repeat(100).toByteArray()
        val source = temporaryFolder.newFile("source.bin").apply { writeBytes(expected) }
        val storage = RecordingStorage()

        val result = saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")

        assertEquals("uri-1", result)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "publish:uri-1"), storage.events)
        assertArrayEquals(expected, storage.publishedBytes)
        assertFalse(storage.deleted)
    }

    @Test
    fun `deletes unfinished download when source read fails`() = runBlocking {
        val source = File(temporaryFolder.root, "missing.bin")
        val storage = RecordingStorage()

        val result = runCatching {
            saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
        }

        assertTrue(result.isFailure)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "delete:uri-1"), storage.events)
        assertTrue(storage.deleted)
        assertNull(storage.publishedBytes)
    }

    @Test
    fun `fails clearly and deletes unfinished download when output stream is unavailable`() = runBlocking {
        val source = temporaryFolder.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val storage = RecordingStorage(outputFactory = { null })

        val result = runCatching {
            saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
        }

        assertEquals("Не удалось открыть файл в Downloads", result.exceptionOrNull()?.message)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "delete:uri-1"), storage.events)
        assertTrue(storage.deleted)
        assertNull(storage.publishedBytes)
    }

    @Test
    fun `deletes unfinished download when writing fails`() = runBlocking {
        val source = temporaryFolder.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val storage = RecordingStorage(outputFactory = { FailingOutputStream() })

        val result = runCatching {
            saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
        }

        assertTrue(result.isFailure)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "delete:uri-1"), storage.events)
        assertTrue(storage.deleted)
        assertNull(storage.publishedBytes)
    }

    @Test
    fun `preserves original failure when cleanup delete fails`() = runBlocking {
        val source = temporaryFolder.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val cleanupError = IllegalStateException("delete failed")
        val storage = RecordingStorage(
            outputFactory = { FailingOutputStream() },
            deleteError = cleanupError
        )

        val result = runCatching {
            saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
        }

        val failure = result.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("disk full", failure?.message)
        assertEquals(listOf(cleanupError), failure?.suppressedExceptions)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "delete:uri-1"), storage.events)
    }

    @Test
    fun `deletes unfinished download when publish fails`() = runBlocking {
        val source = temporaryFolder.newFile("source.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val storage = RecordingStorage(publishResult = 0)

        val result = runCatching {
            saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
        }

        assertTrue(result.isFailure)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "publish:uri-1", "delete:uri-1"), storage.events)
        assertTrue(storage.deleted)
    }

    @Test
    fun `cancellation stops copy, deletes unfinished download and rethrows cancellation`() = runBlocking {
        val source = temporaryFolder.newFile("source.bin").apply {
            writeBytes(ByteArray(DEFAULT_BUFFER_SIZE * 3) { 7 })
        }
        lateinit var job: Job
        var observed: Throwable? = null
        val storage = RecordingStorage(onFirstWrite = { job.cancel() })
        job = launch(start = CoroutineStart.LAZY) {
            try {
                saveToDownloadsWithStorage(storage, "file.pdf", source, "application/pdf")
            } catch (e: CancellationException) {
                observed = e
                throw e
            }
        }
        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(observed is CancellationException)
        assertEquals(listOf("insert:file.pdf", "open:uri-1", "delete:uri-1"), storage.events)
        assertTrue(storage.deleted)
        assertNull(storage.publishedBytes)
        assertTrue(storage.closedBytes!!.size < source.length().toInt())
    }

    @Test
    fun `isPathInsideDirectory enforces separator boundary and rejects traversal`() {
        val base = temporaryFolder.newFolder("incoming_attachments")
        val inside = File(base, "sub/file.pdf")
        val siblingPrefix = File(temporaryFolder.root, "incoming_attachments_evil/file.pdf")
        val traversed = File(base, "../secret.txt")

        assertTrue(isPathInsideDirectory(base, inside))
        assertFalse(isPathInsideDirectory(base, siblingPrefix))
        assertFalse(isPathInsideDirectory(base, traversed))
    }

    private class RecordingStorage(
        private val outputFactory: () -> OutputStream? = { ByteArrayOutputStream() },
        private val publishResult: Int = 1,
        private val onFirstWrite: (() -> Unit)? = null,
        private val deleteError: Throwable? = null
    ) : DownloadsStorage<String> {
        val events = mutableListOf<String>()
        var closedBytes: ByteArray? = null
        var publishedBytes: ByteArray? = null
        var deleted = false

        override fun insert(displayName: String, mimeType: String): String {
            events += "insert:$displayName"
            return "uri-1"
        }

        override fun openOutputStream(target: String): OutputStream? {
            events += "open:$target"
            val delegate = outputFactory() ?: return null
            return object : OutputStream() {
                private var wroteOnce = false

                override fun write(b: Int) {
                    triggerCancellation()
                    delegate.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    triggerCancellation()
                    delegate.write(b, off, len)
                }

                private fun triggerCancellation() {
                    if (!wroteOnce) {
                        wroteOnce = true
                        onFirstWrite?.invoke()
                    }
                }

                override fun flush() = delegate.flush()

                override fun close() {
                    delegate.close()
                    if (delegate is ByteArrayOutputStream) {
                        closedBytes = delegate.toByteArray()
                    }
                }
            }
        }

        override fun publish(target: String): Int {
            events += "publish:$target"
            if (publishResult > 0) {
                publishedBytes = closedBytes
            }
            return publishResult
        }

        override fun delete(target: String) {
            events += "delete:$target"
            deleteError?.let { throw it }
            deleted = true
        }
    }

    private class FailingOutputStream(
        private val bytesBeforeFailure: Int = 2
    ) : OutputStream() {
        private var written = 0

        override fun write(b: Int) {
            if (written >= bytesBeforeFailure) {
                throw IOException("disk full")
            }
            written++
        }
    }
}

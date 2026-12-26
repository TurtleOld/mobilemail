package com.mobilemail.data.repository

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncomingAttachmentCacheTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var root: File
    private lateinit var cache: IncomingAttachmentCache

    @Before
    fun setUp() {
        root = temporaryFolder.newFolder("incoming")
        cache = IncomingAttachmentCache(root)
    }

    @Test
    fun `commit makes completed download visible by blob id`() {
        val pending = cache.beginDownload("account-a", "blob-1", "report.pdf")
        pending.temporary.writeBytes(byteArrayOf(1, 2, 3))

        cache.commit(pending)

        val cached = cache.cachedFile("account-a", "blob-1")
        assertNotNull(cached)
        assertTrue(cached!!.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `temporary file is not returned as cached`() {
        val pending = cache.beginDownload("account-a", "blob-1", "report.pdf")
        pending.temporary.writeBytes(byteArrayOf(1))

        assertNull(cache.cachedFile("account-a", "blob-1"))
    }

    @Test
    fun `clear account removes only that account cache`() {
        val first = cache.beginDownload("account-a", "blob-1", "a.pdf").also {
            it.temporary.writeBytes(byteArrayOf(1))
            cache.commit(it)
        }
        val second = cache.beginDownload("account-b", "blob-1", "b.pdf").also {
            it.temporary.writeBytes(byteArrayOf(2))
            cache.commit(it)
        }

        cache.clearAccount("account-a")

        assertNull(cache.cachedFile("account-a", "blob-1"))
        assertNotNull(cache.cachedFile("account-b", "blob-1"))
        assertFalse(first.target.exists())
        assertTrue(second.target.exists())
    }

    @Test
    fun `clear all removes every account cache`() {
        val pending = cache.beginDownload("account-a", "blob-1", "a.pdf")
        pending.temporary.writeBytes(byteArrayOf(1))
        cache.commit(pending)

        cache.clearAll()

        assertNull(cache.cachedFile("account-a", "blob-1"))
        assertFalse(root.exists())
    }

    @Test
    fun `clear account from another cache instance invalidates in-flight download`() {
        val pending = cache.beginDownload("account-a", "blob-1", "a.pdf")
        pending.temporary.writeBytes(byteArrayOf(1))

        IncomingAttachmentCache(root).clearAccount("account-a")

        assertTrue(runCatching { cache.commit(pending) }.isFailure)
        assertNull(cache.cachedFile("account-a", "blob-1"))
        assertTrue(root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `begin download removes stale temporary file from aborted process`() {
        val pending = cache.beginDownload("account-a", "blob-1", "a.pdf")
        pending.temporary.writeBytes(byteArrayOf(1))
        pending.temporary.setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)

        cache.beginDownload("account-a", "blob-1", "a.pdf")

        assertFalse(pending.temporary.exists())
    }

    @Test
    fun `clear account removes legacy cache root files and keeps foreign subdirectories`() {
        val cacheRoot = temporaryFolder.newFolder("cacheRoot")
        val incomingRoot = File(cacheRoot, "incoming_attachments")
        val cache = IncomingAttachmentCache(incomingRoot, legacyRoot = cacheRoot)
        val legacyFile = File(cacheRoot, "legacy.pdf").apply { writeBytes(byteArrayOf(1)) }
        val foreignDir = File(cacheRoot, "foreign").apply { mkdirs() }
        val foreignFile = File(foreignDir, "keep.txt").apply { writeText("keep") }
        val cached = cache.beginDownload("account-b", "blob", "b.pdf").also {
            it.temporary.writeBytes(byteArrayOf(2))
            cache.commit(it)
        }

        cache.clearAccount("account-a")

        assertFalse(legacyFile.exists())
        assertTrue(foreignDir.exists())
        assertTrue(foreignFile.exists())
        assertNotNull(cache.cachedFile("account-b", "blob"))
        assertTrue(cached.target.exists())
    }

    @Test
    fun `clear all removes legacy cache root files and keeps foreign subdirectories`() {
        val cacheRoot = temporaryFolder.newFolder("cacheRootAll")
        val incomingRoot = File(cacheRoot, "incoming_attachments")
        val cache = IncomingAttachmentCache(incomingRoot, legacyRoot = cacheRoot)
        val legacyFile = File(cacheRoot, "legacy.pdf").apply { writeBytes(byteArrayOf(1)) }
        val foreignDir = File(cacheRoot, "foreign").apply { mkdirs() }
        val foreignFile = File(foreignDir, "keep.txt").apply { writeText("keep") }
        val pending = cache.beginDownload("account-b", "blob", "b.pdf")
        pending.temporary.writeBytes(byteArrayOf(2))
        cache.commit(pending)

        cache.clearAll()

        assertFalse(legacyFile.exists())
        assertTrue(foreignDir.exists())
        assertTrue(foreignFile.exists())
        assertFalse(incomingRoot.exists())
    }

    @Test
    fun `begin download neutralizes path traversal and control characters in filename`() {
        val pending = cache.beginDownload("account-a", "blob-trav", "../../etc/passwd\u0000.pdf")

        assertTrue(pending.target.canonicalPath.startsWith(root.canonicalPath + File.separator))
        assertFalse(pending.target.name.contains(".."))
        assertFalse(pending.target.name.contains('/'))
        assertFalse(pending.target.name.contains('\\'))
        assertFalse(pending.target.name.contains('\u0000'))
    }

    @Test
    fun `commit rejects target outside cache root including sibling prefix directory`() {
        val pending = cache.beginDownload("account-a", "blob-1", "a.pdf")
        pending.temporary.writeBytes(byteArrayOf(1))
        val siblingDir = temporaryFolder.newFolder("incoming_evil")
        val evilTarget = File(siblingDir, "escaped.bin")

        val result = runCatching {
            cache.commit(IncomingAttachmentCache.PendingDownload(target = evilTarget, temporary = pending.temporary))
        }

        assertTrue(result.isFailure)
        assertFalse(evilTarget.exists())
        assertTrue(pending.temporary.exists())
    }
}

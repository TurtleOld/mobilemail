package com.mobilemail.data.sync

import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QueuedAttachmentCleanupTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var store: AttachmentFileStore

    @Before
    fun setUp() {
        store = AttachmentFileStore(temporaryFolder.newFolder("queued_attachments"))
    }

    @Test
    fun `confirmed send releases the copy that no queue operation needs`() = runTest {
        val path = store.persist("account", "photo.jpg", byteArrayOf(1))
        val dao = FakePendingOperationDao(emptyList())

        QueuedAttachmentCleanup.deleteUnreferenced(dao, store, listOf(path))

        assertFalse(File(path).exists())
    }

    @Test
    fun `copy is kept while a pending send still references it`() = runTest {
        val path = store.persist("account", "photo.jpg", byteArrayOf(1))
        val dao = FakePendingOperationDao(listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload(path))))

        QueuedAttachmentCleanup.deleteUnreferenced(dao, store, listOf(path))

        assertTrue(File(path).exists())
    }

    @Test
    fun `copy is kept while a running send of an already uploaded attachment references it`() = runTest {
        val path = store.persist("account", "photo.jpg", byteArrayOf(1))
        val dao = FakePendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = OfflineQueueManager.TYPE_SEND,
                    payload = sendPayload(path, isUploaded = true),
                    status = OfflineQueueManager.STATUS_RUNNING
                )
            )
        )

        QueuedAttachmentCleanup.deleteUnreferenced(dao, store, listOf(path))

        assertTrue(File(path).exists())
    }

    @Test
    fun `copy is kept when another operation of the same account needs it`() = runTest {
        val path = store.persist("account", "photo.jpg", byteArrayOf(1))
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload(path)))
        )

        QueuedAttachmentCleanup.deleteUnreferenced(dao, store, listOf(path, "  ", null))

        assertTrue(File(path).exists())
    }

    @Test
    fun `blank paths are ignored without touching the queue`() = runTest {
        val dao = object : PendingOperationDao by FakePendingOperationDao(emptyList()) {
            override suspend fun getAll(): List<PendingOperationEntity> =
                error("blank paths must not read the queue")
        }

        QueuedAttachmentCleanup.deleteUnreferenced(dao, store, listOfNotNull(null, "", "   "))
    }

    @Test
    fun `orphans of cancelled drafts and deleted accounts are removed while active copies are kept`() = runTest {
        val accountKey = LocalAccountIdentity.of("https://mail.example.com", "user@example.com")
        val deletedAccountKey = LocalAccountIdentity.of("https://old.example.com", "old@example.com")
        val cancelledDraftPath = store.persist(accountKey, "cancelled.pdf", byteArrayOf(1))
        val deletedAccountPath = store.persist(deletedAccountKey, "old.pdf", byteArrayOf(2))
        val queuedPath = store.persist(accountKey, "queued.pdf", byteArrayOf(3))
        val activeDraftPath = store.persist(accountKey, "active.pdf", byteArrayOf(4))
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = sendPayload(queuedPath)))
        )

        QueuedAttachmentCleanup.deleteOrphans(dao, store, setOf(activeDraftPath))

        assertFalse(File(cancelledDraftPath).exists())
        assertFalse(File(deletedAccountPath).exists())
        assertTrue(File(queuedPath).exists())
        assertTrue(File(activeDraftPath).exists())
        assertFalse(File(deletedAccountPath).parentFile!!.exists())
    }
}

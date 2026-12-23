package com.mobilemail.data.security

import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.data.sync.FakePendingOperationDao
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.data.sync.operation
import com.mobilemail.data.sync.sendPayload
import com.mobilemail.domain.model.Attachment
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeDraftCleanupTest {

    @Test
    fun `clearAccount removes draft attachment files but keeps queued files`() = runTest {
        val dir = Files.createTempDirectory("compose-draft-cleanup-account").toFile()
        try {
            val attachmentStore = AttachmentFileStore(dir)
            val store = SecureComposeDraftStore(
                FileBackedSecureStringStore(File(dir, "drafts.json"))
            )
            val accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
            val draftPath = attachmentStore.persist("account-1", "draft.pdf", byteArrayOf(1))
            val queuedPath = attachmentStore.persist("account-1", "queued.pdf", byteArrayOf(2))
            store.save(
                accountKey,
                "new",
                StoredComposeDraft(
                    subject = "Тема",
                    attachments = listOf(pendingAttachment("local:1", "draft.pdf", draftPath))
                )
            )
            store.save(
                accountKey,
                "reply-token",
                StoredComposeDraft(
                    subject = "Re: Тема",
                    attachments = listOf(pendingAttachment("local:2", "queued.pdf", queuedPath))
                )
            )
            val dao = FakePendingOperationDao(
                listOf(
                    operation(
                        id = 1,
                        type = OfflineQueueManager.TYPE_SEND,
                        payload = sendPayload(localFilePath = queuedPath)
                    )
                )
            )
            val cleanup = ComposeDraftCleanup(
                store = store,
                releasePaths = { paths ->
                    QueuedAttachmentCleanup.deleteUnreferenced(dao, attachmentStore, paths)
                }
            )

            cleanup.clearAccount(accountKey)

            assertFalse(File(draftPath).exists())
            assertTrue(File(queuedPath).exists())
            assertNull(store.load(accountKey, "new"))
            assertNull(store.load(accountKey, "reply-token"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `clearAll removes draft files for every account and keeps queued files`() = runTest {
        val dir = Files.createTempDirectory("compose-draft-cleanup-all").toFile()
        try {
            val attachmentStore = AttachmentFileStore(dir)
            val store = SecureComposeDraftStore(
                FileBackedSecureStringStore(File(dir, "drafts.json"))
            )
            val firstAccount = LocalAccountIdentity.of(SERVER, "first@example.com")
            val secondAccount = LocalAccountIdentity.of(SERVER, "second@example.com")
            val firstPath = attachmentStore.persist("account-1", "first.pdf", byteArrayOf(1))
            val secondPath = attachmentStore.persist("account-2", "second.pdf", byteArrayOf(2))
            val queuedPath = attachmentStore.persist("account-1", "queued.pdf", byteArrayOf(3))
            store.save(
                firstAccount,
                "new",
                StoredComposeDraft(
                    subject = "Первый",
                    attachments = listOf(pendingAttachment("local:1", "first.pdf", firstPath))
                )
            )
            store.save(
                secondAccount,
                DEFAULT_DRAFT_KEY,
                StoredComposeDraft(
                    subject = "Второй",
                    attachments = listOf(
                        pendingAttachment("local:2", "second.pdf", secondPath),
                        pendingAttachment("local:3", "queued.pdf", queuedPath)
                    )
                )
            )
            val dao = FakePendingOperationDao(
                listOf(
                    operation(
                        id = 1,
                        type = OfflineQueueManager.TYPE_SEND,
                        payload = sendPayload(localFilePath = queuedPath)
                    )
                )
            )
            val cleanup = ComposeDraftCleanup(
                store = store,
                releasePaths = { paths ->
                    QueuedAttachmentCleanup.deleteUnreferenced(dao, attachmentStore, paths)
                }
            )

            cleanup.clearAll()

            assertFalse(File(firstPath).exists())
            assertFalse(File(secondPath).exists())
            assertTrue(File(queuedPath).exists())
            assertNull(store.load(firstAccount, "new"))
            assertNull(store.load(secondAccount, DEFAULT_DRAFT_KEY))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun pendingAttachment(id: String, filename: String, path: String): Attachment =
        Attachment(
            id = id,
            filename = filename,
            mime = "application/pdf",
            size = 1L,
            localFilePath = path,
            isUploaded = false
        )

    private companion object {
        const val SERVER = "https://mail.example.com"
        const val EMAIL = "user@example.com"
        const val DEFAULT_DRAFT_KEY = "new"
    }
}

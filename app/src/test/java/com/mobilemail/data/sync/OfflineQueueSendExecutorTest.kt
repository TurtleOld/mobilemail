package com.mobilemail.data.sync

import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.domain.repository.SendMessageResult
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class OfflineQueueSendExecutorTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var store: AttachmentFileStore
    private lateinit var accountKey: String

    @Before
    fun setUp() {
        store = AttachmentFileStore(temporaryFolder.newFolder("queued_attachments"))
        accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
    }

    @Test
    fun `retry after failed send reuses saved blob ids without reuploading`() = runTest {
        val path = store.persist(accountKey, "report.pdf", byteArrayOf(1, 2, 3))
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = payload(path)))
        )
        val repository = RecordingRepository().apply { sendFailure = IOException("связь оборвалась") }

        val firstResult = runAttempt(dao, repository)
        assertTrue(firstResult.isFailure)
        assertEquals(listOf("report.pdf"), repository.uploadedFiles)
        val afterFirst = dao.getById(1)!!.attachmentPayload()
        assertEquals("blob-report.pdf", afterFirst.getString("id"))
        assertTrue(afterFirst.getBoolean("isUploaded"))
        assertEquals(path, afterFirst.getString("localFilePath"))

        repository.sendFailure = null
        val secondResult = runAttempt(dao, repository)

        assertTrue(secondResult.isSuccess)
        assertEquals(listOf("report.pdf"), repository.uploadedFiles)
        val sentAttachment = repository.sentAttachments.last().single()
        assertEquals("blob-report.pdf", sentAttachment.id)
        assertTrue(sentAttachment.isUploaded)
    }

    @Test
    fun `already uploaded attachment is kept when the next upload fails`() = runTest {
        val firstPath = store.persist(accountKey, "first.pdf", byteArrayOf(1))
        val secondPath = store.persist(accountKey, "second.pdf", byteArrayOf(2))
        val dao = FakePendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = OfflineQueueManager.TYPE_SEND,
                    payload = payload(firstPath, secondPath)
                )
            )
        )
        val repository = RecordingRepository().apply { uploadFailureFor = "second.pdf" }

        val firstResult = runAttempt(dao, repository)
        assertTrue(firstResult.isFailure)
        val attachments = dao.getById(1)!!.attachmentPayloads()
        assertEquals("blob-first.pdf", attachments[0].getString("id"))
        assertTrue(attachments[0].getBoolean("isUploaded"))
        assertEquals("local:second.pdf", attachments[1].getString("id"))
        assertFalse(attachments[1].getBoolean("isUploaded"))

        repository.uploadFailureFor = null
        val secondResult = runAttempt(dao, repository)

        assertTrue(secondResult.isSuccess)
        assertEquals(listOf("first.pdf", "second.pdf"), repository.uploadedFiles)
        assertEquals(
            listOf("blob-first.pdf", "blob-second.pdf"),
            repository.sentAttachments.last().map { it.id }
        )
    }

    @Test
    fun `saving blob id does not restore an operation removed from the queue`() = runTest {
        val path = store.persist(accountKey, "report.pdf", byteArrayOf(1))
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = payload(path)))
        )
        val repository = RecordingRepository().apply {
            beforeUploadSuccess = { dao.deleteById(1) }
        }

        val result = runAttempt(dao, repository)

        assertTrue(result.isFailure)
        assertNull(dao.getById(1))
        assertTrue(dao.getAll().isEmpty())
        assertTrue(repository.sentAttachments.isEmpty())
    }

    @Test
    fun `queued send preserves cc bcc and thread headers`() = runTest {
        val payload = JSONObject(payload()).apply {
            put("cc", JSONArray().put("cc@example.com"))
            put("bcc", JSONArray().put("bcc@example.com"))
            put("inReplyTo", JSONArray().put("original@example.com"))
            put("references", JSONArray().put("root@example.com").put("original@example.com"))
        }.toString()
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = payload))
        )
        val repository = RecordingRepository()

        val result = runAttempt(dao, repository)

        assertTrue(result.isSuccess)
        assertEquals(listOf("cc@example.com"), repository.sentCc)
        assertEquals(listOf("bcc@example.com"), repository.sentBcc)
        assertEquals(listOf("original@example.com"), repository.sentInReplyTo)
        assertEquals(listOf("root@example.com", "original@example.com"), repository.sentReferences)
    }

    @Test
    fun `scheduled sendAt is stored in payload and forwarded on execution`() = runTest {
        val scheduledAt = "2026-12-01T09:30:00Z"
        val payload = OfflineQueueManager.buildSendPayload(
            SendParams(
                to = listOf("recipient@example.com"),
                subject = "subject",
                body = "body",
                attachments = emptyList(),
                draftId = null,
                sendAt = scheduledAt
            )
        )
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = payload))
        )
        val repository = RecordingRepository()

        val result = runAttempt(dao, repository)

        assertTrue(result.isSuccess)
        assertEquals(scheduledAt, repository.sentSendAt)
    }

    @Test
    fun `unscheduled send payload omits sendAt`() = runTest {
        val payload = OfflineQueueManager.buildSendPayload(
            SendParams(
                to = listOf("recipient@example.com"),
                subject = "subject",
                body = "body",
                attachments = emptyList(),
                draftId = null
            )
        )
        val dao = FakePendingOperationDao(
            listOf(operation(id = 1, type = OfflineQueueManager.TYPE_SEND, payload = payload))
        )
        val repository = RecordingRepository()

        val result = runAttempt(dao, repository)

        assertTrue(result.isSuccess)
        assertFalse(JSONObject(payload).has("sendAt"))
        assertNull(repository.sentSendAt)
    }

    private suspend fun runAttempt(
        dao: FakePendingOperationDao,
        repository: RecordingRepository
    ): kotlin.Result<Unit> {
        val current = dao.getById(1)!!
        return runCatching {
            OfflineQueueSendExecutor.execute(
                repository = repository,
                payload = current.payload,
                fromEmail = EMAIL,
                onBeforeSubmission = {},
                onPayloadUpdated = { updated ->
                    if (!dao.updateOperationPayload(current.id, updated)) {
                        throw QueueOperationRemovedException(current.id)
                    }
                }
            )
        }.mapCatching { result ->
            result.fold(
                onError = { throw it },
                onSuccess = { }
            )
        }
    }

    private fun payload(vararg paths: String): String = JSONObject().apply {
        put("to", JSONArray().put("recipient@example.com"))
        put("subject", "subject")
        put("body", "body")
        put("draftId", JSONObject.NULL)
        put(
            "attachments",
            JSONArray().apply {
                paths.forEach { path ->
                    val filename = File(path).name.substringAfter('_')
                    put(
                        JSONObject().apply {
                            put("id", "local:$filename")
                            put("filename", filename)
                            put("mime", "application/octet-stream")
                            put("size", 10)
                            put("localFilePath", path)
                            put("isUploaded", false)
                        }
                    )
                }
            }
        )
    }.toString()

    private fun com.mobilemail.data.local.entity.PendingOperationEntity.attachmentPayloads(): List<JSONObject> {
        val array = JSONObject(payload).getJSONArray("attachments")
        return List(array.length()) { index -> array.getJSONObject(index) }
    }

    private fun com.mobilemail.data.local.entity.PendingOperationEntity.attachmentPayload(): JSONObject =
        attachmentPayloads().single()

    private class RecordingRepository : IComposeRepository {
        val uploadedFiles = mutableListOf<String>()
        val sentAttachments = mutableListOf<List<Attachment>>()
        var sentCc: List<String> = emptyList()
        var sentBcc: List<String> = emptyList()
        var sentInReplyTo: List<String> = emptyList()
        var sentReferences: List<String> = emptyList()
        var sentSendAt: String? = null
        var uploadFailureFor: String? = null
        var sendFailure: Throwable? = null
        var beforeUploadSuccess: (suspend () -> Unit)? = null

        override suspend fun uploadAttachment(
            data: ByteArray,
            mimeType: String,
            filename: String
        ): Result<Attachment> {
            if (filename == uploadFailureFor) return Result.Error(IOException("загрузка не удалась"))
            beforeUploadSuccess?.invoke()
            uploadedFiles += filename
            return Result.Success(
                Attachment(
                    id = "blob-$filename",
                    filename = filename,
                    mime = mimeType,
                    size = data.size.toLong(),
                    isUploaded = true
                )
            )
        }

        @Suppress("LongParameterList")
        override suspend fun sendMessageWithResult(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            onBeforeSubmission: (suspend () -> Unit)?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>,
            identityId: String?,
            replyTo: List<String>,
            sendAt: String?
        ): Result<SendMessageResult> {
            sentSendAt = sendAt
            return sendMessage(
                from, to, subject, body, attachments, draftId, onBeforeSubmission,
                cc, bcc, inReplyTo, references, identityId, replyTo
            ).fold(
                onError = { Result.Error(it) },
                onSuccess = { Result.Success(SendMessageResult(submissionId = it)) }
            )
        }

        @Suppress("LongParameterList")
        override suspend fun sendMessage(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            onBeforeSubmission: (suspend () -> Unit)?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>,
            identityId: String?,
            replyTo: List<String>
        ): Result<String> {
            onBeforeSubmission?.invoke()
            sentAttachments += attachments
            sentCc = cc
            sentBcc = bcc
            sentInReplyTo = inReplyTo
            sentReferences = references
            val failure = sendFailure
            return if (failure != null) Result.Error(failure) else Result.Success("submission-1")
        }

        override suspend fun saveDraft(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ): Result<String> = error("not used")

        override suspend fun loadDraft(draftId: String): Result<MessageDetail> = error("not used")

        override suspend fun deleteDraft(draftId: String): Result<Unit> = error("not used")

        override suspend fun getEmailSubmissionStatus(submissionId: String): Result<EmailSubmissionStatus> =
            error("not used")
    }

    private companion object {
        const val SERVER = "https://mail.example.com"
        const val EMAIL = "user@example.com"
    }
}

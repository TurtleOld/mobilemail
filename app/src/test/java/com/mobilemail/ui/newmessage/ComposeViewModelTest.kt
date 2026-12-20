@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import android.app.Application
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.ui.common.NotificationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ComposeViewModelTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tempDir = Files.createTempDirectory("compose-view-model-test").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `attachment added then removed is sent to repository on flush`() = runTest {
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository)
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())
        assertEquals(emptyList<Attachment>(), repository.saveCalls.single().attachments)

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        assertTrue(viewModel.flushDraft())
        val added = repository.saveCalls.last().attachments
        assertEquals(listOf("report.pdf"), added.map { it.filename })
        assertEquals("application/pdf", added.single().mime)
        assertEquals("payload".length.toLong(), added.single().size)
        assertEquals("blob-report.pdf", added.single().id)

        viewModel.removeAttachment(viewModel.uiState.value.attachments.single())
        assertTrue(viewModel.flushDraft())
        assertTrue(repository.saveCalls.last().attachments.isEmpty())
        assertEquals(3, repository.saveCalls.size)
    }

    @Test
    fun `clearing text and removing attachment saves empty draft`() = runTest {
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository)
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        assertTrue(viewModel.flushDraft())

        viewModel.updateSubject("")
        viewModel.updateBody("")
        viewModel.removeAttachment(viewModel.uiState.value.attachments.single())
        assertTrue(viewModel.flushDraft())

        val saved = repository.saveCalls.last()
        assertEquals("", saved.subject)
        assertEquals("", saved.body)
        assertTrue(saved.attachments.isEmpty())
        assertEquals(2, repository.saveCalls.size)
    }

    @Test
    fun `failed upload blocks exit and retry saves after network recovers`() = runTest {
        val repository = RecordingRepository()
        repository.uploadFailure = IOException("нет сети")
        val viewModel = createViewModel(repository)
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val pending = viewModel.uiState.value.attachments.single()
        assertFalse(pending.isUploaded)
        assertFalse(viewModel.flushDraft())
        val notification = viewModel.uiState.value.notification
        assertTrue(notification is NotificationState.Snackbar)
        assertTrue((notification as NotificationState.Snackbar).message.contains("report.pdf"))
        assertEquals(1, repository.saveCalls.size)
        assertEquals(2, repository.uploadAttempts)

        repository.uploadFailure = null
        assertTrue(viewModel.flushDraft())
        val saved = repository.saveCalls.last()
        assertEquals(listOf("report.pdf"), saved.attachments.map { it.filename })
        assertTrue(saved.attachments.single().isUploaded)
        assertEquals(3, repository.uploadAttempts)
        assertEquals(2, repository.saveCalls.size)
    }

    @Test
    fun `attachment file write failure shows error without crashing`() = runTest {
        val repository = RecordingRepository()
        val notDirectory = File(tempDir, "not-a-directory").apply { writeText("blocked") }
        val viewModel = createViewModel(repository, AttachmentFileStore(notDirectory))

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())

        val notification = viewModel.uiState.value.notification
        assertTrue(notification is NotificationState.Snackbar)
        assertTrue((notification as NotificationState.Snackbar).message.isNotBlank())
        assertTrue(viewModel.uiState.value.attachments.isEmpty())
        assertEquals(0, repository.uploadAttempts)
        assertEquals(0, repository.saveCalls.size)
    }

    @Test
    fun `failed draft save keeps attachment change for retry`() = runTest {
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository)
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())
        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())

        repository.saveFailure = IOException("сервер недоступен")
        assertFalse(viewModel.flushDraft())
        assertEquals(listOf("report.pdf"), repository.saveCalls.last().attachments.map { it.filename })

        repository.saveFailure = null
        assertTrue(viewModel.flushDraft())
        assertEquals(listOf("report.pdf"), repository.saveCalls.last().attachments.map { it.filename })
        assertEquals(listOf(0, 1, 1), repository.saveCalls.map { it.attachments.size })
    }

    private fun createViewModel(
        repository: IComposeRepository,
        attachmentStore: AttachmentFileStore = AttachmentFileStore(tempDir)
    ): ComposeViewModel = ComposeViewModel(
        application = Application(),
        server = "https://mail.example.com",
        email = "user@example.com",
        accountId = "account-1",
        repositoryOverride = repository,
        attachmentStoreOverride = attachmentStore
    )

    private class RecordingRepository : IComposeRepository {
        val saveCalls = mutableListOf<SavedDraft>()
        var uploadAttempts = 0
        var uploadFailure: Throwable? = null
        var saveFailure: Throwable? = null

        override suspend fun saveDraft(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?
        ): Result<String> {
            saveCalls += SavedDraft(subject = subject, body = body, attachments = attachments)
            val failure = saveFailure
            if (failure != null) return Result.Error(failure)
            return Result.Success("draft-${saveCalls.size}")
        }

        override suspend fun uploadAttachment(
            data: ByteArray,
            mimeType: String,
            filename: String
        ): Result<Attachment> {
            uploadAttempts++
            val failure = uploadFailure
            if (failure != null) return Result.Error(failure)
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

        override suspend fun sendMessage(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            onBeforeSubmission: (suspend () -> Unit)?
        ): Result<String> = Result.Error(IllegalStateException("отправка не ожидалась"))

        override suspend fun getEmailSubmissionStatus(submissionId: String): Result<EmailSubmissionStatus> =
            Result.Error(IllegalStateException("статус не ожидался"))
    }

    private data class SavedDraft(
        val subject: String,
        val body: String,
        val attachments: List<Attachment>
    )
}

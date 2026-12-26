@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import com.mobilemail.data.security.StoredComposeDraft
import com.mobilemail.domain.common.Result
import com.mobilemail.ui.common.NotificationState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ComposeViewModelSendTest : ComposeViewModelTestBase() {

    @Test
    fun `attachment removal during send resolution is ignored and does not corrupt snapshot`() = runBlocking {
        val storeFile = File(tempDir, "send-remove-race.json")
        val repository = RecordingRepository().apply {
            uploadFailure = IOException("нет сети")
            sendResult = Result.Error(IllegalStateException("сервер недоступен"))
        }
        val viewModel = createViewModel(repository, draftStore = openDraftStore(storeFile))
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val attachment = viewModel.uiState.value.attachments.single()
        val path = attachment.localFilePath!!
        assertTrue(File(path).isFile)

        repository.uploadFailure = null
        var attachmentsAfterRemoveAttempt = -1
        var fileExistsAfterRemoveAttempt = false
        repository.beforeUpload = {
            if (viewModel.uiState.value.isSending) {
                val current = viewModel.uiState.value.attachments.single()
                viewModel.removeAttachment(current)
                attachmentsAfterRemoveAttempt = viewModel.uiState.value.attachments.size
                fileExistsAfterRemoveAttempt = File(path).isFile
            }
        }

        val sendCalled = CompletableDeferred<Unit>()
        val saveCalled = CompletableDeferred<Unit>()
        repository.onSend = { sendCalled.complete(Unit) }
        repository.onSave = { saveCalled.complete(Unit) }
        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        withTimeout(5_000) {
            sendCalled.await()
            saveCalled.await()
        }
        assertEquals(1, attachmentsAfterRemoveAttempt)
        assertTrue(fileExistsAfterRemoveAttempt)
        assertTrue(File(path).isFile)
        val sent = repository.sendCalls.single()
        assertEquals(listOf("report.pdf"), sent.attachments.map { it.filename })
        assertEquals(path, sent.attachments.single().localFilePath)
        val snapshot = viewModel.awaitPersistedSnapshot(storeFile)
        assertEquals(listOf("report.pdf"), snapshot.attachments.map { it.filename })
        assertEquals(path, snapshot.attachments.single().localFilePath)
        assertTrue(File(path).isFile)
    }

    @Test
    fun `two send calls during attachment upload send the letter only once`() = runBlocking {
        val storeFile = File(tempDir, "double-send.json")
        val repository = RecordingRepository().apply {
            uploadFailure = IOException("нет сети")
            sendResult = Result.Error(IllegalStateException("сервер недоступен"))
        }
        val viewModel = createViewModel(repository, draftStore = openDraftStore(storeFile))
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())

        val uploadStarted = CompletableDeferred<Unit>()
        val uploadRelease = CompletableDeferred<Unit>()
        val sendCalled = CompletableDeferred<Unit>()
        val saveCalled = CompletableDeferred<Unit>()
        repository.uploadFailure = null
        repository.uploadGate = uploadRelease
        repository.onUploadStarted = { uploadStarted.complete(Unit) }
        repository.onSend = { sendCalled.complete(Unit) }
        repository.onSave = { saveCalled.complete(Unit) }

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        withTimeout(5_000) { uploadStarted.await() }
        assertTrue(viewModel.uiState.value.isSending)

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        uploadRelease.complete(Unit)
        withTimeout(5_000) {
            sendCalled.await()
            saveCalled.await()
        }
        viewModel.awaitPersistedSnapshot(storeFile)

        assertEquals(1, repository.sendCalls.size)
        assertFalse(viewModel.uiState.value.isSending)
        assertFalse(viewModel.uiState.value.isSent)
    }

    @Test
    fun `two accepted attachments finish before send and both are sent`() = runBlocking {
        val storeFile = File(tempDir, "accepted-attachments-before-send.json")
        val uploadStarted = CompletableDeferred<Unit>()
        val uploadRelease = CompletableDeferred<Unit>()
        val sendCalled = CompletableDeferred<Unit>()
        val saveCalled = CompletableDeferred<Unit>()
        val repository = RecordingRepository().apply {
            uploadGate = uploadRelease
            onUploadStarted = { uploadStarted.complete(Unit) }
            sendResult = Result.Error(IllegalStateException("сервер недоступен"))
            onSend = { sendCalled.complete(Unit) }
            onSave = { saveCalled.complete(Unit) }
        }
        val viewModel = createViewModel(repository, draftStore = openDraftStore(storeFile))
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        val firstAdd = launch {
            viewModel.addAttachmentContent("first.pdf", "application/pdf", "one".toByteArray())
        }
        val secondAdd = launch {
            viewModel.addAttachmentContent("second.pdf", "application/pdf", "two".toByteArray())
        }
        withTimeout(5_000) { uploadStarted.await() }

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        assertTrue(viewModel.uiState.value.isSending)
        uploadRelease.complete(Unit)
        withTimeout(5_000) {
            sendCalled.await()
            saveCalled.await()
            firstAdd.join()
            secondAdd.join()
        }

        val sent = repository.sendCalls.single()
        assertEquals(2, sent.attachments.size)
        assertEquals(
            setOf("first.pdf", "second.pdf"),
            sent.attachments.map { it.filename }.toSet()
        )
        assertTrue(sent.attachments.all { it.isUploaded })
        val snapshot = viewModel.awaitPersistedSnapshot(storeFile)
        assertEquals(2, snapshot.attachments.size)
        assertEquals(
            setOf("first.pdf", "second.pdf"),
            snapshot.attachments.map { it.filename }.toSet()
        )
        assertTrue(snapshot.attachments.all { File(it.localFilePath!!).isFile })
    }

    @Test
    fun `typing after send does not restore local snapshot`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val storeFile = File(tempDir, "post-send-typing.json")
        val store = openDraftStore(storeFile)
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
        }
        val viewModel = createViewModel(repository, draftStore = store)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        assertNotNull(store.snapshot())
        var sent = false

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {
                viewModel.updateTo("late@example.com")
                viewModel.updateSubject("Поздняя тема")
                viewModel.updateBody("Поздний текст")
                sent = true
            }
        )
        runCurrent()
        advanceUntilIdle()

        assertTrue(sent)
        assertTrue(viewModel.uiState.value.isSent)
        assertNull(openDraftStore(storeFile).snapshot())
        assertEquals("recipient@example.com", viewModel.draft.value.to)
        assertEquals("Тема", viewModel.draft.value.subject)
        assertEquals("Текст", viewModel.draft.value.body)
    }

    @Test
    fun `confirmed send clears local snapshot`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val storeFile = File(tempDir, "send-clear.json")
        val store = openDraftStore(storeFile)
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
        }
        val viewModel = createViewModel(repository, draftStore = store)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        assertNotNull(store.snapshot())
        var sent = false

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = { sent = true }
        )
        runCurrent()
        advanceUntilIdle()

        assertTrue(sent)
        assertTrue(viewModel.uiState.value.isSent)
        assertNull(openDraftStore(storeFile).snapshot())
        assertTrue(viewModel.uiState.value.attachments.isEmpty())
    }

    @Test
    fun `delivery polling continues past queued smtpReply until final delivered status`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val storeFile = File(tempDir, "send-poll-queued.json")
        val statusQueue = ArrayDeque(
            listOf(
                com.mobilemail.domain.model.EmailSubmissionStatus(
                    id = "submission-1",
                    emailId = "email-1",
                    delivered = null,
                    failed = null,
                    lastStatusText = "250 2.0.0 Queued"
                ),
                com.mobilemail.domain.model.EmailSubmissionStatus(
                    id = "submission-1",
                    emailId = "email-1",
                    delivered = true,
                    failed = false,
                    lastStatusText = "250 2.0.0 Delivered"
                )
            )
        )
        var statusCalls = 0
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            onGetEmailSubmissionStatus = {
                statusCalls += 1
                Result.Success(statusQueue.removeFirst())
            }
        }
        val viewModel = createViewModel(repository, draftStore = openDraftStore(storeFile))
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        advanceUntilIdle()

        assertEquals(2, statusCalls)
        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertTrue("Expected final delivered message, got: ${notification.message}", notification.message.contains("доставлено"))
        assertTrue("Expected SMTP reply detail, got: ${notification.message}", notification.message.contains("250 2.0.0 Delivered"))
    }

    private suspend fun ComposeViewModel.awaitSendFinished() {
        withTimeout(5_000) {
            uiState.first { !it.isSending }
        }
    }

    /**
     * Дожидается завершения отправки и финальной локальной записи черновика.
     * [RecordingRepository.onSave] срабатывает до того, как координатор отправит
     * идентификатор черновика в [ComposeViewModel.onDraftIdChanged] и запишет снимок,
     * поэтому читать файл сразу после этого сигнала нельзя.
     */
    private suspend fun ComposeViewModel.awaitPersistedSnapshot(storeFile: File): StoredComposeDraft {
        awaitSendFinished()
        val store = openDraftStore(storeFile)
        return withTimeout(5_000) {
            var snapshot = store.snapshot()
            while (snapshot?.draftId == null) {
                delay(1)
                snapshot = store.snapshot()
            }
            checkNotNull(snapshot) { "Черновик не сохранился локально" }
        }
    }
}

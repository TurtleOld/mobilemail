@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import android.net.TestUri
import androidx.lifecycle.viewModelScope
import com.mobilemail.data.security.StoredComposeDraft
import com.mobilemail.domain.common.Result
import com.mobilemail.ui.common.NotificationState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
        val store = SignallingDraftStore(openDraftStore(storeFile))
        val viewModel = createViewModel(repository, draftStore = store)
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
        val snapshot = viewModel.awaitPersistedSnapshot(store)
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
        val store = SignallingDraftStore(openDraftStore(storeFile))
        val viewModel = createViewModel(repository, draftStore = store)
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
        viewModel.awaitPersistedSnapshot(store)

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
        val store = SignallingDraftStore(openDraftStore(storeFile))
        val viewModel = createViewModel(repository, draftStore = store)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        viewModel.addAttachment(
            fakeAttachmentContentResolver("first.pdf", "application/pdf", "one".toByteArray()),
            TestUri("content://mobilemail.test/first.pdf")
        )
        viewModel.addAttachment(
            fakeAttachmentContentResolver("second.pdf", "application/pdf", "two".toByteArray()),
            TestUri("content://mobilemail.test/second.pdf")
        )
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
        }

        val sent = repository.sendCalls.single()
        assertEquals(2, sent.attachments.size)
        assertEquals(
            setOf("first.pdf", "second.pdf"),
            sent.attachments.map { it.filename }.toSet()
        )
        assertTrue(sent.attachments.all { it.isUploaded })
        val snapshot = viewModel.awaitPersistedSnapshot(store)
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

    @Test
    fun `delivery status check and final notice continue after editor screen closes`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val notices = mutableListOf<String>()
        var statusCalls = 0
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            onGetEmailSubmissionStatus = { id ->
                statusCalls += 1
                Result.Success(
                    com.mobilemail.domain.model.EmailSubmissionStatus(
                        id = id,
                        delivered = true,
                        failed = false,
                        lastStatusText = "250 2.0.0 Delivered"
                    )
                )
            }
        }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = { viewModel.viewModelScope.cancel() },
            onPostSendWarning = { notices += it }
        )
        runCurrent()

        assertTrue(viewModel.uiState.value.isSent)
        assertEquals("status check must wait for the first poll interval", 0, statusCalls)

        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(1, statusCalls)
        assertTrue(
            "Expected final delivery notice, got: $notices",
            notices.any { it.contains("доставлено") && it.contains("250 2.0.0 Delivered") }
        )
    }

    @Test
    fun `delivery status check warns when polling attempts are exhausted`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val notices = mutableListOf<String>()
        var statusCalls = 0
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            onGetEmailSubmissionStatus = { id ->
                statusCalls += 1
                Result.Success(
                    com.mobilemail.domain.model.EmailSubmissionStatus(
                        id = id,
                        delivered = null,
                        failed = null,
                        lastStatusText = "250 2.0.0 Queued"
                    )
                )
            }
        }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {},
            onPostSendWarning = { notices += it }
        )
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(12, statusCalls)
        assertTrue("Expected unknown status warning, got: $notices", notices.any { it.contains("неизвестен") })
        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertTrue(notification.message.contains("неизвестен"))
    }

    @Test
    fun `delivery status check warns when a later status request fails`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val notices = mutableListOf<String>()
        var statusCalls = 0
        val statuses = listOf(
            Result.Success(
                com.mobilemail.domain.model.EmailSubmissionStatus(
                    id = "submission-1",
                    delivered = null,
                    failed = null,
                    lastStatusText = "250 2.0.0 Queued"
                )
            ),
            Result.Error(IOException("таймаут проверки статуса"))
        )
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            onGetEmailSubmissionStatus = {
                statusCalls += 1
                statuses[statusCalls - 1]
            }
        }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)
        viewModel.updateTo("recipient@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")

        viewModel.sendMessage(
            to = listOf("recipient@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {},
            onPostSendWarning = { notices += it }
        )
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(2, statusCalls)
        assertTrue("Expected unknown status warning, got: $notices", notices.any { it.contains("неизвестен") })
        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertTrue(notification.message.contains("неизвестен"))
    }

    @Test
    fun `sending draft opened from drafts clears earlier new compose snapshot bound to same draft`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val storeFile = File(tempDir, "linked-new-snapshot-send.json")
        val firstRepository = RecordingRepository()
        val first = createViewModel(
            repository = firstRepository,
            draftStore = openDraftStore(storeFile),
            sendStatusScope = backgroundScope
        )
        first.updateTo("to@example.com")
        first.updateBody("Текст нового черновика")
        assertTrue(first.flushDraft())
        assertEquals("draft-1", openDraftStore(storeFile).snapshot(draftKey = "new")?.draftId)

        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            draftToLoad = Result.Success(
                com.mobilemail.domain.model.MessageDetail(
                    id = "draft-1",
                    threadId = "thread-draft-1",
                    mailboxIds = setOf("drafts"),
                    from = com.mobilemail.domain.model.EmailAddress(email = EMAIL),
                    to = listOf(com.mobilemail.domain.model.EmailAddress(email = "to@example.com")),
                    subject = "Черновик",
                    date = java.util.Date(1_700_000_000_000L),
                    body = com.mobilemail.domain.model.MessageBody(text = "Текст"),
                    flags = com.mobilemail.domain.model.MessageFlags(unread = false)
                )
            )
            onGetEmailSubmissionStatus = { id ->
                Result.Success(
                    com.mobilemail.domain.model.EmailSubmissionStatus(id = id, delivered = true)
                )
            }
        }
        val opened = createViewModel(
            repository = repository,
            draftStore = openDraftStore(storeFile),
            draftKey = "draft:draft-1",
            initialDraftId = "draft-1",
            sendStatusScope = backgroundScope
        )
        withTimeout(5_000) {
            opened.uiState.first { !it.isLoadingDraft }
        }

        opened.sendMessage(
            to = listOf("to@example.com"),
            subject = "Черновик",
            body = "Текст",
            onSuccess = {}
        )
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()

        assertTrue(opened.uiState.value.isSent)
        assertNull(openDraftStore(storeFile).snapshot(draftKey = "new"))
        assertNull(openDraftStore(storeFile).snapshot(draftKey = "draft:draft-1"))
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
    private suspend fun ComposeViewModel.awaitPersistedSnapshot(store: SignallingDraftStore): StoredComposeDraft {
        awaitSendFinished()
        return store.awaitSavedDraftId()
    }
}

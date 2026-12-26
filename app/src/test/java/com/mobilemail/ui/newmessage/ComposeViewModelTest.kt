@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import android.net.TestUri
import android.app.Application
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.security.ComposeDraftStore
import com.mobilemail.data.security.FileBackedSecureStringStore
import com.mobilemail.data.security.SecureComposeDraftStore
import com.mobilemail.data.security.StoredComposeDraft
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.data.sync.FakePendingOperationDao
import com.mobilemail.data.sync.QueuedAttachmentCleanup
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.model.MessageBody
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.ui.common.NotificationState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("LargeClass")
class ComposeViewModelTest : ComposeViewModelTestBase() {
    private val testPrefillText = ComposePrefillText(
        replyPrefix = "Re:",
        forwardPrefix = "Fwd:",
        forwardedHeader = "---------- Пересланное сообщение ----------",
        fromLabel = "От:",
        dateLabel = "Дата:",
        subjectLabel = "Тема:",
        toLabel = "Кому:",
        ccLabel = "Копия:",
        quotedHeaderFormat = "%1\$s %2\$s пишет:"
    )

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
    fun `orphan cleanup does not delete attachment added to an open draft`() = runTest {
        val storeRoot = File(tempDir, "draft-race-attachments").apply { mkdirs() }
        val attachmentStore = AttachmentFileStore(storeRoot)
        val innerDraftStore = openDraftStore(File(tempDir, "draft-race.json"))
        val saveEntered = CountDownLatch(1)
        val allowSave = CountDownLatch(1)
        val draftStore = BlockingSaveDraftStore(innerDraftStore, saveEntered, allowSave)
        val viewModel = createViewModel(
            repository = RecordingRepository(),
            attachmentStore = attachmentStore,
            draftStore = draftStore
        )
        // Main в тестах — Unconfined, а withContext(IO) может завершиться до приостановки
        // и вернуться на вызывающий поток. Блокирующий save нельзя выполнять в потоке теста.
        val addJob = launch(Dispatchers.Default) {
            viewModel.addAttachment(
                fakeAttachmentContentResolver("report.pdf", "application/pdf", "payload".toByteArray()),
                TestUri("content://mobilemail.test/report.pdf")
            )
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { saveEntered.await(5, TimeUnit.SECONDS) })
            val path = viewModel.uiState.value.attachments.single().localFilePath!!
            assertTrue(File(path).isFile)
            val providerCalled = AtomicBoolean(false)
            val cleanupJob = async(start = CoroutineStart.UNDISPATCHED) {
                QueuedAttachmentCleanup.cleanupOrphans(
                    dao = FakePendingOperationDao(emptyList()),
                    store = attachmentStore,
                    readDraftAttachmentPaths = {
                        providerCalled.set(true)
                        draftStore.attachmentPaths()
                    }
                )
            }

            assertFalse("cleanup must wait until draft reference is saved", cleanupJob.isCompleted)
            assertFalse("cleanup must not read draft paths before the attachment reference is saved", providerCalled.get())
            assertTrue(File(path).isFile)

            allowSave.countDown()
            viewModel.awaitAttachmentOutcome("report.pdf")
            cleanupJob.await()

            assertTrue(providerCalled.get())
            assertTrue(File(path).isFile)
            assertEquals(path, draftStore.attachmentPaths().single())
        } finally {
            allowSave.countDown()
            addJob.cancel()
        }
    }

    @Test
    fun `attachment copies are stored under local server and email identity`() = runTest {
        val storeRoot = File(tempDir, "identity-attachments").apply { mkdirs() }
        val store = AttachmentFileStore(storeRoot)
        val repository = RecordingRepository().apply { uploadFailure = IOException("нет сети") }
        val viewModel = createViewModel(repository, attachmentStore = store)

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val path = viewModel.uiState.value.attachments.single().localFilePath!!
        assertTrue(File(path).isFile)

        store.clearAccount(LocalAccountIdentity.of(SERVER, EMAIL))

        assertFalse(File(path).exists())
    }

    @Test
    fun `attachment file write failure shows error without crashing`() = runTest {
        val repository = RecordingRepository()
        val notDirectory = File(tempDir, "not-a-directory").apply { writeText("blocked") }
        val viewModel = createViewModel(repository, AttachmentFileStore(notDirectory))

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())

        val notification = viewModel.uiState.value.notification
        assertTrue(notification is NotificationState.Snackbar)
        val message = (notification as NotificationState.Snackbar).message
        assertTrue(
            "Ожидалась ошибка записи в хранилище вложений, а не чтения: $message",
            message.contains(notDirectory.name)
        )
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

    @Test
    fun `deterministic reply and forward keys restore drafts after cold process death without network`() = runTest {
        assertEquals("reply:message-1", ComposePrefillStore.draftKey(ReplyAction.REPLY, "message-1"))
        assertEquals("reply_all:message-1", ComposePrefillStore.draftKey(ReplyAction.REPLY_ALL, "message-1"))
        assertEquals("forward:message-1", ComposePrefillStore.draftKey(ReplyAction.FORWARD, "message-1"))

        listOf(ReplyAction.REPLY, ReplyAction.FORWARD).forEach { action ->
            val storeFile = File(tempDir, "process-death-${action.name.lowercase()}.json")
            val message = message("message-${action.name.lowercase()}")
            val draftKey = ComposePrefillStore.draftKey(action, message.id)
            val token = ComposePrefillStore.createReplyDraft(message, EMAIL, action, testPrefillText)
            assertEquals(draftKey, token)
            val prefill = ComposePrefillStore.consume(token)!!
            if (action == ReplyAction.FORWARD) {
                assertTrue(prefill.subject.startsWith(testPrefillText.forwardPrefix))
                assertTrue(prefill.body.contains(testPrefillText.forwardedHeader))
                assertTrue(prefill.body.contains("${testPrefillText.fromLabel} "))
                assertTrue(prefill.body.contains("${testPrefillText.subjectLabel} "))
                assertTrue(prefill.body.contains("${testPrefillText.toLabel} "))
            } else {
                assertTrue(prefill.subject.startsWith(testPrefillText.replyPrefix))
                assertTrue(prefill.body.contains("пишет:"))
            }
            val offlineRepository = RecordingRepository().apply { saveFailure = IOException("нет сети") }
            val first = createViewModel(
                offlineRepository,
                draftStore = openDraftStore(storeFile),
                draftKey = draftKey
            )
            first.seedDraft(prefill.to, prefill.subject, prefill.body)
            first.appendSignatureIfEmpty("--\nИван")
            first.updateBody("${prefill.body}\nДописано без сети")
            assertFalse(first.flushDraft())

            // Холодный запуск: набор prefill в памяти потерян, но повторное нажатие
            // «Ответить»/«Переслать» даёт тот же детерминированный ключ.
            val reopenedToken = ComposePrefillStore.createReplyDraft(message, EMAIL, action, testPrefillText)
            assertEquals(draftKey, reopenedToken)
            val freshPrefill = ComposePrefillStore.consume(reopenedToken)!!
            val restartedRepository = RecordingRepository().apply { saveFailure = IOException("нет сети") }
            val restored = createViewModel(
                restartedRepository,
                draftStore = openDraftStore(storeFile),
                draftKey = reopenedToken
            )
            restored.seedDraft(freshPrefill.to, freshPrefill.subject, freshPrefill.body)
            restored.appendSignatureIfEmpty("--\nИван")

            assertEquals(prefill.to, restored.draft.value.to)
            assertEquals(prefill.subject, restored.draft.value.subject)
            assertEquals("${prefill.body}\nДописано без сети", restored.draft.value.body)
            assertTrue(restartedRepository.saveCalls.isEmpty())
            assertEquals(
                "${prefill.body}\nДописано без сети",
                openDraftStore(storeFile).snapshot(draftKey = reopenedToken)?.body
            )
        }
    }

    @Test
    fun `new reply prefill is not replaced by saved draft from another draft key`() = runTest {
        val storeFile = File(tempDir, "draft-keys.json")
        val repository = RecordingRepository()
        val oldMessage = message("old-thread")
        val oldKey = ComposePrefillStore.draftKey(ReplyAction.REPLY, oldMessage.id)
        val existing = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            draftKey = oldKey
        )
        existing.updateSubject("Старый черновик")
        assertNotNull(openDraftStore(storeFile).snapshot(draftKey = oldKey))

        val newMessage = message("new-thread", subject = "Новое письмо")
        val newKey = ComposePrefillStore.draftKey(ReplyAction.REPLY, newMessage.id)
        val newReply = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            draftKey = newKey
        )
        val prefill = ComposePrefill(
            to = "new-recipient@example.com",
            subject = "Re: Новое письмо",
            body = "\n\n> новое письмо"
        )
        newReply.seedDraft(prefill.to, prefill.subject, prefill.body)

        assertEquals(prefill.to, newReply.draft.value.to)
        assertEquals(prefill.subject, newReply.draft.value.subject)
        assertEquals(prefill.body, newReply.draft.value.body)
        val savedReply = openDraftStore(storeFile).snapshot(draftKey = newKey)
        assertEquals(prefill.to, savedReply?.to)
        assertEquals(prefill.subject, savedReply?.subject)

        val restoredReply = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            draftKey = newKey
        )
        restoredReply.seedDraft("", "", "")
        assertEquals(prefill.to, restoredReply.draft.value.to)
        assertEquals(prefill.subject, restoredReply.draft.value.subject)
        assertEquals(prefill.body, restoredReply.draft.value.body)
        assertEquals("Старый черновик", openDraftStore(storeFile).snapshot(draftKey = oldKey)?.subject)
    }

    @Test
    fun `deleted signature does not return after process death restart`() = runTest {
        val storeFile = File(tempDir, "deleted-signature.json")
        val draftKey = ComposePrefillStore.draftKey(ReplyAction.FORWARD, "message-signature")
        val first = createViewModel(
            RecordingRepository(),
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        first.appendSignatureIfEmpty("--\nИван")
        first.updateSubject("Тема")
        assertTrue(first.draft.value.body.contains("Иван"))
        first.updateBody("")
        assertEquals("", first.draft.value.body)

        val restored = createViewModel(
            RecordingRepository(),
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        restored.seedDraft("", "", "")
        restored.appendSignatureIfEmpty("--\nИван")

        assertEquals("Тема", restored.draft.value.subject)
        assertEquals("", restored.draft.value.body)
    }

    @Test
    fun `signature only draft is not stored and not saved remotely`() = runTest {
        val storeFile = File(tempDir, "signature-only.json")
        val store = openDraftStore(storeFile)
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository, draftStore = store)

        viewModel.appendSignatureIfEmpty("--\nИван")

        assertTrue(viewModel.draft.value.body.contains("Иван"))
        assertTrue(viewModel.flushDraft())
        assertTrue(repository.saveCalls.isEmpty())
        assertNull(store.snapshot())
        assertNull(openDraftStore(storeFile).snapshot())

        viewModel.updateBody("Добрый день")
        assertTrue(viewModel.flushDraft())
        assertEquals(1, repository.saveCalls.size)
        assertEquals("Добрый день", openDraftStore(storeFile).snapshot()?.body)
    }

    @Test
    fun `restored offline attachment keeps local file and uploads on flush`() = runTest {
        val storeFile = File(tempDir, "restored-attachment.json")
        val offlineRepository = RecordingRepository().apply { uploadFailure = IOException("нет сети") }
        val first = createViewModel(offlineRepository, draftStore = openDraftStore(storeFile))
        first.updateSubject("Тема")
        first.updateBody("Текст")
        first.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val path = first.uiState.value.attachments.single().localFilePath
        assertNotNull(path)
        assertTrue(File(path!!).isFile)

        val restartedRepository = RecordingRepository()
        val restored = createViewModel(
            restartedRepository,
            draftStore = openDraftStore(storeFile)
        )

        val attachment = restored.uiState.value.attachments.single()
        assertEquals("report.pdf", attachment.filename)
        assertEquals("application/pdf", attachment.mime)
        assertEquals("payload".length.toLong(), attachment.size)
        assertEquals(path, attachment.localFilePath)
        assertFalse(attachment.isUploaded)
        assertTrue(restored.uiState.value.missingAttachmentIds.isEmpty())
        assertTrue(File(path).isFile)

        assertTrue(restored.flushDraft())
        val saved = restartedRepository.saveCalls.single()
        assertEquals(listOf("report.pdf"), saved.attachments.map { it.filename })
        assertTrue(saved.attachments.single().isUploaded)
    }

    @Test
    fun `attachment is persisted locally before network upload starts`() = runTest {
        val storeFile = File(tempDir, "attachment-before-upload.json")
        val draftKey = "upload-race"
        var snapshotAtUpload: StoredComposeDraft? = null
        var fileExistsAtUpload = false
        val repository = RecordingRepository().apply {
            beforeUpload = {
                val saved = openDraftStore(storeFile).snapshot(draftKey = draftKey)
                snapshotAtUpload = saved
                fileExistsAtUpload = saved
                    ?.attachments
                    ?.singleOrNull()
                    ?.localFilePath
                    ?.let { path -> File(path).isFile } == true
            }
            uploadFailure = IOException("процесс завершился во время загрузки")
        }
        val viewModel = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        viewModel.updateSubject("Тема")

        viewModel.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())

        val savedAtUpload = snapshotAtUpload
        assertNotNull(savedAtUpload)
        assertEquals(listOf("report.pdf"), savedAtUpload!!.attachments.map { it.filename })
        assertFalse(savedAtUpload.attachments.single().isUploaded)
        assertTrue(fileExistsAtUpload)

        val restored = createViewModel(
            RecordingRepository(),
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        val restoredAttachment = restored.uiState.value.attachments.single()
        assertEquals("report.pdf", restoredAttachment.filename)
        assertEquals(savedAtUpload.attachments.single().localFilePath, restoredAttachment.localFilePath)
        assertTrue(File(restoredAttachment.localFilePath!!).isFile)
    }

    @Test
    fun `restored attachment with missing local file is kept and reported`() = runTest {
        val storeFile = File(tempDir, "missing-attachment.json")
        val offlineRepository = RecordingRepository().apply { uploadFailure = IOException("нет сети") }
        val first = createViewModel(offlineRepository, draftStore = openDraftStore(storeFile))
        first.updateSubject("Тема")
        first.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val path = first.uiState.value.attachments.single().localFilePath!!
        assertTrue(File(path).delete())

        val restartedRepository = RecordingRepository()
        val restored = createViewModel(
            restartedRepository,
            draftStore = openDraftStore(storeFile)
        )

        val attachment = restored.uiState.value.attachments.single()
        assertEquals("report.pdf", attachment.filename)
        assertTrue(attachment.id in restored.uiState.value.missingAttachmentIds)
        val warning = restored.uiState.value.notification
        assertTrue(warning is NotificationState.Snackbar)
        assertTrue((warning as NotificationState.Snackbar).message.contains("report.pdf"))
        assertTrue(warning.message.contains("Не найдены локальные файлы"))

        assertFalse(restored.flushDraft())
        assertTrue(restartedRepository.saveCalls.isEmpty())
        assertEquals(listOf("report.pdf"), restored.uiState.value.attachments.map { it.filename })
        val failure = restored.uiState.value.notification
        assertTrue(failure is NotificationState.Snackbar)
        assertTrue((failure as NotificationState.Snackbar).message.contains("недоступен"))
    }

    @Test
    fun `confirmed server draft id is saved and reused after process death`() = runTest {
        val storeFile = File(tempDir, "draft-id.json")
        val draftKey = "draft-id-key"
        val firstRepository = RecordingRepository()
        val first = createViewModel(
            firstRepository,
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        first.updateBody("Текст")
        assertTrue(first.flushDraft())

        assertNull(firstRepository.saveCalls.single().draftId)
        assertEquals("draft-1", openDraftStore(storeFile).snapshot(draftKey = draftKey)?.draftId)

        val secondRepository = RecordingRepository().apply { savedDraftId = "draft-server-2" }
        val restored = createViewModel(
            secondRepository,
            draftStore = openDraftStore(storeFile),
            draftKey = draftKey
        )
        restored.updateBody("Текст 2")
        assertTrue(restored.flushDraft())

        assertEquals("draft-1", secondRepository.saveCalls.single().draftId)
        assertEquals("draft-server-2", openDraftStore(storeFile).snapshot(draftKey = draftKey)?.draftId)
    }

    @Test
    fun `explicit discard clears local snapshot and editor`() = runTest {
        val storeFile = File(tempDir, "explicit-discard.json")
        val store = openDraftStore(storeFile)
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository, draftStore = store)
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        assertNotNull(store.snapshot())
        var discarded = false

        viewModel.discardDraft { discarded = true }

        assertNull(openDraftStore(storeFile).snapshot())
        assertEquals(ComposeDraft(), viewModel.draft.value)
        assertTrue(viewModel.uiState.value.attachments.isEmpty())
        assertTrue(discarded)
    }

    @Test
    fun `discarding a draft with a server draft id deletes it remotely before closing`() = runTest {
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository)
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())
        assertEquals(1, repository.saveCalls.size)
        var discarded = false

        viewModel.discardDraft(onDiscarded = { discarded = true })
        runCurrent()

        assertEquals(listOf("draft-1"), repository.deletedDraftIds)
        assertTrue(discarded)
        assertTrue(viewModel.uiState.value.isDiscarded)
        assertFalse(viewModel.uiState.value.isDiscarding)
        assertTrue(viewModel.draft.value.isEmpty)
    }

    @Test
    fun `discarding blocks repeated delete and send until the server confirms`() = runTest {
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository)
        viewModel.updateTo("a@example.com")
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        var discardedCount = 0

        viewModel.discardDraft { discardedCount++ }
        runCurrent()
        assertTrue(viewModel.uiState.value.isDiscarding)

        viewModel.discardDraft { discardedCount++ }
        viewModel.sendMessage(
            to = listOf("a@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )
        runCurrent()

        assertEquals(0, discardedCount)
        assertTrue(repository.sendCalls.isEmpty())

        gate.complete(Unit)
        runCurrent()

        assertEquals(1, discardedCount)
        assertEquals(listOf("draft-1"), repository.deletedDraftIds)
        assertTrue(viewModel.uiState.value.isDiscarded)
        assertFalse(viewModel.uiState.value.isDiscarding)
    }

    @Test
    fun `failed server draft deletion keeps editor open and shows error`() = runTest {
        val repository = RecordingRepository().apply {
            deleteFailure = IllegalStateException("сервер отклонил удаление")
        }
        val viewModel = createViewModel(repository)
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())
        var discarded = false

        viewModel.discardDraft(onDiscarded = { discarded = true })
        runCurrent()

        val notification = viewModel.uiState.value.notification
        assertFalse(discarded)
        assertFalse(viewModel.uiState.value.isDiscarded)
        assertFalse(viewModel.uiState.value.isDiscarding)
        assertEquals("Текст", viewModel.draft.value.body)
        assertTrue(notification is NotificationState.Snackbar)
        assertTrue((notification as NotificationState.Snackbar).message.contains("Не удалось удалить черновик"))
    }

    @Test
    fun `exit without saving keeps restored offline attachment in the local snapshot`() = runTest {
        val storeFile = File(tempDir, "revert-offline-attachment.json")
        val offlineRepository = RecordingRepository().apply { uploadFailure = IOException("нет сети") }
        val first = createViewModel(offlineRepository, draftStore = openDraftStore(storeFile))
        first.updateSubject("Тема")
        first.updateBody("Текст")
        first.addAttachmentContent("report.pdf", "application/pdf", "payload".toByteArray())
        val pendingPath = first.uiState.value.attachments.single().localFilePath
        assertNotNull(pendingPath)

        val restarted = createViewModel(
            RecordingRepository(),
            draftStore = openDraftStore(storeFile)
        )
        restarted.updateBody("Несохранённая правка")

        restarted.revertUnsavedChanges()

        val attachment = restarted.uiState.value.attachments.single()
        assertEquals("report.pdf", attachment.filename)
        assertEquals(pendingPath, attachment.localFilePath)
        assertFalse(attachment.isUploaded)
        assertEquals("Текст", restarted.draft.value.body)
        assertEquals(pendingPath, restarted.draft.value.attachments.single().localFilePath)
        assertEquals(pendingPath, openDraftStore(storeFile).snapshot()?.attachments?.single()?.localFilePath)
    }

    @Test
    fun `exit without saving reverts unsaved edits to the last saved snapshot`() = runTest {
        val storeFile = File(tempDir, "revert-unsaved.json")
        val store = openDraftStore(storeFile)
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository, draftStore = store)
        viewModel.updateSubject("Сохранено")
        viewModel.updateBody("Текст")
        assertTrue(viewModel.flushDraft())

        viewModel.updateSubject("Несохранённое")
        assertEquals("Несохранённое", openDraftStore(storeFile).snapshot()?.subject)

        viewModel.revertUnsavedChanges()

        assertEquals("Сохранено", viewModel.draft.value.subject)
        assertEquals("Сохранено", openDraftStore(storeFile).snapshot()?.subject)
    }

    @Test
    fun `local snapshots are isolated between accounts`() = runTest {
        val storeFile = File(tempDir, "account-isolation.json")
        val repository = RecordingRepository()
        val firstAccount = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            email = "first@example.com"
        )
        firstAccount.updateSubject("Первый")

        val secondAccount = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            email = "second@example.com"
        )
        assertTrue(secondAccount.draft.value.isEmpty)
        secondAccount.updateBody("Второй")

        val firstAgain = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            email = "first@example.com"
        )
        assertEquals("Первый", firstAgain.draft.value.subject)
        assertEquals("", firstAgain.draft.value.body)

        val secondAgain = createViewModel(
            repository,
            draftStore = openDraftStore(storeFile),
            email = "second@example.com"
        )
        assertEquals("", secondAgain.draft.value.subject)
        assertEquals("Второй", secondAgain.draft.value.body)
    }

    @Test
    fun `draft save and send pass cc bcc and thread headers`() = runTest {
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
            onGetEmailSubmissionStatus = { id ->
                Result.Success(EmailSubmissionStatus(id = id, delivered = true))
            }
        }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)
        viewModel.seedDraft(
            to = "to@example.com, second@example.com",
            subject = "Re: Тема",
            body = "Текст",
            cc = "cc@example.com, CC2@example.com",
            bcc = "bcc@example.com",
            inReplyTo = listOf("original@example.com"),
            references = listOf("root@example.com", "original@example.com")
        )

        assertTrue(viewModel.flushDraft())
        val saved = repository.saveCalls.single()
        assertEquals(listOf("to@example.com", "second@example.com"), saved.to)
        assertEquals(listOf("cc@example.com", "CC2@example.com"), saved.cc)
        assertEquals(listOf("bcc@example.com"), saved.bcc)
        assertEquals(listOf("original@example.com"), saved.inReplyTo)
        assertEquals(listOf("root@example.com", "original@example.com"), saved.references)

        var sent = false
        val current = viewModel.draft.value
        viewModel.sendMessage(
            to = parseRecipients(current.to),
            cc = parseRecipients(current.cc),
            bcc = parseRecipients(current.bcc),
            subject = current.subject,
            body = current.body,
            onSuccess = { sent = true }
        )
        runCurrent()

        assertTrue(sent)
        val sentDraft = repository.sendCalls.single()
        assertEquals(listOf("to@example.com", "second@example.com"), sentDraft.to)
        assertEquals(listOf("cc@example.com", "CC2@example.com"), sentDraft.cc)
        assertEquals(listOf("bcc@example.com"), sentDraft.bcc)
        assertEquals(listOf("original@example.com"), sentDraft.inReplyTo)
        assertEquals(listOf("root@example.com", "original@example.com"), sentDraft.references)
    }

    @Test
    fun `invalid cc address blocks send`() = runTest {
        val repository = RecordingRepository().apply {
            sendResult = Result.Success("submission-1")
        }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)
        viewModel.updateTo("to@example.com")
        viewModel.updateCc("not-an-email")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        var sent = false
        val current = viewModel.draft.value

        viewModel.sendMessage(
            to = parseRecipients(current.to),
            cc = parseRecipients(current.cc),
            subject = current.subject,
            body = current.body,
            onSuccess = { sent = true }
        )

        assertFalse(sent)
        assertTrue(repository.sendCalls.isEmpty())
        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertTrue(notification.message.contains("Некорректный адрес: not-an-email"))
    }

    @Test
    fun `draft opened from drafts folder keeps server draft id for saving`() = runTest {
        val storeFile = File(tempDir, "open-draft-edit.json")
        val repository = RecordingRepository().apply {
            draftToLoad = Result.Success(
                loadedDraftMessage(
                    id = "draft-42",
                    attachments = listOf(
                        Attachment(id = "blob-1", filename = "report.pdf", mime = "application/pdf", size = 10)
                    )
                )
            )
        }
        val viewModel = createViewModel(
            repository = repository,
            draftStore = openDraftStore(storeFile),
            draftKey = "draft:draft-42",
            initialDraftId = "draft-42",
            sendStatusScope = backgroundScope
        )
        withTimeout(5_000) {
            viewModel.uiState.first { !it.isLoadingDraft }
        }

        assertEquals(listOf("draft-42"), repository.loadedDraftIds)
        assertEquals("to@example.com", viewModel.draft.value.to)
        assertEquals("cc@example.com", viewModel.draft.value.cc)
        assertEquals("bcc@example.com", viewModel.draft.value.bcc)
        assertEquals("Черновик", viewModel.draft.value.subject)
        assertEquals("Сохранённый текст", viewModel.draft.value.body)
        assertEquals(listOf("orig@example.com"), viewModel.draft.value.inReplyTo)
        assertEquals(listOf("root@example.com", "orig@example.com"), viewModel.draft.value.references)
        assertEquals(listOf("report.pdf"), viewModel.uiState.value.attachments.map { it.filename })

        viewModel.updateBody("Изменённый текст")
        assertTrue(viewModel.flushDraft())

        val saved = repository.saveCalls.single()
        assertEquals("draft-42", saved.draftId)
        assertEquals(listOf("to@example.com"), saved.to)
        assertEquals(listOf("cc@example.com"), saved.cc)
        assertEquals(listOf("bcc@example.com"), saved.bcc)
        assertEquals(listOf("blob-1"), saved.attachments.map { it.id })
        assertEquals(listOf("orig@example.com"), saved.inReplyTo)
        assertEquals(listOf("root@example.com", "orig@example.com"), saved.references)
    }

    @Test
    fun `draft opened from drafts prefers newer local snapshot over stale server version`() = runTest {
        val storeFile = File(tempDir, "open-draft-local-newer.json")
        val accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
        openDraftStore(storeFile).save(
            accountKey,
            "new",
            StoredComposeDraft(
                to = "to@example.com",
                subject = "Свежая тема",
                body = "Свежая локальная версия",
                draftId = "draft-42",
                inReplyTo = listOf("orig@example.com"),
                references = listOf("root@example.com", "orig@example.com")
            )
        )
        val repository = RecordingRepository().apply {
            savedDraftId = "draft-42"
            draftToLoad = Result.Success(
                loadedDraftMessage(id = "draft-42").copy(
                    subject = "Старая серверная тема",
                    body = MessageBody(text = "Старая серверная версия")
                )
            )
        }

        val viewModel = createViewModel(
            repository = repository,
            draftStore = openDraftStore(storeFile),
            draftKey = "draft:draft-42",
            initialDraftId = "draft-42",
            sendStatusScope = backgroundScope
        )
        runCurrent()

        assertEquals("Свежая локальная версия", viewModel.draft.value.body)
        assertEquals("Свежая тема", viewModel.draft.value.subject)
        assertTrue("server draft must not be loaded when a local snapshot exists", repository.loadedDraftIds.isEmpty())
        assertFalse(viewModel.uiState.value.isLoadingDraft)
        assertEquals(
            "local snapshot must stay intact",
            "Свежая локальная версия",
            openDraftStore(storeFile).snapshot(draftKey = "new")?.body
        )
        assertEquals(listOf("orig@example.com"), viewModel.draft.value.inReplyTo)
        assertEquals(listOf("root@example.com", "orig@example.com"), viewModel.draft.value.references)

        assertTrue("restored local snapshot must flush fresh text to the server", viewModel.flushDraft())
        val saved = repository.saveCalls.single()
        assertEquals("draft-42", saved.draftId)
        assertEquals("Свежая тема", saved.subject)
        assertEquals("Свежая локальная версия", saved.body)
        assertEquals(listOf("orig@example.com"), saved.inReplyTo)
        assertEquals(listOf("root@example.com", "orig@example.com"), saved.references)
        val migrated = openDraftStore(storeFile).snapshot(draftKey = "draft:draft-42")
        assertEquals("draft-42", migrated?.draftId)
        assertEquals("Свежая локальная версия", migrated?.body)
        assertNull("older new snapshot is superseded by the synced draft", openDraftStore(storeFile).snapshot(draftKey = "new"))
        assertTrue(viewModel.flushDraft())
        assertEquals("confirmed draft must not be saved twice", 1, repository.saveCalls.size)
    }

    @Test
    fun `explicitly deleting opened draft removes it from the server`() = runTest {
        val storeFile = File(tempDir, "open-draft-delete.json")
        val repository = RecordingRepository().apply {
            draftToLoad = Result.Success(loadedDraftMessage(id = "draft-42"))
        }
        val viewModel = createViewModel(
            repository = repository,
            draftStore = openDraftStore(storeFile),
            draftKey = "draft:draft-42",
            initialDraftId = "draft-42",
            sendStatusScope = backgroundScope
        )
        withTimeout(5_000) {
            viewModel.uiState.first { !it.isLoadingDraft }
        }
        var discarded = false

        viewModel.discardDraft(onDiscarded = { discarded = true })
        runCurrent()

        assertEquals(listOf("draft-42"), repository.deletedDraftIds)
        assertTrue(discarded)
        assertTrue(viewModel.uiState.value.isDiscarded)
        assertNull(openDraftStore(storeFile).snapshot(draftKey = "draft:draft-42"))
    }

    @Test
    fun `deleting draft opened from drafts clears earlier new compose snapshot bound to same draft`() = runTest {
        val storeFile = File(tempDir, "linked-new-snapshot-delete.json")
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
            savedDraftId = "draft-2"
            draftToLoad = Result.Success(loadedDraftMessage(id = "draft-1"))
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
        opened.updateBody("Изменённый текст")
        assertTrue(opened.flushDraft())
        assertNull(
            "stale new compose snapshot must not survive editing the same draft through drafts",
            openDraftStore(storeFile).snapshot(draftKey = "new")
        )
        val editedSnapshot = openDraftStore(storeFile).snapshot(draftKey = "draft:draft-1")
        assertEquals("draft-2", editedSnapshot?.draftId)
        assertEquals("Изменённый текст", editedSnapshot?.body)
        var discarded = false

        opened.discardDraft(onDiscarded = { discarded = true })
        runCurrent()

        assertTrue(discarded)
        assertNull(openDraftStore(storeFile).snapshot(draftKey = "new"))
        assertNull(openDraftStore(storeFile).snapshot(draftKey = "draft:draft-1"))
    }

    @Test
    fun `forward prefill preserves original attachments and cc header`() = runTest {
        val source = message("forward-me").copy(
            cc = listOf(EmailAddress(email = "carol@example.com")),
            attachments = listOf(
                Attachment(id = "blob-report", filename = "report.pdf", mime = "application/pdf", size = 12)
            )
        )
        val token = ComposePrefillStore.createReplyDraft(source, EMAIL, ReplyAction.FORWARD, testPrefillText)
        val prefill = ComposePrefillStore.consume(token)!!
        val repository = RecordingRepository()
        val viewModel = createViewModel(repository, draftKey = token, sendStatusScope = backgroundScope)
        viewModel.seedDraft(
            to = prefill.to,
            subject = prefill.subject,
            body = prefill.body,
            cc = prefill.cc,
            bcc = prefill.bcc,
            attachments = prefill.attachments,
            inReplyTo = prefill.inReplyTo,
            references = prefill.references
        )
        viewModel.updateTo("target@example.com")

        assertEquals(listOf("report.pdf"), viewModel.uiState.value.attachments.map { it.filename })
        assertTrue(viewModel.draft.value.body.contains("Копия: carol@example.com"))
        assertTrue(viewModel.flushDraft())

        val saved = repository.saveCalls.single()
        assertEquals(listOf("blob-report"), saved.attachments.map { it.id })
        assertTrue(saved.attachments.single().isUploaded)
        assertTrue(saved.body.contains("Копия: carol@example.com"))
    }

    @Test
    fun `reply signature is placed above the quoted text`() = runTest {
        val source = message("signature-reply")
        val token = ComposePrefillStore.createReplyDraft(source, EMAIL, ReplyAction.REPLY, testPrefillText)
        val prefill = ComposePrefillStore.consume(token)!!
        val viewModel = createViewModel(RecordingRepository(), draftKey = token, sendStatusScope = backgroundScope)
        viewModel.seedDraft(
            to = prefill.to,
            subject = prefill.subject,
            body = prefill.body,
            cc = prefill.cc,
            bcc = prefill.bcc,
            attachments = prefill.attachments,
            inReplyTo = prefill.inReplyTo,
            references = prefill.references
        )

        viewModel.appendSignatureIfEmpty("--\nИван")

        val body = viewModel.draft.value.body
        assertTrue(body.contains("--\nИван"))
        assertTrue(
            "Signature must appear before quoted text, body=$body",
            body.indexOf("--\nИван") < body.indexOf("> Текст письма")
        )
    }

    private fun loadedDraftMessage(
        id: String,
        attachments: List<Attachment> = emptyList()
    ): MessageDetail = MessageDetail(
        id = id,
        threadId = "thread-$id",
        mailboxIds = setOf("drafts"),
        from = EmailAddress(email = EMAIL),
        to = listOf(EmailAddress(email = "to@example.com")),
        cc = listOf(EmailAddress(email = "cc@example.com")),
        bcc = listOf(EmailAddress(email = "bcc@example.com")),
        subject = "Черновик",
        date = Date(1_700_000_000_000L),
        body = MessageBody(text = "Сохранённый текст"),
        attachments = attachments,
        flags = MessageFlags(unread = false),
        messageId = listOf("draft-message@example.com"),
        inReplyTo = listOf("orig@example.com"),
        references = listOf("root@example.com", "orig@example.com")
    )
}

private class BlockingSaveDraftStore(
    private val delegate: ComposeDraftStore,
    private val saveEntered: CountDownLatch,
    private val allowSave: CountDownLatch
) : ComposeDraftStore by delegate {
    private val delegateLock = Any()

    // Файловое хранилище ниже не потокобезопасно, а очистка читает пути параллельно
    // с повторным сохранением черновика после загрузки вложения.
    override fun save(accountKey: String, draftKey: String, draft: StoredComposeDraft) {
        saveEntered.countDown()
        check(allowSave.await(5, TimeUnit.SECONDS)) { "draft save gate timed out" }
        synchronized(delegateLock) { delegate.save(accountKey, draftKey, draft) }
    }

    override fun attachmentPaths(): Set<String> =
        synchronized(delegateLock) { delegate.attachmentPaths() }
}

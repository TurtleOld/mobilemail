@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.messagedetail

import android.app.Application
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.JmapBodyPart
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapThread
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.AttachmentRepository
import com.mobilemail.data.repository.IncomingAttachmentCache
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.NotificationState
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class MessageDetailViewModelTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var actionScope: CoroutineScope

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        actionScope = CoroutineScope(SupervisorJob() + dispatcher)
    }

    @After
    fun tearDown() {
        actionScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `loaded read message and folders are exposed in state`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("m1", state.message?.id)
        assertEquals("Subject m1", state.message?.subject)
        assertEquals(listOf("inbox", "trash"), state.folders.map { it.id })
        assertEquals("inbox", state.sourceFolderId)
        assertFalse(state.isLoading)
        assertNull(state.error)
    }

    @Test
    fun `load failure exposes mapped error`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply { sessionFailure = IOException("offline") }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.message)
        assertEquals(false, state.isLoading)
        assertTrue(state.error is AppError.NetworkError)
    }

    @Test
    fun `moving to current folder reports notification without action`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        viewModel.moveMessage(toFolderId = "inbox", onSuccess = {})

        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertEquals("Письмо уже находится в выбранной папке", notification.message)
    }

    @Test
    fun `clear methods reset error and notification state`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()
        viewModel.moveMessage(toFolderId = "inbox", onSuccess = {})
        assertTrue(viewModel.uiState.value.notification is NotificationState.Snackbar)

        viewModel.clearNotification()
        viewModel.clearError()

        assertEquals(NotificationState.None, viewModel.uiState.value.notification)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `thread messages are loaded through Thread get in chronological order`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ ->
                ids.map { id ->
                    sampleJmapEmail(
                        id = id,
                        unread = false,
                        receivedAt = when (id) {
                            "m1" -> "2026-01-01T10:00:00Z"
                            "m2" -> "2026-01-02T10:00:00Z"
                            else -> "2026-01-03T10:00:00Z"
                        }
                    ).copy(threadId = "thread-m1")
                }
            }
            threads = mapOf("thread-m1" to JmapThread("thread-m1", listOf("m2", "m1")))
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        assertEquals(listOf("m1", "m2"), viewModel.uiState.value.threadMessages.map { it.id })
    }

    @Test
    fun `inline cid images are separated from attachments and cached once`() = runTest(dispatcher) {
        val downloads = AtomicInteger(0)
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            downloadAttachmentHandler = { _, destination ->
                downloads.incrementAndGet()
                destination.writeBytes(byteArrayOf(1, 2, 3))
            }
            getEmailsHandler = { ids, _ ->
                ids.map { id ->
                    sampleJmapEmail(id, unread = false).copy(
                        threadId = "thread-m1",
                        attachments = listOf(
                            JmapBodyPart(
                                partId = "2",
                                blobId = "blob-inline",
                                size = 3,
                                name = "logo.png",
                                type = "image",
                                subtype = "png",
                                disposition = "inline",
                                cid = "logo@cid"
                            )
                        )
                    )
                }
            }
            threads = mapOf("thread-m1" to JmapThread("thread-m1", listOf("m1")))
        }
        val attachmentRepository = AttachmentRepository(
            jmapClient = api,
            cache = IncomingAttachmentCache(temporaryFolder.newFolder("inline-cache")),
            accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
        )
        val viewModel = createViewModel(api, attachmentRepository = attachmentRepository)
        advanceUntilIdle()
        awaitCondition { viewModel.uiState.value.inlineFiles["blob-inline"] != null }

        val state = viewModel.uiState.value
        assertTrue(state.message?.attachments.orEmpty().isEmpty())
        val inlineFile = state.inlineFiles["blob-inline"]
        assertTrue(File(requireNotNull(inlineFile)).isFile)
        assertEquals(1, downloads.get())

        viewModel.previewAttachment("blob-inline", "logo.png", "image/png", true)
        awaitCondition { viewModel.uiState.value.attachmentPreview != null }

        assertEquals(AttachmentPreviewKind.IMAGE, viewModel.uiState.value.attachmentPreview?.kind)
        assertEquals(1, downloads.get())
    }

    @Test
    fun `preview attachment reuses cached file without redownloading`() = runTest(dispatcher) {
        val downloads = AtomicInteger(0)
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            downloadAttachmentHandler = { _, destination ->
                downloads.incrementAndGet()
                destination.writeBytes(byteArrayOf(9, 8, 7))
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val attachmentRepository = AttachmentRepository(
            jmapClient = api,
            cache = IncomingAttachmentCache(temporaryFolder.newFolder("preview-cache")),
            accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
        )
        val viewModel = createViewModel(api, attachmentRepository = attachmentRepository)
        advanceUntilIdle()

        viewModel.previewAttachment("blob-photo", "photo.png", "image/png", true)
        awaitCondition { viewModel.uiState.value.attachmentPreview != null }
        val firstPreview = viewModel.uiState.value.attachmentPreview
        assertEquals(AttachmentPreviewKind.IMAGE, firstPreview?.kind)
        assertEquals("photo.png", firstPreview?.filename)

        viewModel.dismissAttachmentPreview()
        assertEquals(null, viewModel.uiState.value.attachmentPreview)

        viewModel.previewAttachment("blob-photo", "photo.png", "image/png", true)
        awaitCondition { viewModel.uiState.value.attachmentPreview != null }

        assertEquals(1, downloads.get())
    }

    @Test
    fun `quick reply sends reply to last thread message and clears input`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val composeRepository = RecordingComposeRepository()
        val viewModel = createViewModel(api, composeRepository = composeRepository)
        advanceUntilIdle()

        viewModel.updateQuickReply("Thanks!")
        viewModel.sendQuickReply()
        advanceUntilIdle()

        val sent = composeRepository.sent.single()
        assertEquals(EMAIL, sent.from)
        assertEquals(listOf("sender@example.test"), sent.to)
        assertEquals("Re: Subject m1", sent.subject)
        assertEquals("Thanks!", sent.body)
        assertEquals("", viewModel.uiState.value.quickReplyText)
        assertFalse(viewModel.uiState.value.isSendingQuickReply)
    }

    @Test
    fun `preview does not open when attachments are no longer allowed`() = runTest(dispatcher) {
        val downloads = AtomicInteger(0)
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            downloadAttachmentHandler = { _, destination ->
                downloads.incrementAndGet()
                destination.writeBytes(byteArrayOf(9, 8, 7))
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val attachmentRepository = AttachmentRepository(
            jmapClient = api,
            cache = IncomingAttachmentCache(temporaryFolder.newFolder("denied-cache")),
            accountKey = LocalAccountIdentity.of(SERVER, EMAIL)
        )
        val viewModel = createViewModel(
            api,
            attachmentRepository = attachmentRepository,
            canUseAttachmentsOverride = { false }
        )
        advanceUntilIdle()

        viewModel.previewAttachment("blob-photo", "photo.png", "image/png", true)
        awaitCondition { downloads.get() == 1 && viewModel.uiState.value.attachmentProgress.isEmpty() }

        assertNull(viewModel.uiState.value.attachmentPreview)
    }

    @Test
    fun `quick reply to an outgoing last message targets its recipient`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ ->
                ids.map { id ->
                    when (id) {
                        "m2" -> sampleJmapEmail(
                            id = "m2",
                            unread = false,
                            receivedAt = "2026-01-02T10:00:00Z"
                        ).copy(
                            threadId = "thread-m1",
                            from = listOf(EmailAddress(name = "User", email = EMAIL)),
                            to = listOf(EmailAddress(name = null, email = "colleague@example.test"))
                        )
                        else -> sampleJmapEmail(
                            id = id,
                            unread = false,
                            receivedAt = "2026-01-01T10:00:00Z"
                        ).copy(threadId = "thread-m1")
                    }
                }
            }
            threads = mapOf("thread-m1" to JmapThread("thread-m1", listOf("m1", "m2")))
        }
        val composeRepository = RecordingComposeRepository()
        val viewModel = createViewModel(api, composeRepository = composeRepository)
        advanceUntilIdle()

        viewModel.updateQuickReply("Following up")
        viewModel.sendQuickReply()
        advanceUntilIdle()

        val sent = composeRepository.sent.single()
        assertEquals(listOf("colleague@example.test"), sent.to)
        assertEquals("Re: Subject m2", sent.subject)
    }

    @Test
    fun `quick reply to outgoing message without other recipients falls back to previous sender`() =
        runTest(dispatcher) {
            val api = FakeJmapApiStub().apply {
                mailboxes = mailboxes()
                getEmailsHandler = { ids, _ ->
                    ids.map { id ->
                        when (id) {
                            "m2" -> sampleJmapEmail(
                                id = "m2",
                                unread = false,
                                receivedAt = "2026-01-02T10:00:00Z"
                            ).copy(
                                threadId = "thread-m1",
                                from = listOf(EmailAddress(name = "User", email = EMAIL)),
                                to = listOf(EmailAddress(name = null, email = EMAIL))
                            )
                            else -> sampleJmapEmail(
                                id = id,
                                unread = false,
                                receivedAt = "2026-01-01T10:00:00Z"
                            ).copy(threadId = "thread-m1")
                        }
                    }
                }
                threads = mapOf("thread-m1" to JmapThread("thread-m1", listOf("m1", "m2")))
            }
            val composeRepository = RecordingComposeRepository()
            val viewModel = createViewModel(api, composeRepository = composeRepository)
            advanceUntilIdle()

            viewModel.updateQuickReply("Fallback reply")
            viewModel.sendQuickReply()
            advanceUntilIdle()

            assertEquals(listOf("sender@example.test"), composeRepository.sent.single().to)
        }

    @Test
    fun `sharing installable package is blocked before download`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = mailboxes()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it, unread = false) } }
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        viewModel.shareAttachment("blob-apk", "update.apk", "application/vnd.android.package-archive", true)

        val notification = viewModel.uiState.value.notification as NotificationState.Snackbar
        assertEquals(
            "Открытие установочных пакетов Android из писем заблокировано",
            notification.message
        )
    }

    private suspend fun kotlinx.coroutines.test.TestScope.awaitCondition(
        timeoutMillis: Long = 3_000L,
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!condition()) {
            advanceUntilIdle()
            if (System.currentTimeMillis() > deadline) error("Condition was not met in time")
            Thread.sleep(5)
        }
        advanceUntilIdle()
    }

    private fun createViewModel(
        api: FakeJmapApiStub,
        composeRepository: IComposeRepository? = null,
        attachmentRepository: AttachmentRepository? = null,
        canUseAttachmentsOverride: (suspend () -> Boolean)? = { true }
    ) = MessageDetailViewModel(
        application = Application(),
        session = SavedSession(SERVER, EMAIL, "acc-1"),
        messageId = "m1",
        actionScope = actionScope,
        sourceFolderId = "inbox",
        repositoryOverride = MailRepository(api),
        actionsRepositoryOverride = null,
        composeRepositoryOverride = composeRepository,
        attachmentRepositoryOverride = attachmentRepository,
        canUseAttachmentsOverride = canUseAttachmentsOverride
    )

    private fun mailboxes() = listOf(
        JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"),
        JmapMailbox(id = "trash", name = "Trash", role = "trash")
    )

    private class RecordingComposeRepository : IComposeRepository {
        data class Sent(
            val from: String,
            val to: List<String>,
            val subject: String,
            val body: String,
            val inReplyTo: List<String>,
            val references: List<String>
        )

        val sent = mutableListOf<Sent>()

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
            sent += Sent(from, to, subject, body, inReplyTo, references)
            return Result.Success("submission-1")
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
        ): Result<String> = Result.Error(UnsupportedOperationException("unused"))

        override suspend fun loadDraft(draftId: String): Result<MessageDetail> =
            Result.Error(UnsupportedOperationException("unused"))

        override suspend fun deleteDraft(draftId: String): Result<Unit> = Result.Success(Unit)

        override suspend fun getEmailSubmissionStatus(submissionId: String): Result<EmailSubmissionStatus> =
            Result.Error(UnsupportedOperationException("unused"))

        override suspend fun uploadAttachment(
            data: ByteArray,
            mimeType: String,
            filename: String
        ): Result<Attachment> = Result.Error(UnsupportedOperationException("unused"))
    }

    private companion object {
        const val SERVER = "https://mail.example.test"
        const val EMAIL = "user@example.test"
    }
}

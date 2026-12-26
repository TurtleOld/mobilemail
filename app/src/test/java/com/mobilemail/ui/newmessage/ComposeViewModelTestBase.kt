@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import android.app.Application
import android.net.TestUri
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.security.ComposeDraftStore
import com.mobilemail.data.security.FileBackedSecureStringStore
import com.mobilemail.data.security.SecureComposeDraftStore
import com.mobilemail.data.security.StoredComposeDraft
import com.mobilemail.data.sync.AttachmentFileStore
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.EmailSubmissionStatus
import com.mobilemail.domain.model.Identity
import com.mobilemail.domain.model.MessageBody
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.ui.common.NotificationState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import java.io.File
import java.nio.file.Files
import java.util.Date

abstract class ComposeViewModelTestBase {
    protected lateinit var tempDir: File

    companion object {
        const val SERVER: String = "https://mail.example.com"
        const val EMAIL: String = "user@example.com"
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        tempDir = Files.createTempDirectory("compose-view-model-test").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    protected fun message(id: String, subject: String = "Исходное письмо"): MessageDetail =
        MessageDetail(
            id = id,
            threadId = "thread-$id",
            from = EmailAddress(name = "Отправитель", email = "sender@example.com"),
            to = listOf(EmailAddress(name = null, email = EMAIL)),
            subject = subject,
            date = Date(1_700_000_000_000L),
            body = MessageBody(text = "Текст письма"),
            flags = MessageFlags(unread = false)
        )

    protected fun openDraftStore(file: File): ComposeDraftStore =
        SecureComposeDraftStore(FileBackedSecureStringStore(file))

    protected fun ComposeDraftStore.snapshot(
        email: String = EMAIL,
        draftKey: String = DEFAULT_COMPOSE_DRAFT_KEY
    ): StoredComposeDraft? = load(LocalAccountIdentity.of(SERVER, email), draftKey)

    protected suspend fun ComposeViewModel.addAttachmentContent(
        name: String,
        type: String,
        bytes: ByteArray
    ) {
        val resolver = fakeAttachmentContentResolver(name, type, bytes)
        addAttachment(resolver, TestUri("content://mobilemail.test/$name"))
        awaitAttachmentOutcome(name)
    }

    protected suspend fun ComposeViewModel.awaitAttachmentOutcome(name: String) {
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                uiState.first { state ->
                    val message = (state.notification as? NotificationState.Snackbar)?.message
                    message != null && message != "Загрузка вложения: $name"
                }
            }
        }
    }

    @Suppress("LongParameterList")
    protected fun createViewModel(
        repository: IComposeRepository,
        attachmentStore: AttachmentFileStore = AttachmentFileStore(tempDir),
        draftStore: ComposeDraftStore = openDraftStore(File(tempDir, "drafts-${System.nanoTime()}.json")),
        server: String = SERVER,
        email: String = EMAIL,
        accountId: String = "account-1",
        draftKey: String = DEFAULT_COMPOSE_DRAFT_KEY,
        initialDraftId: String? = null,
        sendStatusScope: CoroutineScope = ComposeBackgroundScope.scope
    ): ComposeViewModel = ComposeViewModel(
        application = Application(),
        server = server,
        email = email,
        accountId = accountId,
        repositoryOverride = repository,
        attachmentStoreOverride = attachmentStore,
        draftStoreOverride = draftStore,
        draftKey = draftKey,
        initialDraftId = initialDraftId,
        sendStatusScope = sendStatusScope
    )
}

internal class SignallingDraftStore(
    private val delegate: ComposeDraftStore
) : ComposeDraftStore by delegate {
    private val _snapshots = MutableStateFlow<StoredComposeDraft?>(null)
    val snapshots: StateFlow<StoredComposeDraft?> = _snapshots.asStateFlow()

    override fun save(accountKey: String, draftKey: String, draft: StoredComposeDraft) {
        delegate.save(accountKey, draftKey, draft)
        _snapshots.value = delegate.load(accountKey, draftKey)
    }

    suspend fun awaitSavedDraftId(): StoredComposeDraft = withTimeout(5_000) {
        snapshots.filterNotNull().first { it.draftId != null }
    }
}

internal class RecordingRepository : IComposeRepository {
    val saveCalls = mutableListOf<SavedDraft>()
    val sendCalls = mutableListOf<SavedDraft>()
    val deletedDraftIds = mutableListOf<String>()
    val loadedDraftIds = mutableListOf<String>()
    var deleteFailure: Throwable? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    var uploadAttempts = 0
    var uploadFailure: Throwable? = null
    var beforeUpload: (() -> Unit)? = null
    var onUploadStarted: (() -> Unit)? = null
    var uploadGate: CompletableDeferred<Unit>? = null
    var onSend: (() -> Unit)? = null
    var onSave: (() -> Unit)? = null
    var saveFailure: Throwable? = null
    var savedDraftId: String? = null
    var sendResult: Result<String> = Result.Error(IllegalStateException("отправка не ожидалась"))
    var onGetEmailSubmissionStatus: (suspend (String) -> Result<EmailSubmissionStatus>)? = null
    var draftToLoad: Result<MessageDetail> = Result.Error(IllegalStateException("черновик не ожидался"))
    var identitiesResult: Result<List<Identity>> = Result.Success(emptyList())

    override suspend fun getIdentities(): Result<List<Identity>> = identitiesResult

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
    ): Result<String> {
        saveCalls += SavedDraft(
            from = from,
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            body = body,
            attachments = attachments,
            draftId = draftId,
            inReplyTo = inReplyTo,
            references = references
        )
        onSave?.invoke()
        val failure = saveFailure
        if (failure != null) return Result.Error(failure)
        return Result.Success(savedDraftId ?: "draft-${saveCalls.size}")
    }

    override suspend fun loadDraft(draftId: String): Result<MessageDetail> {
        loadedDraftIds += draftId
        return draftToLoad
    }

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String
    ): Result<Attachment> {
        uploadAttempts++
        beforeUpload?.invoke()
        onUploadStarted?.invoke()
        uploadGate?.await()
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
        onBeforeSubmission: (suspend () -> Unit)?,
        cc: List<String>,
        bcc: List<String>,
        inReplyTo: List<String>,
        references: List<String>,
        identityId: String?,
        replyTo: List<String>
    ): Result<String> {
        sendCalls += SavedDraft(
            from = from,
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            body = body,
            attachments = attachments,
            draftId = draftId,
            inReplyTo = inReplyTo,
            references = references,
            identityId = identityId,
            replyTo = replyTo
        )
        onSend?.invoke()
        return sendResult
    }

    override suspend fun deleteDraft(draftId: String): Result<Unit> {
        deleteGate?.await()
        deleteFailure?.let { return Result.Error(it) }
        deletedDraftIds += draftId
        return Result.Success(Unit)
    }

    override suspend fun getEmailSubmissionStatus(submissionId: String): Result<EmailSubmissionStatus> =
        onGetEmailSubmissionStatus?.invoke(submissionId)
            ?: Result.Error(IllegalStateException("статус не ожидался"))
}

internal data class SavedDraft(
    val subject: String,
    val body: String,
    val attachments: List<Attachment>,
    val draftId: String? = null,
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val from: String = "",
    val identityId: String? = null,
    val replyTo: List<String> = emptyList()
)

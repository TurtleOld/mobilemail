package com.mobilemail.data.sync

import android.app.Application
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.Result.Success
import com.mobilemail.domain.common.Result.Error
import com.mobilemail.data.jmap.JmapHttpException
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.jmap.SendOutcomeUnknownException
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.repository.ComposeRepository
import com.mobilemail.domain.model.toData
import com.mobilemail.data.oauth.OAuthException
import com.mobilemail.data.repository.MessageActionsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class SendParams(
    val to: List<String>,
    val subject: String,
    val body: String,
    val attachments: List<com.mobilemail.data.model.Attachment>,
    val draftId: String?,
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val from: String? = null,
    val identityId: String? = null,
    val replyTo: List<String> = emptyList(),
    val sendAt: String? = null
)

data class OfflineQueueSummary(
    val processedCount: Int,
    val failedCount: Int,
    val pendingCount: Int,
    val permanentFailedCount: Int = 0,
    val unknownOutcomeCount: Int = 0,
    val processedByAccount: Map<Pair<String, String>, Int> = emptyMap()
) {
    fun processedCountFor(server: String, email: String): Int =
        processedByAccount[server to email] ?: 0
}

data class OfflineQueueStats(
    val pendingCount: Int,
    val failedCount: Int,
    val permanentFailedCount: Int,
    val totalCount: Int,
    val unknownOutcomeCount: Int = 0
)

@Suppress("TooManyFunctions")
object OfflineQueueManager {
    const val TYPE_SEND = "send"
    const val TYPE_DELETE = "delete"
    const val TYPE_MOVE = "move"
    const val TYPE_MARK_READ = "mark_read"
    const val TYPE_TOGGLE_STAR = "toggle_star"

    const val STATUS_PENDING = "pending"
    const val STATUS_FAILED = "failed"
    const val STATUS_RUNNING = "running"

    /** Прямой запрос изменения флага ещё выполняется в текущем процессе. */
    const val STATUS_IN_FLIGHT = "in_flight"

    /** Запрос отправки уже ушёл на сервер; только для операций [TYPE_SEND]. */
    const val STATUS_SUBMITTING = "submitting"

    /** Результат отправки неизвестен: письмо нельзя отправлять повторно автоматически. */
    const val STATUS_UNKNOWN_OUTCOME = "unknown_outcome"
    const val STATUS_PERMANENT_FAILED = "permanent_failed"

    private val mutex = Mutex()

    /**
     * Ставит отправку письма в офлайн-очередь.
     *
     * @param outcomeUnknown True, когда запрос отправки мог дойти до сервера, но подтверждение
     *   потеряно: задание попадает в очередь как [STATUS_UNKNOWN_OUTCOME] и не повторяется
     *   автоматически.
     */
    suspend fun enqueueSend(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        params: SendParams,
        outcomeUnknown: Boolean = false
    ) {
        enqueue(
            application = application,
            type = TYPE_SEND,
            server = server,
            email = email,
            accountId = accountId,
            payload = buildSendPayload(params),
            status = if (outcomeUnknown) STATUS_UNKNOWN_OUTCOME else STATUS_PENDING
        )
        OfflineQueueWorker.scheduleContinuation(application)
    }

    internal fun buildSendPayload(params: SendParams): String = JSONObject().apply {
        put("to", params.to.toJsonArray())
        put("cc", params.cc.toJsonArray())
        put("bcc", params.bcc.toJsonArray())
        put("inReplyTo", params.inReplyTo.toJsonArray())
        put("references", params.references.toJsonArray())
        put("subject", params.subject)
        put("body", params.body)
        put("draftId", params.draftId)
        put("attachments", JSONArray().apply { params.attachments.forEach { put(it.toPayloadJson()) } })
        params.from?.takeIf { it.isNotBlank() }?.let { put("from", it) }
        params.identityId?.takeIf { it.isNotBlank() }?.let { put("identityId", it) }
        if (params.replyTo.isNotEmpty()) put("replyTo", params.replyTo.toJsonArray())
        params.sendAt?.takeIf { it.isNotBlank() }?.let { put("sendAt", it) }
    }.toString()

    private fun List<String>.toJsonArray(): JSONArray = JSONArray().apply { forEach { put(it) } }

    private fun Attachment.toPayloadJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("filename", filename)
        put("mime", mime)
        put("size", size)
        put("localFilePath", localFilePath)
        put("isUploaded", isUploaded)
    }

    @Suppress("LongParameterList")
    suspend fun enqueueSend(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftId: String?,
        outcomeUnknown: Boolean = false,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        from: String? = null,
        identityId: String? = null,
        replyTo: List<String> = emptyList(),
        sendAt: String? = null
    ) = enqueueSend(
        application = application,
        server = server,
        email = email,
        accountId = accountId,
        params = SendParams(
            to = to,
            subject = subject,
            body = body,
            attachments = attachments,
            draftId = draftId,
            cc = cc,
            bcc = bcc,
            inReplyTo = inReplyTo,
            references = references,
            from = from,
            identityId = identityId,
            replyTo = replyTo,
            sendAt = sendAt
        ),
        outcomeUnknown = outcomeUnknown
    )

    suspend fun enqueueDelete(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        messageId: String
    ) {
        enqueue(application, TYPE_DELETE, server, email, accountId, JSONObject().put("messageId", messageId).toString())
        OfflineQueueWorker.scheduleContinuation(application)
    }

    suspend fun enqueueMove(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        messageId: String,
        fromMailboxId: String,
        toMailboxId: String
    ) {
        enqueue(
            application,
            TYPE_MOVE,
            server,
            email,
            accountId,
            JSONObject().apply {
                put("messageId", messageId)
                put("fromMailboxId", fromMailboxId)
                put("toMailboxId", toMailboxId)
            }.toString()
        )
        OfflineQueueWorker.scheduleContinuation(application)
    }

    suspend fun enqueueMarkRead(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        messageId: String,
        isRead: Boolean
    ) {
        enqueue(
            application,
            TYPE_MARK_READ,
            server,
            email,
            accountId,
            JSONObject().apply {
                put("messageId", messageId)
                put("isRead", isRead)
            }.toString()
        )
        OfflineQueueWorker.scheduleContinuation(application)
    }

    suspend fun enqueueToggleStar(
        application: Application,
        server: String,
        email: String,
        accountId: String,
        messageId: String,
        isStarred: Boolean
    ) {
        enqueue(
            application,
            TYPE_TOGGLE_STAR,
            server,
            email,
            accountId,
            JSONObject().apply {
                put("messageId", messageId)
                put("isStarred", isStarred)
            }.toString()
        )
        OfflineQueueWorker.scheduleContinuation(application)
    }

    suspend fun processPending(application: Application, limit: Int = 25): OfflineQueueSummary = mutex.withLock {
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        QueuedAttachmentCleanup.releaseOrphans(application)
        processOperations(
            dao = dao,
            limit = limit,
            releaseAttachments = { operation -> QueuedAttachmentCleanup.releaseForOperations(application, listOf(operation)) }
        ) { operation, onBeforeSubmission -> executeOperation(application, dao, operation, onBeforeSubmission) }
    }

    /**
     * Выполняет задания очереди.
     *
     * @param execute обработчик задания; второй аргумент — точка восстановления, которую
     *   операция отправки обязана вызвать непосредственно перед запросом EmailSubmission/set.
     */
    internal suspend fun processOperations(
        dao: PendingOperationDao,
        limit: Int,
        releaseAttachments: suspend (PendingOperationEntity) -> Unit = {},
        execute: suspend (PendingOperationEntity, suspend () -> Unit) -> Result<Unit>
    ): OfflineQueueSummary {
        // No worker is running while the mutex is held, so any 'running' row was left by a killed process.
        dao.resetRunning(System.currentTimeMillis())
        // A 'submitting' row died after the EmailSubmission/set request may have reached the server,
        // so its result is unknown and it must not be resent automatically.
        dao.resetInterruptedSubmissions(System.currentTimeMillis())
        PendingStateActionQueue.recoverInterrupted(dao, System.currentTimeMillis())
        val operations = dao.getProcessable(limit)
        val supersededIds = mutableSetOf<Long>()
        val processedByAccount = mutableMapOf<Pair<String, String>, Int>()
        var processedCount = 0
        var failedCount = 0

        operations.forEach { operation ->
            if (operation.id in supersededIds) return@forEach
            PendingStateActionQueue.withActionLock(operation) {
                if (dao.claimRunning(operation.id, System.currentTimeMillis()) == 0) return@withActionLock
                val claimed = dao.getById(operation.id) ?: return@withActionLock
                val onBeforeSubmission: suspend () -> Unit = {
                    dao.updateStatus(
                        id = claimed.id,
                        status = STATUS_SUBMITTING,
                        attemptCount = claimed.attemptCount,
                        lastError = claimed.lastError,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                val result = try {
                    execute(claimed, onBeforeSubmission)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.Error(error)
                }

                when (result) {
                    is Result.Success -> {
                        supersededIds.addAll(PendingStateActionQueue.removeOlderSuperseded(dao, claimed))
                        dao.deleteById(claimed.id)
                        // Копии освобождаются после удаления строки, чтобы она не считалась их потребителем.
                        releaseAttachments(claimed)
                        val accountKey = claimed.server to claimed.email
                        processedByAccount[accountKey] = (processedByAccount[accountKey] ?: 0) + 1
                        processedCount++
                    }
                    is Result.Error -> {
                        if (result.exception is QueueOperationRemovedException) return@withActionLock
                        val nextAttemptCount = claimed.attemptCount + 1
                        val status = resolveNextStatus(
                            operationType = claimed.type,
                            nextAttemptCount = nextAttemptCount,
                            error = result.exception
                        )
                        if (status != STATUS_PERMANENT_FAILED) {
                            supersededIds.addAll(PendingStateActionQueue.removeOlderSuperseded(dao, claimed))
                        }
                        if (status == STATUS_FAILED) {
                            failedCount++
                        }
                        dao.updateStatus(
                            id = claimed.id,
                            status = status,
                            attemptCount = nextAttemptCount,
                            lastError = result.exception.message,
                            updatedAt = System.currentTimeMillis()
                        )
                    }
                }
            }
        }

        val pendingCount = dao.getPendingCount()
        val permanentFailedCount = dao.getPermanentFailedCount()
        return OfflineQueueSummary(
            processedCount = processedCount,
            failedCount = failedCount,
            pendingCount = pendingCount,
            permanentFailedCount = permanentFailedCount,
            unknownOutcomeCount = dao.getUnknownOutcomeCount(),
            processedByAccount = processedByAccount
        )
    }

    suspend fun beginStateAction(
        application: Application,
        type: String,
        server: String,
        email: String,
        accountId: String,
        messageId: String,
        value: Boolean
    ): Long {
        val payload = JSONObject().apply {
            put("messageId", messageId)
            when (type) {
                TYPE_MARK_READ -> put("isRead", value)
                TYPE_TOGGLE_STAR -> put("isStarred", value)
                else -> error("Unsupported state action: $type")
            }
        }.toString()
        return PendingStateActionQueue.begin(
            dao = AppDatabase.getInstance(application).pendingOperationDao(),
            type = type,
            server = server,
            email = email,
            accountId = accountId,
            payload = payload
        )
    }

    suspend fun completeStateAction(application: Application, id: Long) {
        PendingStateActionQueue.complete(AppDatabase.getInstance(application).pendingOperationDao(), id)
    }

    suspend fun requeueStateAction(application: Application, id: Long) {
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        if (PendingStateActionQueue.requeue(dao, id)) {
            OfflineQueueWorker.scheduleContinuation(application)
        }
    }

    suspend fun discardStateAction(application: Application, id: Long) {
        PendingStateActionQueue.discard(AppDatabase.getInstance(application).pendingOperationDao(), id)
    }

    fun releaseStateAction(id: Long) {
        PendingStateActionQueue.release(id)
    }

    fun observeAll(application: Application) = AppDatabase.getInstance(application).pendingOperationDao().observeAll()

    fun observeForAccount(application: Application, server: String, email: String) =
        AppDatabase.getInstance(application).pendingOperationDao().observeForAccount(server, email)

    suspend fun getStats(application: Application, server: String, email: String): OfflineQueueStats {
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        return statsForAccount(dao, server, email)
    }

    internal suspend fun statsForAccount(
        dao: PendingOperationDao,
        server: String,
        email: String
    ): OfflineQueueStats = statsFor(dao.getForAccount(server, email))

    internal fun statsFor(operations: List<PendingOperationEntity>): OfflineQueueStats {
        val counts = operations.groupingBy { it.statsBucket() }.eachCount()
        val pending = counts[QueueStatsBucket.PENDING] ?: 0
        val failed = counts[QueueStatsBucket.FAILED] ?: 0
        val permanent = counts[QueueStatsBucket.PERMANENT_FAILED] ?: 0
        val unknownOutcome = counts[QueueStatsBucket.UNKNOWN_OUTCOME] ?: 0
        return OfflineQueueStats(
            pendingCount = pending,
            failedCount = failed,
            permanentFailedCount = permanent,
            totalCount = pending + failed + permanent + unknownOutcome,
            unknownOutcomeCount = unknownOutcome
        )
    }

    private fun PendingOperationEntity.statsBucket(): QueueStatsBucket = when (status) {
        STATUS_FAILED -> QueueStatsBucket.FAILED
        STATUS_PERMANENT_FAILED -> QueueStatsBucket.PERMANENT_FAILED
        STATUS_UNKNOWN_OUTCOME -> QueueStatsBucket.UNKNOWN_OUTCOME
        else -> QueueStatsBucket.PENDING
    }

    private enum class QueueStatsBucket {
        PENDING,
        FAILED,
        PERMANENT_FAILED,
        UNKNOWN_OUTCOME
    }

    suspend fun remove(application: Application, id: Long) {
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        val operation = dao.getById(id)
        dao.delete(id)
        QueuedAttachmentCleanup.releaseForOperations(application, listOfNotNull(operation))
    }

    suspend fun retryOne(application: Application, id: Long) {
        retryOne(AppDatabase.getInstance(application).pendingOperationDao(), id, System.currentTimeMillis())
        OfflineQueueWorker.scheduleContinuation(application)
    }

    internal suspend fun retryOne(dao: PendingOperationDao, id: Long, updatedAt: Long) {
        dao.retryById(id, updatedAt)
    }

    suspend fun retryAllFailed(application: Application, server: String, email: String) {
        retryAllFailed(
            dao = AppDatabase.getInstance(application).pendingOperationDao(),
            server = server,
            email = email,
            updatedAt = System.currentTimeMillis()
        )
        OfflineQueueWorker.scheduleContinuation(application)
    }

    internal suspend fun retryAllFailed(
        dao: PendingOperationDao,
        server: String,
        email: String,
        updatedAt: Long
    ) {
        dao.retryAllFailed(server, email, updatedAt)
    }

    suspend fun clearFailed(application: Application, server: String, email: String) {
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        val operations = dao.getFailedOperations(server, email)
        dao.clearFailed(server, email)
        QueuedAttachmentCleanup.releaseForOperations(application, operations)
    }

    fun shouldQueue(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            when (current) {
                is IOException -> return true
                is JmapHttpException -> if (isRetryableHttpStatus(current.statusCode)) return true
                is OAuthException -> if (current.statusCode?.let(::isRetryableHttpStatus) == true) return true
            }
            current = current.cause
        }
        return false
    }

    private fun isRetryableHttpStatus(statusCode: Int): Boolean =
        statusCode == 408 || statusCode == 429 || statusCode in 500..599

    /**
     * Проверяет, что отправка могла дойти до сервера, но её результат неизвестен.
     *
     * @param error ошибка операции отправки, включая обёрнутые причины.
     * @return True, когда письмо нельзя отправлять повторно без решения пользователя.
     */
    fun isSendOutcomeUnknown(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is SendOutcomeUnknownException) return true
            current = current.cause
        }
        return false
    }

    private suspend fun enqueue(
        application: Application,
        type: String,
        server: String,
        email: String,
        accountId: String,
        payload: String,
        status: String = STATUS_PENDING
    ) {
        val now = PendingStateActionQueue.orderFor(type)
        val dao = AppDatabase.getInstance(application).pendingOperationDao()
        val operation = PendingOperationEntity(
            type = type,
            server = server,
            email = email,
            accountId = accountId,
            payload = payload,
            status = status,
            attemptCount = 0,
            lastError = null,
            createdAt = now,
            updatedAt = now
        )
        dao.insert(operation)
    }

    private suspend fun executeOperation(
        application: Application,
        dao: PendingOperationDao,
        operation: PendingOperationEntity,
        onBeforeSubmission: suspend () -> Unit
    ): Result<Unit> {
        val client = MailClientFactory.create(
            application = application,
            server = operation.server,
            email = operation.email,
            accountId = operation.accountId
        )
        val messageDao = runCatching { AppDatabase.getInstance(application).messageDao() }.getOrNull()
        val localAccountId = com.mobilemail.data.local.LocalAccountIdentity.of(operation.server, operation.email)
        val actionsRepository = MessageActionsRepository(client, messageDao, localAccountId)

        return when (operation.type) {
            TYPE_SEND -> OfflineQueueSendExecutor.execute(
                repository = ComposeRepository(client),
                payload = operation.payload,
                fromEmail = operation.email,
                onBeforeSubmission = onBeforeSubmission,
                onPayloadUpdated = { updatedPayload ->
                    if (!dao.updateOperationPayload(operation.id, updatedPayload)) {
                        throw QueueOperationRemovedException(operation.id)
                    }
                }
            )
            TYPE_DELETE -> executeDelete(actionsRepository, operation.payload)
            TYPE_MOVE -> executeMove(actionsRepository, operation.payload)
            TYPE_MARK_READ -> executeMarkRead(actionsRepository, operation.payload)
            TYPE_TOGGLE_STAR -> executeToggleStar(actionsRepository, operation.payload)
            else -> Result.Error(IllegalArgumentException("Unsupported queue op: ${operation.type}"))
        }
    }

    private suspend fun executeDelete(
        actionsRepository: MessageActionsRepository,
        payload: String
    ): Result<Unit> {
        val json = JSONObject(payload)
        return actionsRepository.deleteMessage(json.getString("messageId")).mapUnit()
    }

    private suspend fun executeMove(
        actionsRepository: MessageActionsRepository,
        payload: String
    ): Result<Unit> {
        val json = JSONObject(payload)
        return actionsRepository.moveMessage(
            messageId = json.getString("messageId"),
            fromMailboxId = json.getString("fromMailboxId"),
            toMailboxId = json.getString("toMailboxId")
        ).mapUnit()
    }

    private suspend fun executeMarkRead(
        actionsRepository: MessageActionsRepository,
        payload: String
    ): Result<Unit> {
        val json = JSONObject(payload)
        return actionsRepository
            .markAsRead(json.getString("messageId"), json.getBoolean("isRead"))
            .mapUnit()
    }

    private suspend fun executeToggleStar(
        actionsRepository: MessageActionsRepository,
        payload: String
    ): Result<Unit> {
        val json = JSONObject(payload)
        return actionsRepository
            .toggleStarred(json.getString("messageId"), json.getBoolean("isStarred"))
            .mapUnit()
    }

    private fun Result<Boolean>.mapUnit(): Result<Unit> {
        return fold(
            onError = { Result.Error(it) },
            onSuccess = { Result.Success(Unit) }
        )
    }

    private fun maxAttemptsFor(type: String): Int = when (type) {
        TYPE_SEND -> 8
        TYPE_DELETE, TYPE_MOVE -> 6
        TYPE_MARK_READ, TYPE_TOGGLE_STAR -> 4
        else -> 4
    }

    internal fun resolveNextStatus(
        operationType: String,
        nextAttemptCount: Int,
        error: Throwable
    ): String {
        return when {
            isSendOutcomeUnknown(error) -> STATUS_UNKNOWN_OUTCOME
            !shouldQueue(error) -> STATUS_PERMANENT_FAILED
            nextAttemptCount >= maxAttemptsFor(operationType) -> STATUS_PERMANENT_FAILED
            else -> STATUS_FAILED
        }
    }
}

package com.mobilemail.ui.newmessage

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.model.Attachment
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Снимок редактируемого письма, который передаётся в сохранение или отправку.
 */
data class DraftSnapshot(
    val to: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
    val attachments: List<Attachment> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val from: String? = null,
    val identityId: String? = null,
    val replyTo: List<String> = emptyList(),
    val sendAt: String? = null
) {
    val isEmpty: Boolean
        get() = to.isEmpty() && cc.isEmpty() && bcc.isEmpty() && subject.isBlank() &&
            body.isBlank() && attachments.isEmpty()
}

sealed interface DraftSaveResult {
    data object Success : DraftSaveResult
    data class Failure(val error: AppError) : DraftSaveResult

    val isSuccess: Boolean
        get() = this is Success
}

/**
 * Последовательно выполняет сохранения и отправку одного черновика.
 *
 * В любой момент выполняется не больше одной операции над черновиком: отправка ждёт
 * начатое сохранение, а правки, пришедшие во время сохранения, склеиваются в один запрос
 * с последним снимком. Идентификатор черновика меняет только завершившееся сохранение,
 * поэтому устаревший ответ не может заменить актуальный.
 */
class DraftSyncCoordinator(
    private val scope: CoroutineScope,
    private val saveDraft: suspend (snapshot: DraftSnapshot, draftId: String?) -> Result<String>,
    private val sendMessage: suspend (snapshot: DraftSnapshot, draftId: String?) -> Result<String>,
    initialDraftId: String? = null,
    private val onDraftIdChanged: (String?) -> Unit = {},
    private val onDraftSent: (String?) -> Unit = {}
) {

    private val mutex = Mutex()
    private val pending = MutableStateFlow<DraftSnapshot?>(null)
    private val _isSaving = MutableStateFlow(false)

    @Volatile
    var draftId: String? = initialDraftId
        private set

    /** Истина, пока есть сохранение в работе или в очереди. */
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private var persisted: DraftSnapshot? = null
    private var sent = false
    private var discarded = false

    /** Ставит снимок в очередь на сохранение, вытесняя ещё не начатые правки. */
    fun requestSave(snapshot: DraftSnapshot) {
        if (sent || discarded) return
        pending.value = snapshot
        _isSaving.value = true
        scope.launch { drain() }
    }

    /** Сохранение при выходе подтверждается только после ответа сервера. */
    suspend fun save(snapshot: DraftSnapshot): DraftSaveResult = mutex.withLock {
        if (sent || discarded || snapshot == persisted) return@withLock DraftSaveResult.Success
        _isSaving.value = true
        try {
            persist(snapshot).fold(
                onError = { DraftSaveResult.Failure(ErrorMapper.mapException(it)) },
                onSuccess = { DraftSaveResult.Success }
            )
        } finally {
            _isSaving.value = pending.value != null && !discarded
        }
    }

    fun discard() {
        pending.value = null
        discarded = true
        draftId = null
        persisted = null
        _isSaving.value = false
    }

    /**
     * Удаляет черновик, дожидаясь завершения активного сохранения и отменяя ещё не начатые.
     * Возвращает идентификатор, который был актуальным на момент удаления.
     */
    suspend fun deleteDraft(
        delete: suspend (draftId: String) -> Result<Unit>,
        onDeleted: (String?) -> Unit = {}
    ): Result<Unit> = mutex.withLock {
        if (discarded || sent) return@withLock Result.Success(Unit)
        val targetId = draftId
        val result = if (targetId == null) {
            Result.Success(Unit)
        } else {
            delete(targetId)
        }
        if (result.isSuccess) {
            pending.value = null
            discarded = true
            draftId = null
            persisted = null
            _isSaving.value = false
            onDeleted(targetId)
        } else {
            _isSaving.value = pending.value != null
        }
        result
    }

    /** Дожидается текущего сохранения и отправляет последний снимок с актуальным draftId. */
    suspend fun send(snapshot: DraftSnapshot): Result<String> = mutex.withLock {
        if (discarded) return@withLock Result.Error(IllegalStateException("Черновик удалён"))
        pending.value = null
        val result = sendMessage(snapshot, draftId)
        if (result.isSuccess) {
            sent = true
            val previousDraftId = draftId
            draftId = null
            persisted = null
            if (previousDraftId != null) {
                onDraftIdChanged(null)
            }
            onDraftSent(previousDraftId)
        } else if (result is Result.Error &&
            com.mobilemail.data.sync.OfflineQueueManager.isSendOutcomeUnknown(result.exception)
        ) {
            sent = true
            pending.value = null
        } else {
            // Письмо не ушло, поэтому несохранённые правки возвращаются в очередь.
            pending.value = snapshot
            scope.launch { drain() }
        }
        _isSaving.value = pending.value != null
        result
    }

    private suspend fun drain() {
        var snapshot = takePending()
        while (snapshot != null && !discarded) {
            val current = snapshot
            mutex.withLock {
                when {
                    discarded -> pending.value = null
                    sent -> pending.value = null
                    current != persisted -> persist(current)
                }
            }
            _isSaving.value = pending.value != null && !discarded
            snapshot = takePending()
        }
        if (discarded) pending.value = null
        _isSaving.value = pending.value != null && !discarded
    }

    private fun takePending(): DraftSnapshot? {
        while (true) {
            val current = pending.value ?: return null
            if (pending.compareAndSet(current, null)) return current
        }
    }

    private suspend fun persist(snapshot: DraftSnapshot): Result<String> {
        _isSaving.value = true
        return saveDraft(snapshot, draftId).onSuccess { newDraftId ->
            if (discarded) {
                onDraftIdChanged(newDraftId)
            } else {
                draftId = newDraftId
                persisted = snapshot
                onDraftIdChanged(newDraftId)
            }
        }
    }
}

package com.mobilemail.ui.newmessage

import com.mobilemail.domain.model.Attachment
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Текст и вложения черновика, которые вводит пользователь. */
data class ComposeDraft(
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val attachments: List<Attachment> = emptyList(),
    val autoSignatureBody: String? = null
) {
    val isEmpty: Boolean
        get() = to.isBlank() && subject.isBlank() &&
            (body.isBlank() || body == autoSignatureBody) && attachments.isEmpty()

    internal fun toServerPayload(): ComposeDraft =
        if (isEmpty) {
            copy(body = "", autoSignatureBody = null)
        } else {
            copy(autoSignatureBody = null)
        }
}

/**
 * Хранит текст и вложения черновика и сохраняет их на сервере с задержкой [debounceMillis].
 *
 * Состояние живёт вне композиции, поэтому переживает пересоздание экрана.
 * Снимок считается сохранённым только после того, как [saveDraft] вернул `true`.
 *
 * @param saveDraft сохраняет черновик; возвращает `true`, только когда сервер подтвердил запись.
 */
class ComposeDraftEditor(
    private val saveDraft: suspend (ComposeDraft) -> Boolean,
    private val debounceMillis: Long = AUTOSAVE_DEBOUNCE_MILLIS,
    initialDraft: ComposeDraft = ComposeDraft(),
    initialSeeded: Boolean = false
) {
    private val _draft = MutableStateFlow(initialDraft)
    val draft: StateFlow<ComposeDraft> = _draft.asStateFlow()

    // Сериализует записи: иначе автосохранение и выход могут создать два черновика.
    private val saveMutex = Mutex()
    private var savedDraft: ComposeDraft? = if (initialSeeded) initialDraft else null
    private var seeded = initialSeeded
    private var signatureApplied = initialSeeded

    /** Подставляет переданный текст (ответ, пересылку) один раз — при повторном создании экрана не затирает правки. */
    fun seed(to: String, subject: String, body: String) {
        if (seeded) return
        seeded = true
        if (to.isBlank() && subject.isBlank() && body.isBlank()) return
        _draft.value = ComposeDraft(to = to, subject = subject, body = body)
    }

    fun updateTo(value: String) {
        _draft.value = _draft.value.copy(to = value)
    }

    fun updateSubject(value: String) {
        _draft.value = _draft.value.copy(subject = value)
    }

    fun updateBody(value: String) {
        _draft.value = _draft.value.copy(body = value, autoSignatureBody = null)
    }

    fun updateAttachments(attachments: List<Attachment>) {
        _draft.value = _draft.value.copy(attachments = attachments)
    }

    fun appendSignatureIfEmpty(signature: String) {
        if (signatureApplied) return
        signatureApplied = true
        if (signature.isBlank() || _draft.value.body.isNotBlank()) return
        val body = "\n\n$signature"
        _draft.value = _draft.value.copy(body = body, autoSignatureBody = body)
    }

    /** Очищает редактор при явном удалении черновика. */
    fun discard() {
        seeded = true
        signatureApplied = true
        savedDraft = null
        _draft.value = ComposeDraft()
    }

    /** Возвращает последнюю подтверждённую сервером версию, отбрасывая несохранённые правки. */
    fun revertToSaved(): ComposeDraft {
        val restored = savedDraft ?: ComposeDraft()
        _draft.value = restored
        return restored
    }

    fun isDirty(): Boolean {
        val snapshot = _draft.value
        return snapshot != savedDraft && (savedDraft != null || !snapshot.isEmpty)
    }

    /** Ждёт [debounceMillis] и сохраняет изменившийся черновик; возвращает `true`, если сохранять нечего или запись подтверждена. */
    suspend fun autosave(): Boolean {
        if (!isDirty()) return true
        delay(debounceMillis)
        return saveIfChanged()
    }

    /** Сохраняет черновик сразу, не дожидаясь задержки автосохранения. */
    suspend fun flush(): Boolean {
        while (true) {
            if (!saveIfChanged()) return false
            if (!isDirty()) return true
        }
    }

    private suspend fun saveIfChanged(): Boolean = saveMutex.withLock {
        val snapshot = _draft.value
        if (snapshot == savedDraft || (savedDraft == null && snapshot.isEmpty)) return@withLock true
        // Запись не отменяем: отмена после отправки запроса оставила бы на сервере лишний черновик.
        val saved = withContext(NonCancellable) { saveDraft(snapshot.toServerPayload()) }
        if (saved) savedDraft = snapshot
        saved
    }

    companion object {
        const val AUTOSAVE_DEBOUNCE_MILLIS = 1200L
    }
}

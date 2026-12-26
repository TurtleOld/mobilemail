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
    val autoSignatureBody: String? = null,
    val cc: String = "",
    val bcc: String = "",
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList()
) {
    val isEmpty: Boolean
        get() = to.isBlank() && cc.isBlank() && bcc.isBlank() && subject.isBlank() &&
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
    initialSeeded: Boolean = false,
    initialConfirmed: Boolean = false
) {
    private val _draft = MutableStateFlow(initialDraft)
    val draft: StateFlow<ComposeDraft> = _draft.asStateFlow()

    // Сериализует записи: иначе автосохранение и выход могут создать два черновика.
    private val saveMutex = Mutex()
    private var savedDraft: ComposeDraft? = if (initialConfirmed) initialDraft else null
    private var restoredDraft: ComposeDraft? = if (initialSeeded && !initialConfirmed) initialDraft else null
    private var seeded = initialSeeded
    private var signatureApplied = initialSeeded

    /**
     * Подставляет переданный текст (ответ, пересылку) один раз — при повторном создании экрана не затирает правки.
     * @return true, если черновик был заполнен заново.
     */
    @Suppress("LongParameterList")
    fun seed(
        to: String,
        subject: String,
        body: String,
        cc: String = "",
        bcc: String = "",
        attachments: List<Attachment> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList()
    ): Boolean {
        if (seeded) return false
        seeded = true
        val hasText = listOf(to, cc, bcc, subject, body).any(String::isNotBlank)
        if (!hasText && attachments.isEmpty()) {
            return false
        }
        _draft.value = ComposeDraft(
            to = to,
            cc = cc,
            bcc = bcc,
            subject = subject,
            body = body,
            attachments = attachments,
            inReplyTo = inReplyTo,
            references = references
        )
        return true
    }

    fun updateTo(value: String) {
        _draft.value = _draft.value.copy(to = value)
    }

    fun updateCc(value: String) {
        _draft.value = _draft.value.copy(cc = value)
    }

    fun updateBcc(value: String) {
        _draft.value = _draft.value.copy(bcc = value)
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
        if (signature.isBlank()) return
        val currentBody = _draft.value.body
        val signatureBlock = "\n\n$signature"
        val body = when {
            currentBody.isBlank() -> signatureBlock
            // Ответ и пересылка уже содержат цитату: подпись должна стоять над ней.
            currentBody.startsWith("\n") -> signatureBlock + currentBody
            else -> "$signatureBlock\n\n$currentBody"
        }
        _draft.value = _draft.value.copy(body = body, autoSignatureBody = signatureBlock)
    }

    /** Replaces the auto signature when switching identities until the user edits the body. */
    fun applyIdentitySignature(signature: String) {
        if (!signatureApplied) {
            appendSignatureIfEmpty(signature)
            return
        }
        val current = _draft.value
        val previousBlock = current.autoSignatureBody ?: return
        if (!current.body.startsWith(previousBlock)) return
        val newBlock = if (signature.isBlank()) "" else "\n\n$signature"
        _draft.value = current.copy(
            body = newBlock + current.body.removePrefix(previousBlock),
            autoSignatureBody = newBlock.takeIf { it.isNotBlank() }
        )
    }

    /** Загружает подтверждённый сервером черновик целиком, не помечая его как изменённый. */
    fun loadInitial(draft: ComposeDraft) {
        seeded = true
        signatureApplied = true
        savedDraft = draft
        restoredDraft = null
        _draft.value = draft
    }

    /** Очищает редактор при явном удалении черновика. */
    fun discard() {
        seeded = true
        signatureApplied = true
        savedDraft = null
        restoredDraft = null
        _draft.value = ComposeDraft()
    }

    /** Возвращает последнюю подтверждённую сервером версию, отбрасывая несохранённые правки. */
    fun revertToSaved(): ComposeDraft {
        val restored = savedDraft ?: restoredDraft ?: ComposeDraft()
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
        if (saved) {
            savedDraft = snapshot
            restoredDraft = null
        }
        saved
    }

    companion object {
        const val AUTOSAVE_DEBOUNCE_MILLIS = 1200L
    }
}

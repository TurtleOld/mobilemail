@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import com.mobilemail.domain.model.Attachment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Проверяет [ComposeDraftEditor] через его публичную границу: текст [ComposeDraftEditor.draft],
 * [ComposeDraftEditor.autosave] и [ComposeDraftEditor.flush]. Сохранение на сервер подменяется
 * лямбдой, которая решает, подтверждена ли запись.
 */
class ComposeDraftEditorTest {

    @Test
    fun `draft survives screen recreation`() {
        val editor = ComposeDraftEditor(saveDraft = { true })
        editor.seed(to = "a@example.com", subject = "Тема", body = "Текст")
        editor.updateBody("Текст с правкой")

        // Пересоздание экрана: новая композиция заново подставляет переданный текст.
        editor.seed(to = "a@example.com", subject = "Тема", body = "Текст")

        assertEquals("a@example.com", editor.draft.value.to)
        assertEquals("Тема", editor.draft.value.subject)
        assertEquals("Текст с правкой", editor.draft.value.body)
    }

    @Test
    fun `exit before autosave delay saves the latest edit`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })
        editor.updateTo("a@example.com")
        editor.updateSubject("Тема")
        editor.updateBody("Последняя правка")

        assertTrue(editor.flush())

        assertEquals(1, saved.size)
        assertEquals("Последняя правка", saved.single().body)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `failed save is not marked as saved and can be retried`() = runTest {
        var serverAccepts = false
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            serverAccepts
        })
        editor.updateSubject("Тема")
        editor.updateBody("Текст")

        assertFalse(editor.flush())
        assertTrue(editor.isDirty())

        serverAccepts = true
        assertTrue(editor.flush())

        assertFalse(editor.isDirty())
        assertEquals(listOf("Текст", "Текст"), saved.map { it.body })
    }

    @Test
    fun `autosave saves after the debounce and skips an unchanged draft`() = runTest {
        var calls = 0
        val editor = ComposeDraftEditor(saveDraft = {
            calls++
            true
        })
        editor.updateBody("Черновик")

        val job = launch { editor.autosave() }
        advanceTimeBy(ComposeDraftEditor.AUTOSAVE_DEBOUNCE_MILLIS - 1)
        runCurrent()
        assertEquals(0, calls)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, calls)
        job.join()

        assertTrue(editor.autosave())
        assertEquals(1, calls)
    }

    @Test
    fun `autosave skips an empty draft`() = runTest {
        var calls = 0
        val editor = ComposeDraftEditor(saveDraft = {
            calls++
            true
        })

        assertTrue(editor.autosave())
        assertTrue(editor.flush())
        assertEquals(0, calls)
    }

    @Test
    fun `exit during in-flight autosave still saves the latest text`() = runTest {
        val saved = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.body
            gate.await()
            true
        })
        editor.updateBody("Черновик")

        val autosave = async { editor.autosave() }
        advanceTimeBy(ComposeDraftEditor.AUTOSAVE_DEBOUNCE_MILLIS)
        runCurrent()

        editor.updateBody("Черновик с правкой")
        val flush = async { editor.flush() }
        runCurrent()
        gate.complete(Unit)

        assertTrue(autosave.await())
        assertTrue(flush.await())
        assertEquals(listOf("Черновик", "Черновик с правкой"), saved)
    }

    @Test
    fun `attachment added after text save is saved on exit`() = runTest {
        val saved = mutableListOf<List<Attachment>>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.attachments
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateSubject("Тема")
        editor.updateBody("Текст")
        assertTrue(editor.flush())

        editor.updateAttachments(listOf(attachment))
        assertTrue(editor.flush())

        assertEquals(listOf(emptyList(), listOf(attachment)), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `attachment removed after text save is saved on exit`() = runTest {
        val saved = mutableListOf<List<Attachment>>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.attachments
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateBody("Текст")
        editor.updateAttachments(listOf(attachment))
        assertTrue(editor.flush())

        editor.updateAttachments(emptyList())
        assertTrue(editor.flush())

        assertEquals(listOf(listOf(attachment), emptyList()), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `autosave saves attachment change after text was saved`() = runTest {
        val saved = mutableListOf<List<Attachment>>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.attachments
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateBody("Текст")
        assertTrue(editor.flush())

        editor.updateAttachments(listOf(attachment))
        val autosave = launch { editor.autosave() }
        advanceTimeBy(ComposeDraftEditor.AUTOSAVE_DEBOUNCE_MILLIS + 1)
        runCurrent()
        assertTrue(autosave.isCompleted)

        assertEquals(listOf(emptyList(), listOf(attachment)), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `attachment only draft is saved`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateAttachments(listOf(attachment))

        assertTrue(editor.flush())

        assertEquals(listOf(attachment), saved.single().attachments)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `clearing saved text and attachments saves an empty snapshot`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateSubject("Тема")
        editor.updateBody("Текст")
        editor.updateAttachments(listOf(attachment))
        assertTrue(editor.flush())

        editor.updateSubject("")
        editor.updateBody("")
        editor.updateAttachments(emptyList())
        assertTrue(editor.flush())

        assertEquals(2, saved.size)
        assertEquals(ComposeDraft(), saved.last())
        assertFalse(editor.isDirty())
    }

    @Test
    fun `flush saves attachment added while save is in flight`() = runTest {
        val saved = mutableListOf<List<Attachment>>()
        val gate = CompletableDeferred<Unit>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.attachments
            if (saved.size == 1) gate.await()
            true
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateBody("Текст")

        val flush = async { editor.flush() }
        runCurrent()
        editor.updateAttachments(listOf(attachment))
        gate.complete(Unit)

        assertTrue(flush.await())
        assertEquals(listOf(emptyList(), listOf(attachment)), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `failed save of attachment change is not marked as saved`() = runTest {
        var serverAccepts = true
        val saved = mutableListOf<List<Attachment>>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.attachments
            serverAccepts
        })
        val attachment = Attachment(id = "att-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        editor.updateBody("Текст")
        assertTrue(editor.flush())

        editor.updateAttachments(listOf(attachment))
        serverAccepts = false
        assertFalse(editor.flush())
        assertTrue(editor.isDirty())

        serverAccepts = true
        assertTrue(editor.flush())

        assertEquals(listOf(emptyList(), listOf(attachment), listOf(attachment)), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `signature only draft is considered empty and not saved`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })

        editor.appendSignatureIfEmpty("--\nИван")

        assertTrue(editor.draft.value.body.contains("Иван"))
        assertTrue(editor.draft.value.isEmpty)
        assertFalse(editor.isDirty())
        assertTrue(editor.autosave())
        assertTrue(editor.flush())
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `editing another field saves the auto signature with the real draft`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })

        editor.appendSignatureIfEmpty("Подпись")
        editor.updateSubject("Тема")
        assertTrue(editor.flush())

        assertEquals(1, saved.size)
        assertEquals("Тема", saved.single().subject)
        assertTrue(saved.single().body.contains("Подпись"))
        assertFalse(editor.draft.value.isEmpty)
    }

    @Test
    fun `clearing the only edited field leaves signature only draft empty`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })

        editor.appendSignatureIfEmpty("Подпись")
        editor.updateSubject("Тема")
        assertTrue(editor.flush())
        editor.updateSubject("")
        assertTrue(editor.flush())

        assertEquals(2, saved.size)
        assertEquals("", saved.last().subject)
        assertEquals("", saved.last().body)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `auto signature is applied only once on initial editor fill`() {
        val editor = ComposeDraftEditor(saveDraft = { true })

        editor.appendSignatureIfEmpty("Подпись")
        editor.updateBody("")
        editor.appendSignatureIfEmpty("Подпись")

        assertEquals("", editor.draft.value.body)
        assertFalse(editor.draft.value.body.contains("Подпись"))
    }

    @Test
    fun `restored editor does not apply auto signature`() {
        val restored = ComposeDraft(subject = "Тема", body = "")
        val editor = ComposeDraftEditor(
            saveDraft = { true },
            initialDraft = restored,
            initialSeeded = true
        )

        editor.appendSignatureIfEmpty("Подпись")

        assertEquals(restored, editor.draft.value)
    }

    @Test
    fun `restored draft is not overwritten by seed`() {
        val restored = ComposeDraft(to = "a@example.com", subject = "Re: Тема", body = "\n\n> цитата")
        val editor = ComposeDraftEditor(
            saveDraft = { true },
            initialDraft = restored,
            initialSeeded = true
        )

        editor.seed(to = "", subject = "", body = "")

        assertEquals(restored, editor.draft.value)
    }

    @Test
    fun `revert restores the restored local draft snapshot`() {
        val restored = ComposeDraft(subject = "Восстановлено", body = "Текст")
        val editor = ComposeDraftEditor(
            saveDraft = { true },
            initialDraft = restored,
            initialSeeded = true
        )

        editor.updateSubject("Несохранённое")
        val reverted = editor.revertToSaved()

        assertEquals(restored, reverted)
        assertEquals(restored, editor.draft.value)
    }

    @Test
    fun `reply and forward signature is inserted above the quoted block`() {
        val original = "\n\nИван wrote:\n> цитата"
        val editor = ComposeDraftEditor(saveDraft = { true })

        editor.seed(to = "a@example.com", subject = "Re: Тема", body = original)
        editor.appendSignatureIfEmpty("--\nИван")

        val body = editor.draft.value.body
        assertTrue(body.contains("--\nИван"))
        assertTrue(
            "Signature must be above the quote, body=$body",
            body.indexOf("--\nИван") < body.indexOf("> цитата")
        )
        assertTrue(body.endsWith(original.trimStart('\n')))
    }

    @Test
    fun `restored local snapshot is dirty until the server confirms it`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val restored = ComposeDraft(subject = "Свежая тема", body = "Свежий локальный текст")
        val editor = ComposeDraftEditor(
            saveDraft = { draft ->
                saved += draft
                true
            },
            initialDraft = restored,
            initialSeeded = true
        )

        assertTrue(editor.isDirty())
        assertTrue(editor.flush())
        assertEquals(listOf(restored), saved)
        assertFalse(editor.isDirty())
    }

    @Test
    fun `loaded server draft is saved only after a real edit and keeps headers and recipients`() = runTest {
        val saved = mutableListOf<ComposeDraft>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft
            true
        })
        val attachment = Attachment(id = "blob-1", filename = "report.pdf", mime = "application/pdf", size = 42)
        val loaded = ComposeDraft(
            to = "to@example.com",
            cc = "cc@example.com",
            bcc = "bcc@example.com",
            subject = "Тема",
            body = "Текст",
            attachments = listOf(attachment),
            inReplyTo = listOf("orig@example.com"),
            references = listOf("root@example.com", "orig@example.com")
        )

        editor.loadInitial(loaded)
        assertFalse(editor.isDirty())
        assertTrue(editor.flush())
        assertTrue(saved.isEmpty())
        editor.appendSignatureIfEmpty("Подпись")
        assertEquals(loaded, editor.draft.value)

        editor.updateBody("Изменённый текст")
        assertTrue(editor.flush())

        val savedDraft = saved.single()
        assertEquals("cc@example.com", savedDraft.cc)
        assertEquals("bcc@example.com", savedDraft.bcc)
        assertEquals(listOf("orig@example.com"), savedDraft.inReplyTo)
        assertEquals(listOf("root@example.com", "orig@example.com"), savedDraft.references)
        assertEquals(listOf(attachment), savedDraft.attachments)
    }

    @Test
    fun `cancelled autosave still records the confirmed save`() = runTest {
        val saved = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val editor = ComposeDraftEditor(saveDraft = { draft ->
            saved += draft.body
            gate.await()
            true
        })
        editor.updateBody("Текст")

        val autosave = launch { editor.autosave() }
        advanceTimeBy(ComposeDraftEditor.AUTOSAVE_DEBOUNCE_MILLIS)
        runCurrent()

        // Экран пересоздан, пока запрос в пути: запись завершается и не повторяется.
        autosave.cancel()
        gate.complete(Unit)
        runCurrent()

        assertFalse(editor.isDirty())
        assertTrue(editor.flush())
        assertEquals(listOf("Текст"), saved)
    }
}

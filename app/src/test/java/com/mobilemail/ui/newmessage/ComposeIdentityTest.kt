@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.newmessage

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.Identity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeIdentityTest : ComposeViewModelTestBase() {

    @Test
    fun `selected identity is sent with identityId and replyTo`() = runTest {
        val repository = RecordingRepository().apply {
            identitiesResult = Result.Success(
                listOf(
                    Identity(id = "id-main", name = "Main", email = EMAIL),
                    Identity(
                        id = "id-alias",
                        name = "Alias",
                        email = "alias@example.com",
                        replyTo = listOf("reply@example.com")
                    )
                )
            )
            sendResult = Result.Success("submission-1")
        }
        val sendCalled = CompletableDeferred<Unit>()
        repository.onSend = { sendCalled.complete(Unit) }
        val viewModel = createViewModel(repository, sendStatusScope = backgroundScope)

        withTimeout(5_000) { viewModel.uiState.first { it.identitiesLoaded } }
        assertEquals("id-main", viewModel.uiState.value.selectedIdentity?.id)

        viewModel.selectIdentity("id-alias")
        assertEquals("id-alias", viewModel.uiState.value.selectedIdentity?.id)
        viewModel.updateTo("target@example.com")
        viewModel.updateSubject("Тема")
        viewModel.updateBody("Текст")
        viewModel.sendMessage(
            to = listOf("target@example.com"),
            subject = "Тема",
            body = "Текст",
            onSuccess = {}
        )

        withTimeout(5_000) { sendCalled.await() }
        val sent = repository.sendCalls.single()
        assertEquals("alias@example.com", sent.from)
        assertEquals("id-alias", sent.identityId)
        assertEquals(listOf("reply@example.com"), sent.replyTo)
    }

    @Test
    fun `switching identity replaces untouched auto signature but keeps edited body`() {
        val editor = ComposeDraftEditor(saveDraft = { true })
        editor.appendSignatureIfEmpty("--\nMain")

        editor.applyIdentitySignature("--\nAlias")
        assertTrue(editor.draft.value.body.contains("Alias"))
        assertFalse(editor.draft.value.body.contains("Main"))

        editor.updateBody("Мой текст")
        editor.applyIdentitySignature("--\nOther")
        assertEquals("Мой текст", editor.draft.value.body)
    }

    @Test
    fun `switching identity replaces signature above quoted reply body`() {
        val editor = ComposeDraftEditor(saveDraft = { true })
        editor.seed(to = "a@example.com", subject = "Re: Тема", body = "\n\n> цитата")
        editor.appendSignatureIfEmpty("--\nMain")

        editor.applyIdentitySignature("--\nAlias")

        val body = editor.draft.value.body
        assertTrue(body.contains("--\nAlias"))
        assertFalse(body.contains("--\nMain"))
        assertTrue(body.indexOf("--\nAlias") < body.indexOf("> цитата"))
    }
}

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.messagedetail

import android.app.Application
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.NotificationState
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

    private fun createViewModel(api: FakeJmapApiStub) = MessageDetailViewModel(
        application = Application(),
        session = SavedSession(SERVER, EMAIL, "acc-1"),
        messageId = "m1",
        actionScope = actionScope,
        sourceFolderId = "inbox",
        repositoryOverride = MailRepository(api),
        actionsRepositoryOverride = null
    )

    private fun mailboxes() = listOf(
        JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"),
        JmapMailbox(id = "trash", name = "Trash", role = "trash")
    )

    private companion object {
        const val SERVER = "https://mail.example.test"
        const val EMAIL = "user@example.test"
    }
}

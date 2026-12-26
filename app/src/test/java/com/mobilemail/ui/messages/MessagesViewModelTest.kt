@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.messages

import android.app.Application
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.ui.common.AppError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Date

class MessagesViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial load selects inbox and exposes folders`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 2),
                JmapMailbox(id = "archive", name = "Archive", role = "archive")
            )
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("inbox", "archive"), state.folders.map { it.id })
        assertEquals("inbox", state.selectedFolder?.id)
        assertFalse(state.isLoading)
        assertEquals(null, state.error)
    }

    @Test
    fun `initial load error is mapped and stops loading`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply { sessionFailure = IOException("offline") }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.error is AppError.NetworkError)
    }

    @Test
    fun `queue observations update counters`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = listOf(JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"))
        }
        val operations = listOf(
            PendingOperationEntity(
                id = 1,
                type = OfflineQueueManager.TYPE_SEND,
                server = SERVER,
                email = EMAIL,
                accountId = "acc-1",
                payload = "{}",
                status = OfflineQueueManager.STATUS_PENDING,
                attemptCount = 0,
                lastError = null,
                createdAt = 1_000L,
                updatedAt = 1_000L
            ),
            PendingOperationEntity(
                id = 2,
                type = OfflineQueueManager.TYPE_DELETE,
                server = SERVER,
                email = EMAIL,
                accountId = "acc-1",
                payload = "{}",
                status = OfflineQueueManager.STATUS_UNKNOWN_OUTCOME,
                attemptCount = 1,
                lastError = null,
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
        )
        val viewModel = createViewModel(api, operations)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.pendingQueueCount)
        assertEquals(1, viewModel.uiState.value.queueAttentionCount)
    }

    @Test
    fun `removed message is hidden and selection operations work on merged pages`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = listOf(JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"))
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        viewModel.updateVisibleMessages(listOf(listItem("m1"), listItem("m2")))
        viewModel.removeMessage("m1")
        viewModel.updateVisibleMessages(listOf(listItem("m1"), listItem("m2")))
        assertEquals(listOf("m2"), viewModel.uiState.value.messages.map { it.id })

        viewModel.toggleMessageSelection("m2")
        assertEquals(setOf("m2"), viewModel.uiState.value.selectedMessageIds)
        viewModel.toggleMessageSelection("m2")
        assertTrue(viewModel.uiState.value.selectedMessageIds.isEmpty())

        viewModel.selectAll()
        assertEquals(setOf("m2"), viewModel.uiState.value.selectedMessageIds)
        viewModel.clearSelection()
        assertTrue(viewModel.uiState.value.selectedMessageIds.isEmpty())
    }

    @Test
    fun `moveSelected reports invalid destination without touching repository`() = runTest(dispatcher) {
        val api = FakeJmapApiStub().apply {
            mailboxes = listOf(JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"))
        }
        val viewModel = createViewModel(api)
        advanceUntilIdle()

        viewModel.moveSelected("missing")

        assertEquals(
            "Не удалось найти целевую папку",
            (viewModel.uiState.value.notification as com.mobilemail.ui.common.NotificationState.Snackbar).message
        )
    }

    private fun createViewModel(
        api: FakeJmapApiStub,
        operations: List<PendingOperationEntity> = emptyList()
    ) = MessagesViewModel(
        app = Application(),
        server = SERVER,
        email = EMAIL,
        accountId = "acc-1",
        repositoryOverride = MailRepository(api),
        actionsRepositoryOverride = null,
        observeQueueOperations = { _, _, _ -> flowOf(operations) }
    )

    private fun listItem(id: String) = MessageListItem(
        id = id,
        threadId = "thread-$id",
        from = EmailAddress("Sender", "sender@example.test"),
        subject = "Subject",
        snippet = "snippet",
        date = Date(1_000L),
        flags = MessageFlags(unread = false),
        size = 10
    )

    private companion object {
        const val SERVER = "https://mail.example.test"
        const val EMAIL = "user@example.test"
    }
}

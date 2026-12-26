@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.outbox

import android.app.Application
import com.mobilemail.R
import com.mobilemail.data.local.database.DatabaseOpenException
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.sync.OfflineQueueManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class OutboxViewModelTest {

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
    fun `operations flow populates list and stats`() = runTest(dispatcher) {
        val operations = listOf(
            operation(id = 1, status = OfflineQueueManager.STATUS_PENDING),
            operation(id = 2, status = OfflineQueueManager.STATUS_FAILED),
            operation(id = 3, status = OfflineQueueManager.STATUS_PERMANENT_FAILED)
        )
        val viewModel = OutboxViewModel(
            application = Application(),
            server = SERVER,
            email = EMAIL,
            observeOperations = { _, _, _ -> flowOf(operations) },
            stringProvider = testStringProvider
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf(1L, 2L, 3L), state.operations.map { it.id })
        assertEquals(3, state.stats.totalCount)
        assertEquals(1, state.stats.pendingCount)
        assertEquals(1, state.stats.failedCount)
        assertEquals(1, state.stats.permanentFailedCount)
    }

    @Test
    fun `database open failure exposes unavailable state and disables actions`() = runTest(dispatcher) {
        val viewModel = OutboxViewModel(
            application = Application(),
            server = SERVER,
            email = EMAIL,
            observeOperations = { _, _, _ ->
                flow { throw DatabaseOpenException(File("mail.db"), false, IOException("broken")) }
            },
            stringProvider = testStringProvider
        )
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.queueUnavailableMessage)

        viewModel.retryNow()
        viewModel.retryOperation(1L)
        viewModel.retryFailed()
        viewModel.clearFailed()
        viewModel.remove(1L)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNotNull(state.queueUnavailableMessage)
        assertEquals(false, state.isProcessing)
        assertEquals(emptyList<PendingOperationEntity>(), state.operations)
    }

    private fun operation(id: Long, status: String) = PendingOperationEntity(
        id = id,
        type = OfflineQueueManager.TYPE_SEND,
        server = SERVER,
        email = EMAIL,
        accountId = "acc-1",
        payload = "{}",
        status = status,
        attemptCount = 1,
        lastError = null,
        createdAt = 1_000L,
        updatedAt = 2_000L
    )

    private val testStringProvider: (Int, Any?) -> String = { resId, arg ->
        when (resId) {
            R.string.outbox_unavailable_message -> "queue unavailable"
            else -> if (arg == null) "res:$resId" else "res:$resId:$arg"
        }
    }

    private companion object {
        const val SERVER = "https://mail.example.test"
        const val EMAIL = "user@example.test"
    }
}

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mobilemail.ui.search

import android.app.Application
import androidx.paging.AsyncPagingDataDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.repository.FakeStoredMessageDao
import com.mobilemail.data.repository.SearchPage
import com.mobilemail.data.repository.SearchPageRepository
import com.mobilemail.data.repository.SearchRepository
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.domain.repository.SearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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

class SearchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(repository: SearchPageRepository) = SearchViewModel(
        application = Application(),
        server = "https://mail.example.test",
        email = "user@example.test",
        accountId = "acc-1",
        searchRepositoryOverride = repository
    )

    private fun differ(): AsyncPagingDataDiffer<MessageListItem> = AsyncPagingDataDiffer(
        diffCallback = object : DiffUtil.ItemCallback<MessageListItem>() {
            override fun areItemsTheSame(oldItem: MessageListItem, newItem: MessageListItem): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: MessageListItem, newItem: MessageListItem): Boolean =
                oldItem == newItem
        },
        updateCallback = object : ListUpdateCallback {
            override fun onInserted(position: Int, count: Int) = Unit
            override fun onRemoved(position: Int, count: Int) = Unit
            override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
            override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
        },
        workerDispatcher = dispatcher,
        mainDispatcher = dispatcher
    )

    @Test
    fun `sender filter input is debounced and sends only the final query`() = runTest(dispatcher) {
        val repository = FakeSearchPageRepository()
        val viewModel = viewModel(repository)
        val differ = differ()
        backgroundScope.launch(dispatcher) {
            viewModel.pagedResults.collect { differ.submitData(it) }
        }
        runCurrent()

        viewModel.updateSenderQuery("a")
        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS - 1)
        runCurrent()
        assertTrue(repository.queries.isEmpty())

        viewModel.updateSenderQuery("alice")
        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS - 1)
        runCurrent()
        assertTrue(repository.queries.isEmpty())
        assertFalse(viewModel.uiState.value.hasSearched)

        advanceTimeBy(2)
        advanceUntilIdle()

        assertEquals(1, repository.queries.size)
        assertEquals("alice", repository.queries.single().senderQuery)
        assertTrue(viewModel.uiState.value.hasSearched)
    }

    @Test
    fun `clearing the last sender filter resets the active search and results`() = runTest(dispatcher) {
        val repository = FakeSearchPageRepository()
        val viewModel = viewModel(repository)
        val differ = differ()
        backgroundScope.launch(dispatcher) {
            viewModel.pagedResults.collect { differ.submitData(it) }
        }
        runCurrent()

        viewModel.updateSenderQuery("alice")
        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS + 1)
        advanceUntilIdle()
        assertEquals(1, repository.queries.size)
        assertEquals(1, differ.itemCount)

        viewModel.updateSenderQuery("")
        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS + 1)
        advanceUntilIdle()

        assertEquals(1, repository.queries.size)
        assertFalse(viewModel.uiState.value.hasSearched)
        assertEquals(0, differ.itemCount)
    }

    @Test
    fun `clearing the sender filter before the debounce does not search`() = runTest(dispatcher) {
        val repository = FakeSearchPageRepository()
        val viewModel = viewModel(repository)
        val differ = differ()
        backgroundScope.launch(dispatcher) {
            viewModel.pagedResults.collect { differ.submitData(it) }
        }
        runCurrent()

        viewModel.updateSenderQuery("alice")
        viewModel.updateSenderQuery("")
        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS + 1)
        advanceUntilIdle()

        assertTrue(repository.queries.isEmpty())
        assertFalse(viewModel.uiState.value.hasSearched)
    }

    @Test
    fun `background action error is exposed on the search screen state`() = runTest(dispatcher) {
        val viewModel = viewModel(FakeSearchPageRepository())
        val error = com.mobilemail.ui.common.AppError.AuthError("Сессия истекла")

        viewModel.handleBackgroundActionError(error)

        assertEquals(error, viewModel.uiState.value.error)
    }

    @Test
    fun `server failure with non empty room cache shows items and error state`() = runTest(dispatcher) {
        val account = "https://mail.example.test|user@example.test"
        val cached = MessageEntity(
            localAccountId = account,
            id = "cached-1",
            threadId = "t1",
            folderId = "inbox",
            accountId = account,
            fromName = "Sender",
            fromEmail = "sender@example.test",
            subject = "invoice",
            snippet = "invoice",
            date = Date(300),
            isUnread = false,
            isStarred = false,
            isImportant = false,
            hasAttachments = false,
            size = 10,
            textBody = null,
            htmlBody = null,
            syncedAt = 1
        )
        val repository = SearchRepository(
            jmapClient = FailingSearchJmapApi(IOException("network unavailable")),
            messageDao = FakeStoredMessageDao(listOf(cached)),
            cachedLocalAccountId = account
        )
        val viewModel = viewModel(repository)
        val differ = differ()
        backgroundScope.launch(dispatcher) {
            viewModel.pagedResults.collect { differ.submitData(it) }
        }
        runCurrent()

        viewModel.updateQuery("invoice")
        viewModel.performSearch()
        runCurrent()
        advanceTimeBy(1)
        advanceUntilIdle()

        assertEquals(1, differ.itemCount)
        val error = viewModel.uiState.value.serverError
        assertTrue(error is com.mobilemail.ui.common.AppError.NetworkError)
    }

    @Test
    fun `explicit search runs immediately and cancels pending debounce`() = runTest(dispatcher) {
        val repository = FakeSearchPageRepository()
        val viewModel = viewModel(repository)
        val differ = differ()
        backgroundScope.launch(dispatcher) {
            viewModel.pagedResults.collect { differ.submitData(it) }
        }
        runCurrent()

        viewModel.updateQuery("invoice")
        viewModel.updateSenderQuery("alice")
        viewModel.performSearch()
        runCurrent()
        advanceTimeBy(1)
        advanceUntilIdle()

        assertEquals(1, repository.queries.size)
        assertEquals("invoice", repository.queries.single().query)
        assertEquals("alice", repository.queries.single().senderQuery)
        assertEquals("invoice", viewModel.uiState.value.query)
        assertEquals("alice", viewModel.uiState.value.senderQuery)

        advanceTimeBy(SEARCH_SENDER_DEBOUNCE_MILLIS + 1)
        advanceUntilIdle()
        assertEquals(1, repository.queries.size)
    }
}

private class FakeSearchPageRepository(
    private val serverError: Throwable? = null
) : SearchPageRepository {
    val queries = mutableListOf<SearchQuery>()

    override suspend fun searchMessagesPage(
        searchQuery: SearchQuery,
        position: Int,
        limit: Int,
        dateFromMillis: Long?
    ): Result<SearchPage> {
        queries += searchQuery
        val items = if (searchQuery.senderQuery.isNotBlank() || searchQuery.query.isNotBlank()) {
            listOf(
                MessageListItem(
                    id = "message-1",
                    threadId = "thread-1",
                    from = EmailAddress(name = "Alice", email = "alice@example.test"),
                    subject = "Invoice",
                    snippet = "Invoice details",
                    date = Date(1_700_000_000_000L),
                    flags = MessageFlags(unread = false),
                    size = 10
                )
            )
        } else {
            emptyList()
        }
        return Result.Success(
            SearchPage(
                items = items,
                nextPosition = null,
                hasMore = false,
                serverError = serverError
            )
        )
    }

    override fun dateRangeStartMillis(dateRange: DateRange): Long? = null
}

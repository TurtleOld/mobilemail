package com.mobilemail.data.paging

import androidx.paging.PagingSource
import com.mobilemail.data.repository.SearchPage
import com.mobilemail.data.repository.SearchPageRepository
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageFlags
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.domain.repository.SearchQuery
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class SearchPagingSourcePagingTest {

    @Test
    fun `pages preserve order and drop duplicate ids across pages`() = runTest {
        val repository = RecordingSearchRepository { position ->
            when (position) {
                0 -> SearchPage(
                    items = listOf(item("m1"), item("m2")),
                    nextPosition = 2,
                    hasMore = true
                )
                else -> SearchPage(
                    items = listOf(item("m2"), item("m3")),
                    nextPosition = null,
                    hasMore = false
                )
            }
        }
        val source = SearchPagingSource(repository, SearchQuery(query = "invoice"))

        val first = source.load(refreshParams(key = null, loadSize = 2)) as PagingSource.LoadResult.Page
        val second = source.load(
            PagingSource.LoadParams.Append(key = 2, loadSize = 2, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page

        assertEquals(listOf("m1", "m2"), first.data.map { it.id })
        assertEquals(2, first.nextKey)
        assertNull(first.prevKey)
        assertEquals(listOf("m3"), second.data.map { it.id })
        assertEquals(0, second.prevKey)
        assertNull(second.nextKey)
    }

    @Test
    fun `error page is reported without clearing previous loads`() = runTest {
        val repository = RecordingSearchRepository { position ->
            if (position == 0) {
                SearchPage(listOf(item("m1")), nextPosition = 1, hasMore = true)
            } else {
                error("boom")
            }
        }
        val source = SearchPagingSource(repository, SearchQuery(query = "invoice"))
        source.load(refreshParams(key = null, loadSize = 1))

        val result = source.load(
            PagingSource.LoadParams.Append(key = 1, loadSize = 1, placeholdersEnabled = false)
        )

        assertTrue(result is PagingSource.LoadResult.Error)
    }

    @Test
    fun `refresh resets duplicate tracking`() = runTest {
        val repository = RecordingSearchRepository { SearchPage(listOf(item("m1")), null, false) }
        val source = SearchPagingSource(repository, SearchQuery(query = "invoice"))

        source.load(refreshParams(key = null))
        val refreshed = source.load(refreshParams(key = null)) as PagingSource.LoadResult.Page

        assertEquals(listOf("m1"), refreshed.data.map { it.id })
    }

    private fun refreshParams(key: Int?, loadSize: Int = 25) = PagingSource.LoadParams.Refresh(
        key = key,
        loadSize = loadSize,
        placeholdersEnabled = false
    )

    private fun item(id: String) = MessageListItem(
        id = id,
        threadId = "thread-$id",
        from = EmailAddress("Sender", "sender@example.test"),
        subject = "Subject $id",
        snippet = "snippet",
        date = Date(1_000L),
        flags = MessageFlags(unread = false),
        size = 10
    )
}

private class RecordingSearchRepository(
    private val pageProvider: suspend (position: Int) -> SearchPage
) : SearchPageRepository {
    val requestedPositions = mutableListOf<Int>()

    override suspend fun searchMessagesPage(
        searchQuery: SearchQuery,
        position: Int,
        limit: Int,
        dateFromMillis: Long?
    ): Result<SearchPage> {
        requestedPositions += position
        return try {
            Result.Success(pageProvider(position))
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override fun dateRangeStartMillis(dateRange: DateRange): Long? = null
}

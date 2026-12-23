package com.mobilemail.data.paging

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.mobilemail.domain.common.fold
import com.mobilemail.data.repository.SearchRepository
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.domain.repository.SearchQuery

class SearchPagingSource(
    private val repository: SearchRepository,
    private val searchQuery: SearchQuery
) : PagingSource<Int, MessageListItem>() {
    private val loadedIds = mutableSetOf<String>()
    private val dateFromMillis = repository.dateRangeStartMillis(searchQuery.dateRange)

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MessageListItem> {
        val position = params.key ?: 0
        if (position == 0) loadedIds.clear()
        return repository.searchMessagesPage(
            searchQuery = searchQuery,
            position = position,
            limit = params.loadSize,
            dateFromMillis = dateFromMillis
        ).fold(
            onError = { LoadResult.Error(it) },
            onSuccess = { page ->
                val uniqueItems = page.items.filter { loadedIds.add(it.id) }
                LoadResult.Page(
                    data = uniqueItems,
                    prevKey = if (position == 0) null else maxOf(0, position - params.loadSize),
                    nextKey = page.nextPosition.takeIf { page.hasMore }
                )
            }
        )
    }

    override fun getRefreshKey(state: PagingState<Int, MessageListItem>): Int? = 0
}

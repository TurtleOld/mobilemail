package com.mobilemail.data.paging

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.data.repository.MailRepository

class MailPagingSource(
    private val repository: MailRepository,
    private val folderId: String,
    private val collapseThreads: Boolean = false
) : PagingSource<Int, MessageListItem>() {
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MessageListItem> {
        val position = params.key ?: 0
        return repository.getMessagesPage(
            folderId = folderId,
            position = position,
            limit = params.loadSize,
            collapseThreads = collapseThreads
        ).fold(
            onError = { LoadResult.Error(it) },
            onSuccess = { page ->
                LoadResult.Page(
                    data = page.items,
                    prevKey = if (position == 0) null else maxOf(0, position - params.loadSize),
                    nextKey = page.nextPosition.takeIf { page.hasMore }
                )
            }
        )
    }

    override fun getRefreshKey(state: PagingState<Int, MessageListItem>): Int? =
        state.anchorPosition?.let { 0 }
}

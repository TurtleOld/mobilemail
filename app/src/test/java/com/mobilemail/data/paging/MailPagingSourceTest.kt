package com.mobilemail.data.paging

import androidx.paging.PagingSource
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MailPagingSourceTest {

    @Test
    fun `first page returns items and next key when page is full`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                if (position == 0) {
                    com.mobilemail.data.model.EmailQueryResult(listOf("m1", "m2"), position = 0)
                } else {
                    com.mobilemail.data.model.EmailQueryResult(emptyList(), position = position)
                }
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it) } }
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(refreshParams(key = null, loadSize = 2))

        result as PagingSource.LoadResult.Page
        assertEquals(listOf("m1", "m2"), result.data.map { it.id })
        assertNull(result.prevKey)
        assertEquals(2, result.nextKey)
    }

    @Test
    fun `last page exposes previous key and no next key`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                com.mobilemail.data.model.EmailQueryResult(listOf("m3"), position = position)
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it) } }
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(
            PagingSource.LoadParams.Append(key = 2, loadSize = 2, placeholdersEnabled = false)
        )

        result as PagingSource.LoadResult.Page
        assertEquals(listOf("m3"), result.data.map { it.id })
        assertEquals(0, result.prevKey)
        assertNull(result.nextKey)
    }

    @Test
    fun `network failure returns LoadResult Error`() = runTest {
        val api = FakeJmapApiStub().apply {
            sessionFailure = IOException("offline")
        }
        val source = MailPagingSource(MailRepository(api), folderId = "inbox")

        val result = source.load(refreshParams(key = null))

        assertTrue(result is PagingSource.LoadResult.Error)
    }

    private fun refreshParams(key: Int?, loadSize: Int = 25) = PagingSource.LoadParams.Refresh(
        key = key,
        loadSize = loadSize,
        placeholdersEnabled = false
    )
}

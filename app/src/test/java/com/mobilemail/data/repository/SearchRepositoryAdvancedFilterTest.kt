package com.mobilemail.data.repository

import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.JmapSearchSnippet
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.repository.SearchQuery
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at JmapApi seam: isolates SearchRepository filter assembly and snippet merging from HTTP
class SearchRepositoryAdvancedFilterTest {

    @Test
    fun `searchMessagesPage passes to cc subject before after filters and merges snippets`() = runTest {
        var capturedFilter: Map<String, Any>? = null
        var capturedSnippetFilter: Map<String, Any>? = null
        val afterMillis = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
        val beforeMillis = Instant.parse("2026-12-20T23:59:59Z").toEpochMilli()

        val fakeApi = object : FakeJmapApiStub() {
            override suspend fun queryAndGetEmails(
                mailboxId: String?,
                accountId: String?,
                position: Int,
                limit: Int,
                filter: Map<String, Any>?,
                searchText: String?,
                properties: List<String>?
            ): Pair<EmailQueryResult, List<com.mobilemail.data.model.JmapEmail>> {
                capturedFilter = filter
                return EmailQueryResult(ids = listOf("e1"), position = 0, total = 1) to listOf(
                    sampleJmapEmail(
                        id = "e1",
                        subject = "Plain Subject",
                        receivedAt = "2026-12-10T12:00:00Z"
                    )
                )
            }

            override suspend fun getSearchSnippets(
                emailIds: List<String>,
                filter: Map<String, Any>,
                accountId: String?
            ): List<JmapSearchSnippet> {
                capturedSnippetFilter = filter
                return listOf(
                    JmapSearchSnippet(
                        emailId = "e1",
                        subject = "Highlighted <mark>Report</mark>",
                        preview = "See attached <mark>Report</mark>"
                    )
                )
            }
        }

        val repo = SearchRepository(fakeApi)
        val result = repo.searchMessagesPage(
            SearchQuery(
                query = "report",
                toQuery = "team@example.com",
                ccQuery = "lead@example.com",
                subjectQuery = "Report",
                dateAfterMillis = afterMillis,
                dateBeforeMillis = beforeMillis
            )
        )

        assertTrue(result is Result.Success)
        val items = (result as Result.Success).data.items
        assertEquals(1, items.size)
        assertEquals("Highlighted <mark>Report</mark>", items[0].subject)
        assertEquals("See attached <mark>Report</mark>", items[0].snippet)

        assertEquals(capturedFilter, capturedSnippetFilter)
        @Suppress("UNCHECKED_CAST")
        val conditions = capturedFilter?.get("conditions") as List<Map<String, Any>>
        assertTrue(conditions.any { it["to"] == "team@example.com" })
        assertTrue(conditions.any { it["cc"] == "lead@example.com" })
        assertTrue(conditions.any { it["subject"] == "Report" })
        assertTrue(conditions.any { it["after"] == "2026-12-01T00:00:00Z" })
        assertTrue(conditions.any { it["before"] == "2026-12-20T23:59:59Z" })
    }

    @Test
    fun `searchMessagesPage degrades gracefully when SearchSnippet get throws`() = runTest {
        val fakeApi = object : FakeJmapApiStub() {
            override suspend fun queryAndGetEmails(
                mailboxId: String?,
                accountId: String?,
                position: Int,
                limit: Int,
                filter: Map<String, Any>?,
                searchText: String?,
                properties: List<String>?
            ) = EmailQueryResult(ids = listOf("e1"), position = 0, total = 1) to listOf(
                sampleJmapEmail(id = "e1", subject = "Fallback Subject")
            )

            override suspend fun getSearchSnippets(
                emailIds: List<String>,
                filter: Map<String, Any>,
                accountId: String?
            ): List<JmapSearchSnippet> = error("unsupported")
        }

        val result = SearchRepository(fakeApi).searchMessagesPage(SearchQuery(query = "fallback"))
        assertTrue(result is Result.Success)
        assertEquals("Fallback Subject", (result as Result.Success).data.items.single().subject)
    }
}

package com.mobilemail.data.repository

import androidx.paging.PagingSource
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.paging.SearchPagingSource
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.domain.repository.SearchQuery
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date

class SearchRepositoryDateRangeTest {

    @Test
    fun `today filter excludes yesterday message less than 24 hours ago`() = runTest {
        val zone = ZoneId.of("Europe/Berlin")
        val clock = Clock.fixed(LocalDateTime.of(2026, 3, 29, 9, 0).atZone(zone).toInstant(), zone)

        assertTodayBoundary(
            clock = clock,
            expectedStart = LocalDate.of(2026, 3, 29).atStartOfDay(zone).toInstant(),
            yesterdayWithin24Hours = Instant.parse("2026-03-28T08:00:00Z"),
            today = Instant.parse("2026-03-29T06:30:00Z")
        )
    }

    @Test
    fun `today filter starts exactly at local midnight`() = runTest {
        val zone = ZoneId.of("Europe/Berlin")
        val clock = Clock.fixed(LocalDateTime.of(2026, 6, 15, 0, 30).atZone(zone).toInstant(), zone)

        assertTodayBoundary(
            clock = clock,
            expectedStart = LocalDate.of(2026, 6, 15).atStartOfDay(zone).toInstant(),
            yesterdayWithin24Hours = Instant.parse("2026-06-14T21:30:00Z"),
            today = Instant.parse("2026-06-14T22:15:00Z")
        )
    }

    @Test
    fun `today filter uses local midnight on DST fallback day`() = runTest {
        val zone = ZoneId.of("Europe/Berlin")
        val clock = Clock.fixed(LocalDateTime.of(2026, 10, 25, 9, 0).atZone(zone).toInstant(), zone)

        assertTodayBoundary(
            clock = clock,
            expectedStart = LocalDate.of(2026, 10, 25).atStartOfDay(zone).toInstant(),
            yesterdayWithin24Hours = Instant.parse("2026-10-24T09:00:00Z"),
            today = Instant.parse("2026-10-25T07:30:00Z")
        )
    }

    @Test
    fun `pagination keeps day boundary pinned across midnight`() = runTest {
        val zone = ZoneId.of("Europe/Berlin")
        val beforeMidnight = LocalDateTime.of(2026, 6, 14, 23, 59).atZone(zone).toInstant()
        val afterMidnight = LocalDateTime.of(2026, 6, 15, 0, 1).atZone(zone).toInstant()
        val clock = MutableClock(beforeMidnight, zone)
        val messages = (0 until 60).map { index ->
            cachedMessage("m${index.toString().padStart(2, '0')}", beforeMidnight.minusSeconds(60L * index + 60))
        }
        val expectedIds = messages.sortedByDescending { it.date }.map { it.id }
        val dao = FakeStoredMessageDao(messages)
        val repository = SearchRepository(
            jmapClient = CapturingJmapApi(emails = emptyList(), offline = true),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            clock = clock
        )
        val query = SearchQuery(query = "", dateRange = DateRange.TODAY)
        val pagingSource = SearchPagingSource(repository, query)

        val firstLoad = pagingSource.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 50, placeholdersEnabled = false)
        ) as PagingSource.LoadResult.Page
        clock.setTo(afterMidnight)
        val secondLoad = pagingSource.load(
            PagingSource.LoadParams.Append(
                key = requireNotNull(firstLoad.nextKey),
                loadSize = 25,
                placeholdersEnabled = false
            )
        ) as PagingSource.LoadResult.Page

        assertEquals(expectedIds.take(50), firstLoad.data.map { it.id })
        assertEquals(expectedIds.drop(50), secondLoad.data.map { it.id })

        val refreshedLoad = SearchPagingSource(repository, query).load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 50, placeholdersEnabled = false)
        )
        assertTrue(refreshedLoad is PagingSource.LoadResult.Error)
    }

    @Test
    fun `offline fallback reuses server day boundary when request crosses midnight`() = runTest {
        val zone = ZoneId.of("Europe/Berlin")
        val startOfDay = LocalDate.of(2026, 6, 14).atStartOfDay(zone).toInstant()
        val beforeMidnight = LocalDateTime.of(2026, 6, 14, 23, 59).atZone(zone).toInstant()
        val afterMidnight = LocalDateTime.of(2026, 6, 15, 0, 1).atZone(zone).toInstant()
        val clock = MutableClock(beforeMidnight, zone)
        val dao = FakeStoredMessageDao(
            listOf(cachedMessage("late-message", beforeMidnight.minusSeconds(60)))
        )
        val api = CapturingJmapApi(
            emails = emptyList(),
            offline = true,
            onQuery = { clock.setTo(afterMidnight) }
        )
        val repository = SearchRepository(
            jmapClient = api,
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            clock = clock
        )

        val page = repository.searchMessagesPage(
            SearchQuery(query = "", dateRange = DateRange.TODAY)
        ).getOrThrow()

        assertEquals(startOfDay, Instant.parse(api.lastFilter?.get("after") as String))
        assertEquals(listOf(startOfDay.toEpochMilli()), dao.searchDateFromMillis)
        assertEquals(listOf("late-message"), page.items.map { it.id })
    }

    private suspend fun assertTodayBoundary(
        clock: Clock,
        expectedStart: Instant,
        yesterdayWithin24Hours: Instant,
        today: Instant
    ) {
        val beforeBoundary = expectedStart.minusMillis(1)
        val remoteMessages = listOf(
            remoteMessage("yesterday", yesterdayWithin24Hours),
            remoteMessage("before-boundary", beforeBoundary),
            remoteMessage("at-boundary", expectedStart),
            remoteMessage("today", today)
        )
        val remoteApi = CapturingJmapApi(emails = remoteMessages)
        val onlineRepository = SearchRepository(
            jmapClient = remoteApi,
            clock = clock
        )

        val onlinePage = onlineRepository.searchMessagesPage(
            SearchQuery(query = "", dateRange = DateRange.TODAY)
        ).getOrThrow()

        assertEquals(
            setOf("at-boundary", "today"),
            onlinePage.items.map { it.id }.toSet()
        )
        assertEquals(expectedStart, Instant.parse(remoteApi.lastFilter?.get("after") as String))

        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("yesterday", yesterdayWithin24Hours),
                cachedMessage("before-boundary", beforeBoundary),
                cachedMessage("at-boundary", expectedStart),
                cachedMessage("today", today)
            )
        )
        val offlineRepository = SearchRepository(
            jmapClient = CapturingJmapApi(emails = emptyList(), offline = true),
            messageDao = dao,
            cachedLocalAccountId = ACCOUNT,
            clock = clock
        )

        val offlinePage = offlineRepository.searchMessagesPage(
            SearchQuery(query = "", dateRange = DateRange.TODAY)
        ).getOrThrow()

        assertEquals(
            setOf("at-boundary", "today"),
            offlinePage.items.map { it.id }.toSet()
        )
        assertEquals(listOf(expectedStart.toEpochMilli()), dao.searchDateFromMillis)
    }

    private fun remoteMessage(id: String, receivedAt: Instant) = JmapEmail(
        id = id,
        threadId = "thread-$id",
        mailboxIds = mapOf(INBOX to true),
        keywords = emptyMap(),
        size = 10,
        receivedAt = receivedAt.toString(),
        hasAttachment = false,
        preview = id,
        subject = id,
        from = listOf(EmailAddress(name = "Sender", email = "sender@example.test"))
    )

    private fun cachedMessage(id: String, date: Instant) = MessageEntity(
        localAccountId = ACCOUNT,
        id = id,
        threadId = "thread-$id",
        folderId = INBOX,
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = id,
        snippet = id,
        date = Date.from(date),
        isUnread = false,
        isStarred = false,
        isImportant = false,
        hasAttachments = false,
        size = 10,
        textBody = null,
        htmlBody = null,
        syncedAt = 1
    )

    private class MutableClock(
        private var current: Instant,
        private val zone: ZoneId
    ) : Clock() {
        override fun getZone(): ZoneId = zone

        override fun withZone(zone: ZoneId): Clock = MutableClock(current, zone)

        override fun instant(): Instant = current

        fun setTo(instant: Instant) {
            current = instant
        }
    }

    private class CapturingJmapApi(
        private val emails: List<JmapEmail>,
        private val offline: Boolean = false,
        private val onQuery: () -> Unit = {}
    ) : JmapApi {
        var lastFilter: Map<String, Any>? = null
            private set

        override suspend fun getSession() = JmapSession(
            apiUrl = "https://example.test/api",
            downloadUrl = "https://example.test/download",
            uploadUrl = "https://example.test/upload",
            accounts = mapOf(ACCOUNT to JmapAccount(ACCOUNT, "Test", isPersonal = true, isReadOnly = false)),
            primaryAccounts = PrimaryAccounts(mail = ACCOUNT)
        )

        override suspend fun getMailboxes(accountId: String?) = emptyList<JmapMailbox>()

        override suspend fun queryEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?
        ) = error("unused")

        override suspend fun getEmails(ids: List<String>, accountId: String?, properties: List<String>?) =
            emptyList<JmapEmail>()

        override suspend fun queryAndGetEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?,
            properties: List<String>?
        ): Pair<EmailQueryResult, List<JmapEmail>> {
            lastFilter = filter
            onQuery()
            if (offline) throw IOException("offline")
            return EmailQueryResult(ids = emails.map { it.id }, position = 0) to emails
        }

        override suspend fun updateEmailKeywords(emailId: String, keywords: Map<String, Boolean>, accountId: String?) =
            error("unused")

        override suspend fun deleteEmail(emailId: String, accountId: String?) = error("unused")

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ) = error("unused")

        override suspend fun downloadAttachment(
            blobId: String,
            accountId: String?,
            destination: File,
            onProgress: (Long, Long?) -> Unit
        ) = error("unused")

        override suspend fun uploadAttachment(data: ByteArray, mimeType: String, filename: String, accountId: String?) =
            error("unused")

        override suspend fun sendEmail(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            onBeforeSubmission: (suspend () -> Unit)?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ) = error("unused")

        override suspend fun getEmailSubmission(submissionId: String, accountId: String?): EmailSubmissionStatus =
            error("unused")

        override suspend fun saveDraft(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ) = error("unused")
    }

    private companion object {
        const val ACCOUNT = "https://example.test|user@example.test"
        const val INBOX = "inbox"
    }
}

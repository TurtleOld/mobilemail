package com.mobilemail.data.repository

import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.JmapBodyPart
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapThread
import com.mobilemail.domain.common.Result
import com.mobilemail.testing.FakeJmapApiStub
import com.mobilemail.testing.sampleJmapEmail
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailRepositoryThreadTest {

    @Test
    fun `collapsed message page requests collapseThreads and reports thread counts`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                EmailQueryResult(ids = listOf("m1", "m2"), position = position)
            }
            getEmailsHandler = { ids, _ ->
                ids.map { id ->
                    sampleJmapEmail(id, receivedAt = "2026-01-02T03:04:05Z").copy(
                        threadId = if (id == "m1") "t1" else "t2"
                    )
                }
            }
            threads = mapOf(
                "t1" to JmapThread(id = "t1", emailIds = listOf("m1", "m1b", "m1c")),
                "t2" to JmapThread(id = "t2", emailIds = listOf("m2", "m2b"))
            )
        }
        val repository = MailRepository(api)

        val page = repository.getMessagesPage("inbox", position = 0, limit = 25, collapseThreads = true)
            .getOrThrow()

        assertEquals(listOf(true), api.collapseThreadsRequests)
        assertEquals(listOf(3, 2), page.items.map { it.threadCount })
    }

    @Test
    fun `non collapsed message page does not ask server for thread sizes`() = runTest {
        val api = FakeJmapApiStub().apply {
            queryEmailsHandler = { position, _, _ ->
                EmailQueryResult(ids = listOf("m1"), position = position)
            }
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it).copy(threadId = "t1") } }
            threads = mapOf("t1" to JmapThread("t1", listOf("m1", "m2")))
        }
        val repository = MailRepository(api)

        val page = repository.getMessagesPage("inbox", position = 0, limit = 25).getOrThrow()

        assertEquals(listOf(false), api.collapseThreadsRequests)
        assertEquals(1, page.items.single().threadCount)
    }

    @Test
    fun `thread messages are loaded through Thread_get in chronological order`() = runTest {
        var requestedProperties: List<String>? = null
        val api = FakeJmapApiStub().apply {
            threads = mapOf("t1" to JmapThread("t1", listOf("m3", "m1", "m2")))
            getEmailsHandler = { ids, properties ->
                requestedProperties = properties
                ids.map { id ->
                    val email = emailWithTime(id, time = when (id) {
                        "m1" -> "2026-01-01T10:00:00Z"
                        "m2" -> "2026-01-02T10:00:00Z"
                        else -> "2026-01-03T10:00:00Z"
                    })
                    email
                }
            }
        }
        val repository = MailRepository(api)

        val thread = repository.getThreadMessages("t1").getOrThrow()

        assertEquals(listOf("m1", "m2", "m3"), thread.map { it.id })
        assertTrue(requestedProperties.orEmpty().contains("attachments"))
        val details = repository.getThreadMessages("t1").getOrThrow()
        assertEquals(3, details.size)
    }

    @Test
    fun `thread messages separate cid inline image from file attachments`() = runTest {
        val api = FakeJmapApiStub().apply {
            threads = mapOf("t1" to JmapThread("t1", listOf("m1")))
            getEmailsHandler = { ids, _ ->
                ids.map { id ->
                    sampleJmapEmail(id, receivedAt = "2026-01-02T03:04:05Z").copy(
                        threadId = "t1",
                        attachments = listOf(
                            JmapBodyPart(
                                partId = "2",
                                blobId = "blob-inline",
                                size = 12,
                                name = "logo.png",
                                type = "image",
                                subtype = "png",
                                disposition = "inline",
                                cid = "<logo@cid>"
                            ),
                            JmapBodyPart(
                                partId = "3",
                                blobId = "blob-pdf",
                                size = 42,
                                name = "report.pdf",
                                type = "application",
                                subtype = "pdf",
                                disposition = "attachment"
                            )
                        )
                    )
                }
            }
        }
        val repository = MailRepository(api)

        val detail = repository.getThreadMessages("t1").getOrThrow().single()

        assertEquals(listOf("report.pdf"), detail.attachments.map { it.filename })
        val inline = detail.inlineResources.single()
        assertEquals("logo@cid", inline.contentId)
        assertEquals("blob-inline", inline.blobId)
        assertEquals("image/png", inline.mime)
    }

    @Test
    fun `missing thread fails without falling back to a single message`() = runTest {
        val api = FakeJmapApiStub().apply {
            threads = emptyMap()
            getEmailsHandler = { ids, _ -> ids.map { sampleJmapEmail(it) } }
        }
        val repository = MailRepository(api)

        val result = repository.getThreadMessages("missing")

        assertTrue(result is Result.Error)
    }

    @Test
    fun `collapsed page falls back to cached threads when offline`() = runTest {
        val api = FakeJmapApiStub().apply { sessionFailure = IOException("offline") }
        val dao = FakeStoredMessageDao()
        val repository = MailRepository(api, messageDao = dao, localAccountId = ACCOUNT)

        val cached = listOf(
            cachedEntity("m1", "t1", time = 3_000L),
            cachedEntity("m2", "t1", time = 2_000L),
            cachedEntity("m3", "t2", time = 1_000L)
        )
        dao.insertMessages(cached)

        val page = repository.getMessagesPage("inbox", position = 0, limit = 25, collapseThreads = true)
            .getOrThrow()

        assertTrue(page.fromCache)
        assertEquals(2, page.items.size)
        assertEquals(2, page.items.first { it.threadId == "t1" }.threadCount)
        assertFalse(page.items.any { it.id == "m2" })
    }

    private fun emailWithTime(id: String, time: String): JmapEmail =
        sampleJmapEmail(id, receivedAt = time).copy(
            threadId = "t1",
            attachments = listOf(
                JmapBodyPart(
                    partId = "2",
                    blobId = "inline-$id",
                    size = 4,
                    name = "inline.png",
                    type = "image",
                    subtype = "png",
                    disposition = "inline",
                    cid = "cid-$id"
                )
            )
        )

    private fun cachedEntity(id: String, threadId: String, time: Long) =
        com.mobilemail.data.local.entity.MessageEntity(
            localAccountId = ACCOUNT,
            id = id,
            threadId = threadId,
            folderId = "inbox",
            accountId = "acc-1",
            fromName = "Sender",
            fromEmail = "sender@example.test",
            subject = "Subject $id",
            snippet = "snippet",
            date = java.util.Date(time),
            isUnread = false,
            isStarred = false,
            isImportant = false,
            hasAttachments = false,
            size = 10,
            textBody = null,
            htmlBody = null
        )

    private companion object {
        const val ACCOUNT = "local-account"
    }
}

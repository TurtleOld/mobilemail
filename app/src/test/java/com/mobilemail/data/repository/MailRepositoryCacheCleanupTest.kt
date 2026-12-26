package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Date

class MailRepositoryCacheCleanupTest {

    @Test
    fun `deleted on server message disappears from offline cache after sync`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", dateMillis = 300),
                cachedMessage("m2", dateMillis = 200)
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("m1"), position = 0, total = 1) },
            emails = mapOf("m1" to serverEmail("m1", dateMillis = 300))
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        val page = repository.getMessagesPage(FOLDER, position = 0, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m1"), page.items.map { it.id })
        assertEquals(listOf("m1"), dao.messages.map { it.id })
        assertTrue(dao.batchDeleteCalls.any { it.contains("m2") })

        api.offline = true
        val offline = repository.getMessagesPage(FOLDER, position = 0, limit = 50).getOrThrow()

        assertTrue(offline.fromCache)
        assertEquals(listOf("m1"), offline.items.map { it.id })
    }

    @Test
    fun `message moved by another client leaves old folder cache and appears in new one`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", folderId = INBOX)))
        val api = FakeCacheJmapApi(
            queryResults = { folderId, _, _ ->
                when (folderId) {
                    INBOX -> EmailQueryResult(ids = listOf("m2"), position = 0, total = 1)
                    else -> EmailQueryResult(ids = listOf("m1"), position = 0, total = 1)
                }
            },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 300, mailboxIds = mapOf(ARCHIVE to true)),
                "m2" to serverEmail("m2", dateMillis = 200)
            )
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, limit = 50, forceRefresh = true).getOrThrow()
        repository.getMessagesPage(ARCHIVE, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(
            setOf(INBOX to "m2", ARCHIVE to "m1"),
            dao.messages.map { it.folderId to it.id }.toSet()
        )
    }

    @Test
    fun `message in several folders keeps membership of every folder after sync`() = runTest {
        val dao = FakeStoredMessageDao()
        val api = FakeCacheJmapApi(
            queryResult = { folderId, _, _ -> EmailQueryResult(ids = listOf("m1"), position = 0, total = 1) },
            emails = mapOf("m1" to serverEmail("m1", dateMillis = 300))
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, limit = 50, forceRefresh = true).getOrThrow()
        repository.getMessagesPage(ARCHIVE, limit = 50, forceRefresh = true).getOrThrow()
        repository.getMessagesPage(INBOX, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(
            setOf(INBOX to "m1", ARCHIVE to "m1"),
            dao.messages.map { it.folderId to it.id }.toSet()
        )
    }

    @Test
    fun `first page sync removes stale first page rows but keeps cached later pages`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", dateMillis = 500),
                cachedMessage("m2", dateMillis = 400),
                cachedMessage("m3", dateMillis = 300),
                cachedMessage("m4", dateMillis = 200)
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ ->
                EmailQueryResult(ids = listOf("mNew", "m2"), position = 0, total = 6)
            },
            emails = mapOf(
                "mNew" to serverEmail("mNew", dateMillis = 600),
                "m2" to serverEmail("m2", dateMillis = 400),
                "m3" to serverEmail("m3", dateMillis = 300),
                "m4" to serverEmail("m4", dateMillis = 200)
            )
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, position = 0, limit = 2, forceRefresh = true).getOrThrow()

        val cachedIds = dao.messages.filter { it.folderId == INBOX }.map { it.id }.toSet()
        assertEquals(setOf("mNew", "m2", "m3", "m4"), cachedIds)
        assertFalse("m1" in cachedIds)
        assertTrue(dao.messages.any { it.id == "m3" })
        assertTrue(dao.messages.any { it.id == "m4" })
    }

    @Test
    fun `incomplete email get on full query page keeps cached next page rows`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m3", dateMillis = 300)))
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("m1", "m2"), position = 0) },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 500),
                "m3" to serverEmail("m3", dateMillis = 300)
            )
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        val page = repository.getMessagesPage(INBOX, position = 0, limit = 2, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m1"), page.items.map { it.id })
        assertEquals(setOf("m1", "m3"), dao.messages.map { it.id }.toSet())
    }

    @Test
    fun `deleted message from next page is removed even with equal dates`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", dateMillis = 300),
                cachedMessage("m2", dateMillis = 300),
                cachedMessage("m3", dateMillis = 300)
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("m1", "m2"), position = 0) },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 300),
                "m2" to serverEmail("m2", dateMillis = 300),
                "m3" to serverEmail("m3", dateMillis = 300, mailboxIds = mapOf(ARCHIVE to true))
            )
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, position = 0, limit = 2, forceRefresh = true).getOrThrow()

        assertEquals(setOf("m1", "m2"), dao.messages.map { it.id }.toSet())
    }

    @Test
    fun `sync before queue processing keeps local pending actions applied on read`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", dateMillis = 300),
                cachedMessage("m2", dateMillis = 200),
                cachedMessage("m3", dateMillis = 100)
            )
        )
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "toggle_star",
                    payload = """{"messageId":"m1","isStarred":true}"""
                ),
                operation(
                    id = 2,
                    type = "delete",
                    payload = """{"messageId":"m2"}"""
                ),
                operation(
                    id = 3,
                    type = "move",
                    payload = """{"messageId":"m3","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val api = FakeCacheJmapApi(
            queryResults = { folderId, _, _ ->
                if (folderId == INBOX) {
                    EmailQueryResult(ids = listOf("m1", "m2", "m3"), position = 0)
                } else {
                    EmailQueryResult(ids = emptyList(), position = 0)
                }
            },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 300),
                "m2" to serverEmail("m2", dateMillis = 200),
                "m3" to serverEmail("m3", dateMillis = 100)
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val inboxPage = repository.getMessagesPage(INBOX, position = 0, limit = 50, forceRefresh = true).getOrThrow()
        val archivePage = repository.getMessagesPage(ARCHIVE, position = 0, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m1"), inboxPage.items.map { it.id })
        assertTrue(inboxPage.items.single().flags.starred)
        assertEquals(listOf("m3"), archivePage.items.map { it.id })

        pendingOperations.operations.clear()
        api.offline = true
        val restored = repository.getMessagesPage(INBOX, position = 0, limit = 50).getOrThrow()
        assertEquals(setOf("m1", "m2", "m3"), restored.items.map { it.id }.toSet())
        assertFalse(restored.items.first { it.id == "m1" }.flags.starred)
    }

    @Test
    fun `pending deletion keeps next position based on unfiltered page size`() = runTest {
        val freshSync = System.currentTimeMillis()
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", dateMillis = 300, syncedAt = freshSync),
                cachedMessage("m2", dateMillis = 200, syncedAt = freshSync),
                cachedMessage("m3", dateMillis = 100, syncedAt = freshSync)
            )
        )
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(operation(id = 1, type = "delete", payload = """{"messageId":"m2"}"""))
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("m1", "m2", "m3"), position = 0) },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 300),
                "m2" to serverEmail("m2", dateMillis = 200),
                "m3" to serverEmail("m3", dateMillis = 100)
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val page = repository.getMessagesPage(INBOX, position = 0, limit = 3).getOrThrow()

        assertEquals(listOf("m1", "m3"), page.items.map { it.id })
        assertEquals(3, page.nextPosition)
    }

    @Test
    fun `pending move is inserted only on first page`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m3", folderId = INBOX, dateMillis = 100)))
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m3","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, position, _ ->
                if (position == 1) {
                    EmailQueryResult(ids = listOf("m5"), position = 1)
                } else {
                    EmailQueryResult(ids = listOf("m6"), position = 0)
                }
            },
            emails = mapOf(
                "m5" to serverEmail("m5", dateMillis = 200, mailboxIds = mapOf(ARCHIVE to true)),
                "m6" to serverEmail("m6", dateMillis = 300, mailboxIds = mapOf(ARCHIVE to true))
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val secondPage = repository.getMessagesPage(ARCHIVE, position = 1, limit = 1, forceRefresh = true).getOrThrow()
        assertEquals(listOf("m5"), secondPage.items.map { it.id })

        val firstPage = repository.getMessagesPage(ARCHIVE, position = 0, limit = 1, forceRefresh = true).getOrThrow()
        assertEquals(listOf("m6", "m3"), firstPage.items.map { it.id })
    }

    @Test
    fun `pending move does not duplicate between pages`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(cachedMessage("m1", folderId = INBOX, dateMillis = 200))
        )
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { folderId, position, _ ->
                if (folderId == ARCHIVE && position == 0) {
                    EmailQueryResult(ids = listOf("m2"), position = 0)
                } else {
                    EmailQueryResult(ids = listOf("m1"), position = position)
                }
            },
            emails = mapOf(
                "m1" to serverEmail("m1", dateMillis = 200, mailboxIds = mapOf(ARCHIVE to true)),
                "m2" to serverEmail("m2", dateMillis = 300, mailboxIds = mapOf(ARCHIVE to true))
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val firstPage = repository.getMessagesPage(ARCHIVE, position = 0, limit = 1, forceRefresh = true).getOrThrow()
        val secondPage = repository.getMessagesPage(ARCHIVE, position = 1, limit = 1, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m2", "m1"), firstPage.items.map { it.id })
        assertTrue(secondPage.items.none { it.id == "m1" })
    }

    @Test
    fun `pending move is not duplicated when message already cached in destination page`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                cachedMessage("m1", folderId = INBOX, dateMillis = 200),
                cachedMessage("m1", folderId = ARCHIVE, dateMillis = 200)
            )
        )
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ ->
                EmailQueryResult(ids = listOf("m2"), position = 0, total = 1)
            },
            emails = mapOf(
                "m2" to serverEmail("m2", dateMillis = 300, mailboxIds = mapOf(ARCHIVE to true)),
                "m1" to serverEmail("m1", dateMillis = 200, mailboxIds = mapOf(ARCHIVE to true))
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val page = repository.getMessagesPage(ARCHIVE, position = 0, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m2"), page.items.map { it.id })
    }

    @Test
    fun `pending move loads empty destination folder when getSession fails`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", folderId = INBOX)))
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val repository = MailRepository(
            jmapClient = FakeCacheJmapApi(sessionOffline = true),
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val page = repository.getMessagesPage(ARCHIVE, position = 0, limit = 50).getOrThrow()

        assertTrue(page.fromCache)
        assertEquals(listOf("m1"), page.items.map { it.id })
    }

    @Test
    fun `pending move loads empty destination folder offline`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", folderId = INBOX)))
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "move",
                    payload = """{"messageId":"m1","fromMailboxId":"inbox","toMailboxId":"archive"}"""
                )
            )
        )
        val repository = MailRepository(
            jmapClient = FakeCacheJmapApi(offline = true),
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val page = repository.getMessagesPage(ARCHIVE, position = 0, limit = 50).getOrThrow()

        assertTrue(page.fromCache)
        assertEquals(listOf("m1"), page.items.map { it.id })
    }

    @Test
    fun `cancelled pending action restores cached server state`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("m1", dateMillis = 300)))
        val pendingOperations = FakeLocalPendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = "toggle_star",
                    payload = """{"messageId":"m1","isStarred":true}"""
                )
            )
        )
        val api = FakeCacheJmapApi(offline = true)
        val repository = MailRepository(
            jmapClient = api,
            messageDao = dao,
            pendingOperationDao = pendingOperations,
            localAccountId = ACCOUNT
        )

        val pendingView = repository.getMessagesPage(INBOX, position = 0, limit = 50).getOrThrow()
        assertTrue(pendingView.items.single().flags.starred)

        pendingOperations.operations.clear()
        val restoredView = repository.getMessagesPage(INBOX, position = 0, limit = 50).getOrThrow()

        assertFalse(restoredView.items.single().flags.starred)
        assertFalse(dao.messages.single().isStarred)
    }

    @Test
    fun `large stale cleanup deletes in chunks`() = runTest {
        val stale = (0 until 1001).map { cachedMessage("stale-$it", dateMillis = 100L + it) }
        val dao = FakeStoredMessageDao(stale)
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("m-valid"), position = 0, total = 1) },
            emails = mapOf("m-valid" to serverEmail("m-valid", dateMillis = 500))
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, position = 0, limit = 50, forceRefresh = true).getOrThrow()

        assertEquals(listOf("m-valid"), dao.messages.map { it.id })
        assertEquals(listOf(500, 500, 1), dao.batchDeleteCalls.map { it.size })
    }

    @Test
    fun `cache trimming deletes excess rows in one batch`() = runTest {
        val ids = (0 until 205).map { "m-$it" }
        val dao = FakeStoredMessageDao()
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = ids, position = 0, total = ids.size) },
            emails = ids.associateWith { serverEmail(it, dateMillis = 10_000L - it.substringAfter("-").toLong()) }
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(INBOX, position = 0, limit = 205, forceRefresh = true).getOrThrow()

        assertEquals(200, dao.messages.size)
        assertEquals(1, dao.batchDeleteCalls.size)
        assertEquals(5, dao.batchDeleteCalls.single().size)
        assertEquals(0, dao.singleDeleteCalls)
    }

    private fun operation(id: Long, type: String, payload: String) = PendingOperationEntity(
        id = id,
        type = type,
        server = SERVER,
        email = EMAIL,
        accountId = ACCOUNT,
        payload = payload,
        status = "pending",
        attemptCount = 0,
        lastError = null,
        createdAt = id,
        updatedAt = id
    )

    private fun cachedMessage(
        id: String,
        folderId: String = INBOX,
        dateMillis: Long = 300,
        syncedAt: Long = 1
    ) = MessageEntity(
        localAccountId = ACCOUNT,
        id = id,
        threadId = "thread-$id",
        folderId = folderId,
        accountId = ACCOUNT,
        fromName = "Sender",
        fromEmail = "sender@example.test",
        subject = "Subject $id",
        snippet = "Snippet",
        date = Date(dateMillis),
        isUnread = false,
        isStarred = false,
        isImportant = false,
        hasAttachments = false,
        size = 10,
        textBody = null,
        htmlBody = null,
        syncedAt = syncedAt
    )

    @Test
    fun `late response after wipe does not write stale emails back to room`() = runTest {
        val dao = FakeStoredMessageDao(listOf(cachedMessage("old", dateMillis = 100)))
        val api = FakeCacheJmapApi(
            queryResult = { _, _, _ -> EmailQueryResult(ids = listOf("stale"), position = 0, total = 1) },
            emails = mapOf("stale" to serverEmail("stale", dateMillis = 200)),
            onGetEmails = {
                com.mobilemail.data.security.WipeEpoch.withSuspendWipeLock {
                    dao.messages.clear()
                }
            },
        )
        val repository = MailRepository(api, dao, localAccountId = ACCOUNT)

        repository.getMessagesPage(FOLDER, position = 0, limit = 50, forceRefresh = true).getOrThrow()

        assertTrue("Stale response after wipe must not persist rows", dao.messages.isEmpty())
    }

    private fun serverEmail(
        id: String,
        dateMillis: Long,
        mailboxIds: Map<String, Boolean> = mapOf(INBOX to true)
    ) = JmapEmail(
        id = id,
        threadId = "thread-$id",
        mailboxIds = mailboxIds,
        keywords = mapOf("\$seen" to true),
        size = 10,
        receivedAt = "1970-01-01T00:00:00Z",
        subject = "Subject $id",
        from = listOf(EmailAddress(email = "sender@example.test"))
    ).copy(receivedAt = java.time.Instant.ofEpochMilli(dateMillis).toString())

    private class FakeCacheJmapApi(
        private val queryResult: ((String, Int, Int) -> EmailQueryResult)? = null,
        private val queryResults: ((String, Int, Int) -> EmailQueryResult)? = null,
        private val emails: Map<String, JmapEmail> = emptyMap(),
        var offline: Boolean = false,
        private val sessionOffline: Boolean = false,
        private val onGetEmails: suspend () -> Unit = {}
    ) : JmapApi {

        override suspend fun getSession(): JmapSession {
            if (sessionOffline) throw IOException("offline session")
            return JmapSession(
                apiUrl = "https://example.test/api",
                downloadUrl = "https://example.test/download",
                uploadUrl = "https://example.test/upload",
                accounts = mapOf(ACCOUNT to JmapAccount(ACCOUNT, "Test", isPersonal = true, isReadOnly = false)),
                primaryAccounts = PrimaryAccounts(mail = ACCOUNT)
            )
        }

        override suspend fun getMailboxes(accountId: String?) = emptyList<JmapMailbox>()

        override suspend fun queryEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?
        ): EmailQueryResult {
            if (offline) throw IOException("offline")
            val folder = mailboxId.orEmpty()
            return (queryResults ?: queryResult ?: error("query not configured")).invoke(folder, position, limit)
        }

        override suspend fun getEmails(
            ids: List<String>,
            accountId: String?,
            properties: List<String>?
        ): List<JmapEmail> {
            if (offline) throw IOException("offline")
            onGetEmails()
            return ids.mapNotNull { emails[it] }
        }

        override suspend fun queryAndGetEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?,
            properties: List<String>?
        ): Pair<EmailQueryResult, List<JmapEmail>> {
            val query = queryEmails(mailboxId, accountId, position, limit, filter, searchText)
            val emails = if (query.ids.isEmpty()) emptyList() else getEmails(query.ids, accountId, properties)
            return query to emails
        }

        override suspend fun updateEmailKeywords(emailId: String, keywords: Map<String, Boolean>, accountId: String?) =
            error("not used")

        override suspend fun deleteEmail(emailId: String, accountId: String?) = error("not used")

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ) = error("not used")

        override suspend fun downloadAttachment(
            blobId: String,
            accountId: String?,
            destination: java.io.File,
            onProgress: (Long, Long?) -> Unit
        ) = error("not used")

        override suspend fun uploadAttachment(data: ByteArray, mimeType: String, filename: String, accountId: String?) =
            error("not used")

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
        ) = error("not used")

        override suspend fun getEmailSubmission(submissionId: String, accountId: String?): EmailSubmissionStatus =
            error("not used")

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
        ) = error("not used")
    }

    private companion object {
        const val ACCOUNT = "https://example.test|user@example.test"
        const val SERVER = "https://example.test"
        const val EMAIL = "user@example.test"
        const val INBOX = "inbox"
        const val ARCHIVE = "archive"
        const val FOLDER = INBOX
    }
}

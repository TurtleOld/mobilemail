package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.jmap.JmapChangesResult
import com.mobilemail.data.jmap.JmapEmailBatchResult
import com.mobilemail.data.jmap.JmapMailboxListResult
import com.mobilemail.data.local.dao.FolderDao
import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.local.dao.SyncStateDao
import com.mobilemail.data.local.entity.FolderEntity
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.local.entity.SyncStateEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.FolderRole
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.PrimaryAccounts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant

// mock at JmapApi + in-memory DAO seam: verifies repository caching and delta-sync state transitions
class MailRepositoryFolderCacheAndDeltaSyncTest {

    @Test
    fun `getFolders persists to Room preserves queryState and serves offline fallback`() = runTest {
        val folderDao = InMemoryFolderDao()
        val syncStateDao = InMemorySyncStateDao()
        val api = FakeDeltaJmapApi(
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 2),
                JmapMailbox(id = "archive", name = "Archive", role = "archive", unreadEmails = 0)
            ),
            mailboxState = "mb-state-1"
        )
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val loaded = repository.getFolders().getOrThrow()
        assertEquals(listOf("inbox", "archive"), loaded.map { it.id })
        assertEquals("mb-state-1", syncStateDao.state?.mailboxState)

        val refreshed = repository.getFolders().getOrThrow()
        assertEquals(listOf("inbox", "archive"), refreshed.map { it.id })
        assertEquals(1, api.mailboxGetAllCalls)

        api.offline = true
        val offline = repository.getFolders().getOrThrow()
        assertEquals(listOf("inbox", "archive"), offline.map { it.id })
    }

    @Test
    fun `getFolders refreshes from server when mailboxState is absent and preserves queryState`() = runTest {
        val folderDao = InMemoryFolderDao(
            listOf(
                FolderEntity(
                    localAccountId = LOCAL_ACCOUNT,
                    id = "inbox",
                    accountId = "acc1",
                    name = "Inbox",
                    role = FolderRole.INBOX,
                    unreadCount = 2,
                    queryState = "qs-42",
                    syncedAt = 123_456L
                )
            )
        )
        val syncStateDao = InMemorySyncStateDao()
        val api = FakeDeltaJmapApi(
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 5)
            ),
            mailboxState = "mb-state-2"
        )
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val refreshed = repository.getFolders().getOrThrow()
        assertEquals(listOf("inbox"), refreshed.map { it.id })
        assertEquals(5, refreshed.single().unreadCount)
        assertEquals("qs-42", folderDao.getFolderById("inbox", LOCAL_ACCOUNT)?.queryState)
        assertEquals(123_456L, folderDao.getFolderById("inbox", LOCAL_ACCOUNT)?.syncedAt)
        assertEquals("mb-state-2", syncStateDao.state?.mailboxState)
    }

    @Test
    fun `getMessagesPage uses single batch call skips tail page and does not advance emailState`() = runTest {
        val messageDao = InMemoryMessageDao()
        val folderDao = InMemoryFolderDao(
            listOf(FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX))
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-1", emailState = "em-initial")
        )
        val api = FakeDeltaJmapApi(
            emails = mapOf(
                "m1" to email("m1", 200L),
                "m2" to email("m2", 100L)
            ),
            queryIds = listOf("m1", "m2"),
            queryTotal = 2,
            queryState = "qs-1",
            emailState = "em-state-advanced"
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val page = repository.getMessagesPage("inbox", position = 0, limit = 2).getOrThrow()

        assertEquals(1, api.batchCalls)
        assertEquals(0, api.queryOnlyCalls)
        assertEquals(0, api.getOnlyCalls)
        assertEquals(listOf("m1", "m2"), page.items.map { it.id })
        assertFalse(page.hasMore)
        assertEquals(null, page.nextPosition)
        assertEquals("qs-1", folderDao.getFolderById("inbox", LOCAL_ACCOUNT)?.queryState)
        assertEquals("em-initial", syncStateDao.state?.emailState)
    }

    @Test
    fun `getMessagesPage uses fresh server page when queryState matches in one batch call`() = runTest {
        val messageDao = InMemoryMessageDao()
        val folderDao = InMemoryFolderDao(
            listOf(FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX, queryState = "qs-same"))
        )
        messageDao.insertMessage(
            MessageEntity(
                localAccountId = LOCAL_ACCOUNT,
                id = "m-stale",
                threadId = "t-stale",
                folderId = "inbox",
                accountId = "acc1",
                fromName = null,
                fromEmail = "a@example.com",
                subject = "Stale",
                snippet = "",
                date = java.util.Date(100L),
                isUnread = false,
                isStarred = false,
                isImportant = false,
                hasAttachments = false,
                size = 10,
                textBody = null,
                htmlBody = null,
                syncedAt = System.currentTimeMillis()
            )
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-1", emailState = "em-1")
        )
        val api = FakeDeltaJmapApi(
            emails = mapOf("m1" to email("m1", 200L)),
            queryIds = listOf("m1"),
            queryTotal = 1,
            queryState = "qs-same",
            emailState = "em-1"
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val page = repository.getMessagesPage("inbox", position = 0, limit = 50).getOrThrow()
        assertFalse(page.fromCache)
        assertEquals(listOf("m1"), page.items.map { it.id })
        assertEquals(1, api.batchCalls)
        assertEquals(0, api.queryOnlyCalls)
        assertEquals(0, api.getOnlyCalls)
    }

    @Test
    fun `warm cache without emailState still uses single batch JMAP call`() = runTest {
        val messageDao = InMemoryMessageDao()
        val folderDao = InMemoryFolderDao(
            listOf(
                FolderEntity(
                    localAccountId = LOCAL_ACCOUNT,
                    id = "inbox",
                    accountId = "acc1",
                    name = "Inbox",
                    role = FolderRole.INBOX,
                    queryState = "qs-old",
                    syncedAt = System.currentTimeMillis()
                )
            )
        )
        messageDao.insertMessage(
            MessageEntity(
                localAccountId = LOCAL_ACCOUNT,
                id = "m-old",
                threadId = "t-old",
                folderId = "inbox",
                accountId = "acc1",
                fromName = null,
                fromEmail = "a@example.com",
                subject = "Old",
                snippet = "",
                date = java.util.Date(100L),
                isUnread = false,
                isStarred = false,
                isImportant = false,
                hasAttachments = false,
                size = 10,
                textBody = null,
                htmlBody = null,
                syncedAt = System.currentTimeMillis()
            )
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-1", emailState = null)
        )
        val api = FakeDeltaJmapApi(
            emails = mapOf("m-new" to email("m-new", 500L)),
            queryIds = listOf("m-new"),
            queryTotal = 1,
            queryState = "qs-new",
            emailState = "em-2"
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val page = repository.getMessagesPage("inbox", position = 0, limit = 50).getOrThrow()

        assertFalse(page.fromCache)
        assertEquals(listOf("m-new"), page.items.map { it.id })
        assertEquals(1, api.batchCalls)
        assertEquals(0, api.queryOnlyCalls)
        assertEquals(0, api.getOnlyCalls)
    }

    @Test
    fun `syncChanges applies mailbox and email deltas and persists new states`() = runTest {
        val messageDao = InMemoryMessageDao()
        val folderDao = InMemoryFolderDao(
            listOf(
                FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX),
                FolderEntity(LOCAL_ACCOUNT, "old-folder", "acc1", "Old", FolderRole.CUSTOM)
            )
        )
        messageDao.insertMessages(
            listOf(
                MessageEntity(
                    localAccountId = LOCAL_ACCOUNT,
                    id = "m-deleted",
                    threadId = "t-del",
                    folderId = "inbox",
                    accountId = "acc1",
                    fromName = null,
                    fromEmail = "a@example.com",
                    subject = "Deleted",
                    snippet = "",
                    date = java.util.Date(100L),
                    isUnread = false,
                    isStarred = false,
                    isImportant = false,
                    hasAttachments = false,
                    size = 10,
                    textBody = null,
                    htmlBody = null
                )
            )
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-1", emailState = "em-1")
        )
        val api = FakeDeltaJmapApi(
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 1)
            ),
            mailboxState = "mb-2",
            mailboxChanges = JmapChangesResult.Changes(
                oldState = "mb-1",
                newState = "mb-2",
                hasMoreChanges = false,
                created = emptyList(),
                updated = emptyList(),
                destroyed = listOf("old-folder")
            ),
            emailChanges = JmapChangesResult.Changes(
                oldState = "em-1",
                newState = "em-2",
                hasMoreChanges = false,
                created = listOf("m-new"),
                updated = emptyList(),
                destroyed = listOf("m-deleted")
            ),
            emails = mapOf("m-new" to email("m-new", 500L, mailboxIds = mapOf("inbox" to true)))
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val summary = repository.syncChanges().getOrThrow()

        assertTrue(summary.mailboxDeltaUsed)
        assertTrue(summary.emailDeltaUsed)
        assertEquals(1, summary.createdOrUpdatedEmails)
        assertEquals(1, summary.destroyedEmails)
        assertEquals(listOf("inbox"), folderDao.getFoldersByAccountSync(LOCAL_ACCOUNT).map { it.id })
        assertEquals(listOf("m-new"), messageDao.getMessageIdsByFolder("inbox", LOCAL_ACCOUNT))
        assertEquals("mb-2", syncStateDao.state?.mailboxState)
        assertEquals("em-2", syncStateDao.state?.emailState)
    }

    @Test
    fun `syncChanges falls back to full refresh on cannotCalculateChanges and clears stale other folders`() = runTest {
        val messageDao = InMemoryMessageDao()
        messageDao.insertMessage(
            MessageEntity(
                localAccountId = LOCAL_ACCOUNT,
                id = "m-sent-stale",
                threadId = "t-sent",
                folderId = "sent",
                accountId = "acc1",
                fromName = null,
                fromEmail = "me@example.com",
                subject = "Deleted in Sent",
                snippet = "",
                date = java.util.Date(100L),
                isUnread = false,
                isStarred = false,
                isImportant = false,
                hasAttachments = false,
                size = 10,
                textBody = null,
                htmlBody = null
            )
        )
        val folderDao = InMemoryFolderDao(
            listOf(
                FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX, queryState = "qs-old"),
                FolderEntity(LOCAL_ACCOUNT, "sent", "acc1", "Sent", FolderRole.SENT, queryState = "qs-sent-old")
            )
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-stale", emailState = "em-stale")
        )
        val api = FakeDeltaJmapApi(
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 0),
                JmapMailbox(id = "sent", name = "Sent", role = "sent", unreadEmails = 0)
            ),
            mailboxState = "mb-fresh",
            mailboxChanges = JmapChangesResult.CannotCalculateChanges,
            emailChanges = JmapChangesResult.CannotCalculateChanges,
            queryIds = emptyList(),
            queryTotal = 0,
            queryState = "qs-empty",
            emailState = "em-fresh",
            emails = emptyMap(),
            maxObjectsInGet = 20
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val summary = repository.syncChanges().getOrThrow()

        assertFalse(summary.mailboxDeltaUsed)
        assertFalse(summary.emailDeltaUsed)
        assertEquals(20, api.lastBatchLimit)
        assertEquals(emptyList<String>(), messageDao.getMessageIdsByFolder("sent", LOCAL_ACCOUNT))
        assertEquals(null, folderDao.getFolderById("sent", LOCAL_ACCOUNT)?.queryState)
        assertEquals("qs-empty", folderDao.getFolderById("inbox", LOCAL_ACCOUNT)?.queryState)
        assertEquals("mb-fresh", syncStateDao.state?.mailboxState)
        assertEquals("em-fresh", syncStateDao.state?.emailState)
    }

    @Test
    fun `syncChanges chunks email get by server maxObjectsInGet and updates only changed mailboxes`() = runTest {
        val messageDao = InMemoryMessageDao()
        val folderDao = InMemoryFolderDao(
            listOf(FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX))
        )
        val syncStateDao = InMemorySyncStateDao(
            SyncStateEntity(LOCAL_ACCOUNT, mailboxState = "mb-1", emailState = "em-1")
        )
        val api = FakeDeltaJmapApi(
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox", unreadEmails = 1),
                JmapMailbox(id = "new-f", name = "New", role = null, unreadEmails = 0)
            ),
            mailboxState = "mb-2",
            mailboxChanges = JmapChangesResult.Changes(
                oldState = "mb-1",
                newState = "mb-2",
                hasMoreChanges = false,
                created = listOf("new-f"),
                updated = emptyList(),
                destroyed = emptyList()
            ),
            emailChanges = JmapChangesResult.Changes(
                oldState = "em-1",
                newState = "em-2",
                hasMoreChanges = false,
                created = listOf("m1", "m2", "m3", "m4", "m5"),
                updated = emptyList(),
                destroyed = emptyList()
            ),
            emails = (1..5).associate { i -> "m$i" to email("m$i", i * 100L) },
            maxObjectsInGet = 2
        )
        val repository = MailRepository(
            jmapClient = api,
            messageDao = messageDao,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = syncStateDao
        )

        val summary = repository.syncChanges().getOrThrow()

        assertTrue(summary.mailboxDeltaUsed)
        assertTrue(summary.emailDeltaUsed)
        assertEquals(0, api.mailboxGetAllCalls)
        assertEquals(listOf(listOf("new-f")), api.mailboxGetByIdsCalls)
        assertTrue((folderDao.getFolderById("new-f", LOCAL_ACCOUNT)?.syncedAt ?: 0L) > 0L)
        assertEquals(listOf(2, 2, 1), api.emailGetBatchSizes)
        assertEquals(listOf(2, 2), api.lastMaxChanges)
        assertEquals(5, messageDao.getMessageCountByFolder("inbox", LOCAL_ACCOUNT))
    }

    private fun email(
        id: String,
        epochMillis: Long,
        mailboxIds: Map<String, Boolean> = mapOf("inbox" to true)
    ) = JmapEmail(
        id = id,
        threadId = "t-$id",
        mailboxIds = mailboxIds,
        keywords = emptyMap(),
        size = 42L,
        receivedAt = Instant.ofEpochMilli(epochMillis).toString(),
        hasAttachment = false,
        preview = "preview-$id",
        subject = "Subject $id",
        from = listOf(EmailAddress(email = "sender@example.com"))
    )

    private companion object {
        const val LOCAL_ACCOUNT = "https://mail.example.com|user@example.com"
    }
}

@Suppress("LongParameterList")
private class FakeDeltaJmapApi(
    var mailboxes: List<JmapMailbox> = emptyList(),
    var mailboxState: String? = null,
    var mailboxChanges: JmapChangesResult = JmapChangesResult.CannotCalculateChanges,
    var emailChanges: JmapChangesResult = JmapChangesResult.CannotCalculateChanges,
    var emails: Map<String, JmapEmail> = emptyMap(),
    var queryIds: List<String> = emptyList(),
    var queryTotal: Int? = null,
    var queryState: String? = null,
    var emailState: String? = null,
    var offline: Boolean = false,
    var maxObjectsInGet: Int? = null
) : JmapApi {
    var batchCalls = 0
    var queryOnlyCalls = 0
    var getOnlyCalls = 0
    var mailboxGetAllCalls = 0
    val mailboxGetByIdsCalls = mutableListOf<List<String>>()
    val emailGetBatchSizes = mutableListOf<Int>()
    val lastMaxChanges = mutableListOf<Int?>()
    var lastBatchLimit: Int? = null

    private val session get() = JmapSession(
        apiUrl = "https://mail.example.com/jmap",
        downloadUrl = "",
        uploadUrl = "",
        accounts = mapOf("acc1" to JmapAccount("acc1", "Main", isPersonal = true, isReadOnly = false)),
        primaryAccounts = PrimaryAccounts(mail = "acc1"),
        coreLimits = maxObjectsInGet?.let {
            com.mobilemail.data.model.JmapCoreCapabilities(maxObjectsInGet = it)
        }
    )

    override suspend fun getSession(): JmapSession {
        if (offline) throw IOException("offline")
        return session
    }

    override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> {
        if (offline) throw IOException("offline")
        mailboxGetAllCalls++
        return mailboxes
    }

    override suspend fun getMailboxesWithState(accountId: String?): JmapMailboxListResult {
        if (offline) throw IOException("offline")
        mailboxGetAllCalls++
        return JmapMailboxListResult(mailboxes = mailboxes, state = mailboxState)
    }

    override suspend fun getMailboxesByIds(ids: List<String>, accountId: String?): JmapMailboxListResult {
        if (offline) throw IOException("offline")
        mailboxGetByIdsCalls += ids
        val wanted = ids.toSet()
        return JmapMailboxListResult(mailboxes = mailboxes.filter { it.id in wanted }, state = mailboxState)
    }

    override suspend fun getMailboxChanges(sinceState: String, accountId: String?, maxChanges: Int?): JmapChangesResult {
        if (offline) throw IOException("offline")
        lastMaxChanges += maxChanges
        return mailboxChanges
    }

    override suspend fun getEmailChanges(sinceState: String, accountId: String?, maxChanges: Int?): JmapChangesResult {
        if (offline) throw IOException("offline")
        lastMaxChanges += maxChanges
        return emailChanges
    }

    override suspend fun queryEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?
    ): EmailQueryResult {
        if (offline) throw IOException("offline")
        queryOnlyCalls++
        return EmailQueryResult(ids = queryIds, position = position, total = queryTotal, queryState = queryState)
    }

    override suspend fun getEmails(
        ids: List<String>,
        accountId: String?,
        properties: List<String>?
    ): List<JmapEmail> {
        if (offline) throw IOException("offline")
        getOnlyCalls++
        emailGetBatchSizes += ids.size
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
        val batch = queryAndGetEmailsWithState(mailboxId, accountId, position, limit, filter, searchText, properties)
        return batch.queryResult to batch.emails
    }

    override suspend fun queryAndGetEmailsWithState(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?
    ): JmapEmailBatchResult {
        if (offline) throw IOException("offline")
        batchCalls++
        lastBatchLimit = limit
        return JmapEmailBatchResult(
            queryResult = EmailQueryResult(ids = queryIds, position = position, total = queryTotal, queryState = queryState),
            emails = queryIds.mapNotNull { emails[it] },
            emailState = emailState
        )
    }

    override suspend fun updateEmailKeywords(
        emailId: String,
        keywords: Map<String, Boolean>,
        accountId: String?
    ) = error("unused")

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

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String,
        accountId: String?
    ): Attachment = error("unused")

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

private class InMemorySyncStateDao(var state: SyncStateEntity? = null) : SyncStateDao {
    override suspend fun getSyncState(localAccountId: String): SyncStateEntity? =
        state?.takeIf { it.localAccountId == localAccountId }

    override suspend fun upsertSyncState(state: SyncStateEntity) {
        this.state = state
    }

    override suspend fun deleteByAccount(localAccountId: String) {
        if (state?.localAccountId == localAccountId) state = null
    }
}

private class InMemoryFolderDao(initial: List<FolderEntity> = emptyList()) : FolderDao {
    private val folders = initial.associateBy { it.localAccountId to it.id }.toMutableMap()

    override fun getFoldersByAccount(localAccountId: String): Flow<List<FolderEntity>> =
        flowOf(folders.values.filter { it.localAccountId == localAccountId })

    override suspend fun getFoldersByAccountSync(localAccountId: String): List<FolderEntity> =
        folders.values.filter { it.localAccountId == localAccountId }

    override suspend fun getFolderById(folderId: String, localAccountId: String): FolderEntity? =
        folders[localAccountId to folderId]

    override suspend fun updateFolderSyncState(folderId: String, localAccountId: String, queryState: String?, syncedAt: Long) {
        val current = folders[localAccountId to folderId] ?: return
        folders[localAccountId to folderId] = current.copy(queryState = queryState, syncedAt = syncedAt)
    }

    override suspend fun resetFolderSyncStates(localAccountId: String) {
        folders.keys.filter { it.first == localAccountId }.forEach { key ->
            folders[key]?.let { folders[key] = it.copy(queryState = null, syncedAt = 0L) }
        }
    }

    override suspend fun insertFolder(folder: FolderEntity) {
        folders[folder.localAccountId to folder.id] = folder
    }

    override suspend fun insertFolders(folders: List<FolderEntity>) {
        folders.forEach { insertFolder(it) }
    }

    override suspend fun updateFolder(folder: FolderEntity) {
        insertFolder(folder)
    }

    override suspend fun deleteFolder(folder: FolderEntity) {
        folders.remove(folder.localAccountId to folder.id)
    }

    override suspend fun deleteFoldersByIds(folderIds: List<String>, localAccountId: String) {
        folderIds.forEach { folders.remove(localAccountId to it) }
    }

    override suspend fun deleteFoldersByAccount(localAccountId: String) {
        folders.keys.removeAll { it.first == localAccountId }
    }
}

private class InMemoryMessageDao(initial: List<MessageEntity> = emptyList()) : MessageDao {
    private val rows = initial.toMutableList()

    override fun getMessagesByFolder(folderId: String, localAccountId: String): Flow<List<MessageEntity>> =
        flowOf(rows.filter { it.folderId == folderId && it.localAccountId == localAccountId }.sortedByDescending { it.date })

    override suspend fun getMessagesByFolderPaged(folderId: String, localAccountId: String, limit: Int, offset: Int): List<MessageEntity> =
        rows.filter { it.folderId == folderId && it.localAccountId == localAccountId }
            .sortedByDescending { it.date }
            .drop(offset)
            .take(limit)

    override suspend fun getMessageIdsByFolder(folderId: String, localAccountId: String): List<String> =
        rows.filter { it.folderId == folderId && it.localAccountId == localAccountId }.map { it.id }

    override suspend fun getMessageIdsByFolderPaged(folderId: String, localAccountId: String, limit: Int, offset: Int): List<String> =
        getMessagesByFolderPaged(folderId, localAccountId, limit, offset).map { it.id }

    override suspend fun getMessageCountByFolder(folderId: String, localAccountId: String): Int =
        rows.count { it.folderId == folderId && it.localAccountId == localAccountId }

    override suspend fun getLatestSyncedAtByFolder(folderId: String, localAccountId: String): Long? =
        rows.filter { it.folderId == folderId && it.localAccountId == localAccountId }.maxOfOrNull { it.syncedAt }

    override suspend fun getMessageById(messageId: String, localAccountId: String): MessageEntity? =
        rows.firstOrNull { it.id == messageId && it.localAccountId == localAccountId }

    override suspend fun getMessageInFolder(messageId: String, folderId: String, localAccountId: String): MessageEntity? =
        rows.firstOrNull { it.id == messageId && it.folderId == folderId && it.localAccountId == localAccountId }

    override suspend fun insertMessage(message: MessageEntity) {
        rows.removeAll { it.localAccountId == message.localAccountId && it.folderId == message.folderId && it.id == message.id }
        rows += message
    }

    override suspend fun insertMessages(messages: List<MessageEntity>) {
        messages.forEach { insertMessage(it) }
    }

    override suspend fun updateMessage(message: MessageEntity) {
        insertMessage(message)
    }

    override suspend fun deleteMessage(message: MessageEntity) {
        rows.removeAll { it.localAccountId == message.localAccountId && it.folderId == message.folderId && it.id == message.id }
    }

    override suspend fun deleteMessagesByFolder(folderId: String, localAccountId: String) {
        rows.removeAll { it.folderId == folderId && it.localAccountId == localAccountId }
    }

    override suspend fun deleteMessageById(messageId: String, localAccountId: String) {
        rows.removeAll { it.id == messageId && it.localAccountId == localAccountId }
    }

    override suspend fun deleteMessagesByIdsChunk(messageIds: List<String>, folderId: String, localAccountId: String) {
        rows.removeAll { it.localAccountId == localAccountId && it.folderId == folderId && it.id in messageIds }
    }

    override suspend fun deleteMessagesByIdsAcrossFoldersChunk(messageIds: List<String>, localAccountId: String) {
        rows.removeAll { it.localAccountId == localAccountId && it.id in messageIds }
    }

    override suspend fun deleteMessageOutsideFolders(messageId: String, folderIds: List<String>, localAccountId: String) {
        rows.removeAll { it.localAccountId == localAccountId && it.id == messageId && it.folderId !in folderIds }
    }

    override suspend fun deleteMessagesByAccount(localAccountId: String) {
        rows.removeAll { it.localAccountId == localAccountId }
    }

    override suspend fun updateReadStatus(messageId: String, localAccountId: String, isUnread: Boolean) {
        rows.replaceAll { if (it.id == messageId && it.localAccountId == localAccountId) it.copy(isUnread = isUnread) else it }
    }

    override suspend fun updateStarredStatus(messageId: String, localAccountId: String, isStarred: Boolean) {
        rows.replaceAll { if (it.id == messageId && it.localAccountId == localAccountId) it.copy(isStarred = isStarred) else it }
    }

    override suspend fun searchMessagesFts(
        localAccountId: String,
        matchQuery: String,
        folderId: String?,
        senderLike: String?,
        unreadOnly: Boolean,
        hasAttachments: Boolean,
        starredOnly: Boolean,
        importantOnly: Boolean,
        dateFromMillis: Long?,
        limit: Int,
        offset: Int
    ): List<MessageEntity> = emptyList()

    override suspend fun searchMessagesFtsByIds(
        localAccountId: String,
        messageIds: List<String>,
        matchQuery: String,
        senderLike: String?,
        unreadOnly: Boolean,
        hasAttachments: Boolean,
        starredOnly: Boolean,
        importantOnly: Boolean,
        dateFromMillis: Long?,
        limit: Int,
        offset: Int
    ): List<MessageEntity> = emptyList()

    override suspend fun searchMessagesFilteredByIds(
        localAccountId: String,
        messageIds: List<String>,
        senderLike: String?,
        unreadOnly: Boolean,
        hasAttachments: Boolean,
        starredOnly: Boolean,
        importantOnly: Boolean,
        dateFromMillis: Long?,
        limit: Int,
        offset: Int
    ): List<MessageEntity> = emptyList()

    override suspend fun searchMessagesFiltered(
        localAccountId: String,
        folderId: String?,
        senderLike: String?,
        unreadOnly: Boolean,
        hasAttachments: Boolean,
        starredOnly: Boolean,
        importantOnly: Boolean,
        dateFromMillis: Long?,
        limit: Int,
        offset: Int
    ): List<MessageEntity> = emptyList()
}

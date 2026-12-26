package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapMailboxListResult
import com.mobilemail.data.local.dao.FolderDao
import com.mobilemail.data.local.dao.SyncStateDao
import com.mobilemail.data.local.entity.FolderEntity
import com.mobilemail.data.local.entity.SyncStateEntity
import com.mobilemail.data.model.FolderRole
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole as DomainFolderRole
import com.mobilemail.testing.FakeJmapApiStub
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// mock at JmapApi + in-memory DAO seam: verifies Mailbox/set calls and Room cache mutations
class MailRepositoryFolderManagementTest {

    @Test
    fun `getFolders persists parentId hierarchy in folder cache`() = runTest {
        val api = FolderManagementJmapApi().apply {
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"),
                JmapMailbox(id = "projects", name = "Projects"),
                JmapMailbox(id = "child", name = "Child", parentId = "projects")
            )
            mailboxState = "mb-1"
        }
        val folderDao = FolderMgmtFolderDao()
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = FolderMgmtSyncStateDao()
        )

        val folders = repository.getFolders().getOrThrow()

        assertEquals("projects", folders.first { it.id == "child" }.parentId)
        assertEquals("projects", folderDao.getFolderById("child", LOCAL_ACCOUNT)?.parentId)
    }

    @Test
    fun `createFolder sends parentId and persists the new folder`() = runTest {
        val api = FolderManagementJmapApi().apply {
            mailboxes = listOf(
                JmapMailbox(id = "inbox", name = "Inbox", role = "inbox"),
                JmapMailbox(id = "projects", name = "Projects")
            )
            mailboxState = "mb-1"
        }
        val folderDao = FolderMgmtFolderDao()
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = FolderMgmtSyncStateDao()
        )
        repository.getFolders().getOrThrow()

        val folders = repository.createFolder("Child", parentId = "projects").getOrThrow()

        assertEquals("Child" to "projects", api.createCalls.single())
        val created = folders.first { it.id == "created-1" }
        assertEquals("Child", created.name)
        assertEquals(DomainFolderRole.CUSTOM, created.role)
        assertEquals("projects", created.parentId)
        assertEquals("projects", folderDao.getFolderById("created-1", LOCAL_ACCOUNT)?.parentId)
    }

    @Test
    fun `createFolder rejects blank name without calling server`() = runTest {
        val api = FolderManagementJmapApi()
        val repository = MailRepository(
            jmapClient = api,
            folderDao = FolderMgmtFolderDao(),
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = FolderMgmtSyncStateDao()
        )

        val result = repository.createFolder("   ")

        assertTrue(result is com.mobilemail.domain.common.Result.Error)
        assertTrue(api.createCalls.isEmpty())
    }

    @Test
    fun `renameFolder protects system roles and renames custom folder in cache`() = runTest {
        val api = FolderManagementJmapApi()
        val folderDao = FolderMgmtFolderDao(
            listOf(
                FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX),
                FolderEntity(LOCAL_ACCOUNT, "projects", "acc1", "Projects", FolderRole.CUSTOM)
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = FolderMgmtSyncStateDao()
        )

        val systemResult = repository.renameFolder(
            Folder(id = "inbox", name = "Inbox", role = DomainFolderRole.INBOX),
            "Renamed"
        )
        assertTrue(systemResult is com.mobilemail.domain.common.Result.Error)
        assertTrue(api.updateCalls.isEmpty())

        val result = repository.renameFolder(
            Folder(id = "projects", name = "Projects", role = DomainFolderRole.CUSTOM),
            "Renamed"
        )
        val folders = result.getOrThrow()
        assertEquals(listOf("projects" to "Renamed"), api.updateCalls)
        assertEquals("Renamed", folders.first { it.id == "projects" }.name)
        assertEquals("Renamed", folderDao.getFolderById("projects", LOCAL_ACCOUNT)?.name)
    }

    @Test
    fun `deleteFolder protects system roles and removes custom folder from cache`() = runTest {
        val api = FolderManagementJmapApi()
        val folderDao = FolderMgmtFolderDao(
            listOf(
                FolderEntity(LOCAL_ACCOUNT, "inbox", "acc1", "Inbox", FolderRole.INBOX),
                FolderEntity(LOCAL_ACCOUNT, "projects", "acc1", "Projects", FolderRole.CUSTOM)
            )
        )
        val repository = MailRepository(
            jmapClient = api,
            folderDao = folderDao,
            localAccountId = LOCAL_ACCOUNT,
            syncStateDao = FolderMgmtSyncStateDao()
        )

        val systemResult = repository.deleteFolder(
            Folder(id = "inbox", name = "Inbox", role = DomainFolderRole.INBOX)
        )
        assertTrue(systemResult is com.mobilemail.domain.common.Result.Error)
        assertTrue(api.deleteCalls.isEmpty())

        val result = repository.deleteFolder(
            Folder(id = "projects", name = "Projects", role = DomainFolderRole.CUSTOM)
        )
        val folders = result.getOrThrow()
        assertEquals(listOf("projects"), api.deleteCalls)
        assertFalse(folders.any { it.id == "projects" })
        assertEquals(null, folderDao.getFolderById("projects", LOCAL_ACCOUNT))
    }

    private class FolderManagementJmapApi : FakeJmapApiStub() {
        var mailboxState: String? = null
        val createCalls = mutableListOf<Pair<String, String?>>()
        val updateCalls = mutableListOf<Pair<String, String>>()
        val deleteCalls = mutableListOf<String>()

        override suspend fun getMailboxesWithState(accountId: String?): JmapMailboxListResult =
            JmapMailboxListResult(mailboxes = mailboxes, state = mailboxState)

        override suspend fun createMailbox(name: String, parentId: String?, accountId: String?): String {
            createCalls += name to parentId
            return "created-${createCalls.size}"
        }

        override suspend fun updateMailbox(mailboxId: String, name: String, accountId: String?): Boolean {
            updateCalls += mailboxId to name
            return true
        }

        override suspend fun deleteMailbox(mailboxId: String, accountId: String?): Boolean {
            deleteCalls += mailboxId
            return true
        }
    }

    private companion object {
        const val LOCAL_ACCOUNT = "https://mail.example.test|user@example.test"
    }
}

private class FolderMgmtFolderDao(initial: List<FolderEntity> = emptyList()) : FolderDao {
    private val folders = initial.associateBy { it.localAccountId to it.id }.toMutableMap()

    override fun getFoldersByAccount(localAccountId: String): Flow<List<FolderEntity>> =
        flowOf(folders.values.filter { it.localAccountId == localAccountId })

    override suspend fun getFoldersByAccountSync(localAccountId: String): List<FolderEntity> =
        folders.values.filter { it.localAccountId == localAccountId }

    override suspend fun getFolderById(folderId: String, localAccountId: String): FolderEntity? =
        folders[localAccountId to folderId]

    override suspend fun updateFolderSyncState(
        folderId: String,
        localAccountId: String,
        queryState: String?,
        syncedAt: Long
    ) {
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

private class FolderMgmtSyncStateDao(var state: SyncStateEntity? = null) : SyncStateDao {
    override suspend fun getSyncState(localAccountId: String): SyncStateEntity? =
        state?.takeIf { it.localAccountId == localAccountId }

    override suspend fun upsertSyncState(state: SyncStateEntity) {
        this.state = state
    }

    override suspend fun deleteByAccount(localAccountId: String) {
        if (state?.localAccountId == localAccountId) state = null
    }
}

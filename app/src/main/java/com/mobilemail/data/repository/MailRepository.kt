package com.mobilemail.data.repository

import android.util.Log
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.jmap.JmapChangesResult
import com.mobilemail.data.local.dao.FolderDao
import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.dao.SyncStateDao
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.security.WipeEpoch
import com.mobilemail.data.local.entity.FolderEntity
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.local.entity.SyncStateEntity
import com.mobilemail.data.model.Folder
import com.mobilemail.data.model.FolderRole
import com.mobilemail.data.model.MessageDetail
import com.mobilemail.data.model.MessageListItem
import com.mobilemail.data.sync.PendingLocalActions
import com.mobilemail.data.sync.PendingLocalActionsQueue
import com.mobilemail.domain.model.Account as DomainAccount
import com.mobilemail.data.repository.Mappers.toDomainAccount
import com.mobilemail.data.repository.Mappers.toFolder
import com.mobilemail.data.repository.Mappers.toFolderEntity
import com.mobilemail.data.repository.Mappers.toMessageDetail
import com.mobilemail.data.repository.Mappers.toMessageEntity
import com.mobilemail.data.repository.Mappers.toMessageListItem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.mobilemail.data.repository.Mappers.toMessageListItem as entityToMessageListItem
import com.mobilemail.domain.model.toDomain
import com.mobilemail.domain.repository.IMailRepository
import com.mobilemail.domain.model.Folder as DomainFolder
import com.mobilemail.domain.model.FolderRole as DomainFolderRole
import com.mobilemail.domain.model.MessageDetail as DomainMessageDetail
import com.mobilemail.domain.model.MessageListItem as DomainMessageListItem

data class MessagePage(
    val items: List<DomainMessageListItem>,
    val nextPosition: Int?,
    val hasMore: Boolean,
    val queryState: String? = null,
    val fromCache: Boolean = false
)

data class DeltaSyncSummary(
    val mailboxDeltaUsed: Boolean,
    val emailDeltaUsed: Boolean,
    val createdOrUpdatedEmails: Int = 0,
    val destroyedEmails: Int = 0
)

@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
class MailRepository(
    private val jmapClient: JmapApi,
    private val messageDao: MessageDao? = null,
    private val folderDao: FolderDao? = null,
    private val pendingOperationDao: PendingOperationDao? = null,
    bodyCacheSize: Int = DEFAULT_BODY_CACHE_SIZE,
    private val localAccountId: String? = null,
    private val syncStateDao: SyncStateDao? = null,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() }
) : IMailRepository {
    private val client = jmapClient

    /**
     * LRU-кэш открытых писем. Ограничен [bodyCacheSize], чтобы прокрутка и открытие
     * большого числа писем не удерживали все тела в памяти.
     */
    private val messageCache = object : LinkedHashMap<String, MessageDetail>(bodyCacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MessageDetail>?): Boolean =
            size > bodyCacheSize
    }

    private suspend fun getFoldersData(): Result<List<Folder>> = runCatchingSuspend {
        val mutex = syncMutexFor(localAccountId)
        if (mutex != null) {
            mutex.withLock { loadOrFetchFolders() }
        } else {
            loadOrFetchFolders()
        }
    }

    private suspend fun loadOrFetchFolders(): List<Folder> {
        Log.d("MailRepository", "Начало загрузки папок")
        val cached = loadCachedFolders()
        val hasMailboxState = localAccountId?.let { syncStateDao?.getSyncState(it)?.mailboxState } != null
        if (cached != null && hasMailboxState) {
            return cached
        }
        val fetchStartEpoch = WipeEpoch.current()

        return try {
            val accountId = resolveAccountId()
            Log.d("MailRepository", "Запрос папок для accountId: $accountId")
            val response = client.getMailboxesWithState(accountId)
            Log.d("MailRepository", "Получено папок: ${response.mailboxes.size}")

            val folders = response.mailboxes.map { it.toFolder() }
            persistFoldersToRoom(
                folders = folders,
                accountId = accountId,
                mailboxState = response.state,
                expectedEpoch = fetchStartEpoch,
                replaceAll = true
            )
            folders
        } catch (e: Exception) {
            if (cached != null) {
                Log.d("MailRepository", "Возвращаем кэшированные папки из-за ошибки сети: ${cached.size}")
                return cached
            }
            throw e
        }
    }

    private suspend fun loadCachedFolders(): List<Folder>? {
        val accountKey = localAccountId ?: return null
        val dao = folderDao ?: return null
        return runCatching {
            dao.getFoldersByAccountSync(accountKey)
                .takeIf { it.isNotEmpty() }
                ?.map { it.toFolder() }
        }.getOrNull()
    }

    private suspend fun persistFoldersToRoom(
        folders: List<Folder>,
        accountId: String,
        mailboxState: String?,
        expectedEpoch: Long,
        replaceAll: Boolean = true
    ) {
        val accountKey = localAccountId ?: return
        val dao = folderDao ?: return
        if (!WipeEpoch.isCurrent(expectedEpoch)) return
        try {
            val now = System.currentTimeMillis()
            WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
                runInTransaction {
                    val existing = dao.getFoldersByAccountSync(accountKey).associateBy { it.id }
                    val entities = folders.map { folder ->
                        val prev = existing[folder.id]
                        folder.toFolderEntity(accountId, accountKey).copy(
                            queryState = prev?.queryState,
                            syncedAt = prev?.syncedAt?.takeIf { it > 0L } ?: now
                        )
                    }
                    if (replaceAll) {
                        val serverIds = folders.mapTo(mutableSetOf()) { it.id }
                        val removedIds = existing.keys.filterNot { it in serverIds }
                        if (removedIds.isNotEmpty()) {
                            dao.deleteFoldersByIds(removedIds, accountKey)
                        }
                    }
                    if (entities.isNotEmpty()) {
                        dao.insertFolders(entities)
                    }
                    if (mailboxState != null) {
                        saveSyncState(accountKey, mailboxState = mailboxState)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("MailRepository", "Ошибка сохранения папок в кэш", e)
        }
    }

    private suspend fun saveSyncState(
        accountKey: String,
        mailboxState: String? = null,
        emailState: String? = null
    ) {
        val dao = syncStateDao ?: return
        val current = dao.getSyncState(accountKey)
        dao.upsertSyncState(
            SyncStateEntity(
                localAccountId = accountKey,
                mailboxState = mailboxState ?: current?.mailboxState,
                emailState = emailState ?: current?.emailState,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * Выполняет инкрементальную синхронизацию папок (`Mailbox/changes`) и писем (`Email/changes`)
     * с безопасным откатом к полному обновлению при `cannotCalculateChanges` или отсутствии state.
     * Вызовы сериализуются по аккаунту между UI и фоновым воркером.
     */
    suspend fun syncChanges(): Result<DeltaSyncSummary> = runCatchingSuspend {
        val mutex = syncMutexFor(localAccountId)
        if (mutex != null) {
            mutex.withLock { performSyncChanges() }
        } else {
            performSyncChanges()
        }
    }

    private suspend fun performSyncChanges(): DeltaSyncSummary {
        val startEpoch = WipeEpoch.current()
        val session = client.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")
        val maxObjectsInGet = session.coreLimits?.maxObjectsInGet?.takeIf { it > 0 }
            ?: DEFAULT_MAX_OBJECTS_IN_GET
        val accountKey = localAccountId
        val currentState = accountKey?.let { syncStateDao?.getSyncState(it) }

        val mailboxDeltaUsed = syncMailboxChanges(
            accountId = accountId,
            accountKey = accountKey,
            sinceState = currentState?.mailboxState,
            maxObjectsInGet = maxObjectsInGet,
            expectedEpoch = startEpoch
        )

        val emailOutcome = syncEmailChanges(
            accountId = accountId,
            accountKey = accountKey,
            sinceState = currentState?.emailState,
            maxObjectsInGet = maxObjectsInGet,
            expectedEpoch = startEpoch
        )

        return DeltaSyncSummary(
            mailboxDeltaUsed = mailboxDeltaUsed,
            emailDeltaUsed = emailOutcome.deltaUsed,
            createdOrUpdatedEmails = emailOutcome.createdOrUpdated,
            destroyedEmails = emailOutcome.destroyed
        )
    }

    private suspend fun syncMailboxChanges(
        accountId: String,
        accountKey: String?,
        sinceState: String?,
        maxObjectsInGet: Int,
        expectedEpoch: Long
    ): Boolean {
        if (sinceState.isNullOrBlank() || accountKey == null || folderDao == null) {
            val response = client.getMailboxesWithState(accountId)
            persistFoldersToRoom(
                folders = response.mailboxes.map { it.toFolder() },
                accountId = accountId,
                mailboxState = response.state,
                expectedEpoch = expectedEpoch,
                replaceAll = true
            )
            return false
        }

        val maxChanges = maxObjectsInGet.coerceAtMost(DEFAULT_MAX_CHANGES)
        var cursorState: String = sinceState
        var steps = 0
        while (steps < MAX_DELTA_SYNC_PAGES) {
            steps++
            when (val changes = client.getMailboxChanges(cursorState, accountId, maxChanges = maxChanges)) {
                is JmapChangesResult.CannotCalculateChanges -> {
                    val response = client.getMailboxesWithState(accountId)
                    persistFoldersToRoom(
                        folders = response.mailboxes.map { it.toFolder() },
                        accountId = accountId,
                        mailboxState = response.state,
                        expectedEpoch = expectedEpoch,
                        replaceAll = true
                    )
                    return false
                }
                is JmapChangesResult.Changes -> {
                    applyMailboxDeltaPage(changes, accountId, accountKey, maxObjectsInGet, expectedEpoch)
                    cursorState = changes.newState
                    if (!changes.hasMoreChanges) return true
                }
            }
        }
        return true
    }

    private suspend fun applyMailboxDeltaPage(
        changes: JmapChangesResult.Changes,
        accountId: String,
        accountKey: String,
        maxObjectsInGet: Int,
        expectedEpoch: Long
    ) {
        val dao = folderDao ?: return
        val changedIds = (changes.created + changes.updated).distinct()
        val fetchedMailboxes = changedIds.chunked(maxObjectsInGet).flatMap { chunk ->
            client.getMailboxesByIds(chunk, accountId).mailboxes
        }
        val now = System.currentTimeMillis()
        WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
            runInTransaction {
                if (changes.destroyed.isNotEmpty()) {
                    dao.deleteFoldersByIds(changes.destroyed, accountKey)
                }
                if (fetchedMailboxes.isNotEmpty()) {
                    val existing = dao.getFoldersByAccountSync(accountKey).associateBy { it.id }
                    val entities = fetchedMailboxes.map { mailbox ->
                        val prev = existing[mailbox.id]
                        mailbox.toFolder().toFolderEntity(accountId, accountKey).copy(
                            queryState = prev?.queryState,
                            syncedAt = prev?.syncedAt?.takeIf { it > 0L } ?: now
                        )
                    }
                    dao.insertFolders(entities)
                }
                saveSyncState(accountKey, mailboxState = changes.newState)
            }
        }
    }

    private data class EmailDeltaOutcome(
        val deltaUsed: Boolean,
        val createdOrUpdated: Int = 0,
        val destroyed: Int = 0
    )

    private suspend fun syncEmailChanges(
        accountId: String,
        accountKey: String?,
        sinceState: String?,
        maxObjectsInGet: Int,
        expectedEpoch: Long
    ): EmailDeltaOutcome {
        if (sinceState.isNullOrBlank() || accountKey == null || messageDao == null) {
            fallbackFullEmailSync(accountId, accountKey, maxObjectsInGet, expectedEpoch)
            return EmailDeltaOutcome(deltaUsed = false)
        }

        val maxChanges = maxObjectsInGet.coerceAtMost(DEFAULT_MAX_CHANGES)
        var cursorState: String = sinceState
        var totalCreatedOrUpdated = 0
        var totalDestroyed = 0
        var steps = 0

        while (steps < MAX_DELTA_SYNC_PAGES) {
            steps++
            when (val changes = client.getEmailChanges(cursorState, accountId, maxChanges = maxChanges)) {
                is JmapChangesResult.CannotCalculateChanges -> {
                    fallbackFullEmailSync(accountId, accountKey, maxObjectsInGet, expectedEpoch)
                    return EmailDeltaOutcome(deltaUsed = false)
                }
                is JmapChangesResult.Changes -> {
                    val upsertIds = (changes.created + changes.updated).distinct()
                    val fetchedEmails = fetchEmailsInChunks(upsertIds, accountId, maxObjectsInGet)
                    val now = System.currentTimeMillis()
                    WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
                        runInTransaction {
                            if (changes.destroyed.isNotEmpty()) {
                                messageDao.deleteMessagesByIdsAcrossFolders(changes.destroyed, accountKey)
                            }
                            if (fetchedEmails.isNotEmpty()) {
                                applyFetchedEmails(messageDao, fetchedEmails, accountId, accountKey, now)
                            }
                            saveSyncState(accountKey, emailState = changes.newState)
                        }
                    }
                    totalDestroyed += changes.destroyed.size
                    totalCreatedOrUpdated += upsertIds.size
                    cursorState = changes.newState
                    if (!changes.hasMoreChanges) {
                        return EmailDeltaOutcome(
                            deltaUsed = true,
                            createdOrUpdated = totalCreatedOrUpdated,
                            destroyed = totalDestroyed
                        )
                    }
                }
            }
        }
        return EmailDeltaOutcome(
            deltaUsed = true,
            createdOrUpdated = totalCreatedOrUpdated,
            destroyed = totalDestroyed
        )
    }

    private suspend fun fetchEmailsInChunks(
        ids: List<String>,
        accountId: String,
        maxObjectsInGet: Int
    ): List<com.mobilemail.data.model.JmapEmail> {
        if (ids.isEmpty()) return emptyList()
        val properties = LIST_PROPERTIES + "mailboxIds"
        return ids.chunked(maxObjectsInGet).flatMap { chunk ->
            client.getEmails(
                ids = chunk,
                accountId = accountId,
                properties = properties
            )
        }
    }

    private suspend fun applyFetchedEmails(
        dao: MessageDao,
        emails: List<com.mobilemail.data.model.JmapEmail>,
        accountId: String,
        accountKey: String,
        now: Long
    ) {
        val entities = mutableListOf<MessageEntity>()
        emails.forEach { email ->
            val activeFolders = email.mailboxIds.filterValues { it }.keys.toList()
            if (activeFolders.isEmpty()) {
                dao.deleteMessageById(email.id, accountKey)
            } else {
                dao.deleteMessageOutsideFolders(email.id, activeFolders, accountKey)
                val item = email.toMessageListItem()
                activeFolders.forEach { folderId ->
                    entities += item.toMessageEntity(folderId, accountId, accountKey).copy(syncedAt = now)
                }
            }
        }
        if (entities.isNotEmpty()) {
            dao.upsertListMessages(entities)
        }
    }

    private suspend fun fallbackFullEmailSync(
        accountId: String,
        accountKey: String?,
        maxObjectsInGet: Int,
        expectedEpoch: Long
    ) {
        val key = accountKey ?: return
        val dao = messageDao ?: return
        val folders = loadCachedFolders() ?: return
        val inbox = folders.firstOrNull { it.role == FolderRole.INBOX } ?: return
        val batch = client.queryAndGetEmailsWithState(
            mailboxId = inbox.id,
            accountId = accountId,
            position = 0,
            limit = DEFAULT_SYNC_PAGE_SIZE.coerceAtMost(maxObjectsInGet),
            properties = LIST_PROPERTIES
        )
        val now = System.currentTimeMillis()
        WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
            runInTransaction {
                dao.deleteMessagesByAccount(key)
                folderDao?.resetFolderSyncStates(key)
                if (batch.emails.isNotEmpty()) {
                    val entities = batch.emails.map { email ->
                        email.toMessageListItem()
                            .toMessageEntity(inbox.id, accountId, key)
                            .copy(syncedAt = now)
                    }
                    dao.upsertListMessages(entities)
                }
                folderDao?.updateFolderSyncState(inbox.id, key, batch.queryResult.queryState, now)
                if (batch.emailState != null) {
                    saveSyncState(key, emailState = batch.emailState)
                }
            }
        }
    }

    /** Загружает все ID писем папки напрямую с сервера, без fallback на Room-кэш. */
    suspend fun getServerFolderMessageIds(folderId: String): Result<List<String>> = runCatchingSuspend {
        val session = client.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")
        val ids = linkedSetOf<String>()
        var position = 0
        val limit = 100
        var done = false
        while (!done) {
            val queryResult = client.queryEmails(
                mailboxId = folderId,
                accountId = accountId,
                position = position,
                limit = limit
            )
            if (queryResult.ids.isEmpty()) {
                done = true
            } else {
                val before = ids.size
                queryResult.ids.forEach { ids += it }
                if (ids.size == before) {
                    error("Сервер вернул повторяющиеся письма при загрузке папки")
                }
                val nextPosition = position + queryResult.ids.size
                if (queryResult.ids.size < limit || nextPosition <= position) {
                    done = true
                } else {
                    position = nextPosition
                }
            }
        }
        ids.toList()
    }

    suspend fun getMessagesPage(
        folderId: String,
        position: Int = 0,
        limit: Int = 50,
        @Suppress("UNUSED_PARAMETER") forceRefresh: Boolean = false,
        collapseThreads: Boolean = false
    ): Result<MessagePage> = runCatchingSuspend {
        Log.d("MailRepository", "Загрузка писем для папки: $folderId")
        val cachedMessages = localAccountId?.let {
            messageDao?.getMessagesByFolderPaged(folderId, it, limit, position)
        }
        val folderMetadata = localAccountId?.let { folderDao?.getFolderById(folderId, it) }
        val pendingActions = pendingLocalActions()

        try {
            val session = client.getSession()
            val accountId = session.primaryAccounts?.mail
                ?: session.accounts.keys.firstOrNull()
            if (accountId == null) {
                error("AccountId не найден")
            }

            val fetchStartEpoch = WipeEpoch.current()
            val initialEmailState = localAccountId?.let { syncStateDao?.getSyncState(it)?.emailState }
            val fetched = fetchMessagePage(
                folderId = folderId,
                accountId = accountId,
                position = position,
                limit = limit,
                pendingActions = pendingActions,
                expectedEpoch = fetchStartEpoch,
                expectedEmailState = initialEmailState,
                collapseThreads = collapseThreads
            )
            if (fetched is PageFetchResult.Immediate) {
                return@runCatchingSuspend fetched.page
            }
            val loaded = fetched as PageFetchResult.Loaded
            val serverMessages = applyThreadCounts(
                items = loaded.emails.map { it.toMessageListItem() },
                accountId = accountId,
                collapseThreads = collapseThreads
            )
            val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
            persistEmailsToRoom(
                result = serverMessages,
                folderId = folderId,
                accountId = accountId,
                queryState = loaded.queryResult.queryState,
                queriedIds = loaded.queryResult.ids,
                expectedEpoch = fetchStartEpoch,
                expectedEmailState = initialEmailState
            )
            val result = applyPendingActions(
                serverMessages, folderId, pendingActions, position == 0, movedOnFirstPage
            )

            val hasMore = hasMorePages(position, loaded.queryResult.ids.size, limit, loaded.queryResult.total)
            Log.d("MailRepository", "Обработано писем: ${result.size}")
            MessagePage(
                items = result.map { it.toDomain() },
                nextPosition = (position + loaded.queryResult.ids.size).takeIf { hasMore },
                hasMore = hasMore,
                queryState = loaded.queryResult.queryState,
                fromCache = false
            )
        } catch (e: Exception) {
            Log.e("MailRepository", "Ошибка загрузки писем", e)
            val fallback = cachedFallbackPage(
                folderId = folderId,
                position = position,
                limit = limit,
                cachedMessages = cachedMessages,
                queryState = folderMetadata?.queryState,
                pendingActions = pendingActions,
                collapseThreads = collapseThreads
            )
            if (fallback != null) return@runCatchingSuspend fallback
            throw e
        }
    }.onError { e ->
        Log.e("MailRepository", "Ошибка загрузки писем (onError)", e)
    }

    private sealed class PageFetchResult {
        data class Immediate(val page: MessagePage) : PageFetchResult()
        data class Loaded(
            val queryResult: com.mobilemail.data.model.EmailQueryResult,
            val emails: List<com.mobilemail.data.model.JmapEmail>,
            val emailState: String?
        ) : PageFetchResult()
    }

    private suspend fun fetchMessagePage(
        folderId: String,
        accountId: String,
        position: Int,
        limit: Int,
        pendingActions: PendingLocalActions,
        expectedEpoch: Long,
        expectedEmailState: String?,
        collapseThreads: Boolean
    ): PageFetchResult {
        val batch = client.queryAndGetEmailsWithState(
            mailboxId = folderId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = null,
            searchText = null,
            properties = LIST_PROPERTIES,
            collapseThreads = collapseThreads
        )
        return if (batch.queryResult.ids.isEmpty()) {
            PageFetchResult.Immediate(
                emptyPageWithPendingMoves(
                    folderId = folderId,
                    position = position,
                    queryState = batch.queryResult.queryState,
                    pendingActions = pendingActions,
                    expectedEpoch = expectedEpoch,
                    expectedEmailState = expectedEmailState
                )
            )
        } else {
            PageFetchResult.Loaded(batch.queryResult, batch.emails, batch.emailState)
        }
    }

    private suspend fun emptyPageWithPendingMoves(
        folderId: String,
        position: Int,
        queryState: String?,
        pendingActions: PendingLocalActions,
        expectedEpoch: Long,
        expectedEmailState: String?
    ): MessagePage {
        val emptyPage = handleEmptyPage(folderId, position, queryState, expectedEpoch, expectedEmailState)
        val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
        val movedItems = applyPendingActions(
            emptyList(), folderId, pendingActions, position == 0, movedOnFirstPage
        ).map { it.toDomain() }
        return emptyPage.copy(items = movedItems)
    }

    /**
     * Обрабатывает успешный ответ Email/query с пустым списком идентификаторов.
     *
     * Пустая первая страница означает, что папка пуста: сохранённые письма этой
     * папки удаляются как устаревшие. Пустая следующая страница только завершает
     * пагинацию и не трогает уже загруженные страницы.
     */
    private suspend fun handleEmptyPage(
        folderId: String,
        position: Int,
        queryState: String?,
        expectedEpoch: Long,
        expectedEmailState: String?
    ): MessagePage {
        Log.d("MailRepository", "Список писем пуст: folderId=$folderId, position=$position")
        if (position == 0) {
            try {
                val accountKey = localAccountId
                if (accountKey != null) {
                    val clearBlock: suspend () -> Unit = {
                        val currentEmailState = syncStateDao?.getSyncState(accountKey)?.emailState
                        if (syncStateDao != null && currentEmailState != expectedEmailState) {
                            Log.d("MailRepository", "Пропускаем очистку пустой папки после параллельной дельты")
                        } else {
                            WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
                                runInTransaction {
                                    messageDao?.deleteMessagesByFolder(folderId, accountKey)
                                    folderDao?.updateFolderSyncState(
                                        folderId,
                                        accountKey,
                                        queryState,
                                        System.currentTimeMillis()
                                    )
                                }
                            }
                            Log.d("MailRepository", "Кэш папки очищен: folderId=$folderId")
                        }
                    }
                    val mutex = syncMutexFor(accountKey)
                    if (mutex != null) mutex.withLock { clearBlock() } else clearBlock()
                }
            } catch (e: Exception) {
                Log.e("MailRepository", "Ошибка очистки кэша папки", e)
            }
        }
        return MessagePage(emptyList(), null, false, queryState)
    }

    private fun hasMorePages(
        position: Int,
        pageSize: Int,
        limit: Int,
        total: Int?
    ): Boolean = if (total != null) {
        position + pageSize < total
    } else {
        pageSize >= limit
    }

    private suspend fun applyThreadCounts(
        items: List<MessageListItem>,
        accountId: String,
        collapseThreads: Boolean
    ): List<MessageListItem> {
        if (!collapseThreads) return items
        val threadIds = items.map { it.threadId }.filter { it.isNotBlank() }.distinct()
        if (threadIds.isEmpty()) return items
        val counts = try {
            client.getThreads(threadIds, accountId).associate { it.id to it.emailIds.size }
        } catch (e: Exception) {
            Log.e("MailRepository", "Не удалось получить размеры тредов", e)
            emptyMap()
        }
        if (counts.isEmpty()) return items
        return items.map { item ->
            val count = counts[item.threadId]?.takeIf { it > 0 } ?: 1
            item.copy(threadCount = count)
        }
    }

    private suspend fun cachedFallbackPage(
        folderId: String,
        position: Int,
        limit: Int,
        cachedMessages: List<MessageEntity>?,
        queryState: String?,
        pendingActions: PendingLocalActions,
        collapseThreads: Boolean
    ): MessagePage? {
        val cached = cachedMessages ?: return null
        val items = cached.map { it.toMessageListItem() }
        val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
        val effective = applyPendingActions(
            items, folderId, pendingActions, position == 0, movedOnFirstPage
        )
        if (cached.isEmpty() && effective.isEmpty()) return null
        val displayed = if (collapseThreads) collapseCachedThreads(folderId, effective) else effective
        Log.d("MailRepository", "Возвращаем кэшированные письма из-за ошибки сети")
        return MessagePage(
            items = displayed.map { it.toDomain() },
            nextPosition = (position + cached.size).takeIf { cached.size >= limit },
            hasMore = cached.size >= limit,
            queryState = queryState,
            fromCache = true
        )
    }

    private suspend fun collapseCachedThreads(
        folderId: String,
        items: List<MessageListItem>
    ): List<MessageListItem> {
        val account = localAccountId ?: return items
        val cachedThreadRows = messageDao
            ?.getMessagesByFolderPaged(folderId, account, CACHE_THREAD_SCAN_LIMIT, 0)
            .orEmpty()
        val counts = cachedThreadRows.groupingBy { it.threadId }.eachCount()
        return items.distinctBy { it.threadId }.map { item ->
            item.copy(threadCount = maxOf(item.threadCount, counts[item.threadId] ?: 1))
        }
    }

    /**
     * Загружает все сообщения треда через JMAP `Thread/get` + `Email/get`
     * в хронологическом порядке.
     */
    suspend fun getThreadMessages(threadId: String): Result<List<DomainMessageDetail>> = runCatchingSuspend {
        if (threadId.isBlank()) error("Пустой threadId")
        val accountId = resolveAccountId()
        val thread = client.getThread(threadId, accountId) ?: error("Тред не найден")
        if (thread.emailIds.isEmpty()) return@runCatchingSuspend emptyList()
        val maxObjects = client.getSession().coreLimits?.maxObjectsInGet?.takeIf { it > 0 }
            ?: DEFAULT_MAX_OBJECTS_IN_GET
        val emails = thread.emailIds.chunked(maxObjects).flatMap { chunk ->
            client.getEmails(ids = chunk, accountId = accountId, properties = DETAIL_PROPERTIES)
        }
        val pendingActions = pendingLocalActions()
        val details = emails
            .map { it.toMessageDetail() }
            .map { detail -> detail.applyPendingFlags(pendingActions) }
            .sortedBy { it.date.time }
        details.forEach { cacheMessage(it) }
        details.map { it.toDomain() }
    }.onError { e ->
        Log.e("MailRepository", "Ошибка загрузки треда threadId=$threadId", e)
    }

    private suspend fun pendingMovedIdsForFirstPage(
        folderId: String,
        pendingActions: PendingLocalActions
    ): Set<String> {
        val account = localAccountId ?: return emptySet()
        return pendingActions.movedInto(folderId).mapNotNull { move ->
            if (messageDao?.getMessageInFolder(move.messageId, folderId, account) != null) {
                return@mapNotNull null
            }
            if (messageDao?.getMessageById(move.messageId, account) == null) {
                return@mapNotNull null
            }
            move.messageId
        }.toSet()
    }

    private suspend fun applyPendingActions(
        items: List<MessageListItem>,
        folderId: String,
        pendingActions: PendingLocalActions,
        includeMoved: Boolean,
        movedOnFirstPageIds: Set<String>
    ): List<MessageListItem> {
        val result = items.mapNotNull { pendingActions.applyTo(it, folderId) }.distinctBy { it.id }
        if (!includeMoved) {
            return result.filterNot { it.id in movedOnFirstPageIds }
        }
        val mutableResult = result.toMutableList()
        val account = localAccountId ?: return mutableResult
        val presentIds = mutableResult.mapTo(mutableSetOf()) { it.id }
        var added = false
        pendingActions.movedInto(folderId)
            .filter { it.messageId in movedOnFirstPageIds }
            .forEach { move ->
                if (move.messageId in presentIds) return@forEach
                val cached = messageDao?.getMessageById(move.messageId, account) ?: return@forEach
                presentIds += cached.id
                mutableResult += pendingActions.applyFlags(cached.toMessageListItem())
                added = true
            }
        if (added) {
            mutableResult.sortByDescending { it.date }
        }
        return mutableResult
    }

    private suspend fun pendingLocalActions(): PendingLocalActions =
        try {
            val account = localAccountId
            val operations = pendingOperationDao?.getAll().orEmpty().filter {
                LocalAccountIdentity.of(it.server, it.email) == account
            }
            PendingLocalActionsQueue.from(operations)
        } catch (e: Exception) {
            Log.e("MailRepository", "Не удалось прочитать ожидающие операции очереди", e)
            PendingLocalActions()
        }

    private suspend fun persistEmailsToRoom(
        result: List<MessageListItem>,
        folderId: String,
        accountId: String,
        queryState: String?,
        queriedIds: List<String>,
        expectedEpoch: Long,
        expectedEmailState: String?
    ) {
        val accountKey = localAccountId ?: return
        val dao = messageDao ?: return
        try {
            if (!WipeEpoch.isCurrent(expectedEpoch)) return
            val skipMembershipCheck = syncStateDao != null
            val staleIds = if (skipMembershipCheck) {
                emptyList()
            } else {
                findStaleMessageIds(dao, folderId, accountId, accountKey, queriedIds)
            }
            val writeBlock: suspend () -> Unit = {
                val currentEmailState = syncStateDao?.getSyncState(accountKey)?.emailState
                if (syncStateDao != null && currentEmailState != expectedEmailState) {
                    Log.d("MailRepository", "Пропускаем запись устаревшей страницы после параллельной дельты")
                } else {
                    WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
                        runInTransaction {
                            val now = System.currentTimeMillis()
                            val messagesToSave = result.map { messageListItem ->
                                // The cache mirrors the server. Local intents are applied when reading,
                                // so a stale row must never win over a fresh server response.
                                messageListItem.toMessageEntity(folderId, accountId, accountKey).copy(syncedAt = now)
                            }
                            dao.upsertListMessages(messagesToSave)
                            if (staleIds.isNotEmpty()) {
                                dao.deleteMessagesByIds(staleIds, folderId, accountKey)
                            }
                            trimFolderCache(folderId, accountKey)
                            folderDao?.updateFolderSyncState(folderId, accountKey, queryState, now)
                            Log.d("MailRepository", "Письма сохранены в кэш: ${result.size}")
                        }
                    }
                }
            }
            val mutex = syncMutexFor(accountKey)
            if (mutex != null) mutex.withLock { writeBlock() } else writeBlock()
        } catch (e: Exception) {
            Log.e("MailRepository", "Ошибка сохранения писем в кэш", e)
        }
    }

    /**
     * Deletes cached rows of the folder that no longer belong to it on the server.
     *
     * Query ids are already authoritative for the loaded page; other cached ids are checked
     * in batch by requesting their mailboxIds. Rows of later pages that are still in the folder
     * stay cached, while messages deleted or moved away anywhere in the cached range are removed.
     */
    private suspend fun findStaleMessageIds(
        dao: MessageDao,
        folderId: String,
        accountId: String,
        localAccountId: String,
        queriedIds: List<String>
    ): List<String> {
        val cachedIds = dao.getMessageIdsByFolder(folderId, localAccountId)
        if (cachedIds.isEmpty()) return emptyList()
        val knownIds = queriedIds.toSet()
        val candidates = cachedIds.filterNot { it in knownIds }
        if (candidates.isEmpty()) return emptyList()
        val stillInFolder = try {
            filterIdsStillInFolder(accountId, folderId, candidates)
        } catch (e: Exception) {
            Log.e("MailRepository", "Не удалось проверить принадлежность писем папке", e)
            return emptyList()
        }
        return candidates.filterNot { it in stillInFolder }
    }

    private suspend fun filterIdsStillInFolder(
        accountId: String,
        folderId: String,
        candidateIds: List<String>
    ): Set<String> {
        val stillInFolder = mutableSetOf<String>()
        candidateIds.chunked(MEMBERSHIP_CHECK_CHUNK_SIZE).forEach { chunk ->
            val emails = client.getEmails(
                ids = chunk,
                accountId = accountId,
                properties = listOf("id", "mailboxIds")
            )
            emails.forEach { email ->
                if (email.mailboxIds[folderId] == true) {
                    stillInFolder += email.id
                }
            }
        }
        return stillInFolder
    }

    private suspend fun persistMessageDetailIfFresh(
        detail: MessageDetail,
        accountId: String,
        expectedEpoch: Long,
        expectedEmailState: String?
    ) {
        val account = localAccountId
        val writeBlock: suspend () -> Unit = {
            val currentEmailState = account?.let { syncStateDao?.getSyncState(it)?.emailState }
            if (account != null && syncStateDao != null && currentEmailState != expectedEmailState) {
                Log.d("MailRepository", "Пропускаем запись тела письма после параллельной дельты")
            } else {
                WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
                    cacheMessage(detail)
                    if (account != null) {
                        try {
                            messageDao?.storeMessageDetail(detail, accountId, account)
                        } catch (e: Exception) {
                            Log.e("MailRepository", "Ошибка сохранения содержимого письма", e)
                        }
                    }
                }
            }
        }
        val mutex = syncMutexFor(account)
        if (mutex != null) mutex.withLock { writeBlock() } else writeBlock()
    }

    private fun cachedMessage(messageId: String): MessageDetail? =
        synchronized(messageCache) { messageCache[messageId] }

    private fun cacheMessage(message: MessageDetail) {
        synchronized(messageCache) { messageCache[message.id] = message }
    }

    private suspend fun getMessageData(messageId: String): Result<MessageDetail> {
        val startEpoch = WipeEpoch.current()
        val initialEmailState = localAccountId?.let { syncStateDao?.getSyncState(it)?.emailState }
        val pendingActions = pendingLocalActions()
        val fetched = runCatchingSuspend {
            Log.d("MailRepository", "Загрузка письма: messageId=$messageId")
            val accountId = resolveAccountId()
            val email = fetchSingleEmail(messageId, accountId)
            buildMessageDetail(email, null).also { detail ->
                persistMessageDetailIfFresh(detail, accountId, startEpoch, initialEmailState)
            }
        }.onError { e ->
            Log.e("MailRepository", "Ошибка загрузки письма messageId=$messageId", e)
        }

        return fetched.fold(
            onSuccess = { Result.Success(it.applyPendingFlags(pendingActions)) },
            onError = { error ->
                // Offline fallback: only a previously saved full detail is valid, a list row is not.
                val cachedMessage = cachedMessage(messageId)
                    ?: localAccountId?.let { account ->
                        messageDao?.getMessageById(messageId, account)
                            ?.takeIf { it.contentLoaded }
                            ?.toMessageDetail()
                    }
                cachedMessage?.let {
                    if (messageId in pendingActions.deletedMessageIds) {
                        Result.Error(error)
                    } else {
                        Result.Success(it.applyPendingFlags(pendingActions))
                    }
                } ?: Result.Error(
                    if (error is IOException) MessageContentUnavailableOfflineException(error) else error
                )
            }
        )
    }

    private fun MessageDetail.applyPendingFlags(pendingActions: PendingLocalActions): MessageDetail {
        val unread = pendingActions.readStatusOverrides[id] ?: flags.unread
        val starred = pendingActions.starredOverrides[id] ?: flags.starred
        return if (unread == flags.unread && starred == flags.starred) {
            this
        } else {
            copy(flags = flags.copy(unread = unread, starred = starred))
        }
    }

    private suspend fun resolveAccountId(): String {
        val session = client.getSession()
        val accountId = session.primaryAccounts?.mail ?: session.accounts.keys.firstOrNull()
        Log.d("MailRepository", "AccountId для загрузки письма: $accountId")
        return accountId ?: error("AccountId не найден")
    }

    private suspend fun fetchSingleEmail(messageId: String, accountId: String): com.mobilemail.data.model.JmapEmail {
        Log.d("MailRepository", "Запрос Email/get для messageId: $messageId")
        val emails = client.getEmails(
            ids = listOf(messageId),
            accountId = accountId,
            properties = DETAIL_PROPERTIES
        )
        Log.d("MailRepository", "Получено писем в ответе: ${emails.size}")
        if (emails.isEmpty()) error("Письмо не найдено в ответе")
        return emails[0]
    }

    private fun buildMessageDetail(
        email: com.mobilemail.data.model.JmapEmail,
        pendingUnread: Boolean?
    ): MessageDetail {
        val from = email.from?.firstOrNull()?.email
        Log.d("MailRepository", "Парсинг письма: from=$from, to=${email.to?.size ?: 0}, cc=${email.cc?.size ?: 0}")
        if (pendingUnread != null) {
            Log.d("MailRepository", "Переопределяем прочитанность ожидающим локальным действием: $pendingUnread")
        } else {
            Log.d("MailRepository", "Используем статус прочитанности с сервера")
        }
        val detail = email.toMessageDetail()
        return if (pendingUnread != null) {
            detail.copy(flags = detail.flags.copy(unread = pendingUnread))
        } else {
            detail
        }
    }

    /**
     * Writes a read status that the server already accepted, or that must be restored after
     * a rejected local action, into the caches.
     */
    override suspend fun updateMessageReadStatus(messageId: String, isUnread: Boolean) {
        Log.d("MailRepository", "Обновление статуса прочитанности в кэше: messageId=$messageId, isUnread=$isUnread")

        cachedMessage(messageId)?.let { message ->
            cacheMessage(
                message.copy(flags = message.flags.copy(unread = isUnread))
            )
            Log.d("MailRepository", "Статус обновлен в памяти кэше")
        }

        localAccountId?.let { accountKey ->
            try {
                messageDao?.updateReadStatus(messageId, accountKey, isUnread)
                Log.d("MailRepository", "Статус обновлен в Room")
            } catch (e: Exception) {
                Log.e("MailRepository", "Ошибка обновления статуса в Room", e)
            }
        }
    }

    /**
     * Whether an unfinished local read-status operation currently overrides the server value.
     */
    suspend fun hasPendingReadStatusChange(messageId: String): Boolean =
        pendingLocalActions().readStatusOverrides.containsKey(messageId)

    private suspend fun trimFolderCache(folderId: String, localAccountId: String, maxMessages: Int = 200) {
        val dao = messageDao ?: return
        val totalCount = dao.getMessageCountByFolder(folderId, localAccountId)
        if (totalCount <= maxMessages) return
        val messagesToKeep = dao.getMessageIdsByFolderPaged(folderId, localAccountId, maxMessages, 0).toSet()
        val staleIds = dao.getMessageIdsByFolder(folderId, localAccountId).filterNot { it in messagesToKeep }
        if (staleIds.isNotEmpty()) {
            dao.deleteMessagesByIds(staleIds, folderId, localAccountId)
        }
    }

    suspend fun createFolder(
        name: String,
        parentId: String? = null
    ): Result<List<DomainFolder>> = runCatchingSuspend {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Название папки не может быть пустым" }
        val mutex = syncMutexFor(localAccountId)
        val block: suspend () -> List<DomainFolder> = { createFolderOnServer(trimmed, parentId) }
        if (mutex != null) mutex.withLock { block() } else block()
    }

    private suspend fun createFolderOnServer(
        name: String,
        parentId: String?
    ): List<DomainFolder> {
        val accountId = resolveAccountId()
        val createdId = client.createMailbox(name, parentId, accountId)
        val accountKey = localAccountId
        val dao = folderDao
        if (accountKey != null && dao != null) {
            dao.insertFolder(
                FolderEntity(
                    localAccountId = accountKey,
                    id = createdId,
                    accountId = accountId,
                    name = name,
                    role = FolderRole.CUSTOM,
                    unreadCount = 0,
                    queryState = null,
                    syncedAt = System.currentTimeMillis(),
                    parentId = parentId
                )
            )
        }
        return currentFolders(
            fallback = Folder(id = createdId, name = name, role = FolderRole.CUSTOM, parentId = parentId)
        )
    }

    suspend fun renameFolder(
        folder: DomainFolder,
        newName: String
    ): Result<List<DomainFolder>> = runCatchingSuspend {
        require(folder.role == DomainFolderRole.CUSTOM) { "Системную папку нельзя переименовать" }
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "Название папки не может быть пустым" }
        val mutex = syncMutexFor(localAccountId)
        val block: suspend () -> List<DomainFolder> = { renameFolderOnServer(folder, trimmed) }
        if (mutex != null) mutex.withLock { block() } else block()
    }

    private suspend fun renameFolderOnServer(
        folder: DomainFolder,
        name: String
    ): List<DomainFolder> {
        val accountId = resolveAccountId()
        client.updateMailbox(folder.id, name, accountId)
        val accountKey = localAccountId
        val dao = folderDao
        if (accountKey != null && dao != null) {
            val existing = dao.getFolderById(folder.id, accountKey)
            val updated = existing?.copy(name = name) ?: FolderEntity(
                localAccountId = accountKey,
                id = folder.id,
                accountId = accountId,
                name = name,
                role = FolderRole.CUSTOM,
                unreadCount = folder.unreadCount,
                queryState = null,
                syncedAt = System.currentTimeMillis(),
                parentId = folder.parentId
            )
            dao.insertFolder(updated)
        }
        return currentFolders(
            fallback = Folder(
                id = folder.id,
                name = name,
                role = FolderRole.CUSTOM,
                unreadCount = folder.unreadCount,
                parentId = folder.parentId
            )
        )
    }

    suspend fun deleteFolder(folder: DomainFolder): Result<List<DomainFolder>> = runCatchingSuspend {
        require(folder.role == DomainFolderRole.CUSTOM) { "Системную папку нельзя удалить" }
        val mutex = syncMutexFor(localAccountId)
        val block: suspend () -> List<DomainFolder> = { deleteFolderOnServer(folder) }
        if (mutex != null) mutex.withLock { block() } else block()
    }

    private suspend fun deleteFolderOnServer(folder: DomainFolder): List<DomainFolder> {
        val accountId = resolveAccountId()
        client.deleteMailbox(folder.id, accountId)
        val accountKey = localAccountId
        val dao = folderDao
        if (accountKey != null && dao != null) {
            dao.deleteFoldersByIds(listOf(folder.id), accountKey)
        }
        return currentFolders()
    }

    private suspend fun currentFolders(fallback: Folder? = null): List<DomainFolder> {
        val cached = loadCachedFolders()
        return (cached ?: listOfNotNull(fallback)).map { it.toDomain() }
    }

    // IMailRepository

    override suspend fun getAccount(): Result<DomainAccount> = runCatchingSuspend {
        Log.d("MailRepository", "Получение аккаунта...")
        val session = client.getSession()
        Log.d("MailRepository", "Сессия получена, аккаунтов: ${session.accounts.size}")
        val accountId = session.primaryAccounts?.mail ?: session.accounts.keys.firstOrNull()
        Log.d("MailRepository", "Выбранный accountId: $accountId")
        accountId?.let { id ->
            val account = session.accounts[id]
            account?.let {
                Log.d("MailRepository", "Аккаунт найден: ${it.id}, имя: ${it.name}")
                it.toDomainAccount(id, sessionUsername = session.username)
            } ?: error("AccountId не найден в сессии")
        } ?: error("AccountId не найден в сессии")
    }.onError { e ->
        Log.e("MailRepository", "Ошибка получения аккаунта", e)
    }

    override suspend fun getFolders(): Result<List<DomainFolder>> =
        getFoldersData().map { list -> list.map { it.toDomain() } }

    override suspend fun getMessages(folderId: String, position: Int, limit: Int): Result<List<DomainMessageListItem>> =
        getMessagesPage(folderId, position, limit).map { it.items }

    override suspend fun getMessage(messageId: String): Result<DomainMessageDetail> =
        getMessageData(messageId).map { it.toDomain() }

    private companion object {
        const val DEFAULT_BODY_CACHE_SIZE = 16
        const val MEMBERSHIP_CHECK_CHUNK_SIZE = 500
        const val MAX_DELTA_SYNC_PAGES = 10
        const val DEFAULT_SYNC_PAGE_SIZE = 50
        const val DEFAULT_MAX_OBJECTS_IN_GET = 100
        const val DEFAULT_MAX_CHANGES = 100
        const val CACHE_THREAD_SCAN_LIMIT = 200
        val LIST_PROPERTIES = listOf(
            "id", "threadId", "from", "subject", "receivedAt",
            "preview", "hasAttachment", "size", "keywords", "attachments"
        )
        val DETAIL_PROPERTIES = listOf(
            "id", "threadId", "mailboxIds", "from", "to", "cc", "bcc",
            "subject", "receivedAt", "bodyStructure",
            "bodyValues", "textBody", "htmlBody",
            "keywords", "size", "hasAttachment",
            "messageId", "inReplyTo", "references", "attachments",
            "header:List-Unsubscribe:asText",
            "header:List-Unsubscribe-Post:asText",
            "header:Authentication-Results:asText",
            "header:Received-SPF:asText",
            "header:DKIM-Signature:asText",
            "header:Return-Path:asText",
            "header:Reply-To:asText",
            "header:List-Id:asText"
        )
        private val syncMutexes = ConcurrentHashMap<String, Mutex>()

        private fun syncMutexFor(localAccountId: String?): Mutex? =
            localAccountId?.let { syncMutexes.getOrPut(it) { Mutex() } }
    }
}

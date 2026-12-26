package com.mobilemail.data.repository

import android.util.Log
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.dao.FolderDao
import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.security.WipeEpoch
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Folder
import com.mobilemail.data.model.MessageDetail
import com.mobilemail.data.model.MessageListItem
import com.mobilemail.data.sync.PendingLocalActions
import com.mobilemail.data.sync.PendingLocalActionsQueue
import com.mobilemail.domain.model.Account as DomainAccount
import com.mobilemail.data.repository.Mappers.toDomainAccount
import com.mobilemail.data.repository.Mappers.toFolder
import com.mobilemail.data.repository.Mappers.toMessageDetail
import com.mobilemail.data.repository.Mappers.toMessageEntity
import com.mobilemail.data.repository.Mappers.toMessageListItem
import java.io.IOException
import com.mobilemail.data.repository.Mappers.toMessageListItem as entityToMessageListItem
import com.mobilemail.data.repository.AttachmentParser.parseAttachments
import com.mobilemail.domain.model.toDomain
import com.mobilemail.domain.repository.IMailRepository
import com.mobilemail.domain.model.Folder as DomainFolder
import com.mobilemail.domain.model.MessageDetail as DomainMessageDetail
import com.mobilemail.domain.model.MessageListItem as DomainMessageListItem

data class MessagePage(
    val items: List<DomainMessageListItem>,
    val nextPosition: Int?,
    val hasMore: Boolean,
    val queryState: String? = null,
    val fromCache: Boolean = false
)

class MailRepository(
    private val jmapClient: JmapApi,
    private val messageDao: MessageDao? = null,
    private val folderDao: FolderDao? = null,
    private val pendingOperationDao: PendingOperationDao? = null,
    bodyCacheSize: Int = DEFAULT_BODY_CACHE_SIZE,
    private val localAccountId: String? = null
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
    private val cacheTtlMillis = 2 * 60 * 1000L


    private suspend fun getFoldersData(): Result<List<Folder>> = runCatchingSuspend {
        Log.d("MailRepository", "Начало загрузки папок")
        val session = client.getSession()
        Log.d("MailRepository", "Сессия получена для getFolders")
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()

        if (accountId == null) {
            Log.e("MailRepository", "AccountId не найден в сессии")
            error("AccountId не найден")
        }

        Log.d("MailRepository", "Запрос папок для accountId: $accountId")
        val mailboxes = client.getMailboxes(accountId)
        Log.d("MailRepository", "Получено папок: ${mailboxes.size}")

        mailboxes.map { it.toFolder() }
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
        forceRefresh: Boolean = false
    ): Result<MessagePage> = runCatchingSuspend {
        Log.d("MailRepository", "Загрузка писем для папки: $folderId")
        val cachedMessages = localAccountId?.let {
            messageDao?.getMessagesByFolderPaged(folderId, it, limit, position)
        }
        val folderMetadata = localAccountId?.let { folderDao?.getFolderById(folderId, it) }
        val latestCachedSync = localAccountId?.let {
            messageDao?.getLatestSyncedAtByFolder(folderId, it)
        }
        val isCacheFresh = latestCachedSync != null && (System.currentTimeMillis() - latestCachedSync) <= cacheTtlMillis
        val pendingActions = pendingLocalActions()

        try {
            val session = client.getSession()
            val accountId = session.primaryAccounts?.mail
                ?: session.accounts.keys.firstOrNull()
            if (accountId == null) {
                error("AccountId не найден")
            }

            val queryResult = fetchEmailQuery(folderId, accountId, position, limit)

            if (queryResult.ids.isEmpty()) {
                val emptyPage = handleEmptyPage(folderId, position, queryResult.queryState)
                val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
                val movedItems = applyPendingActions(
                    emptyList(), folderId, pendingActions, position == 0, movedOnFirstPage
                ).map { it.toDomain() }
                return@runCatchingSuspend emptyPage.copy(items = movedItems)
            }

            val cachedQueryState = folderMetadata?.queryState
            if (shouldReturnCache(forceRefresh, position, cachedMessages, cachedQueryState, queryResult.queryState, isCacheFresh)) {
                return@runCatchingSuspend buildCachedPage(
                    folderId = folderId,
                    position = position,
                    limit = limit,
                    cachedMessages = cachedMessages!!,
                    queryState = queryResult.queryState,
                    pendingActions = pendingActions,
                    serverPageSize = queryResult.ids.size
                )
            }

            val fetchStartEpoch = WipeEpoch.current()
            val emails = fetchEmailDetails(folderId, accountId, queryResult.ids)
            val serverMessages = emails.map { it.toMessageListItem(::parseAttachments) }
            val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
            persistEmailsToRoom(
                result = serverMessages,
                folderId = folderId,
                accountId = accountId,
                queryState = queryResult.queryState,
                queriedIds = queryResult.ids,
                expectedEpoch = fetchStartEpoch
            )
            val result = applyPendingActions(
                serverMessages, folderId, pendingActions, position == 0, movedOnFirstPage
            )

            val hasMore = queryResult.ids.size >= limit
            Log.d("MailRepository", "Обработано писем: ${result.size}")
            MessagePage(
                items = result.map { it.toDomain() },
                nextPosition = (position + queryResult.ids.size).takeIf { hasMore },
                hasMore = hasMore,
                queryState = queryResult.queryState,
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
                pendingActions = pendingActions
            )
            if (fallback != null) return@runCatchingSuspend fallback
            throw e
        }
    }.onError { e ->
        Log.e("MailRepository", "Ошибка загрузки писем (onError)", e)
    }

    private suspend fun fetchEmailQuery(
        folderId: String,
        accountId: String,
        position: Int,
        limit: Int
    ) = run {
        Log.d("MailRepository", "Запрос писем для accountId: $accountId, mailboxId: $folderId, position: $position, limit: $limit")
        client.queryEmails(
            mailboxId = folderId,
            accountId = accountId,
            position = position,
            limit = limit
        )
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
        queryState: String?
    ): MessagePage {
        Log.d("MailRepository", "Список писем пуст: folderId=$folderId, position=$position")
        if (position == 0) {
            try {
                localAccountId?.let { messageDao?.deleteMessagesByFolder(folderId, it) }
                Log.d("MailRepository", "Кэш папки очищен: folderId=$folderId")
            } catch (e: Exception) {
                Log.e("MailRepository", "Ошибка очистки кэша папки", e)
            }
        }
        return MessagePage(emptyList(), null, false, queryState)
    }

    private fun shouldReturnCache(
        forceRefresh: Boolean,
        position: Int,
        cachedMessages: List<com.mobilemail.data.local.entity.MessageEntity>?,
        cachedQueryState: String?,
        serverQueryState: String?,
        isCacheFresh: Boolean
    ): Boolean {
        val cacheIsValid = !forceRefresh && position == 0 && cachedMessages != null && cachedMessages.isNotEmpty()
        val queryStateMatches = cachedQueryState == serverQueryState
        return cacheIsValid && queryStateMatches && isCacheFresh
    }

    private suspend fun fetchEmailDetails(@Suppress("UNUSED_PARAMETER") folderId: String, accountId: String, ids: List<String>) = run {
        Log.d("MailRepository", "Загрузка полей списка для писем")
        client.getEmails(
            ids = ids,
            accountId = accountId,
            properties = listOf(
                "id", "threadId", "from", "subject", "receivedAt",
                "preview", "hasAttachment", "size", "keywords"
            )
        ).also { Log.d("MailRepository", "Получено писем для обработки: ${it.size}") }
    }

    private suspend fun buildCachedPage(
        folderId: String,
        position: Int,
        limit: Int,
        cachedMessages: List<MessageEntity>,
        queryState: String?,
        pendingActions: PendingLocalActions,
        serverPageSize: Int
    ): MessagePage {
        val items = cachedMessages.map { it.toMessageListItem() }
        val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
        val effective = applyPendingActions(
            items, folderId, pendingActions, position == 0, movedOnFirstPage
        )
        val hasMore = serverPageSize >= limit
        return MessagePage(
            items = effective.map { it.toDomain() },
            nextPosition = cachedMessages.size.takeIf { hasMore },
            hasMore = hasMore,
            queryState = queryState,
            fromCache = true
        )
    }

    private suspend fun cachedFallbackPage(
        folderId: String,
        position: Int,
        limit: Int,
        cachedMessages: List<MessageEntity>?,
        queryState: String?,
        pendingActions: PendingLocalActions
    ): MessagePage? {
        val cached = cachedMessages ?: return null
        val items = cached.map { it.toMessageListItem() }
        val movedOnFirstPage = pendingMovedIdsForFirstPage(folderId, pendingActions)
        val effective = applyPendingActions(
            items, folderId, pendingActions, position == 0, movedOnFirstPage
        )
        if (cached.isEmpty() && effective.isEmpty()) return null
        Log.d("MailRepository", "Возвращаем кэшированные письма из-за ошибки сети")
        return MessagePage(
            items = effective.map { it.toDomain() },
            nextPosition = (position + cached.size).takeIf { cached.size >= limit },
            hasMore = cached.size >= limit,
            queryState = queryState,
            fromCache = true
        )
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
        expectedEpoch: Long
    ) {
        val accountKey = localAccountId ?: return
        messageDao?.let { dao ->
            try {
                if (!WipeEpoch.isCurrent(expectedEpoch)) return
                val staleIds = findStaleMessageIds(dao, folderId, accountId, accountKey, queriedIds)
                WipeEpoch.withSuspendWriteGuard(expectedEpoch) {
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
            } catch (e: Exception) {
                Log.e("MailRepository", "Ошибка сохранения писем в кэш", e)
            }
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

    private fun cachedMessage(messageId: String): MessageDetail? =
        synchronized(messageCache) { messageCache[messageId] }

    private fun cacheMessage(message: MessageDetail) {
        synchronized(messageCache) { messageCache[message.id] = message }
    }

    private suspend fun getMessageData(messageId: String): Result<MessageDetail> {
        val pendingActions = pendingLocalActions()
        val fetched = runCatchingSuspend {
            Log.d("MailRepository", "Загрузка письма: messageId=$messageId")
            val accountId = resolveAccountId()
            val email = fetchSingleEmail(messageId, accountId)
            buildMessageDetail(email, null).also { detail ->
                cacheMessage(detail)
                val account = localAccountId
                if (account != null) {
                    try {
                        messageDao?.storeMessageDetail(detail, accountId, account)
                    } catch (e: Exception) {
                        Log.e("MailRepository", "Ошибка сохранения содержимого письма", e)
                    }
                }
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
            properties = listOf(
                "id", "threadId", "mailboxIds", "from", "to", "cc", "bcc",
                "subject", "receivedAt", "bodyStructure",
                "bodyValues", "textBody", "htmlBody",
                "keywords", "size", "hasAttachment",
                "messageId", "inReplyTo", "references"
            )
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
        return email.toMessageDetail(::parseAttachments, pendingUnread)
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
    }
}

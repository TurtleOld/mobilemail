package com.mobilemail.data.repository

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.MessageFlags
import com.mobilemail.data.model.MessageListItem
import com.mobilemail.data.repository.Mappers.toMessageListItem
import com.mobilemail.data.sync.PendingLocalActions
import com.mobilemail.data.sync.PendingLocalActionsQueue
import com.mobilemail.domain.model.toDomain
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.domain.repository.ISearchRepository
import com.mobilemail.domain.repository.SearchQuery
import java.time.Instant
import java.util.Date
import com.mobilemail.domain.model.MessageListItem as DomainMessageListItem

private const val MOVED_SEARCH_CHUNK_SIZE = 500

data class SearchPage(
    val items: List<DomainMessageListItem>,
    val nextPosition: Int?,
    val hasMore: Boolean
)

class SearchRepository(
    private val jmapClient: JmapApi,
    private val messageDao: MessageDao? = null,
    private val cachedLocalAccountId: String? = null,
    private val pendingOperationDao: PendingOperationDao? = null
) : ISearchRepository {

    suspend fun searchMessagesPage(
        searchQuery: SearchQuery,
        position: Int = 0,
        limit: Int = 50
    ): Result<SearchPage> {
        val remoteResult = searchRemoteMessagesPage(searchQuery, position, limit)
        if (remoteResult is Result.Success) return remoteResult

        return searchCachedMessagesPage(searchQuery, position, limit)
            ?: remoteResult
    }

    private suspend fun searchRemoteMessagesPage(
        searchQuery: SearchQuery,
        position: Int,
        limit: Int
    ): Result<SearchPage> = runCatchingSuspend {
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val filter = buildFilter(searchQuery)

        val (queryResult, emails) = jmapClient.queryAndGetEmails(
            mailboxId = searchQuery.folderId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = filter,
            searchText = null,
            properties = listOf(
                "id", "threadId", "mailboxIds", "from", "to", "subject",
                "receivedAt", "preview", "hasAttachment",
                "size", "keywords"
            )
        )

        if (queryResult.ids.isEmpty()) {
            return@runCatchingSuspend SearchPage(emptyList(), null, false)
        }

        val items = mapEmailsToSearchItems(emails, searchQuery)
        SearchPage(
            items = items.map { it.toDomain() },
            nextPosition = (position + queryResult.ids.size).takeIf { queryResult.ids.size >= limit },
            hasMore = queryResult.ids.size >= limit
        )
    }

    private suspend fun searchCachedMessagesPage(
        searchQuery: SearchQuery,
        position: Int,
        limit: Int
    ): Result<SearchPage>? {
        val dao = messageDao ?: return null
        val localAccountId = cachedLocalAccountId ?: return null
        return runCatchingSuspend {
            val pendingActions = pendingLocalActions()
            val matchQuery = searchQuery.query.toFtsMatchQuery()
            val dateFromMillis = dateRangeStartMillis(searchQuery.dateRange)
            val senderLike = searchQuery.senderQuery
                .trim()
                .lowercase()
                .takeIf { it.isNotBlank() }
                ?.let { "%$it%" }
            val unreadOnly = searchQuery.unreadOnly && pendingActions.readStatusOverrides.isEmpty()
            val starredOnly = searchQuery.starredOnly && pendingActions.starredOverrides.isEmpty()
            val items = fetchCachedSearchEntities(
                dao = dao,
                localAccountId = localAccountId,
                searchQuery = searchQuery,
                matchQuery = matchQuery,
                senderLike = senderLike,
                unreadOnly = unreadOnly,
                starredOnly = starredOnly,
                dateFromMillis = dateFromMillis,
                position = position,
                limit = limit
            )

            val folderId = searchQuery.folderId
            val baseItems = items.mapNotNull { entity ->
                val item = entity.toMessageListItem()
                val actioned = if (folderId != null) {
                    pendingActions.applyTo(item, folderId)
                } else if (item.id in pendingActions.deletedMessageIds) {
                    null
                } else {
                    pendingActions.applyFlags(item)
                }
                actioned?.takeIf { matchesEffectiveFilters(it, searchQuery) }
            }.distinctBy { it.id }
            val movedOnFirstPage = if (folderId != null) {
                pendingMovedIdsForFirstPage(dao, localAccountId, folderId, pendingActions)
            } else {
                emptySet()
            }
            val effective = if (folderId != null && position > 0) {
                baseItems.filterNot { it.id in movedOnFirstPage }
            } else {
                baseItems
            }.toMutableList()

            if (folderId != null && position == 0 && movedOnFirstPage.isNotEmpty()) {
                appendPendingMovedResults(
                    dao = dao,
                    localAccountId = localAccountId,
                    searchQuery = searchQuery,
                    matchQuery = matchQuery,
                    senderLike = senderLike,
                    unreadOnly = unreadOnly,
                    starredOnly = starredOnly,
                    dateFromMillis = dateFromMillis,
                    movedIds = movedOnFirstPage,
                    pendingActions = pendingActions,
                    target = effective
                )
            }

            SearchPage(
                items = effective.map { it.toDomain() },
                nextPosition = (position + items.size).takeIf { items.size >= limit },
                hasMore = items.size >= limit
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun fetchCachedSearchEntities(
        dao: MessageDao,
        localAccountId: String,
        searchQuery: SearchQuery,
        matchQuery: String?,
        senderLike: String?,
        unreadOnly: Boolean,
        starredOnly: Boolean,
        dateFromMillis: Long?,
        position: Int,
        limit: Int
    ): List<MessageEntity> = if (matchQuery == null) {
        dao.searchMessagesFiltered(
            localAccountId = localAccountId,
            folderId = searchQuery.folderId,
            senderLike = senderLike,
            unreadOnly = unreadOnly,
            hasAttachments = searchQuery.hasAttachments,
            starredOnly = starredOnly,
            importantOnly = searchQuery.importantOnly,
            dateFromMillis = dateFromMillis,
            limit = limit,
            offset = position
        )
    } else {
        dao.searchMessagesFts(
            localAccountId = localAccountId,
            matchQuery = matchQuery,
            folderId = searchQuery.folderId,
            senderLike = senderLike,
            unreadOnly = unreadOnly,
            hasAttachments = searchQuery.hasAttachments,
            starredOnly = starredOnly,
            importantOnly = searchQuery.importantOnly,
            dateFromMillis = dateFromMillis,
            limit = limit,
            offset = position
        )
    }

    private suspend fun pendingLocalActions(): PendingLocalActions =
        try {
            val account = cachedLocalAccountId
            val operations = pendingOperationDao?.getAll().orEmpty().filter {
                LocalAccountIdentity.of(it.server, it.email) == account
            }
            PendingLocalActionsQueue.from(operations)
        } catch (e: Exception) {
            PendingLocalActions()
        }

    private fun matchesEffectiveFilters(item: MessageListItem, searchQuery: SearchQuery): Boolean =
        (!searchQuery.unreadOnly || item.flags.unread) &&
            (!searchQuery.starredOnly || item.flags.starred) &&
            (!searchQuery.importantOnly || item.flags.important) &&
            matchesSender(item, searchQuery.senderQuery) &&
            matchesDateRange(item.date, searchQuery.dateRange)

    private suspend fun pendingMovedIdsForFirstPage(
        dao: MessageDao,
        localAccountId: String,
        folderId: String,
        pendingActions: PendingLocalActions
    ): Set<String> = pendingActions.movedInto(folderId).mapNotNull { move ->
        if (dao.getMessageInFolder(move.messageId, folderId, localAccountId) != null) {
            return@mapNotNull null
        }
        if (dao.getMessageById(move.messageId, localAccountId) == null) {
            return@mapNotNull null
        }
        move.messageId
    }.toSet()

    @Suppress("LongParameterList")
    private suspend fun appendPendingMovedResults(
        dao: MessageDao,
        localAccountId: String,
        searchQuery: SearchQuery,
        matchQuery: String?,
        senderLike: String?,
        unreadOnly: Boolean,
        starredOnly: Boolean,
        dateFromMillis: Long?,
        movedIds: Set<String>,
        pendingActions: PendingLocalActions,
        target: MutableList<MessageListItem>
    ) {
        val presentIds = target.mapTo(mutableSetOf()) { it.id }
        val entities = mutableListOf<MessageEntity>()
        movedIds.chunked(MOVED_SEARCH_CHUNK_SIZE).forEach { chunk ->
            val chunkEntities = if (matchQuery == null) {
                dao.searchMessagesFilteredByIds(
                    localAccountId = localAccountId,
                    messageIds = chunk,
                    senderLike = senderLike,
                    unreadOnly = unreadOnly,
                    hasAttachments = searchQuery.hasAttachments,
                    starredOnly = starredOnly,
                    importantOnly = searchQuery.importantOnly,
                    dateFromMillis = dateFromMillis,
                    limit = chunk.size,
                    offset = 0
                )
            } else {
                dao.searchMessagesFtsByIds(
                    localAccountId = localAccountId,
                    messageIds = chunk,
                    matchQuery = matchQuery,
                    senderLike = senderLike,
                    unreadOnly = unreadOnly,
                    hasAttachments = searchQuery.hasAttachments,
                    starredOnly = starredOnly,
                    importantOnly = searchQuery.importantOnly,
                    dateFromMillis = dateFromMillis,
                    limit = chunk.size,
                    offset = 0
                )
            }
            entities += chunkEntities
        }
        entities.distinctBy { it.id }.forEach { entity ->
            if (entity.id in presentIds) return@forEach
            val item = pendingActions.applyFlags(entity.toMessageListItem())
            if (matchesEffectiveFilters(item, searchQuery)) {
                presentIds += entity.id
                target += item
            }
        }
        target.sortByDescending { it.date }
    }

    private fun buildFilter(searchQuery: SearchQuery): Map<String, Any>? {
        val trimmedQuery = searchQuery.query.trim()
        val conditions = mutableListOf<Map<String, Any>>()
        if (searchQuery.folderId != null) conditions += mapOf("inMailbox" to searchQuery.folderId)
        if (searchQuery.unreadOnly) conditions += mapOf("notKeyword" to "\$seen")
        if (searchQuery.hasAttachments) conditions += mapOf("hasAttachment" to true)
        if (searchQuery.starredOnly) conditions += mapOf("hasKeyword" to "\$flagged")
        if (searchQuery.importantOnly) conditions += mapOf("hasKeyword" to "\$important")
        if (trimmedQuery.isNotBlank()) conditions += mapOf("text" to trimmedQuery)
        if (searchQuery.senderQuery.isNotBlank()) conditions += mapOf("from" to searchQuery.senderQuery.trim())
        val dateFrom = dateRangeStart(searchQuery.dateRange)
        if (dateFrom != null) conditions += mapOf("after" to dateFrom)
        return when (conditions.size) {
            0 -> null
            1 -> conditions.first()
            else -> mapOf("operator" to "AND", "conditions" to conditions)
        }
    }

    private fun mapEmailsToSearchItems(
        emails: List<com.mobilemail.data.model.JmapEmail>,
        searchQuery: SearchQuery
    ): List<MessageListItem> {
        return emails.map { email ->
            val from = email.from?.firstOrNull() ?: EmailAddress(email = "unknown")
            val isUnread = email.keywords?.get("\$seen") != true
            val isStarred = email.keywords?.get("\$flagged") == true
            val isImportant = email.keywords?.get("\$important") == true
            val receivedDate = try {
                Date.from(Instant.parse(email.receivedAt))
            } catch (e: Exception) {
                Date()
            }

            MessageListItem(
                id = email.id,
                threadId = email.threadId,
                from = from,
                subject = email.subject ?: "(без темы)",
                snippet = email.preview ?: "",
                date = receivedDate,
                flags = MessageFlags(
                    unread = isUnread,
                    starred = isStarred,
                    important = isImportant,
                    hasAttachments = resolveHasAttachments(email)
                ),
                size = email.size
            )
        }.filter { message ->
            matchesSender(message, searchQuery.senderQuery) &&
                matchesDateRange(message.date, searchQuery.dateRange) &&
                (!searchQuery.starredOnly || message.flags.starred) &&
                (!searchQuery.importantOnly || message.flags.important)
        }
    }

    private fun resolveHasAttachments(email: com.mobilemail.data.model.JmapEmail): Boolean {
        if (email.bodyStructure == null) return email.hasAttachment == true
        return try {
            val bodyStructureJson = when (email.bodyStructure) {
                is org.json.JSONObject -> email.bodyStructure
                is org.json.JSONArray -> email.bodyStructure
                else -> null
            }
            AttachmentParser.parseAttachments(bodyStructureJson).isNotEmpty()
        } catch (e: Exception) {
            android.util.Log.e("SearchRepository", "Ошибка парсинга вложений для поиска", e)
            email.hasAttachment == true
        }
    }

    private fun matchesSender(message: MessageListItem, senderQuery: String): Boolean {
        if (senderQuery.isBlank()) return true
        val normalized = senderQuery.trim().lowercase()
        return (message.from.name ?: "").lowercase().contains(normalized) ||
            message.from.email.lowercase().contains(normalized)
    }

    private fun dateRangeStart(dateRange: DateRange): String? {
        if (dateRange == DateRange.ANY) return null
        val day = 24L * 60L * 60L * 1000L
        val now = System.currentTimeMillis()
        val fromMillis = when (dateRange) {
            DateRange.ANY -> return null
            DateRange.TODAY -> now - day
            DateRange.LAST_7_DAYS -> now - day * 7
            DateRange.LAST_30_DAYS -> now - day * 30
            DateRange.LAST_365_DAYS -> now - day * 365
        }
        return Instant.ofEpochMilli(fromMillis).toString()
    }

    private fun dateRangeStartMillis(dateRange: DateRange): Long? {
        if (dateRange == DateRange.ANY) return null
        val day = 24L * 60L * 60L * 1000L
        val now = System.currentTimeMillis()
        return when (dateRange) {
            DateRange.ANY -> null
            DateRange.TODAY -> now - day
            DateRange.LAST_7_DAYS -> now - day * 7
            DateRange.LAST_30_DAYS -> now - day * 30
            DateRange.LAST_365_DAYS -> now - day * 365
        }
    }

    private fun matchesDateRange(date: Date, dateRange: DateRange): Boolean {
        if (dateRange == DateRange.ANY) return true
        val now = System.currentTimeMillis()
        val diff = now - date.time
        val day = 24L * 60L * 60L * 1000L
        return when (dateRange) {
            DateRange.ANY -> true
            DateRange.TODAY -> diff <= day
            DateRange.LAST_7_DAYS -> diff <= day * 7
            DateRange.LAST_30_DAYS -> diff <= day * 30
            DateRange.LAST_365_DAYS -> diff <= day * 365
        }
    }

    override suspend fun searchMessages(searchQuery: SearchQuery): Result<List<DomainMessageListItem>> =
        searchMessagesPage(searchQuery, limit = searchQuery.limit).map { it.items }
}

private fun String.toFtsMatchQuery(): String? {
    val terms = Regex("""[\p{L}\p{N}]+""")
        .findAll(this.lowercase())
        .map { "${it.value}*" }
        .toList()
    return terms.takeIf { it.isNotEmpty() }?.joinToString(separator = " ")
}

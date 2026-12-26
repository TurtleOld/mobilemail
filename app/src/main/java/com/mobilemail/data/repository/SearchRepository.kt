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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Date
import com.mobilemail.domain.model.MessageListItem as DomainMessageListItem

private const val MOVED_SEARCH_CHUNK_SIZE = 500

data class SearchPage(
    val items: List<DomainMessageListItem>,
    val nextPosition: Int?,
    val hasMore: Boolean,
    val serverError: Throwable? = null
)

interface SearchPageRepository {
    suspend fun searchMessagesPage(
        searchQuery: SearchQuery,
        position: Int = 0,
        limit: Int = 50,
        dateFromMillis: Long? = dateRangeStartMillis(searchQuery.dateRange)
    ): Result<SearchPage>

    fun dateRangeStartMillis(dateRange: DateRange): Long?
}

class SearchRepository(
    private val jmapClient: JmapApi,
    private val messageDao: MessageDao? = null,
    private val cachedLocalAccountId: String? = null,
    private val pendingOperationDao: PendingOperationDao? = null,
    private val clock: Clock? = null
) : ISearchRepository, SearchPageRepository {

    override suspend fun searchMessagesPage(
        searchQuery: SearchQuery,
        position: Int,
        limit: Int,
        dateFromMillis: Long?
    ): Result<SearchPage> {
        val remoteResult = searchRemoteMessagesPage(searchQuery, dateFromMillis, position, limit)
        return when {
            remoteResult is Result.Success -> remoteResult
            else -> {
                val remoteError = (remoteResult as Result.Error).exception
                val cachedResult = searchCachedMessagesPage(searchQuery, dateFromMillis, position, limit)
                val cachedPage = (cachedResult as? Result.Success)?.data
                when {
                    cachedResult == null -> remoteResult
                    cachedPage == null -> remoteResult
                    cachedPage.items.isEmpty() && !cachedPage.hasMore -> remoteResult
                    else -> Result.Success(cachedPage.copy(serverError = remoteError))
                }
            }
        }
    }

    private suspend fun searchRemoteMessagesPage(
        searchQuery: SearchQuery,
        dateFromMillis: Long?,
        position: Int,
        limit: Int
    ): Result<SearchPage> = runCatchingSuspend {
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val filter = buildFilter(searchQuery, dateFromMillis)

        val (queryResult, emails) = jmapClient.queryAndGetEmails(
            mailboxId = searchQuery.folderId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = filter,
            searchText = null,
            properties = listOf(
                "id", "threadId", "mailboxIds", "from", "to", "cc", "subject",
                "receivedAt", "preview", "hasAttachment",
                "size", "keywords"
            )
        )

        if (queryResult.ids.isEmpty()) {
            return@runCatchingSuspend SearchPage(emptyList(), null, false)
        }

        val snippetsById = if (filter != null && hasTextualSearchCriteria(searchQuery)) {
            runCatching {
                jmapClient.getSearchSnippets(queryResult.ids, filter, accountId)
                    .associateBy { it.emailId }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        val items = mapEmailsToSearchItems(emails, searchQuery, dateFromMillis, snippetsById)
        SearchPage(
            items = items.map { it.toDomain() },
            nextPosition = (position + queryResult.ids.size).takeIf { queryResult.ids.size >= limit },
            hasMore = queryResult.ids.size >= limit
        )
    }

    private suspend fun searchCachedMessagesPage(
        searchQuery: SearchQuery,
        dateFromMillis: Long?,
        position: Int,
        limit: Int
    ): Result<SearchPage>? {
        val dao = messageDao ?: return null
        val localAccountId = cachedLocalAccountId ?: return null
        return runCatchingSuspend {
            val pendingActions = pendingLocalActions()
            val matchQuery = searchQuery.query.toFtsMatchQuery()
            if (searchQuery.query.isNotBlank() && matchQuery == null) {
                return@runCatchingSuspend SearchPage(
                    items = emptyList(),
                    nextPosition = null,
                    hasMore = false
                )
            }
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
                actioned?.takeIf { matchesEffectiveFilters(it, searchQuery, dateFromMillis) }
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

    private fun matchesEffectiveFilters(
        item: MessageListItem,
        searchQuery: SearchQuery,
        dateFromMillis: Long?
    ): Boolean {
        val effectiveAfter = searchQuery.dateAfterMillis ?: dateFromMillis
        return (!searchQuery.unreadOnly || item.flags.unread) &&
            (!searchQuery.starredOnly || item.flags.starred) &&
            (!searchQuery.importantOnly || item.flags.important) &&
            matchesSender(item, searchQuery.senderQuery) &&
            matchesDateRange(item.date, effectiveAfter, searchQuery.dateBeforeMillis) &&
            (searchQuery.subjectQuery.isBlank() ||
                item.subject.contains(searchQuery.subjectQuery.trim(), ignoreCase = true))
    }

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
            if (matchesEffectiveFilters(item, searchQuery, dateFromMillis)) {
                presentIds += entity.id
                target += item
            }
        }
        target.sortByDescending { it.date }
    }

    private fun hasTextualSearchCriteria(searchQuery: SearchQuery): Boolean =
        searchQuery.query.isNotBlank() ||
            searchQuery.subjectQuery.isNotBlank() ||
            searchQuery.senderQuery.isNotBlank() ||
            searchQuery.toQuery.isNotBlank() ||
            searchQuery.ccQuery.isNotBlank()

    private fun buildFilter(searchQuery: SearchQuery, dateFromMillis: Long?): Map<String, Any>? {
        val trimmedQuery = searchQuery.query.trim()
        val conditions = mutableListOf<Map<String, Any>>()
        if (searchQuery.folderId != null) conditions += mapOf("inMailbox" to searchQuery.folderId)
        if (searchQuery.unreadOnly) conditions += mapOf("notKeyword" to "\$seen")
        if (searchQuery.hasAttachments) conditions += mapOf("hasAttachment" to true)
        if (searchQuery.starredOnly) conditions += mapOf("hasKeyword" to "\$flagged")
        if (searchQuery.importantOnly) conditions += mapOf("hasKeyword" to "\$important")
        if (trimmedQuery.isNotBlank()) conditions += mapOf("text" to trimmedQuery)
        if (searchQuery.senderQuery.isNotBlank()) conditions += mapOf("from" to searchQuery.senderQuery.trim())
        if (searchQuery.toQuery.isNotBlank()) conditions += mapOf("to" to searchQuery.toQuery.trim())
        if (searchQuery.ccQuery.isNotBlank()) conditions += mapOf("cc" to searchQuery.ccQuery.trim())
        if (searchQuery.subjectQuery.isNotBlank()) conditions += mapOf("subject" to searchQuery.subjectQuery.trim())
        val effectiveAfter = searchQuery.dateAfterMillis ?: dateFromMillis
        if (effectiveAfter != null) conditions += mapOf("after" to Instant.ofEpochMilli(effectiveAfter).toString())
        if (searchQuery.dateBeforeMillis != null) {
            conditions += mapOf("before" to Instant.ofEpochMilli(searchQuery.dateBeforeMillis).toString())
        }
        return when (conditions.size) {
            0 -> null
            1 -> conditions.first()
            else -> mapOf("operator" to "AND", "conditions" to conditions)
        }
    }

    private fun mapEmailsToSearchItems(
        emails: List<com.mobilemail.data.model.JmapEmail>,
        searchQuery: SearchQuery,
        dateFromMillis: Long?,
        snippetsById: Map<String, com.mobilemail.data.model.JmapSearchSnippet> = emptyMap()
    ): List<MessageListItem> {
        val effectiveAfter = searchQuery.dateAfterMillis ?: dateFromMillis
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
            val snippet = snippetsById[email.id]
            val subjectText = snippet?.subject?.takeIf { it.isNotBlank() } ?: (email.subject ?: "(без темы)")
            val previewText = snippet?.preview?.takeIf { it.isNotBlank() } ?: (email.preview ?: "")

            MessageListItem(
                id = email.id,
                threadId = email.threadId,
                from = from,
                subject = subjectText,
                snippet = previewText,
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
                matchesDateRange(message.date, effectiveAfter, searchQuery.dateBeforeMillis) &&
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

    override fun dateRangeStartMillis(dateRange: DateRange): Long? {
        val searchClock = clock ?: Clock.systemDefaultZone()
        val now = searchClock.instant()
        return when (dateRange) {
            DateRange.ANY -> null
            DateRange.TODAY -> LocalDate.now(searchClock).atStartOfDay(searchClock.zone).toInstant().toEpochMilli()
            DateRange.LAST_7_DAYS -> now.minus(7, ChronoUnit.DAYS).toEpochMilli()
            DateRange.LAST_30_DAYS -> now.minus(30, ChronoUnit.DAYS).toEpochMilli()
            DateRange.LAST_365_DAYS -> now.minus(365, ChronoUnit.DAYS).toEpochMilli()
        }
    }

    private fun matchesDateRange(
        date: Date,
        dateFromMillis: Long?,
        dateBeforeMillis: Long? = null
    ): Boolean =
        (dateFromMillis == null || date.time >= dateFromMillis) &&
            (dateBeforeMillis == null || date.time <= dateBeforeMillis)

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

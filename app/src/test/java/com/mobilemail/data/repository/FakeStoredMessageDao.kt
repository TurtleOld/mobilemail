package com.mobilemail.data.repository

import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.local.entity.MessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class FakeStoredMessageDao(initial: List<MessageEntity> = emptyList()) : MessageDao {
    val messages = initial.toMutableList()
    val batchDeleteCalls = mutableListOf<List<String>>()
    var singleDeleteCalls = 0
        private set
    var searchPages: ((folderId: String?, offset: Int, limit: Int) -> List<MessageEntity>)? = null
    val searchDateFromMillis = mutableListOf<Long?>()

    private fun MessageEntity.key() = Triple(localAccountId, folderId, id)

    private fun store(message: MessageEntity) {
        messages.removeAll { it.key() == message.key() }
        messages.add(message)
    }

    override fun getMessagesByFolder(folderId: String, localAccountId: String): Flow<List<MessageEntity>> =
        flowOf(messages.filter { it.folderId == folderId && it.localAccountId == localAccountId })

    override suspend fun getMessagesByFolderPaged(
        folderId: String,
        localAccountId: String,
        limit: Int,
        offset: Int
    ): List<MessageEntity> = messages
        .filter { it.folderId == folderId && it.localAccountId == localAccountId }
        .sortedByDescending { it.date }
        .drop(offset)
        .take(limit)

    override suspend fun getMessageIdsByFolder(folderId: String, localAccountId: String): List<String> =
        messages.filter { it.folderId == folderId && it.localAccountId == localAccountId }.map { it.id }

    override suspend fun getMessageIdsByFolderPaged(
        folderId: String,
        localAccountId: String,
        limit: Int,
        offset: Int
    ): List<String> = messages
        .filter { it.folderId == folderId && it.localAccountId == localAccountId }
        .sortedByDescending { it.date }
        .drop(offset)
        .take(limit)
        .map { it.id }

    override suspend fun getMessageCountByFolder(folderId: String, localAccountId: String): Int =
        messages.count { it.folderId == folderId && it.localAccountId == localAccountId }

    override suspend fun getLatestSyncedAtByFolder(folderId: String, localAccountId: String): Long? = messages
        .filter { it.folderId == folderId && it.localAccountId == localAccountId }
        .maxOfOrNull { it.syncedAt }

    override suspend fun getMessageById(messageId: String, localAccountId: String): MessageEntity? =
        messages
            .filter { it.id == messageId && it.localAccountId == localAccountId }
            .maxByOrNull { it.contentLoaded }

    override suspend fun getMessageInFolder(
        messageId: String,
        folderId: String,
        localAccountId: String
    ): MessageEntity? = messages.firstOrNull {
        it.id == messageId && it.folderId == folderId && it.localAccountId == localAccountId
    }

    override suspend fun insertMessage(message: MessageEntity) = store(message)

    override suspend fun insertMessages(messages: List<MessageEntity>) = messages.forEach(::store)

    override suspend fun updateMessage(message: MessageEntity) = store(message)

    override suspend fun deleteMessage(message: MessageEntity) {
        singleDeleteCalls++
        messages.removeAll { it.key() == message.key() }
    }

    override suspend fun deleteMessagesByFolder(folderId: String, localAccountId: String) {
        messages.removeAll { it.folderId == folderId && it.localAccountId == localAccountId }
    }

    override suspend fun deleteMessageById(messageId: String, localAccountId: String) {
        messages.removeAll { it.id == messageId && it.localAccountId == localAccountId }
    }

    override suspend fun deleteMessagesByIdsChunk(messageIds: List<String>, folderId: String, localAccountId: String) {
        batchDeleteCalls += messageIds
        messages.removeAll {
            it.localAccountId == localAccountId && it.folderId == folderId && it.id in messageIds
        }
    }

    override suspend fun deleteMessagesByIdsAcrossFoldersChunk(messageIds: List<String>, localAccountId: String) {
        batchDeleteCalls += messageIds
        messages.removeAll { it.localAccountId == localAccountId && it.id in messageIds }
    }

    override suspend fun deleteMessageOutsideFolders(messageId: String, folderIds: List<String>, localAccountId: String) {
        messages.removeAll {
            it.localAccountId == localAccountId && it.id == messageId && it.folderId !in folderIds
        }
    }

    override suspend fun deleteMessagesByAccount(localAccountId: String) {
        messages.removeAll { it.localAccountId == localAccountId }
    }

    override suspend fun updateReadStatus(messageId: String, localAccountId: String, isUnread: Boolean) {
        messages.indices.forEach { index ->
            val message = messages[index]
            if (message.id == messageId && message.localAccountId == localAccountId) {
                messages[index] = message.copy(isUnread = isUnread)
            }
        }
    }

    override suspend fun updateStarredStatus(messageId: String, localAccountId: String, isStarred: Boolean) {
        messages.indices.forEach { index ->
            val message = messages[index]
            if (message.id == messageId && message.localAccountId == localAccountId) {
                messages[index] = message.copy(isStarred = isStarred)
            }
        }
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
    ): List<MessageEntity> {
        searchDateFromMillis += dateFromMillis
        searchPages?.let { return it(folderId, offset, limit) }
        return filterResults(
            localAccountId = localAccountId,
            messageIds = null,
            folderId = folderId,
            senderLike = senderLike,
            unreadOnly = unreadOnly,
            hasAttachments = hasAttachments,
            starredOnly = starredOnly,
            importantOnly = importantOnly,
            dateFromMillis = dateFromMillis
        ).filter { matchesFts(it, matchQuery) }
            .sortedByDescending { it.date }
            .drop(offset)
            .take(limit)
    }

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
    ): List<MessageEntity> {
        searchDateFromMillis += dateFromMillis
        searchPages?.let { return it(folderId, offset, limit) }
        return filterResults(
            localAccountId = localAccountId,
            messageIds = null,
            folderId = folderId,
            senderLike = senderLike,
            unreadOnly = unreadOnly,
            hasAttachments = hasAttachments,
            starredOnly = starredOnly,
            importantOnly = importantOnly,
            dateFromMillis = dateFromMillis
        ).sortedByDescending { it.date }
            .drop(offset)
            .take(limit)
    }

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
    ): List<MessageEntity> = filterResults(
        localAccountId = localAccountId,
        messageIds = messageIds,
        folderId = null,
        senderLike = senderLike,
        unreadOnly = unreadOnly,
        hasAttachments = hasAttachments,
        starredOnly = starredOnly,
        importantOnly = importantOnly,
        dateFromMillis = dateFromMillis
    ).filter { matchesFts(it, matchQuery) }
        .distinctBy { it.id }
        .sortedByDescending { it.date }
        .drop(offset)
        .take(limit)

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
    ): List<MessageEntity> = filterResults(
        localAccountId = localAccountId,
        messageIds = messageIds,
        folderId = null,
        senderLike = senderLike,
        unreadOnly = unreadOnly,
        hasAttachments = hasAttachments,
        starredOnly = starredOnly,
        importantOnly = importantOnly,
        dateFromMillis = dateFromMillis
    ).distinctBy { it.id }
        .sortedByDescending { it.date }
        .drop(offset)
        .take(limit)

    @Suppress("LongParameterList")
    private fun filterResults(
        localAccountId: String,
        messageIds: List<String>?,
        folderId: String?,
        senderLike: String?,
        unreadOnly: Boolean,
        hasAttachments: Boolean,
        starredOnly: Boolean,
        importantOnly: Boolean,
        dateFromMillis: Long?
    ): List<MessageEntity> {
        val senderTerm = senderLike?.trim('%')?.lowercase()
        return messages.asSequence()
            .filter { it.localAccountId == localAccountId }
            .filter { messageIds == null || it.id in messageIds }
            .filter { folderId == null || it.folderId == folderId }
            .filter {
                senderTerm == null ||
                    it.fromName.orEmpty().lowercase().contains(senderTerm) ||
                    it.fromEmail.lowercase().contains(senderTerm)
            }
            .filter { !unreadOnly || it.isUnread }
            .filter { !hasAttachments || it.hasAttachments }
            .filter { !starredOnly || it.isStarred }
            .filter { !importantOnly || it.isImportant }
            .filter { dateFromMillis == null || it.date.time >= dateFromMillis }
            .toList()
    }

    private fun matchesFts(message: MessageEntity, matchQuery: String): Boolean {
        val tokens = Regex("""[\p{L}\p{N}]+""")
            .findAll(
                listOf(
                    message.subject,
                    message.snippet,
                    message.fromName.orEmpty(),
                    message.fromEmail,
                    message.textBody.orEmpty(),
                    message.htmlBody.orEmpty()
                ).joinToString(" ").lowercase()
            )
            .map { it.value }
            .toList()
        val terms = matchQuery.split(Regex("\\s+")).filter { it.isNotBlank() }
        return terms.isNotEmpty() && terms.all { raw ->
            val term = raw.removeSuffix("*").lowercase()
            tokens.any { it.startsWith(term) }
        }
    }
}

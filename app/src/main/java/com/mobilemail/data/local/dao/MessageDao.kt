package com.mobilemail.data.local.dao

import androidx.room.*
import com.mobilemail.data.local.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

private const val DELETE_CHUNK_SIZE = 500

@Suppress("TooManyFunctions")
@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE folderId = :folderId AND localAccountId = :localAccountId ORDER BY date DESC")
    fun getMessagesByFolder(folderId: String, localAccountId: String): Flow<List<MessageEntity>>
    
    @Query(
        """
        SELECT * FROM messages
        WHERE folderId = :folderId AND localAccountId = :localAccountId
        ORDER BY date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getMessagesByFolderPaged(folderId: String, localAccountId: String, limit: Int, offset: Int): List<MessageEntity>

    @Query("SELECT id FROM messages WHERE folderId = :folderId AND localAccountId = :localAccountId")
    suspend fun getMessageIdsByFolder(folderId: String, localAccountId: String): List<String>

    @Query(
        """
        SELECT id FROM messages
        WHERE folderId = :folderId AND localAccountId = :localAccountId
        ORDER BY date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getMessageIdsByFolderPaged(folderId: String, localAccountId: String, limit: Int, offset: Int): List<String>

    @Query("SELECT COUNT(*) FROM messages WHERE folderId = :folderId AND localAccountId = :localAccountId")
    suspend fun getMessageCountByFolder(folderId: String, localAccountId: String): Int

    @Query("SELECT MAX(syncedAt) FROM messages WHERE folderId = :folderId AND localAccountId = :localAccountId")
    suspend fun getLatestSyncedAtByFolder(folderId: String, localAccountId: String): Long?
    
    @Query(
        """
        SELECT * FROM messages
        WHERE id = :messageId AND localAccountId = :localAccountId
        ORDER BY contentLoaded DESC
        LIMIT 1
        """
    )
    suspend fun getMessageById(messageId: String, localAccountId: String): MessageEntity?

    @Query(
        """
        SELECT * FROM messages
        WHERE id = :messageId AND folderId = :folderId AND localAccountId = :localAccountId
        LIMIT 1
        """
    )
    suspend fun getMessageInFolder(messageId: String, folderId: String, localAccountId: String): MessageEntity?
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Transaction
    suspend fun upsertListMessages(messages: List<MessageEntity>) {
        messages.forEach { message ->
            val existingInFolder = getMessageInFolder(message.id, message.folderId, message.localAccountId)
            val existingById = if (existingInFolder?.contentLoaded == true) {
                existingInFolder
            } else {
                getMessageById(message.id, message.localAccountId)
            }
            val detailSource = existingInFolder?.takeIf { it.contentLoaded }
                ?: existingById?.takeIf { it.contentLoaded }
            val existingThreadCount = (existingInFolder ?: existingById)?.threadCount ?: 1
            val threadCount = if (message.threadCount <= 1 && existingThreadCount > 1) {
                existingThreadCount
            } else {
                message.threadCount
            }
            val merged = if (detailSource == null) {
                message.copy(threadCount = threadCount)
            } else {
                message.copy(
                    textBody = detailSource.textBody,
                    htmlBody = detailSource.htmlBody,
                    toAddresses = detailSource.toAddresses,
                    ccAddresses = detailSource.ccAddresses,
                    bccAddresses = detailSource.bccAddresses,
                    attachments = detailSource.attachments,
                    mailboxIds = detailSource.mailboxIds,
                    messageIdHeaders = detailSource.messageIdHeaders,
                    inReplyToHeaders = detailSource.inReplyToHeaders,
                    referenceHeaders = detailSource.referenceHeaders,
                    contentLoaded = detailSource.contentLoaded,
                    inlineResources = detailSource.inlineResources,
                    threadCount = threadCount
                )
            }
            insertMessage(merged)
        }
    }
    
    @Update
    suspend fun updateMessage(message: MessageEntity)
    
    @Delete
    suspend fun deleteMessage(message: MessageEntity)
    
    @Query("DELETE FROM messages WHERE folderId = :folderId AND localAccountId = :localAccountId")
    suspend fun deleteMessagesByFolder(folderId: String, localAccountId: String)

    @Query("DELETE FROM messages WHERE id = :messageId AND localAccountId = :localAccountId")
    suspend fun deleteMessageById(messageId: String, localAccountId: String)

    @Query("DELETE FROM messages WHERE localAccountId = :localAccountId AND folderId = :folderId AND id IN (:messageIds)")
    suspend fun deleteMessagesByIdsChunk(messageIds: List<String>, folderId: String, localAccountId: String)

    @Query("DELETE FROM messages WHERE localAccountId = :localAccountId AND id IN (:messageIds)")
    suspend fun deleteMessagesByIdsAcrossFoldersChunk(messageIds: List<String>, localAccountId: String)

    @Transaction
    suspend fun deleteMessagesByIdsAcrossFolders(messageIds: List<String>, localAccountId: String) {
        messageIds.chunked(DELETE_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) {
                deleteMessagesByIdsAcrossFoldersChunk(chunk, localAccountId)
            }
        }
    }

    @Query("DELETE FROM messages WHERE localAccountId = :localAccountId AND id = :messageId AND folderId NOT IN (:folderIds)")
    suspend fun deleteMessageOutsideFolders(messageId: String, folderIds: List<String>, localAccountId: String)

    @Transaction
    suspend fun deleteMessagesByIds(messageIds: List<String>, folderId: String, localAccountId: String) {
        messageIds.chunked(DELETE_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) {
                deleteMessagesByIdsChunk(chunk, folderId, localAccountId)
            }
        }
    }

    @Transaction
    suspend fun moveCachedMessage(
        messageId: String,
        fromFolderId: String,
        toFolderId: String,
        localAccountId: String
    ) {
        if (fromFolderId == toFolderId) return
        val cached = getMessageInFolder(messageId, fromFolderId, localAccountId) ?: return
        insertMessage(cached.copy(folderId = toFolderId))
        deleteMessage(cached)
    }
    
    @Query("DELETE FROM messages WHERE localAccountId = :localAccountId")
    suspend fun deleteMessagesByAccount(localAccountId: String)
    
    @Query("UPDATE messages SET isUnread = :isUnread WHERE id = :messageId AND localAccountId = :localAccountId")
    suspend fun updateReadStatus(messageId: String, localAccountId: String, isUnread: Boolean)
    
    @Query("UPDATE messages SET isStarred = :isStarred WHERE id = :messageId AND localAccountId = :localAccountId")
    suspend fun updateStarredStatus(messageId: String, localAccountId: String, isStarred: Boolean)

    @Query(
        """
        SELECT messages.* FROM messages
        JOIN messages_fts
            ON messages_fts.messageId = messages.id
            AND messages_fts.localAccountId = messages.localAccountId
            AND messages_fts.folderId = messages.folderId
        WHERE messages_fts MATCH :matchQuery
            AND messages.localAccountId = :localAccountId
            AND (:folderId IS NULL OR messages.folderId = :folderId)
            AND (:senderLike IS NULL OR LOWER(IFNULL(messages.fromName, '')) LIKE :senderLike OR LOWER(messages.fromEmail) LIKE :senderLike)
            AND (:unreadOnly = 0 OR messages.isUnread = 1)
            AND (:hasAttachments = 0 OR messages.hasAttachments = 1)
            AND (:starredOnly = 0 OR messages.isStarred = 1)
            AND (:importantOnly = 0 OR messages.isImportant = 1)
            AND (:dateFromMillis IS NULL OR messages.date >= :dateFromMillis)
        GROUP BY messages.localAccountId, messages.id
        ORDER BY messages.date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    @Suppress("LongParameterList")
    suspend fun searchMessagesFts(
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
    ): List<MessageEntity>

    @Query(
        """
        SELECT messages.* FROM messages
        JOIN messages_fts
            ON messages_fts.messageId = messages.id
            AND messages_fts.localAccountId = messages.localAccountId
            AND messages_fts.folderId = messages.folderId
        WHERE messages_fts MATCH :matchQuery
            AND messages.localAccountId = :localAccountId
            AND messages.id IN (:messageIds)
            AND (:senderLike IS NULL OR LOWER(IFNULL(messages.fromName, '')) LIKE :senderLike OR LOWER(messages.fromEmail) LIKE :senderLike)
            AND (:unreadOnly = 0 OR messages.isUnread = 1)
            AND (:hasAttachments = 0 OR messages.hasAttachments = 1)
            AND (:starredOnly = 0 OR messages.isStarred = 1)
            AND (:importantOnly = 0 OR messages.isImportant = 1)
            AND (:dateFromMillis IS NULL OR messages.date >= :dateFromMillis)
        GROUP BY messages.localAccountId, messages.id
        ORDER BY messages.date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    @Suppress("LongParameterList")
    suspend fun searchMessagesFtsByIds(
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
    ): List<MessageEntity>

    @Query(
        """
        SELECT * FROM messages
        WHERE localAccountId = :localAccountId
            AND id IN (:messageIds)
            AND (:senderLike IS NULL OR LOWER(IFNULL(fromName, '')) LIKE :senderLike OR LOWER(fromEmail) LIKE :senderLike)
            AND (:unreadOnly = 0 OR isUnread = 1)
            AND (:hasAttachments = 0 OR hasAttachments = 1)
            AND (:starredOnly = 0 OR isStarred = 1)
            AND (:importantOnly = 0 OR isImportant = 1)
            AND (:dateFromMillis IS NULL OR date >= :dateFromMillis)
        GROUP BY localAccountId, id
        ORDER BY date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    @Suppress("LongParameterList")
    suspend fun searchMessagesFilteredByIds(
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
    ): List<MessageEntity>

    @Query(
        """
        SELECT * FROM messages
        WHERE localAccountId = :localAccountId
            AND (:folderId IS NULL OR folderId = :folderId)
            AND (:senderLike IS NULL OR LOWER(IFNULL(fromName, '')) LIKE :senderLike OR LOWER(fromEmail) LIKE :senderLike)
            AND (:unreadOnly = 0 OR isUnread = 1)
            AND (:hasAttachments = 0 OR hasAttachments = 1)
            AND (:starredOnly = 0 OR isStarred = 1)
            AND (:importantOnly = 0 OR isImportant = 1)
            AND (:dateFromMillis IS NULL OR date >= :dateFromMillis)
        GROUP BY localAccountId, id
        ORDER BY date DESC
        LIMIT :limit OFFSET :offset
        """
    )
    @Suppress("LongParameterList")
    suspend fun searchMessagesFiltered(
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
    ): List<MessageEntity>
}

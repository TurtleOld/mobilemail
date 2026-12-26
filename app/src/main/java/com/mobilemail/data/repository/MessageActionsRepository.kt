package com.mobilemail.data.repository

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.model.BatchEmailSetResult
import com.mobilemail.data.security.PinLockState
import com.mobilemail.domain.repository.IMessageActionsRepository

class MessageActionsRepository(
    private val jmapClient: JmapApi,
    private val messageDao: MessageDao? = null,
    private val localAccountId: String? = null
) : IMessageActionsRepository {
    private fun requireSuccess(success: Boolean, actionName: String): Boolean {
        check(success) { "JMAP operation failed: $actionName" }
        return true
    }

    override suspend fun updateKeywords(messageId: String, keywords: Map<String, Boolean>): Result<Boolean> = runCatchingSuspend {
        updateKeywordsInternal(messageId, keywords, abortIfPinLocked = false)
    }

    private suspend fun updateKeywordsInternal(
        messageId: String,
        keywords: Map<String, Boolean>,
        abortIfPinLocked: Boolean,
    ): Boolean {
        if (abortIfPinLocked) {
            check(!PinLockState.isLocked.value) { "Application is locked" }
        }
        val session = jmapClient.getSession()
        if (abortIfPinLocked) {
            check(!PinLockState.isLocked.value) { "Application is locked" }
        }
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val success = requireSuccess(
            success = jmapClient.updateEmailKeywords(messageId, keywords, accountId),
            actionName = "update keywords for $messageId"
        )
        applyKeywordCache(messageId, keywords)
        return success
    }

    override suspend fun markAsRead(messageId: String, isRead: Boolean): Result<Boolean> =
        markAsRead(messageId, isRead, abortIfPinLocked = false)

    suspend fun markAsRead(
        messageId: String,
        isRead: Boolean,
        abortIfPinLocked: Boolean,
    ): Result<Boolean> = runCatchingSuspend {
        updateKeywordsInternal(messageId, mapOf("\$seen" to isRead), abortIfPinLocked = abortIfPinLocked)
    }
    
    override suspend fun toggleStarred(messageId: String, isStarred: Boolean): Result<Boolean> = runCatchingSuspend {
        updateKeywords(messageId, mapOf("\$flagged" to isStarred)).getOrThrow()
    }
    
    override suspend fun deleteMessage(messageId: String): Result<Boolean> = runCatchingSuspend {
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail 
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")
        
        val success = requireSuccess(
            success = jmapClient.deleteEmail(messageId, accountId),
            actionName = "delete message $messageId"
        )
        deleteCachedMessage(messageId)
        success
    }
    
    override suspend fun moveMessage(
        messageId: String,
        fromMailboxId: String,
        toMailboxId: String
    ): Result<Boolean> = runCatchingSuspend {
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail 
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")
        
        val success = requireSuccess(
            success = jmapClient.moveEmail(messageId, fromMailboxId, toMailboxId, accountId),
            actionName = "move message $messageId"
        )
        moveCachedMessage(messageId, fromMailboxId, toMailboxId)
        success
    }

    suspend fun updateKeywordsBatchResult(
        messageIds: List<String>,
        keywords: Map<String, Boolean>
    ): Result<BatchEmailSetResult> = runCatchingSuspend {
        val uniqueIds = messageIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return@runCatchingSuspend BatchEmailSetResult()
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val result = jmapClient.batchUpdateEmailKeywords(uniqueIds, keywords, accountId)
        result.succeeded.forEach { messageId -> applyKeywordCache(messageId, keywords) }
        result
    }

    override suspend fun updateKeywordsBatch(
        messageIds: List<String>,
        keywords: Map<String, Boolean>
    ): Result<Boolean> = updateKeywordsBatchResult(messageIds, keywords).let { res ->
        when (res) {
            is Result.Error -> res
            is Result.Success -> if (res.data.allSucceeded) {
                Result.Success(true)
            } else {
                Result.Error(
                    IllegalStateException(
                        "JMAP batch update failed for ${res.data.failed.keys.joinToString()}: " +
                            res.data.failed.values.firstOrNull()
                    )
                )
            }
        }
    }

    suspend fun deleteMessagesBatchResult(messageIds: List<String>): Result<BatchEmailSetResult> = runCatchingSuspend {
        val uniqueIds = messageIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return@runCatchingSuspend BatchEmailSetResult()
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val result = jmapClient.batchDeleteEmails(uniqueIds, accountId)
        result.succeeded.forEach { messageId -> deleteCachedMessage(messageId) }
        result
    }

    override suspend fun deleteMessagesBatch(messageIds: List<String>): Result<Boolean> =
        deleteMessagesBatchResult(messageIds).let { res ->
            when (res) {
                is Result.Error -> res
                is Result.Success -> if (res.data.allSucceeded) {
                    Result.Success(true)
                } else {
                    Result.Error(
                        IllegalStateException(
                            "JMAP batch delete failed for ${res.data.failed.keys.joinToString()}: " +
                                res.data.failed.values.firstOrNull()
                        )
                    )
                }
            }
        }

    suspend fun moveMessagesBatchResult(
        messageIds: List<String>,
        fromMailboxId: String,
        toMailboxId: String
    ): Result<BatchEmailSetResult> = runCatchingSuspend {
        val uniqueIds = messageIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return@runCatchingSuspend BatchEmailSetResult()
        val session = jmapClient.getSession()
        val accountId = session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull()
            ?: error("AccountId не найден")

        val result = jmapClient.batchMoveEmails(uniqueIds, fromMailboxId, toMailboxId, accountId)
        result.succeeded.forEach { messageId -> moveCachedMessage(messageId, fromMailboxId, toMailboxId) }
        result
    }

    override suspend fun moveMessagesBatch(
        messageIds: List<String>,
        fromMailboxId: String,
        toMailboxId: String
    ): Result<Boolean> = moveMessagesBatchResult(messageIds, fromMailboxId, toMailboxId).let { res ->
        when (res) {
            is Result.Error -> res
            is Result.Success -> if (res.data.allSucceeded) {
                Result.Success(true)
            } else {
                Result.Error(
                    IllegalStateException(
                        "JMAP batch move failed for ${res.data.failed.keys.joinToString()}: " +
                            res.data.failed.values.firstOrNull()
                    )
                )
            }
        }
    }

    private suspend fun applyKeywordCache(messageId: String, keywords: Map<String, Boolean>) {
        val dao = messageDao ?: return
        val account = localAccountId ?: return
        runCatching { dao.applyKeywordCache(messageId, account, keywords) }
    }

    private suspend fun deleteCachedMessage(messageId: String) {
        val dao = messageDao ?: return
        val account = localAccountId ?: return
        runCatching { dao.deleteCachedMessage(messageId, account) }
    }

    private suspend fun moveCachedMessage(
        messageId: String,
        fromMailboxId: String,
        toMailboxId: String
    ) {
        val dao = messageDao ?: return
        val account = localAccountId ?: return
        runCatching { dao.moveCachedMessage(messageId, fromMailboxId, toMailboxId, account) }
    }
}

internal suspend fun MessageDao.applyKeywordCache(
    messageId: String,
    localAccountId: String,
    keywords: Map<String, Boolean>
) {
    keywords["\$seen"]?.let { isRead -> updateReadStatus(messageId, localAccountId, isUnread = !isRead) }
    keywords["\$flagged"]?.let { isStarred -> updateStarredStatus(messageId, localAccountId, isStarred) }
}

internal suspend fun MessageDao.deleteCachedMessage(messageId: String, localAccountId: String) {
    deleteMessageById(messageId, localAccountId)
}

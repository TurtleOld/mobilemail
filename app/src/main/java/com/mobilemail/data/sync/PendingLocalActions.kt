package com.mobilemail.data.sync

import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.model.MessageListItem
import org.json.JSONObject

data class PendingMove(
    val messageId: String,
    val fromMailboxIds: Set<String>,
    val toMailboxId: String
)

data class PendingLocalActions(
    val deletedMessageIds: Set<String> = emptySet(),
    val readStatusOverrides: Map<String, Boolean> = emptyMap(),
    val starredOverrides: Map<String, Boolean> = emptyMap(),
    val moves: Map<String, PendingMove> = emptyMap()
) {
    fun applyTo(item: MessageListItem, folderId: String): MessageListItem? {
        if (item.id in deletedMessageIds) return null
        val move = moves[item.id]
        if (move != null && folderId in move.fromMailboxIds && move.toMailboxId != folderId) return null
        return applyFlags(item)
    }

    fun applyFlags(item: MessageListItem): MessageListItem = item.copy(
        flags = item.flags.copy(
            unread = readStatusOverrides[item.id] ?: item.flags.unread,
            starred = starredOverrides[item.id] ?: item.flags.starred
        )
    )

    fun movedInto(folderId: String): List<PendingMove> = moves.values
        .filter { it.toMailboxId == folderId && it.messageId !in deletedMessageIds }
        .filterNot { folderId in it.fromMailboxIds }
}

object PendingLocalActionsQueue {
    private val activeStatuses = setOf(
        OfflineQueueManager.STATUS_PENDING,
        OfflineQueueManager.STATUS_FAILED,
        OfflineQueueManager.STATUS_RUNNING,
        OfflineQueueManager.STATUS_IN_FLIGHT
    )

    fun from(operations: List<PendingOperationEntity>): PendingLocalActions {
        val active = operations
            .filter { it.status in activeStatuses }
            .sortedBy { it.id }
        val deleted = mutableSetOf<String>()
        val starred = mutableMapOf<String, Boolean>()
        val movesFrom = mutableMapOf<String, MutableSet<String>>()
        val movesTo = mutableMapOf<String, String>()

        active.forEach { operation ->
            when (operation.type) {
                OfflineQueueManager.TYPE_DELETE -> payloadMessageId(operation.payload)?.let { deleted += it }
                OfflineQueueManager.TYPE_TOGGLE_STAR -> parseStar(operation.payload)?.let { (id, isStarred) ->
                    starred[id] = isStarred
                }
                OfflineQueueManager.TYPE_MOVE -> parseMove(operation.payload)?.let { (id, from, to) ->
                    movesFrom.getOrPut(id) { mutableSetOf() } += from
                    movesTo[id] = to
                }
            }
        }

        val moves = movesTo.mapValues { (id, to) ->
            PendingMove(messageId = id, fromMailboxIds = movesFrom[id].orEmpty(), toMailboxId = to)
        }
        return PendingLocalActions(
            deletedMessageIds = deleted,
            readStatusOverrides = PendingReadStatusQueue.unreadOverrides(active),
            starredOverrides = starred,
            moves = moves
        )
    }

    private fun parseStar(payload: String): Pair<String, Boolean>? = runCatching {
        val json = JSONObject(payload)
        json.getString("messageId") to json.getBoolean("isStarred")
    }.getOrNull()

    private fun parseMove(payload: String): Triple<String, String, String>? = runCatching {
        val json = JSONObject(payload)
        Triple(
            json.getString("messageId"),
            json.getString("fromMailboxId"),
            json.getString("toMailboxId")
        )
    }.getOrNull()

    private fun payloadMessageId(payload: String): String? = runCatching {
        JSONObject(payload).optString("messageId").takeIf { it.isNotBlank() }
    }.getOrNull()
}

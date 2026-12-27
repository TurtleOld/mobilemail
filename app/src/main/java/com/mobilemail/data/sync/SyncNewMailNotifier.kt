package com.mobilemail.data.sync

import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.notifications.PushMessageTarget
import com.mobilemail.notifications.PushPayload

internal data class SyncNotificationItem(
    val payload: PushPayload,
    val fallbackTitle: String?,
    val fallbackBody: String?
)

/**
 * Выбирает новые непрочитанные входящие письма, появившиеся в локальном кэше
 * после синхронизации, для показа системных уведомлений.
 *
 * При пустом [knownInboxIds] (первая синхронизация после входа/сброса кэша)
 * уведомления не создаются, чтобы не засыпать пользователя историческими письмами.
 */
internal object SyncNewMailNotifier {
    const val SCAN_LIMIT = 25
    const val MAX_NOTIFICATIONS_PER_SYNC = 5

    fun selectNewNotifications(
        session: SavedSession,
        knownInboxIds: Set<String>,
        recentInboxMessages: List<MessageEntity>
    ): List<SyncNotificationItem> {
        if (knownInboxIds.isEmpty()) {
            return emptyList()
        }

        return recentInboxMessages
            .asSequence()
            .filter { it.isUnread && it.id !in knownInboxIds }
            .take(MAX_NOTIFICATIONS_PER_SYNC)
            .toList()
            .asReversed()
            .map { message ->
                val sender = message.fromName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: message.fromEmail.trim().takeIf { it.isNotEmpty() }
                val subject = message.subject.trim().takeIf { it.isNotEmpty() }
                val snippet = message.snippet.trim().takeIf { it.isNotEmpty() }
                SyncNotificationItem(
                    payload = PushPayload(
                        target = PushMessageTarget(
                            messageId = message.id,
                            server = session.server,
                            email = session.email,
                            accountId = session.accountId
                        ),
                        subject = subject,
                        fromName = sender
                    ),
                    fallbackTitle = sender,
                    fallbackBody = snippet ?: subject
                )
            }
    }
}

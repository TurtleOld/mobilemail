package com.mobilemail.notifications

import com.mobilemail.data.preferences.SavedSession

internal data class ResolvedPushNotification(
    val payload: PushPayload,
    val fallbackTitle: String?
)

internal object MobileMailPushOrchestrator {
    fun resolvePendingPayloads(
        topic: String,
        envelopes: List<NtfyEnvelope>,
        savedSession: SavedSession? = null,
    ): List<ResolvedPushNotification> {
        val fallbackAccountId = NtfyTopicPattern.accountIdFromTopic(topic) ?: return emptyList()
        if (savedSession != null && savedSession.accountId != fallbackAccountId) {
            return emptyList()
        }
        return envelopes.mapNotNull { envelope ->
            if (envelope.topic.isNotBlank() && envelope.topic != topic) {
                return@mapNotNull null
            }
            val payload = PushNotificationParser.fromPayloadJson(envelope.message, fallbackAccountId)
                ?: return@mapNotNull null
            if (payload.target.accountId != fallbackAccountId) {
                return@mapNotNull null
            }
            val boundPayload = if (savedSession != null) {
                payload.copy(
                    target = payload.target.copy(
                        server = savedSession.server,
                        email = savedSession.email,
                        accountId = savedSession.accountId,
                    )
                )
            } else {
                payload
            }
            ResolvedPushNotification(
                payload = boundPayload,
                fallbackTitle = envelope.title
            )
        }
    }

    fun accountIdsForResubscribe(rawAccountIds: List<String>): List<String> {
        return rawAccountIds.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

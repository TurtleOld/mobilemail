package com.mobilemail.notifications

import com.mobilemail.data.preferences.NotificationPrivacyMode

internal class FakePushNotificationBoundary(
    override val packageName: String = "com.mobilemail",
    var hasPermission: Boolean = true,
    var notificationsEnabled: Boolean = true,
    var channelEnabled: Boolean = true
) : PushNotificationBoundary {
    private val active = linkedMapOf<Pair<String?, Int>, PushPayload>()

    val postedKeys = mutableListOf<Pair<String?, Int>>()
    val events = mutableListOf<String>()

    override fun ensureChannel() = Unit

    override fun hasPostNotificationsPermission(): Boolean = hasPermission

    override fun areNotificationsEnabled(): Boolean = notificationsEnabled

    override fun isChannelEnabled(): Boolean = channelEnabled

    override fun post(
        tag: String?,
        id: Int,
        payload: PushPayload,
        fallbackTitle: String?,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode
    ): Boolean {
        if (!hasPermission) return false
        val key = tag to id
        postedKeys += key
        active[key] = payload
        events += "post:${payload.target.messageId}"
        return true
    }

    override fun activeNotifications(): List<ActivePushNotification> {
        return active.keys.map { (tag, id) -> ActivePushNotification(packageName, tag, id) }
    }

    override fun cancel(tag: String?, id: Int) {
        active.remove(tag to id)
        events += "cancel:$tag:$id"
    }

    override fun cancelAll() {
        active.clear()
        events += "cancel-all"
    }

    fun activeMessageIds(): List<String> = active.values.map { it.target.messageId }
}

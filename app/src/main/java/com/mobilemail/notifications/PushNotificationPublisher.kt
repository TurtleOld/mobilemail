package com.mobilemail.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mobilemail.MainActivity
import com.mobilemail.R
import com.mobilemail.data.preferences.NotificationPrivacyMode

enum class PushPublishResult {
    PUBLISHED,
    SKIPPED_DISABLED,
    SKIPPED_NO_PERMISSION
}

internal data class ActivePushNotification(
    val packageName: String,
    val tag: String?,
    val id: Int
)

internal object PushNotificationIdentity {
    fun tagFor(accountId: String?): String? {
        return accountId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun idFor(messageId: String): Int = messageId.trim().hashCode()

    fun keysToCancel(
        activeNotifications: List<ActivePushNotification>,
        packageName: String,
        accountId: String
    ): List<ActivePushNotification> {
        val tag = tagFor(accountId) ?: return emptyList()
        return activeNotifications.filter { it.packageName == packageName && it.tag == tag }
    }
}

internal interface PushNotificationBoundary {
    val packageName: String

    fun ensureChannel()
    fun hasPostNotificationsPermission(): Boolean
    fun areNotificationsEnabled(): Boolean
    fun isChannelEnabled(): Boolean
    fun post(
        tag: String?,
        id: Int,
        payload: PushPayload,
        fallbackTitle: String?,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode
    ): Boolean
    fun activeNotifications(): List<ActivePushNotification>
    fun cancel(tag: String?, id: Int)
    fun cancelAll()
}

internal class PushNotificationDispatcher(
    private val boundary: PushNotificationBoundary
) {
    fun show(
        payload: PushPayload,
        fallbackTitle: String?,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode = NotificationPrivacyMode.SHOW_DETAILS
    ): PushPublishResult {
        if (privacyMode == NotificationPrivacyMode.DISABLED) {
            return PushPublishResult.SKIPPED_DISABLED
        }

        boundary.ensureChannel()
        return when {
            !boundary.hasPostNotificationsPermission() -> PushPublishResult.SKIPPED_NO_PERMISSION
            !boundary.areNotificationsEnabled() -> PushPublishResult.SKIPPED_DISABLED
            !boundary.isChannelEnabled() -> PushPublishResult.SKIPPED_DISABLED
            else -> {
                val posted = boundary.post(
                    tag = PushNotificationIdentity.tagFor(payload.target.accountId),
                    id = PushNotificationIdentity.idFor(payload.target.messageId),
                    payload = payload,
                    fallbackTitle = fallbackTitle,
                    fallbackBody = fallbackBody,
                    privacyMode = privacyMode
                )
                if (posted) PushPublishResult.PUBLISHED else PushPublishResult.SKIPPED_NO_PERMISSION
            }
        }
    }

    fun cancelForAccount(accountId: String) {
        val keys = PushNotificationIdentity.keysToCancel(
            activeNotifications = boundary.activeNotifications(),
            packageName = boundary.packageName,
            accountId = accountId
        )
        keys.forEach { key -> boundary.cancel(key.tag, key.id) }
    }

    fun cancelAll() {
        boundary.cancelAll()
    }
}

object PushNotificationPublisher {
    internal const val CHANNEL_ID = "mail_messages"

    fun ensureChannel(context: Context) {
        AndroidPushNotificationBoundary(context).ensureChannel()
    }

    fun show(
        context: Context,
        payload: PushPayload,
        fallbackTitle: String?,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode = NotificationPrivacyMode.SHOW_DETAILS,
    ): PushPublishResult {
        return dispatcher(context).show(payload, fallbackTitle, fallbackBody, privacyMode)
    }

    fun cancelForAccount(context: Context, accountId: String) {
        dispatcher(context).cancelForAccount(accountId)
    }

    fun cancelAll(context: Context) {
        dispatcher(context).cancelAll()
    }

    internal fun dispatcher(context: Context): PushNotificationDispatcher {
        return PushNotificationDispatcher(AndroidPushNotificationBoundary(context))
    }
}

private class AndroidPushNotificationBoundary(context: Context) : PushNotificationBoundary {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(NotificationManager::class.java)
    private val compat = NotificationManagerCompat.from(appContext)

    override val packageName: String = appContext.packageName

    override fun ensureChannel() {
        val manager = manager ?: return
        val channel = NotificationChannel(
            PushNotificationPublisher.CHANNEL_ID,
            appContext.getString(R.string.notification_channel_mail),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = appContext.getString(R.string.notification_channel_mail_description)
        }
        manager.createNotificationChannel(channel)
    }

    override fun hasPostNotificationsPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun areNotificationsEnabled(): Boolean {
        return compat.areNotificationsEnabled()
    }

    override fun isChannelEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val manager = manager ?: return true
        val channel = manager.getNotificationChannel(PushNotificationPublisher.CHANNEL_ID) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun post(
        tag: String?,
        id: Int,
        payload: PushPayload,
        fallbackTitle: String?,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val title = contentTitle(payload, fallbackTitle, privacyMode)
        val body = contentBody(payload, fallbackBody, privacyMode)

        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(PushNotificationParser.EXTRA_MESSAGE_ID, payload.target.messageId)
            payload.target.accountId?.let { putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, it) }
            payload.target.server?.let { putExtra(PushNotificationParser.EXTRA_SERVER, it) }
            payload.target.email?.let { putExtra(PushNotificationParser.EXTRA_EMAIL, it) }
        }

        val pendingIntent = PendingIntent.getActivity(
            appContext,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, PushNotificationPublisher.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(visibilityFor(privacyMode))
            .setPublicVersion(publicVersion())
            .build()

        compat.notify(tag, id, notification)
        return true
    }

    override fun activeNotifications(): List<ActivePushNotification> {
        val manager = manager ?: return emptyList()
        return manager.activeNotifications.map { statusBarNotification ->
            ActivePushNotification(
                packageName = statusBarNotification.packageName,
                tag = statusBarNotification.tag,
                id = statusBarNotification.id
            )
        }
    }

    override fun cancel(tag: String?, id: Int) {
        compat.cancel(tag, id)
    }

    override fun cancelAll() {
        compat.cancelAll()
    }

    private fun contentTitle(
        payload: PushPayload,
        fallbackTitle: String?,
        privacyMode: NotificationPrivacyMode
    ): String {
        if (privacyMode == NotificationPrivacyMode.PRIVATE_CONTENT) {
            return appContext.getString(R.string.notification_new_message_title)
        }

        return payload.fromName
            ?: fallbackTitle
            ?: appContext.getString(R.string.notification_new_message_title)
    }

    private fun contentBody(
        payload: PushPayload,
        fallbackBody: String?,
        privacyMode: NotificationPrivacyMode
    ): String {
        if (privacyMode == NotificationPrivacyMode.PRIVATE_CONTENT) {
            return appContext.getString(R.string.notification_new_message_body)
        }

        return payload.subject
            ?: fallbackBody
            ?: appContext.getString(R.string.notification_new_message_body)
    }

    private fun visibilityFor(privacyMode: NotificationPrivacyMode): Int {
        return if (privacyMode == NotificationPrivacyMode.HIDE_ON_LOCK_SCREEN) {
            NotificationCompat.VISIBILITY_SECRET
        } else {
            NotificationCompat.VISIBILITY_PRIVATE
        }
    }

    private fun publicVersion(): android.app.Notification {
        return NotificationCompat.Builder(appContext, PushNotificationPublisher.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(appContext.getString(R.string.notification_new_message_title))
            .setContentText(appContext.getString(R.string.notification_new_message_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }
}

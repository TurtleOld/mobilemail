package com.mobilemail.notifications

import android.content.Context

internal class NtfyPushStateCleaner(
    private val cursorStore: NtfyCursorStore,
    private val notificationDispatcher: PushNotificationDispatcher
) {
    suspend fun clearAccount(accountId: String) {
        NtfyPushStateLock.withLock {
            cursorStore.clear(NtfyTopics.forAccount(accountId))
            notificationDispatcher.cancelForAccount(accountId)
        }
    }

    suspend fun clearAll() {
        NtfyPushStateLock.withLock {
            cursorStore.clearAll()
            notificationDispatcher.cancelAll()
        }
    }

    companion object {
        fun forContext(context: Context): NtfyPushStateCleaner {
            val appContext = context.applicationContext
            return NtfyPushStateCleaner(
                cursorStore = NtfyCursorStore(SharedPreferencesNtfyCursorPreferences.forContext(appContext)),
                notificationDispatcher = PushNotificationPublisher.dispatcher(appContext)
            )
        }
    }
}

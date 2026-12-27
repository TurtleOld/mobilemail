package com.mobilemail.notifications

import android.content.Context

internal class NtfyPushStateCleaner(
    private val cursorStore: NtfyCursorStore,
    private val notificationDispatcher: PushNotificationDispatcher,
    private val clearCredentials: () -> Unit = {}
) {
    suspend fun clearAccount(accountId: String) {
        NtfyPushStateLock.withLock {
            cursorStore.clear(NtfyTopicPattern.forAccount(accountId))
            notificationDispatcher.cancelForAccount(accountId)
            clearCredentials()
        }
    }

    suspend fun clearAll() {
        NtfyPushStateLock.withLock {
            cursorStore.clearAll()
            notificationDispatcher.cancelAll()
            clearCredentials()
        }
    }

    companion object {
        fun forContext(context: Context): NtfyPushStateCleaner {
            val appContext = context.applicationContext
            return NtfyPushStateCleaner(
                cursorStore = NtfyCursorStore(SharedPreferencesNtfyCursorPreferences.forContext(appContext)),
                notificationDispatcher = PushNotificationPublisher.dispatcher(appContext),
                clearCredentials = { PushCredentialsStore(appContext).clear() }
            )
        }
    }
}

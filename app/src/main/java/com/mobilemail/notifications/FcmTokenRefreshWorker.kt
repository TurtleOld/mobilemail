package com.mobilemail.notifications

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.PushTransportMode
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.util.LogRedactor

/**
 * Обновляет FCM-токен в `mailclient` через `PUT /api/push/fcm/register`
 * без пересоздания `PushSubscription` в Stalwart.
 */
class FcmTokenRefreshWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val target = resolveRefreshTarget() ?: return Result.success()
        return try {
            val accessToken = MailClientFactory.create(
                application = applicationContext,
                server = target.session.server,
                email = target.session.email,
                accountId = target.session.accountId
            ).getValidAccessToken()
            FcmRelayClient()
                .updateToken(
                    relayBaseUrl = target.relayUrl,
                    accessToken = accessToken,
                    channelId = target.channelId,
                    fcmToken = target.fcmToken
                )
                .onFailure { error ->
                    Log.w(TAG, "FCM token update failed: ${LogRedactor.redact(error.message)}")
                }
                .getOrThrow()
            Result.success()
        } catch (error: Exception) {
            Log.w(TAG, "FCM token refresh retry: ${LogRedactor.redact(error.message)}")
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    private suspend fun resolveRefreshTarget(): RefreshTarget? {
        val fcmToken = inputData.getString(KEY_FCM_TOKEN)?.trim().orEmpty()
        val preferencesManager = PreferencesManager(applicationContext)
        val isFcmMode = fcmToken.isNotEmpty() &&
            preferencesManager.getPushTransportMode() == PushTransportMode.FCM_RELAY
        if (!isFcmMode) return null

        val channelId = preferencesManager.getFcmChannelId()
        val relayUrl = preferencesManager.getFcmRelayUrl()
        val session = preferencesManager.getSavedSession()
        return if (channelId != null && relayUrl != null && session != null) {
            RefreshTarget(fcmToken = fcmToken, channelId = channelId, relayUrl = relayUrl, session = session)
        } else {
            null
        }
    }

    private data class RefreshTarget(
        val fcmToken: String,
        val channelId: String,
        val relayUrl: String,
        val session: SavedSession
    )

    companion object {
        private const val TAG = "FcmTokenRefreshWorker"
        private const val UNIQUE_NAME = "fcm-token-refresh"
        private const val KEY_FCM_TOKEN = "fcm_token"
        private const val MAX_RETRIES = 2

        fun scheduleNow(context: Context, fcmToken: String) {
            val trimmed = fcmToken.trim()
            if (trimmed.isEmpty()) return
            val request = OneTimeWorkRequestBuilder<FcmTokenRefreshWorker>()
                .setInputData(Data.Builder().putString(KEY_FCM_TOKEN, trimmed).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}

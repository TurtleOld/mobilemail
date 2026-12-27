package com.mobilemail.notifications

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mobilemail.data.sync.MailSyncWorker
import com.mobilemail.util.LogRedactor
import kotlinx.coroutines.runBlocking

class MobileMailFirebaseMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data[DATA_KEY_TYPE] != DATA_TYPE_JMAP_STATE_CHANGE) {
            return
        }
        runBlocking {
            MailSyncWorker.scheduleNow(applicationContext)
        }
    }

    override fun onNewToken(token: String) {
        Log.d(TAG, "FCM token refreshed: ${LogRedactor.redact("token=$token")}")
        FcmTokenRefreshWorker.scheduleNow(applicationContext, token)
    }

    companion object {
        private const val TAG = "MobileMailFCM"
        internal const val DATA_KEY_TYPE = "type"
        internal const val DATA_TYPE_JMAP_STATE_CHANGE = "jmap_state_change"
    }
}

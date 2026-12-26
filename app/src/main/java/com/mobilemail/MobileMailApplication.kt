package com.mobilemail

import android.app.Application
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.sync.MailSyncWorkPolicy
import com.mobilemail.data.sync.MailSyncWorker
import com.mobilemail.data.sync.OfflineQueueWorker
import com.mobilemail.data.sync.TokenRefreshWorker
import com.mobilemail.notifications.PushNotificationPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MobileMailApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        TokenRefreshWorker.schedulePeriodic(this)
        applicationScope.launch {
            val interval = runCatching {
                PreferencesManager(this@MobileMailApplication).getSyncIntervalMinutes()
            }.getOrDefault(MailSyncWorkPolicy.PERIODIC_INTERVAL_MINUTES)
            MailSyncWorker.schedulePeriodic(this@MobileMailApplication, intervalMinutes = interval)
        }
        OfflineQueueWorker.schedulePeriodic(this)
        PushNotificationPublisher.ensureChannel(this)
    }
}

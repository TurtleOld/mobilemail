package com.mobilemail.data.sync

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.jmap.OAuthTokenExpiredException
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.PushTransportMode
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.notifications.NtfyClient
import com.mobilemail.notifications.PushCredentialsStore
import com.mobilemail.util.LogRedactor

data class MailSyncSummary(
    val syncedCount: Int,
    val failedCount: Int,
    val skippedCount: Int
)

class MailSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val summary = syncSavedAccounts(applicationContext as Application)
        return resolveResult(summary)
    }

    private suspend fun syncSavedAccounts(application: Application): MailSyncSummary {
        val preferencesManager = PreferencesManager(application)
        val database = AppDatabase.getInstance(application)
        val session = preferencesManager.getSavedSession()
            ?: return MailSyncSummary(syncedCount = 0, failedCount = 0, skippedCount = 0)
        pollDirectNtfyIfEnabled(application, preferencesManager)
        return syncSession(application, database, session)
    }

    private suspend fun pollDirectNtfyIfEnabled(
        application: Application,
        preferencesManager: PreferencesManager
    ) {
        runCatching {
            if (preferencesManager.getPushTransportMode() != PushTransportMode.NTFY_DIRECT) {
                return
            }
            val ntfyServerUrl = preferencesManager.getNtfyServerUrl() ?: return
            val topic = preferencesManager.getNtfyTopic() ?: return
            val pushToken = PushCredentialsStore(application).getNtfyToken()
            val ntfyClient = NtfyClient(application)
            val events = ntfyClient.fetchDirectNtfyMessages(
                ntfyServerUrl = ntfyServerUrl,
                topic = topic,
                pushToken = pushToken
            )
            events.lastOrNull()?.id?.takeIf { it.isNotBlank() }?.let { lastEventId ->
                ntfyClient.acknowledgeDirect(topic, lastEventId)
            }
        }.onFailure { error ->
            Log.w("MailSyncWorker", "Direct ntfy poll failed: ${LogRedactor.redact(error.message)}")
        }
    }

    private suspend fun syncSession(
        application: Application,
        database: AppDatabase,
        session: SavedSession
    ): MailSyncSummary {
        return try {
            val client = MailClientFactory.create(
                application = application,
                server = session.server,
                email = session.email,
                accountId = session.accountId
            )
            val repository = MailRepository(
                jmapClient = client,
                messageDao = database.messageDao(),
                folderDao = database.folderDao(),
                pendingOperationDao = database.pendingOperationDao(),
                localAccountId = LocalAccountIdentity.of(session.server, session.email),
                syncStateDao = database.syncStateDao(),
                runInTransaction = { block -> database.withTransaction(block) }
            )
            repository.syncChanges().getOrThrow()
            MailSyncSummary(syncedCount = 1, failedCount = 0, skippedCount = 0)
        } catch (error: OAuthTokenExpiredException) {
            Log.w("MailSyncWorker", "Skipping mail sync for expired session")
            MailSyncSummary(syncedCount = 0, failedCount = 0, skippedCount = 1)
        } catch (error: Exception) {
            Log.e("MailSyncWorker", "Failed to sync mail", error)
            MailSyncSummary(syncedCount = 0, failedCount = 1, skippedCount = 0)
        }
    }

    companion object {
        private val oneTimeScheduler = workManagerOneTimeScheduler(
            MailSyncWorkPolicy::buildOneTimeWorkRequest
        )

        internal fun resolveResult(summary: MailSyncSummary): Result {
            return if (summary.failedCount > 0) Result.retry() else Result.success()
        }

        suspend fun scheduleNow(context: Context): Boolean {
            val uniqueName = MailSyncWorkPolicy.UNIQUE_ONE_TIME
            val policy = MailSyncWorkPolicy.oneTimeExistingWorkPolicy()
            return oneTimeScheduler.scheduleWithFallback(
                target = context,
                uniqueName = uniqueName,
                policy = policy
            ) {
                enqueueWorkManagerOneTimeWork(
                    context = context,
                    uniqueName = uniqueName,
                    policy = policy,
                    buildRequest = MailSyncWorkPolicy::buildOneTimeWorkRequest
                )
            }
        }

        fun schedulePeriodic(
            context: Context,
            intervalMinutes: Long = MailSyncWorkPolicy.PERIODIC_INTERVAL_MINUTES,
            updateExisting: Boolean = false
        ) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                MailSyncWorkPolicy.UNIQUE_PERIODIC,
                MailSyncWorkPolicy.periodicExistingWorkPolicy(updateExisting),
                MailSyncWorkPolicy.buildPeriodicWorkRequest(intervalMinutes)
            )
        }
    }
}

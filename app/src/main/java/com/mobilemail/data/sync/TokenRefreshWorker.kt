package com.mobilemail.data.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.jmap.SessionResetDuringRefreshException
import com.mobilemail.data.oauth.OAuthRefreshFailure
import com.mobilemail.data.oauth.OAuthRefreshFailureClassifier
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.oauth.isAmbiguousRefreshTransportFailure
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.security.WipeEpoch
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

data class TokenRefreshSummary(
    val refreshedCount: Int,
    val failedCount: Int,
    val skippedCount: Int
)

class TokenRefreshWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val summary = refreshSavedAccounts(applicationContext)
        return resolveResult(summary)
    }

    private suspend fun refreshSavedAccounts(context: Context): TokenRefreshSummary {
        val appContext = context.applicationContext
        val preferencesManager = PreferencesManager(appContext)
        val tokenStore = TokenStore(appContext)
        val session = preferencesManager.getSavedSession()
            ?: return TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 0)
        return refreshSession(tokenStore, session)
    }

    private suspend fun refreshSession(
        tokenStore: TokenStore,
        session: SavedSession
    ): TokenRefreshSummary {
        val stored = tokenStore.getTokens(session.server, session.email)
        if (!shouldRefresh(stored, System.currentTimeMillis())) {
            return TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 1)
        }

        val startEpoch = WipeEpoch.current()
        return try {
            val client = MailClientFactory.create(
                application = applicationContext,
                server = session.server,
                email = session.email,
                accountId = session.accountId
            )
            client.getValidAccessToken(REFRESH_WINDOW_MILLIS)
            TokenRefreshSummary(refreshedCount = 1, failedCount = 0, skippedCount = 0)
        } catch (error: CancellationException) {
            throw error
        } catch (_: SessionResetDuringRefreshException) {
            TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 1)
        } catch (error: Exception) {
            if (!WipeEpoch.isCurrent(startEpoch)) {
                TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 1)
            } else {
                handleRefreshFailure(error)
            }
        }
    }

    /**
     * Тот же шов классификации, что использует [com.mobilemail.data.jmap.JmapOAuthClient].
     * Удаление токенов выполняется централизованно в [com.mobilemail.data.jmap.JmapOAuthClient]
     * внутри `WipeEpoch.withWriteGuard`. При потере ответа уже отправленного refresh
     * (неоднозначный [IOException]) слепой `Result.retry()` не выполняется, чтобы не
     * спровоцировать повторную отправку ротированного refresh-токена.
     */
    private fun handleRefreshFailure(error: Exception): TokenRefreshSummary {
        Log.e("TokenRefreshWorker", "Failed to refresh OAuth token", error)
        if (isAmbiguousRefreshFailure(error)) {
            return TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 1)
        }
        return when (OAuthRefreshFailureClassifier.classify(error)) {
            is OAuthRefreshFailure.TerminalAuthFailure -> {
                TokenRefreshSummary(refreshedCount = 0, failedCount = 0, skippedCount = 1)
            }
            is OAuthRefreshFailure.Transient -> {
                TokenRefreshSummary(refreshedCount = 0, failedCount = 1, skippedCount = 0)
            }
        }
    }

    companion object {
        private val REFRESH_WINDOW_MILLIS = TimeUnit.MINUTES.toMillis(TokenRefreshWorkPolicy.REFRESH_WINDOW_MINUTES)

        internal fun isAmbiguousRefreshFailure(error: Throwable): Boolean =
            isAmbiguousRefreshTransportFailure(error)

        internal fun shouldRefresh(stored: StoredToken?, nowMillis: Long): Boolean {
            if (stored == null || stored.refreshToken.isNullOrBlank() || stored.refreshOutcomeUnknown) return false
            val expiresAt = stored.expiresAt ?: return true
            return expiresAt - nowMillis <= REFRESH_WINDOW_MILLIS
        }

        internal fun resolveResult(summary: TokenRefreshSummary): Result {
            return if (summary.failedCount > 0) Result.retry() else Result.success()
        }

        fun schedulePeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                TokenRefreshWorkPolicy.UNIQUE_PERIODIC,
                TokenRefreshWorkPolicy.periodicExistingWorkPolicy(),
                TokenRefreshWorkPolicy.buildPeriodicWorkRequest()
            )
        }
    }
}

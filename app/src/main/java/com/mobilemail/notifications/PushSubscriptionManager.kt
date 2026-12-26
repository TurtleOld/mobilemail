package com.mobilemail.notifications

import android.content.Context
import android.util.Log
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.util.LogRedactor

/**
 * Управляет регистрацией и удалением JMAP `PushSubscription/set`
 * для UnifiedPush и пользовательского ntfy без зависимости от Firebase.
 */
object PushSubscriptionManager {
    private const val TAG = "PushSubManager"
    private const val DEVICE_CLIENT_ID_PREFIX = "mobilemail-android-"

    fun buildNtfyEndpointUrl(ntfyServerUrl: String, topic: String): String {
        val base = OAuthOriginValidator.requireHttpsOrigin(ntfyServerUrl, "ntfyServerUrl")
        val portPart = if (base.port != okhttp3.HttpUrl.defaultPort(base.scheme)) ":${base.port}" else ""
        val path = base.encodedPath.trimEnd('/')
        val cleanTopic = topic.trim()
        require(cleanTopic.isNotEmpty()) { "ntfy topic must not be blank" }
        return "${base.scheme}://${base.host}$portPart$path/$cleanTopic"
    }

    suspend fun register(
        jmapApi: JmapApi,
        accountId: String,
        endpointUrl: String,
        previousSubscriptionId: String? = null,
        saveSubscriptionId: suspend (String) -> Unit
    ): Result<String> {
        val validated = runCatching {
            OAuthOriginValidator.requireHttpsOrigin(endpointUrl, "pushEndpointUrl").toString()
        }.getOrElse { return Result.failure(it) }

        if (!previousSubscriptionId.isNullOrBlank()) {
            jmapApi.destroyPushSubscription(previousSubscriptionId)
        }

        val deviceClientId = "$DEVICE_CLIENT_ID_PREFIX$accountId"
        return jmapApi.setPushSubscription(
            deviceClientId = deviceClientId,
            url = validated
        ).onSuccess { newId ->
            saveSubscriptionId(newId)
        }.onFailure { error ->
            Log.w(TAG, "PushSubscription/set failed: ${LogRedactor.redact(error.message)}")
        }
    }

    suspend fun unregisterBestEffort(
        context: Context,
        preferencesManager: PreferencesManager
    ) {
        val subscriptionId = preferencesManager.getJmapPushSubscriptionId() ?: return
        val session = preferencesManager.getSavedSession() ?: return
        runCatching {
            val client = MailClientFactory.create(
                application = context.applicationContext,
                server = session.server,
                email = session.email,
                accountId = session.accountId
            )
            client.destroyPushSubscription(subscriptionId)
        }.onFailure { error ->
            Log.w(TAG, "PushSubscription destroy skipped: ${LogRedactor.redact(error.message)}")
        }
        preferencesManager.setJmapPushSubscriptionId(null)
    }
}

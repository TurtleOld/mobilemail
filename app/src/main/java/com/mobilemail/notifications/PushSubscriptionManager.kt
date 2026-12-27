package com.mobilemail.notifications

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.jmap.MailClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.util.LogRedactor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.SecureRandom
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Управляет регистрацией и удалением JMAP `PushSubscription/set`
 * для FCM Relay, UnifiedPush и пользовательского ntfy.
 */
object PushSubscriptionManager {
    private const val TAG = "PushSubManager"
    private const val DEVICE_CLIENT_ID_PREFIX = "mobilemail-android-"
    private const val RANDOM_TOPIC_BYTES = 32
    private const val RANDOM_TOPIC_PREFIX = "mm-"
    private val secureRandom = SecureRandom()

    fun generateHighEntropyTopic(): String {
        val bytes = ByteArray(RANDOM_TOPIC_BYTES)
        secureRandom.nextBytes(bytes)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return "$RANDOM_TOPIC_PREFIX$encoded"
    }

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

    @Suppress("LongParameterList")
    suspend fun registerFcmRelay(
        jmapApi: JmapApi,
        accountId: String,
        relayBaseUrl: String,
        accessToken: String,
        previousChannelId: String? = null,
        previousSubscriptionId: String? = null,
        fcmRelayClient: FcmRelayClient = FcmRelayClient(),
        fetchFcmToken: suspend () -> String = ::fetchFirebaseMessagingToken,
        saveChannelId: suspend (String) -> Unit,
        saveSubscriptionId: suspend (String) -> Unit
    ): Result<FcmRelayRegistration> = runCatching {
        val validatedRelayUrl = OAuthOriginValidator.requireHttpsOrigin(relayBaseUrl, "fcmRelayUrl").toString()
        val fcmToken = fetchFcmToken()
        val registration = fcmRelayClient.register(
            relayBaseUrl = validatedRelayUrl,
            accessToken = accessToken,
            fcmToken = fcmToken,
            channelId = previousChannelId
        ).getOrThrow()

        saveChannelId(registration.channelId)
        register(
            jmapApi = jmapApi,
            accountId = accountId,
            endpointUrl = registration.hookUrl,
            previousSubscriptionId = previousSubscriptionId,
            saveSubscriptionId = saveSubscriptionId
        ).getOrThrow()

        registration
    }.onFailure { error ->
        Log.w(TAG, "FCM relay setup failed: ${LogRedactor.redact(error.message)}")
    }

    suspend fun unregisterBestEffort(
        context: Context,
        preferencesManager: PreferencesManager,
        fcmRelayClient: FcmRelayClient = FcmRelayClient()
    ) {
        val subscriptionId = preferencesManager.getJmapPushSubscriptionId()
        val channelId = preferencesManager.getFcmChannelId()
        val relayUrl = preferencesManager.getFcmRelayUrl()
        val session = preferencesManager.getSavedSession()
        val hasFcmRegistration = !channelId.isNullOrBlank() && !relayUrl.isNullOrBlank()
        val hasRemoteSubscription = !subscriptionId.isNullOrBlank() || hasFcmRegistration

        if (session != null && hasRemoteSubscription) {
            val client = runCatching {
                MailClientFactory.create(
                    application = context.applicationContext,
                    server = session.server,
                    email = session.email,
                    accountId = session.accountId
                )
            }.onFailure { error ->
                Log.w(TAG, "MailClientFactory unavailable for push unregister: ${LogRedactor.redact(error.message)}")
            }.getOrNull()

            if (client != null && !subscriptionId.isNullOrBlank()) {
                runCatching {
                    client.destroyPushSubscription(subscriptionId)
                }.onFailure { error ->
                    Log.w(TAG, "PushSubscription destroy skipped: ${LogRedactor.redact(error.message)}")
                }
            }

            if (client != null && hasFcmRegistration) {
                runCatching {
                    val accessToken = client.getValidAccessToken()
                    fcmRelayClient.unregister(relayUrl.orEmpty(), accessToken, channelId.orEmpty()).getOrThrow()
                }.onFailure { error ->
                    Log.w(TAG, "FCM relay unregister skipped: ${LogRedactor.redact(error.message)}")
                }
            }
        }

        if (!subscriptionId.isNullOrBlank()) {
            preferencesManager.setJmapPushSubscriptionId(null)
        }
        if (!channelId.isNullOrBlank()) {
            preferencesManager.setFcmChannelId(null)
        }
    }

    internal suspend fun fetchFirebaseMessagingToken(): String {
        check(isFirebaseInitialized()) { "FirebaseApp is not initialized" }
        return suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    if (continuation.isActive) {
                        if (token.isNullOrBlank()) {
                            continuation.resumeWithException(IllegalStateException("FCM returned empty token"))
                        } else {
                            continuation.resume(token)
                        }
                    }
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
        }
    }

    private fun isFirebaseInitialized(): Boolean = runCatching {
        val firebaseAppClass = Class.forName("com.google.firebase.FirebaseApp")
        val getInstance = firebaseAppClass.getMethod("getInstance")
        getInstance.invoke(null) != null
    }.getOrDefault(false)
}

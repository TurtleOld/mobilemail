package com.mobilemail.notifications

import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.mobilemail.BuildConfig
import java.security.SecureRandom
import java.util.Base64

object NtfyTopics {
    private const val TAG = "NtfyTopics"
    private const val RANDOM_TOPIC_BYTES = 32
    private const val RANDOM_TOPIC_PREFIX = "mm-"
    private val secureRandom = SecureRandom()
    private val topicPattern = BuildConfig.NTFY_TOPIC_PATTERN.ifBlank { "homemail-user-{accountId}" }
    private val supportedMarkers = listOf("{accountId}", "{user}")

    fun generateHighEntropyTopic(): String {
        val bytes = ByteArray(RANDOM_TOPIC_BYTES)
        secureRandom.nextBytes(bytes)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return "$RANDOM_TOPIC_PREFIX$encoded"
    }

    fun forAccount(accountId: String): String {
        val marker = topicMarker() ?: return topicPattern
        return topicPattern.replace(marker, accountId)
    }

    fun accountIdFromTopic(topic: String): String? {
        val marker = topicMarker() ?: return null
        val markerIndex = topicPattern.indexOf(marker)
        if (markerIndex < 0) return null

        val prefix = topicPattern.substring(0, markerIndex)
        val suffix = topicPattern.substring(markerIndex + marker.length)
        if (!topic.startsWith(prefix) || !topic.endsWith(suffix)) {
            return null
        }

        return topic.removePrefix(prefix).removeSuffix(suffix).takeIf { it.isNotBlank() }
    }

    fun isTopicAllowedForAccounts(topic: String, accountIds: Collection<String>): Boolean {
        val accountId = accountIdFromTopic(topic) ?: return false
        return accountIds.any { it == accountId }
    }

    fun subscribe(accountId: String) {
        if (BuildConfig.MOBILE_PUSH_PROXY_URL.isBlank()) return
        if (!isFirebaseInitialized()) return
        runCatching {
            FirebaseMessaging.getInstance().subscribeToTopic(forAccount(accountId))
        }.onFailure { error ->
            Log.d(TAG, "Firebase topic subscribe unavailable: ${error.javaClass.simpleName}")
        }
    }

    fun unsubscribe(accountId: String) {
        if (BuildConfig.MOBILE_PUSH_PROXY_URL.isBlank()) return
        if (!isFirebaseInitialized()) return
        runCatching {
            FirebaseMessaging.getInstance().unsubscribeFromTopic(forAccount(accountId))
        }.onFailure { error ->
            Log.d(TAG, "Firebase topic unsubscribe unavailable: ${error.javaClass.simpleName}")
        }
    }

    private fun isFirebaseInitialized(): Boolean = runCatching {
        val firebaseAppClass = Class.forName("com.google.firebase.FirebaseApp")
        val getInstance = firebaseAppClass.getMethod("getInstance")
        getInstance.invoke(null) != null
    }.getOrDefault(false)

    private fun topicMarker(): String? {
        return supportedMarkers.firstOrNull { topicPattern.contains(it) }
    }
}

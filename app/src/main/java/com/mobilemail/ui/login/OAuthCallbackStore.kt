package com.mobilemail.ui.login

import android.content.Intent
import com.mobilemail.data.oauth.OAuthPkceClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object OAuthCallbackStore {
    private val _pendingCallbackUri = MutableStateFlow<String?>(null)
    val pendingCallbackUri: StateFlow<String?> = _pendingCallbackUri.asStateFlow()

    fun publishFromIntent(
        intent: Intent?,
        expectedRedirectUri: String = OAuthPkceClient.DEFAULT_REDIRECT_URI
    ): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val uri = intent.data?.toString() ?: return false
        if (!OAuthPkceClient.isMatchingRedirectUri(uri, expectedRedirectUri)) return false
        _pendingCallbackUri.value = uri
        return true
    }

    fun consume(): String? {
        val current = _pendingCallbackUri.value
        _pendingCallbackUri.value = null
        return current
    }

    fun clear() {
        _pendingCallbackUri.value = null
    }
}

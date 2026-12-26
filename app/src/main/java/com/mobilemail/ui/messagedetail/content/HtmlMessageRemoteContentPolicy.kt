package com.mobilemail.ui.messagedetail.content

import android.net.Uri
import java.util.Locale

internal object HtmlMessageRemoteContentPolicy {
    val remoteImageDomainAllowlist: Set<String> = emptySet()

    fun settingsFor(blockRemoteLoads: Boolean): WebViewRemoteContentSettings {
        return when (blockRemoteLoads) {
            true -> WebViewRemoteContentSettings(
                mode = RemoteImageMode.BlockAll,
                blockNetworkImages = true,
                blockNetworkLoads = true
            )
            false -> WebViewRemoteContentSettings(
                mode = RemoteImageMode.AllowAllAfterUserConsent,
                blockNetworkImages = false,
                blockNetworkLoads = false
            )
        }
    }

    fun shouldAllowRequest(
        uri: Uri?,
        isForMainFrame: Boolean,
        blockRemoteLoads: Boolean,
    ): Boolean = shouldAllowRequest(
        scheme = uri?.scheme,
        isForMainFrame = isForMainFrame,
        blockRemoteLoads = blockRemoteLoads
    )

    fun shouldAllowRequest(
        scheme: String?,
        isForMainFrame: Boolean,
        blockRemoteLoads: Boolean,
    ): Boolean {
        val normalizedScheme = scheme?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (isForMainFrame && (normalizedScheme == "about" || normalizedScheme == "data")) {
            return true
        }
        return when (normalizedScheme) {
            "data" -> true
            "https", "http" -> !blockRemoteLoads
            else -> false
        }
    }
}

internal data class WebViewRemoteContentSettings(
    val mode: RemoteImageMode,
    val blockNetworkImages: Boolean,
    val blockNetworkLoads: Boolean,
)

internal enum class RemoteImageMode {
    BlockAll,
    AllowAllAfterUserConsent,
}

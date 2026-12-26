package com.mobilemail.ui.messagedetail.content

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mobilemail.R
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.delay

@Composable
internal fun HtmlMessageWebView(
    contentKey: String,
    htmlDocument: String,
    isExpandedLayout: Boolean,
    blockRemoteLoads: Boolean,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
    inlineImages: Map<String, InlineImageSource> = emptyMap(),
) {
    val (minHeight, defaultHeight) = rememberHtmlWebViewHeightDefaults()
    var webViewHeight by remember(contentKey) { mutableStateOf(defaultHeight) }
    var isLoading by remember(contentKey) { mutableStateOf(true) }
    val currentBlockRemoteLoads by rememberUpdatedState(blockRemoteLoads)
    val currentInlineImages by rememberUpdatedState(inlineImages)
    val currentContentKey by rememberUpdatedState(contentKey)
    val currentOnMeasuredHeight by rememberUpdatedState<(Dp) -> Unit> { measured ->
        webViewHeight = measured
    }
    val currentOnFinishedLoading by rememberUpdatedState<() -> Unit> {
        isLoading = false
    }
    val webContentDescription = stringResource(R.string.html_content_description)

    LaunchedEffect(contentKey) {
        isLoading = true
        delay(2_500)
        if (isLoading) {
            isLoading = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = webContentDescription }
    ) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            val webView = view ?: return
                            val loadKey = currentContentKey
                            if (webView.tag != loadKey) return
                            HtmlWebViewHeightMeasurer.scheduleHeightMeasurement(webView) { measured ->
                                if (webView.tag == loadKey) {
                                    currentOnMeasuredHeight(measured)
                                }
                            }
                            currentOnFinishedLoading()
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val req = request ?: return blockedWebResourceResponse()
                            val requestUrl = req.url?.toString()
                            if (HtmlInlineImageResolver.isContentIdUrl(requestUrl)) {
                                return inlineImageResponse(requestUrl, currentInlineImages)
                            }
                            return if (
                                HtmlMessageRemoteContentPolicy.shouldAllowRequest(
                                    uri = req.url,
                                    isForMainFrame = req.isForMainFrame,
                                    blockRemoteLoads = currentBlockRemoteLoads
                                )
                            ) {
                                null
                            } else {
                                blockedWebResourceResponse()
                            }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            if (request != null && shouldOpenExternalUri(request)) {
                                openExternalUriSafely(ctx, request.url)
                            }
                            return true
                        }
                    }
                    HtmlMessageWebViewPolicy.applySettings(
                        webView = this,
                        isExpandedLayout = isExpandedLayout,
                        blockRemoteLoads = currentBlockRemoteLoads,
                        isDarkTheme = isDarkTheme
                    )
                    tag = contentKey
                    HtmlMessageWebViewLoader.load(this, htmlDocument)
                }
            },
            update = { webView ->
                HtmlMessageWebViewPolicy.updateRemoteContentBlocking(
                    webView = webView,
                    blockRemoteLoads = blockRemoteLoads,
                    reloadIfUnblocked = false
                )
                HtmlMessageWebViewPolicy.applyDarkContentSupport(webView, isDarkTheme)
                if (webView.tag != contentKey) {
                    webView.tag = contentKey
                    isLoading = true
                    webViewHeight = defaultHeight
                    HtmlMessageWebViewLoader.load(webView, htmlDocument)
                }
            },
            onRelease = { webView ->
                disposeMessageWebView(webView)
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .height(webViewHeight)
        )

        if (isLoading) {
            HtmlLoadingPlaceholder(minHeight = minHeight)
        }
    }
}

private fun inlineImageResponse(
    url: String?,
    sources: Map<String, InlineImageSource>
): WebResourceResponse {
    val source = HtmlInlineImageResolver.resolve(url, sources)
        ?: return blockedWebResourceResponse()
    val file = File(source.filePath)
    if (!file.isFile || !file.canRead()) return blockedWebResourceResponse()
    return runCatching {
        WebResourceResponse(
            source.mimeType,
            null,
            200,
            "OK",
            mapOf(
                "Cache-Control" to "no-store",
                "X-Content-Type-Options" to "nosniff"
            ),
            file.inputStream()
        )
    }.getOrElse { blockedWebResourceResponse() }
}

private fun blockedWebResourceResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0))
)

private fun disposeMessageWebView(webView: WebView) {
    webView.stopLoading()
    webView.clearHistory()
    webView.clearCache(true)
    webView.loadUrl("about:blank")
    webView.removeAllViews()
    webView.webViewClient = WebViewClient()
    webView.destroy()
}

/**
 * Returns whether an intercepted navigation may open an external app.
 *
 * Only https/http/mailto links initiated by a user gesture are allowed, so
 * content-driven navigations cannot leave the application.
 */
internal fun shouldOpenExternalUri(request: WebResourceRequest?): Boolean =
    request?.hasGesture() == true && isAllowedExternalUri(request.url)

@Composable
private fun HtmlLoadingPlaceholder(minHeight: Dp) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight.coerceAtLeast(220.dp)),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.html_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

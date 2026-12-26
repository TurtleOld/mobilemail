package com.mobilemail.ui.messagedetail.content

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.R
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.ui.messagedetail.ClickableTextWithLinks

@Composable
internal fun MessageBodySection(
    accountKey: String,
    message: MessageDetail,
    isExpandedLayout: Boolean,
    modifier: Modifier = Modifier,
    inlineFiles: Map<String, String> = emptyMap(),
) {
    val context = LocalContext.current
    val preferencesManager = remember(context) { PreferencesManager(context) }
    val blockRemoteContent by preferencesManager.blockRemoteContent.collectAsStateWithLifecycle(initialValue = true)
    var allowRemoteContentForMessage by remember(accountKey, message.id) {
        mutableStateOf(RemoteContentAllowanceStore.isAllowed(accountKey, message.id))
    }

    Column(modifier = modifier.fillMaxWidth()) {
        message.body.html?.let { html ->
            val sanitizedHtml = remember(message.id, html) { sanitizeHtmlForWebView(html) }
            val hasRemoteContent = remember(sanitizedHtml) { hasExternalRemoteContent(sanitizedHtml) }
            val blockRemoteLoads = blockRemoteContent && !allowRemoteContentForMessage
            val adaptedHtml = remember(sanitizedHtml, blockRemoteLoads) {
                HtmlDocumentComposer.composeResponsiveDocument(
                    sourceHtml = sanitizedHtml,
                    blockRemoteLoads = blockRemoteLoads
                )
            }
            val inlineSources = remember(message.inlineResources, inlineFiles) {
                HtmlInlineImageResolver.buildSources(message.inlineResources, inlineFiles)
            }
            val contentKey = "${message.id}:$blockRemoteLoads:${adaptedHtml.hashCode()}:${inlineSources.hashCode()}"

            if (blockRemoteLoads && hasRemoteContent) {
                RemoteContentBlockedCard(
                    onAllowRemoteContent = {
                        allowRemoteContentForMessage = true
                        RemoteContentAllowanceStore.allow(accountKey, message.id)
                    }
                )
            }

            HtmlMessageWebView(
                contentKey = contentKey,
                htmlDocument = adaptedHtml,
                isExpandedLayout = isExpandedLayout,
                blockRemoteLoads = blockRemoteLoads,
                isDarkTheme = isSystemInDarkTheme(),
                inlineImages = inlineSources,
            )
        } ?: message.body.text?.let { text ->
            ClickableTextWithLinks(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(vertical = 4.dp),
                context = context
            )
        } ?: Text(
            text = stringResource(R.string.detail_body_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RemoteContentBlockedCard(onAllowRemoteContent: () -> Unit) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = stringResource(R.string.remote_content_blocked_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.remote_content_blocked_message),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            TextButton(
                onClick = onAllowRemoteContent,
                modifier = Modifier.align(Alignment.End),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text(stringResource(R.string.remote_content_show_images))
            }
        }
    }
}

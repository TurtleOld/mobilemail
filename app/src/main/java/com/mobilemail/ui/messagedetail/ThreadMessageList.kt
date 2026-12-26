package com.mobilemail.ui.messagedetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.ui.common.MonogramAvatar
import com.mobilemail.ui.common.isExpandedWindowWidth
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
internal fun ThreadMessageFeed(
    messages: List<MessageDetail>,
    selectedMessageId: String?,
    accountKey: String,
    attachmentProgress: Map<String, AttachmentProgress>,
    inlineFiles: Map<String, String>,
    onDownloadAttachment: (String, String, String, Boolean) -> Unit,
    onOpenAttachment: (String, String, String, Boolean) -> Unit,
    onShareAttachment: (String, String, String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (messages.isEmpty()) return
    val ordered = remember(messages) { messages.sortedBy { it.date.time } }
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { SimpleDateFormat("dd.MM.yyyy HH:mm", locale) }
    val noAddressLabel = stringResource(R.string.detail_no_address)
    val messageContentDescription = stringResource(R.string.detail_content_description)
    val isExpandedLayout = isExpandedWindowWidth()
    val scrollState = rememberScrollState()
    val initialExpanded = remember(ordered, selectedMessageId) {
        if (ordered.size <= 1) {
            ordered.map { it.id }.toSet()
        } else {
            ordered.filterIndexed { index, item ->
                index == ordered.lastIndex || item.id == selectedMessageId
            }.map { it.id }.toSet()
        }
    }
    var expandedIds by remember(ordered.map { it.id }, selectedMessageId) {
        mutableStateOf(initialExpanded)
    }
    val selectedSubject = ordered.firstOrNull { it.id == selectedMessageId }?.subject ?: ordered.last().subject

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { contentDescription = messageContentDescription }
    ) {
        Text(
            text = selectedSubject,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        if (ordered.size > 1) {
            Text(
                text = stringResource(R.string.detail_thread_messages_count, ordered.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        ordered.forEachIndexed { index, message ->
            val expanded = message.id in expandedIds
            val toggleExpanded = {
                expandedIds = if (expanded) expandedIds - message.id else expandedIds + message.id
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { toggleExpanded() }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonogramAvatar(name = message.from.name ?: message.from.email, size = 32.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatEmailAddressForHeader(message.from, noAddressLabel),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = dateFormat.format(message.date),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(
                            if (expanded) R.string.detail_thread_collapse else R.string.detail_thread_expand
                        ),
                    )
                }
                if (expanded) {
                    ThreadMessageHeader(message = message, noAddressLabel = noAddressLabel)
                    MessageExpandedContent(
                        accountKey = accountKey,
                        message = message,
                        attachmentProgress = attachmentProgress,
                        inlineFiles = inlineFiles,
                        onDownloadAttachment = onDownloadAttachment,
                        onOpenAttachment = onOpenAttachment,
                        onShareAttachment = onShareAttachment,
                        isExpandedLayout = isExpandedLayout,
                    )
                }
                if (index < ordered.lastIndex) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun ThreadMessageHeader(
    message: MessageDetail,
    noAddressLabel: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (message.to.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.detail_to_prefix,
                    message.to.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        message.cc?.takeIf { it.isNotEmpty() }?.let { ccList ->
            Text(
                text = stringResource(
                    R.string.detail_cc_prefix,
                    ccList.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        message.bcc?.takeIf { it.isNotEmpty() }?.let { bccList ->
            Text(
                text = stringResource(
                    R.string.detail_bcc_prefix,
                    bccList.joinToString(", ") { formatEmailAddressForHeader(it, noAddressLabel) }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

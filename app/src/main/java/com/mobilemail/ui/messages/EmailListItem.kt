package com.mobilemail.ui.messages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LabelImportant
import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.ui.common.MonogramAvatar
import com.mobilemail.ui.theme.StarredColor
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun formatMessageTime(date: Date): String {
    val cal = Calendar.getInstance()
    val today = cal.get(Calendar.DAY_OF_YEAR)
    val year = cal.get(Calendar.YEAR)
    cal.time = date
    return if (cal.get(Calendar.YEAR) == year && cal.get(Calendar.DAY_OF_YEAR) == today) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)
    } else {
        SimpleDateFormat("d MMM", Locale.getDefault()).format(date)
    }
}

fun dateSectionKey(date: Date): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

fun dateSectionLabel(
    date: Date,
    todayLabel: String,
    yesterdayLabel: String,
    now: Date = Date()
): String {
    val today = Calendar.getInstance().apply { time = now }
    val target = Calendar.getInstance().apply { time = date }
    val yesterday = Calendar.getInstance().apply {
        time = now
        add(Calendar.DAY_OF_YEAR, -1)
    }
    return when {
        target.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            target.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) -> todayLabel
        target.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
            target.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR) -> yesterdayLabel
        target.get(Calendar.YEAR) == today.get(Calendar.YEAR) ->
            SimpleDateFormat("d MMMM", Locale.getDefault()).format(date)
        else ->
            SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(date)
    }
}

@Composable
fun DateSectionHeader(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EmailListItem(
    message: MessageListItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    isSelected: Boolean = false,
    isActive: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val unread = message.flags.unread
    val senderName = message.from.name?.ifBlank { message.from.email } ?: message.from.email

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        color = if (isSelected || isActive) cs.secondaryContainer else cs.surface,
    ) {
        Column {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isSelected) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = stringResource(R.string.message_selected),
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Box(contentAlignment = Alignment.TopEnd) {
                    val ring = if (unread)
                        Modifier.border(2.dp, cs.primary, CircleShape) else Modifier
                    Box(ring.clip(CircleShape)) {
                        MonogramAvatar(name = senderName, size = 48.dp)
                    }
                    if (unread) {
                        Surface(
                            color = cs.primary,
                            shape = CircleShape,
                            border = BorderStroke(2.5.dp, cs.surface),
                            modifier = Modifier.size(14.dp),
                        ) {}
                    }
                }

                Spacer(Modifier.width(14.dp))

                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = senderName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatMessageTime(message.date),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (unread) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = message.subject,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (unread) cs.onSurface else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = message.snippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val hasFlagBadges = message.flags.starred ||
                        message.flags.important ||
                        message.flags.hasAttachments
                    val hasThreadBadge = message.threadCount > 1
                    if (hasFlagBadges || hasThreadBadge) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (message.flags.starred) {
                                Icon(
                                    Icons.Default.Star,
                                    contentDescription = stringResource(R.string.message_starred),
                                    tint = StarredColor,
                                    modifier = Modifier.padding(end = 4.dp).size(14.dp),
                                )
                            }
                            if (message.flags.important) {
                                Icon(
                                    Icons.AutoMirrored.Filled.LabelImportant,
                                    contentDescription = stringResource(R.string.message_important),
                                    tint = cs.error,
                                    modifier = Modifier.padding(end = 4.dp).size(14.dp),
                                )
                            }
                            if (message.flags.hasAttachments) {
                                Icon(
                                    Icons.Default.Attachment,
                                    contentDescription = stringResource(R.string.message_has_attachments),
                                    tint = cs.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            if (hasThreadBadge) {
                                val threadDescription = stringResource(
                                    R.string.messages_thread_count_description,
                                    message.threadCount
                                )
                                Surface(
                                    color = cs.secondaryContainer,
                                    contentColor = cs.onSecondaryContainer,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .padding(start = 4.dp)
                                        .semantics { contentDescription = threadDescription },
                                ) {
                                    Text(
                                        text = stringResource(R.string.message_thread_count, message.threadCount),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(start = 78.dp),
                color = cs.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

package com.mobilemail.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.LabelImportant
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobilemail.R
import com.mobilemail.domain.model.MessageListItem
import com.mobilemail.ui.common.mergeMessagePages
import com.mobilemail.domain.repository.DateRange
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.EmailListSkeleton
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.FeatureScreenEffects
import com.mobilemail.ui.common.isMediumOrExpandedWindowWidth
import com.mobilemail.ui.common.rememberFeatureScreenSnackbarHostState
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onMessageClick: (String) -> Unit,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pagingItems = viewModel.pagedResults.collectAsLazyPagingItems()
    val snackbarHostState = rememberFeatureScreenSnackbarHostState()
    val isExpandedLayout = isMediumOrExpandedWindowWidth()
    var showFolderDialog by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    FeatureScreenEffects(
        uiState = uiState,
        onErrorConsumed = viewModel::clearError,
        onNotificationConsumed = viewModel::clearNotification,
        snackbarHostState = snackbarHostState,
    )

    // Диалог выбора папки
    if (showFolderDialog) {
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text(stringResource(R.string.search_select_folder)) },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp)
                ) {
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.search_all_folders)) },
                            modifier = Modifier.clickable {
                                viewModel.selectFolder(null)
                                showFolderDialog = false
                            },
                            leadingContent = {
                                RadioButton(
                                    selected = uiState.selectedFolder == null,
                                    onClick = {
                                        viewModel.selectFolder(null)
                                        showFolderDialog = false
                                    }
                                )
                            }
                        )
                    }
                    items(uiState.folders, key = { it.id }) { folder ->
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            modifier = Modifier.clickable {
                                viewModel.selectFolder(folder)
                                showFolderDialog = false
                            },
                            leadingContent = {
                                RadioButton(
                                    selected = uiState.selectedFolder?.id == folder.id,
                                    onClick = {
                                        viewModel.selectFolder(folder)
                                        showFolderDialog = false
                                    }
                                )
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFolderDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.search_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (uiState.hasActiveFilters) {
                        IconButton(onClick = { viewModel.clearFilters() }) {
                            Icon(Icons.Default.FilterAltOff, contentDescription = stringResource(R.string.search_reset_filters))
                        }
                    }
                    IconButton(onClick = { viewModel.toggleAdvancedFilters() }) {
                        Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.search_advanced_filters))
                    }
                    IconButton(
                        onClick = { viewModel.performSearch() },
                        enabled = (uiState.query.isNotBlank() || uiState.hasActiveFilters) && !uiState.isLoading
                    ) {
                        if (uiState.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.search_title))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = if (isExpandedLayout) 24.dp else 0.dp)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                tonalElevation = if (isExpandedLayout) 1.dp else 0.dp,
                color = if (isExpandedLayout) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.extraLarge
            ) {
                Column(
                    modifier = Modifier.padding(if (isExpandedLayout) 20.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = uiState.query,
                        onValueChange = {
                            viewModel.updateQuery(it)
                            if (it.isBlank()) {
                                viewModel.performSearch()
                            }
                        },
                        label = { Text(stringResource(R.string.search_query_label)) },
                        placeholder = { Text(stringResource(R.string.search_query_placeholder)) },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            if (uiState.query.isNotEmpty()) {
                                IconButton(onClick = {
                                    viewModel.updateQuery("")
                                    viewModel.performSearch()
                                }) {
                                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_clear))
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                keyboardController?.hide()
                                viewModel.performSearch()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SearchSmartFilter.entries.forEach { filter ->
                            val isSelected = when (filter) {
                                SearchSmartFilter.RECENT ->
                                    uiState.dateRange == DateRange.LAST_7_DAYS
                                SearchSmartFilter.UNREAD -> uiState.unreadOnly
                                SearchSmartFilter.ATTACHMENTS -> uiState.hasAttachments
                                SearchSmartFilter.STARRED -> uiState.starredOnly
                                SearchSmartFilter.IMPORTANT -> uiState.importantOnly
                            }
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.applySmartFilter(filter) },
                                label = { Text(stringResource(filter.labelRes)) }
                            )
                        }
                        FilterChip(
                            selected = uiState.selectedFolder != null,
                            onClick = { showFolderDialog = true },
                            label = {
                                Text(
                                    text = uiState.selectedFolder?.name ?: stringResource(R.string.search_all_folders),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }

                    if (uiState.showAdvancedFilters) {
                        OutlinedTextField(
                            value = uiState.senderQuery,
                            onValueChange = { viewModel.updateSenderQuery(it) },
                            label = { Text(stringResource(R.string.search_sender_label)) },
                            placeholder = { Text(stringResource(R.string.search_sender_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = uiState.toQuery,
                                onValueChange = { viewModel.updateToQuery(it) },
                                label = { Text(stringResource(R.string.search_to_label)) },
                                placeholder = { Text(stringResource(R.string.search_to_placeholder)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = uiState.ccQuery,
                                onValueChange = { viewModel.updateCcQuery(it) },
                                label = { Text(stringResource(R.string.search_cc_label)) },
                                placeholder = { Text(stringResource(R.string.search_cc_placeholder)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = uiState.subjectQuery,
                            onValueChange = { viewModel.updateSubjectQuery(it) },
                            label = { Text(stringResource(R.string.search_subject_label)) },
                            placeholder = { Text(stringResource(R.string.search_subject_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        var afterText by remember(uiState.dateAfterMillis) {
                            mutableStateOf(formatIsoDate(uiState.dateAfterMillis))
                        }
                        var beforeText by remember(uiState.dateBeforeMillis) {
                            mutableStateOf(formatIsoDate(uiState.dateBeforeMillis))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = afterText,
                                onValueChange = { raw ->
                                    afterText = raw
                                    val parsed = parseIsoDateStartMillis(raw)
                                    if (raw.isBlank() || parsed != null) {
                                        viewModel.setDateAfterMillis(parsed)
                                    }
                                },
                                label = { Text(stringResource(R.string.search_date_after_label)) },
                                placeholder = { Text(stringResource(R.string.search_date_iso_placeholder)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = beforeText,
                                onValueChange = { raw ->
                                    beforeText = raw
                                    val parsed = parseIsoDateEndMillis(raw)
                                    if (raw.isBlank() || parsed != null) {
                                        viewModel.setDateBeforeMillis(parsed)
                                    }
                                },
                                label = { Text(stringResource(R.string.search_date_before_label)) },
                                placeholder = { Text(stringResource(R.string.search_date_iso_placeholder)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DateFilterChip(
                                label = stringResource(R.string.search_date_any),
                                selected = uiState.dateRange == DateRange.ANY,
                                onClick = { viewModel.setDateRange(DateRange.ANY) }
                            )
                            DateFilterChip(
                                label = stringResource(R.string.search_date_today),
                                selected = uiState.dateRange == DateRange.TODAY,
                                onClick = { viewModel.setDateRange(DateRange.TODAY) }
                            )
                            DateFilterChip(
                                label = stringResource(R.string.search_date_30_days),
                                selected = uiState.dateRange == DateRange.LAST_30_DAYS,
                                onClick = { viewModel.setDateRange(DateRange.LAST_30_DAYS) }
                            )
                            DateFilterChip(
                                label = stringResource(R.string.search_date_year),
                                selected = uiState.dateRange ==
                                    DateRange.LAST_365_DAYS,
                                onClick = {
                                    viewModel.setDateRange(
                                        DateRange.LAST_365_DAYS
                                    )
                                }
                            )
                        }

                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            uiState.serverError?.let { serverError ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (serverError is AppError.AuthError) {
                                serverError.getUserMessage()
                            } else {
                                stringResource(R.string.search_saved_results, serverError.getUserMessage())
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { pagingItems.refresh() }) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                }
            }

            // Результаты поиска
            val refreshState = pagingItems.loadState.refresh
            val appendState = pagingItems.loadState.append
            if (refreshState is LoadState.Loading && pagingItems.itemCount == 0) {
                EmailListSkeleton(
                    count = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else if (refreshState is LoadState.Error && pagingItems.itemCount == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = ErrorMapper.mapException(refreshState.error).getUserMessage(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = { pagingItems.retry() }) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
            } else if (pagingItems.itemCount == 0 && uiState.hasSearched && refreshState !is LoadState.Loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.search_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (pagingItems.itemCount > 0) {
                val isRefreshing = pagingItems.loadState.refresh is LoadState.Loading
                PullToRefreshBox(
                    isRefreshing = isRefreshing,
                    onRefresh = { pagingItems.refresh() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                val displayMessages = mergeMessagePages(pagingItems.itemSnapshotList.items)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (refreshState is LoadState.Error) {
                        item(key = "refresh_error") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = ErrorMapper.mapException(refreshState.error).getUserMessage(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                TextButton(onClick = { pagingItems.retry() }) {
                                    Text(stringResource(R.string.common_retry))
                                }
                            }
                        }
                    }
                    items(
                        count = displayMessages.size,
                        key = { index -> displayMessages[index].id }
                    ) { index ->
                        val message = displayMessages[index]
                        MessageItem(
                            message = message,
                            onClick = { onMessageClick(message.id) }
                        )
                    }
                    item(key = "search_paging_append_trigger") {
                        if (pagingItems.itemCount > 0) {
                            pagingItems[0]
                            pagingItems[pagingItems.itemCount - 1]
                        }
                    }
                    if (appendState is LoadState.Loading) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                    if (appendState is LoadState.Error) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = ErrorMapper.mapException(appendState.error).getUserMessage(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                TextButton(onClick = { pagingItems.retry() }) {
                                    Text(stringResource(R.string.common_retry))
                                }
                            }
                        }
                    }
                }
                } // PullToRefreshBox
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.search_enter_query),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) }
    )
}

@Composable
fun MessageItem(
    message: MessageListItem,
    onClick: () -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { SimpleDateFormat("dd.MM.yyyy HH:mm", locale) }
    val unreadState = stringResource(R.string.search_state_unread)
    val readState = stringResource(R.string.search_state_read)
    val starredState = stringResource(R.string.search_state_starred)
    val importantState = stringResource(R.string.search_state_important)
    val attachmentsState = stringResource(R.string.search_state_attachments)
    val itemStateDescription = buildString {
        append(if (message.flags.unread) unreadState else readState)
        if (message.flags.starred) append(starredState)
        if (message.flags.important) append(importantState)
        if (message.flags.hasAttachments) append(attachmentsState)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = Role.Button
                stateDescription = itemStateDescription
            }
            .clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.flags.unread) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    val senderWeight = if (message.flags.unread) FontWeight.Bold else FontWeight.SemiBold
                    Text(
                        text = message.from.name ?: message.from.email,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = senderWeight),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = dateFormat.format(message.date),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (message.flags.unread) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (message.flags.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            val highlightBg = MaterialTheme.colorScheme.primaryContainer
            val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

            Text(
                text = buildHighlightedSnippet(message.subject, highlightBg, highlightFg),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (message.snippet.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildHighlightedSnippet(message.snippet, highlightBg, highlightFg),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (message.flags.starred || message.flags.important || message.flags.hasAttachments) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (message.flags.starred) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = stringResource(R.string.message_starred),
                            tint = com.mobilemail.ui.theme.StarredColor,
                            modifier = Modifier.padding(end = 4.dp).size(14.dp)
                        )
                    }
                    if (message.flags.important) {
                        Icon(
                            Icons.AutoMirrored.Filled.LabelImportant,
                            contentDescription = stringResource(R.string.message_important),
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(end = 4.dp).size(14.dp)
                        )
                    }
                    if (message.flags.hasAttachments) {
                        Icon(
                            Icons.Default.Attachment,
                            contentDescription = stringResource(R.string.message_has_attachments),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

private val MARK_REGEX = Regex("<mark>(.*?)</mark>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun buildHighlightedSnippet(
    rawText: String,
    highlightBackground: Color,
    highlightColor: Color
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    MARK_REGEX.findAll(rawText).forEach { match ->
        if (match.range.first > cursor) {
            append(rawText.substring(cursor, match.range.first))
        }
        val start = length
        append(match.groupValues[1])
        addStyle(
            style = SpanStyle(
                background = highlightBackground,
                color = highlightColor,
                fontWeight = FontWeight.SemiBold
            ),
            start = start,
            end = length
        )
        cursor = match.range.last + 1
    }
    if (cursor < rawText.length) {
        append(rawText.substring(cursor))
    }
}

private fun formatIsoDate(millis: Long?): String {
    if (millis == null) return ""
    return Instant.ofEpochMilli(millis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ISO_LOCAL_DATE)
}

internal fun parseIsoDateStartMillis(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    }.getOrNull()
}

internal fun parseIsoDateEndMillis(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
            .plusDays(1)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli() - 1L
    }.getOrNull()
}

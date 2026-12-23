package com.mobilemail.ui.common

import com.mobilemail.domain.model.MessageListItem

fun mergeMessagePages(messages: List<MessageListItem>): List<MessageListItem> =
    messages.distinctBy { it.id }
        .sortedWith(compareByDescending<MessageListItem> { it.date.time }.thenBy { it.id })

package com.mobilemail.ui.messagedetail.content

import java.util.concurrent.ConcurrentHashMap

internal object RemoteContentAllowanceStore {
    private val allowedByAccount = ConcurrentHashMap<String, MutableSet<String>>()

    fun isAllowed(accountKey: String, messageId: String): Boolean =
        allowedByAccount[accountKey]?.contains(messageId) == true

    fun allow(accountKey: String, messageId: String) {
        val messageIds = allowedByAccount.computeIfAbsent(accountKey) { ConcurrentHashMap.newKeySet() }
        messageIds.add(messageId)
    }

    fun clearAccount(accountKey: String) {
        allowedByAccount.remove(accountKey)
    }

    fun clearAll() {
        allowedByAccount.clear()
    }
}

package com.mobilemail.ui.messagedetail

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.mobilemail.data.local.database.AppDatabase
import com.mobilemail.data.preferences.SavedSession

class MessageDetailViewModelFactory(
    private val application: Application,
    private val session: SavedSession,
    private val messageId: String,
    private val database: AppDatabase? = null,
    private val sourceFolderId: String? = null,
    private val onOpenOutbox: () -> Unit = {}
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MessageDetailViewModel::class.java)) {
            return MessageDetailViewModel(
                application,
                session,
                messageId,
                database,
                sourceFolderId = sourceFolderId,
                onOpenOutbox = onOpenOutbox
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

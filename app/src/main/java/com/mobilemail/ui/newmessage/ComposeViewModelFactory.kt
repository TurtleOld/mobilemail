package com.mobilemail.ui.newmessage

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

class ComposeViewModelFactory(
    private val application: Application,
    private val server: String,
    private val email: String,
    private val accountId: String,
    private val draftKey: String = DEFAULT_COMPOSE_DRAFT_KEY,
    private val onOpenOutbox: () -> Unit = {},
    private val initialDraftId: String? = null
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ComposeViewModel::class.java)) {
            return ComposeViewModel(
                application,
                server,
                email,
                accountId,
                draftKey = draftKey,
                onOpenOutbox = onOpenOutbox,
                initialDraftId = initialDraftId
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

package com.mobilemail.ui.common

sealed class NotificationState {
    object None : NotificationState()
    data class Snackbar(
        val message: String,
        val actionLabel: String? = null,
        val onAction: (() -> Unit)? = null,
        val duration: SnackbarDuration = SnackbarDuration.Short
    ) : NotificationState()
}

enum class SnackbarDuration {
    Short,
    Long,
    Indefinite
}

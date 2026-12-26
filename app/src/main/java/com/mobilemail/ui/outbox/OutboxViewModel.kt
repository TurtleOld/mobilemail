package com.mobilemail.ui.outbox

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobilemail.R
import com.mobilemail.data.local.database.DatabaseOpenException
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.data.sync.OfflineQueueStats
import com.mobilemail.data.sync.OfflineQueueWorker
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.ui.common.SnackbarDuration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OutboxUiState(
    val operations: List<PendingOperationEntity> = emptyList(),
    val stats: OfflineQueueStats = OfflineQueueStats(
        pendingCount = 0,
        failedCount = 0,
        permanentFailedCount = 0,
        totalCount = 0
    ),
    override val error: AppError? = null,
    override val notification: NotificationState = NotificationState.None,
    val isProcessing: Boolean = false,
    val queueUnavailableMessage: String? = null
) : FeatureScreenUiState

class OutboxViewModel(
    application: Application,
    private val server: String,
    private val email: String,
    private val observeOperations: (
        Application,
        String,
        String
    ) -> Flow<List<PendingOperationEntity>> = OfflineQueueManager::observeForAccount,
    private val stringProvider: (Int, Any?) -> String = { resId, arg ->
        if (arg == null) application.getString(resId) else application.getString(resId, arg)
    }
) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(OutboxUiState())
    val uiState: StateFlow<OutboxUiState> = _uiState.asStateFlow()

    private val isQueueUnavailable: Boolean
        get() = _uiState.value.queueUnavailableMessage != null

    init {
        viewModelScope.launch {
            try {
                observeOperations(getApplication(), server, email).collect { accountOperations ->
                    val stats = OfflineQueueManager.statsFor(accountOperations)
                    _uiState.value = _uiState.value.copy(operations = accountOperations, stats = stats)
                }
            } catch (_: DatabaseOpenException) {
                _uiState.value = _uiState.value.copy(
                    queueUnavailableMessage = string(R.string.outbox_unavailable_message)
                )
            }
        }
    }

    fun retryNow() {
        viewModelScope.launch {
            if (isQueueUnavailable) return@launch
            _uiState.value = _uiState.value.copy(isProcessing = true)
            val summary = OfflineQueueManager.processPending(getApplication())
            OfflineQueueWorker.scheduleContinuation(getApplication())
            val processedCount = summary.processedCountFor(server, email)
            val stats = OfflineQueueManager.getStats(getApplication(), server, email)
            val pendingCount = stats.pendingCount + stats.failedCount
            val attentionCount = stats.permanentFailedCount + stats.unknownOutcomeCount
            _uiState.value = _uiState.value.copy(
                isProcessing = false,
                stats = stats,
                notification = NotificationState.Snackbar(
                    message = when {
                        processedCount > 0 -> string(
                            R.string.outbox_snackbar_synced,
                            processedCount
                        )
                        attentionCount > 0 -> string(
                            R.string.outbox_snackbar_attention,
                            attentionCount
                        )
                        pendingCount > 0 -> string(
                            R.string.outbox_snackbar_pending,
                            pendingCount
                        )
                        else -> string(R.string.outbox_snackbar_empty)
                    },
                    duration = SnackbarDuration.Short
                )
            )
        }
    }

    fun retryOperation(id: Long) {
        viewModelScope.launch {
            if (isQueueUnavailable) return@launch
            OfflineQueueManager.retryOne(getApplication(), id)
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = string(R.string.outbox_retry_operation_queued),
                    duration = SnackbarDuration.Short
                )
            )
        }
    }

    fun retryFailed() {
        viewModelScope.launch {
            if (isQueueUnavailable) return@launch
            OfflineQueueManager.retryAllFailed(getApplication(), server, email)
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = string(R.string.outbox_retry_all_queued),
                    duration = SnackbarDuration.Short
                )
            )
        }
    }

    fun clearFailed() {
        viewModelScope.launch {
            if (isQueueUnavailable) return@launch
            OfflineQueueManager.clearFailed(getApplication(), server, email)
            _uiState.value = _uiState.value.copy(
                notification = NotificationState.Snackbar(
                    message = string(R.string.outbox_failed_cleared),
                    duration = SnackbarDuration.Short
                )
            )
        }
    }

    fun remove(id: Long) {
        viewModelScope.launch {
            if (isQueueUnavailable) return@launch
            OfflineQueueManager.remove(getApplication(), id)
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    private fun string(resId: Int, arg: Any? = null): String =
        stringProvider(resId, arg)
}

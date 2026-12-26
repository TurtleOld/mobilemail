package com.mobilemail.data.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mobilemail.ui.settings.UpdateDownloadCoordinatorHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Принимает системный сигнал о завершении загрузки и напрямую запускает сверку
 * через [UpdateDownloadCoordinatorHolder] под `goAsync()`. Это не теряет
 * событие при холодном старте процесса, когда подписчик на
 * [UpdateDownloadSignalBus] ещё не создан. Никаких Activity из receiver не
 * запускается; окончательное решение принимает координатор после сверки с
 * DownloadManager.
 */
class UpdateDownloadReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, INVALID_DOWNLOAD_ID)
        if (downloadId == INVALID_DOWNLOAD_ID) return
        val pendingResult = goAsync()
        val applicationContext = context.applicationContext
        receiverScope.launch {
            try {
                val coordinator = UpdateDownloadCoordinatorHolder.get(applicationContext)
                coordinator.reconcileNow(receiverScope, signaledDownloadId = downloadId)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val INVALID_DOWNLOAD_ID = -1L
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

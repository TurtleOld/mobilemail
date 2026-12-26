package com.mobilemail.ui.settings

import com.mobilemail.domain.model.UpdateInstallState
import com.mobilemail.domain.model.UpdateReleaseManifest
import com.mobilemail.domain.port.InstallCallback
import com.mobilemail.domain.port.InstallOutcome
import com.mobilemail.domain.port.InstallStartResult
import com.mobilemail.domain.port.PendingInstall
import com.mobilemail.domain.port.UpdateApkCleanupPort
import com.mobilemail.domain.port.UpdateInstallPersistencePort
import com.mobilemail.domain.port.UpdateInstallPort
import com.mobilemail.ui.common.AppError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicLong

private data class InstallTarget(
    val manifest: UpdateReleaseManifest,
    val apkFilePath: String
) {
    val key: String get() = "${manifest.versionCode}:$apkFilePath"
}

/**
 * Координирует установку уже скачанного и проверенного APK через системный
 * `PackageInstaller`: разрешение источника, обязательное подтверждение
 * пользователя, отмена и ошибки.
 *
 * Живёт один экземпляр на процесс (см. [UpdateInstallCoordinatorHolder]), не
 * хранит Activity и callbacks. Результат установки принимается только от
 * активной попытки: повторный или посторонний callback игнорируется. Системное
 * подтверждение запускается только из foreground и только после разблокировки —
 * из receiver оно лишь откладывается.
 *
 * Активная попытка сохраняется через [UpdateInstallPersistencePort]. При
 * следующем запуске она согласуется с фактически установленной версией: если
 * самообновление состоялось без callback, показывается [UpdateInstallState.Installed];
 * невосстанавливаемая попытка не открывает системные экраны повторно, а новая
 * создаётся только по явной команде [install].
 */
class UpdateInstallCoordinator(
    private val installPort: UpdateInstallPort,
    private val store: UpdateInstallPersistencePort,
    private val cleaner: UpdateApkCleanupPort,
    private val installedVersionCode: () -> Int,
    private val apkExists: (String) -> Boolean = { File(it).exists() },
    private val nextAttemptId: () -> Long = defaultAttemptIdGenerator()
) {
    private val _state = MutableStateFlow<UpdateInstallState>(UpdateInstallState.Idle)
    val state: StateFlow<UpdateInstallState> = _state.asStateFlow()

    private val _isOfferDismissed = MutableStateFlow(false)
    val isOfferDismissed: StateFlow<Boolean> = _isOfferDismissed.asStateFlow()

    private val mutex = Mutex()
    private var currentInstall: InstallTarget? = null
    private var activeAttemptId: Long? = null
    private var isUserActionDeferred = false

    @Volatile
    private var isForeground = false

    @Volatile
    private var isUnlocked = false

    /**
     * Загрузка завершилась: показываем предложение «Установить» / «Позже».
     * Если пользователь дождался загрузки в foreground ([autoContinue]),
     * попытка один раз продолжается к системному подтверждению.
     */
    fun onDownloadCompleted(
        scope: CoroutineScope,
        manifest: UpdateReleaseManifest,
        apkFilePath: String,
        autoContinue: Boolean
    ) {
        scope.launch {
            mutex.withLock {
                if (installedVersionCode() >= manifest.versionCode) {
                    cleaner.clean(apkFilePath)
                    _state.value = UpdateInstallState.Installed(manifest)
                    return@withLock
                }
                val target = InstallTarget(manifest, apkFilePath)
                if (currentInstall?.key == target.key) return@withLock
                currentInstall = target
                _isOfferDismissed.value = false
                if (autoContinue) {
                    startInstallLocked()
                } else {
                    _state.value = UpdateInstallState.Ready(manifest, apkFilePath)
                }
            }
        }
    }

    /** Явное согласие пользователя: «Установить» или «Повторить». */
    fun install(scope: CoroutineScope) {
        scope.launch {
            mutex.withLock { startInstallLocked() }
        }
    }

    /** «Позже»: предложение скрывается, но готовый APK остаётся для установки. */
    fun dismissOffer() {
        _isOfferDismissed.value = true
    }

    /**
     * Скачанное обновление стало непригодным (например, истёк срок): активное
     * предложение снимается, установка не предлагается.
     */
    fun onApkExpired(scope: CoroutineScope, manifest: UpdateReleaseManifest) {
        scope.launch {
            mutex.withLock {
                if (currentInstall?.manifest?.versionCode != manifest.versionCode) return@withLock
                currentInstall = null
                activeAttemptId = null
                isUserActionDeferred = false
                _state.value = UpdateInstallState.Expired(manifest)
            }
        }
    }

    /**
     * Приложение вернулось в foreground. Пока [unlocked] равно `false` (например,
     * действует PIN-блокировка), ни отложенное подтверждение, ни проверка
     * разрешения не выполняются.
     */
    fun onAppForegrounded(scope: CoroutineScope, unlocked: Boolean) {
        scope.launch {
            mutex.withLock {
                isForeground = true
                isUnlocked = unlocked
                if (!unlocked) return@withLock
                if (isUserActionDeferred) {
                    launchDeferredUserActionLocked()
                    return@withLock
                }
                if (_state.value is UpdateInstallState.AwaitingPermission) {
                    resumeAfterPermissionLocked()
                }
            }
        }
    }

    fun onAppBackgrounded() {
        isForeground = false
        isUnlocked = false
    }

    private suspend fun startInstallLocked() {
        val target = currentInstall ?: return
        if (!apkExists(target.apkFilePath)) {
            activeAttemptId = null
            store.clear()
            _state.value = UpdateInstallState.Failed(
                AppError.UnknownError("Скачанный файл обновления не найден"),
                target.manifest,
                target.apkFilePath
            )
            return
        }
        if (cleaner.isExpired()) {
            activeAttemptId = null
            cleaner.clean(target.apkFilePath)
            _state.value = UpdateInstallState.Expired(target.manifest)
            return
        }
        if (!installPort.isInstallPermissionGranted()) {
            if (installPort.openInstallPermissionSettings()) {
                _state.value = UpdateInstallState.AwaitingPermission(target.manifest, target.apkFilePath)
            } else {
                _state.value = UpdateInstallState.Failed(
                    AppError.UnknownError("Не удалось открыть настройки разрешения установки"),
                    target.manifest,
                    target.apkFilePath
                )
            }
            return
        }
        val attemptId = nextAttemptId()
        store.savePendingInstall(PendingInstall(target.manifest, target.apkFilePath))
        activeAttemptId = attemptId
        val result = cleaner.duringInstallTransfer {
            installPort.startInstall(target.apkFilePath, target.manifest, attemptId)
        }
        when (result) {
            InstallStartResult.Started -> {
                _state.value = UpdateInstallState.AwaitingConfirmation(target.manifest, target.apkFilePath)
            }
            is InstallStartResult.Failed -> {
                activeAttemptId = null
                store.clear()
                _state.value = UpdateInstallState.Failed(
                    AppError.UnknownError(result.reason),
                    target.manifest,
                    target.apkFilePath
                )
            }
        }
    }

    private suspend fun resumeAfterPermissionLocked() {
        val target = currentInstall ?: return
        if (installPort.isInstallPermissionGranted()) {
            startInstallLocked()
        } else {
            _state.value = UpdateInstallState.Ready(target.manifest, target.apkFilePath)
        }
    }

    private fun launchDeferredUserActionLocked() {
        if (!isUserActionDeferred || !isForeground || !isUnlocked) return
        if (installPort.launchDeferredUserAction()) {
            isUserActionDeferred = false
        }
    }

    private suspend fun onInstallCallback(callback: InstallCallback) {
        mutex.withLock {
            val attemptId = activeAttemptId ?: return@withLock
            if (callback.attemptId != attemptId) return@withLock
            val target = currentInstall ?: return@withLock
            when (val outcome = callback.outcome) {
                InstallOutcome.Success -> {
                    activeAttemptId = null
                    isUserActionDeferred = false
                    cleaner.clean(target.apkFilePath)
                    _state.value = UpdateInstallState.Installed(target.manifest)
                }
                InstallOutcome.Cancelled -> {
                    activeAttemptId = null
                    isUserActionDeferred = false
                    store.clear()
                    _state.value = UpdateInstallState.Cancelled(target.manifest, target.apkFilePath)
                }
                InstallOutcome.AwaitingUserAction -> {
                    isUserActionDeferred = true
                    _state.value = UpdateInstallState.AwaitingConfirmation(target.manifest, target.apkFilePath)
                    launchDeferredUserActionLocked()
                }
                is InstallOutcome.Failed -> {
                    activeAttemptId = null
                    isUserActionDeferred = false
                    store.clear()
                    _state.value = UpdateInstallState.Failed(
                        AppError.UnknownError(outcome.reason),
                        target.manifest,
                        target.apkFilePath
                    )
                }
            }
        }
    }

    /**
     * Согласует сохранённую установочную попытку с фактическим результатом.
     * Уже установленная версия отмечается как [UpdateInstallState.Installed],
     * просроченный APK очищается как [UpdateInstallState.Expired]; иначе попытка
     * не возобновляется сама, а лишь предлагает «Установить».
     */
    private fun restore(scope: CoroutineScope) {
        scope.launch {
            mutex.withLock {
                val pending = store.loadPendingInstall() ?: return@withLock
                activeAttemptId = null
                if (installedVersionCode() >= pending.manifest.versionCode) {
                    cleaner.clean(pending.apkFilePath)
                    _state.value = UpdateInstallState.Installed(pending.manifest)
                    return@withLock
                }
                if (cleaner.isExpired()) {
                    cleaner.clean(pending.apkFilePath)
                    _state.value = UpdateInstallState.Expired(pending.manifest)
                    return@withLock
                }
                val apkStillExists = apkExists(pending.apkFilePath)
                store.clear()
                currentInstall = InstallTarget(pending.manifest, pending.apkFilePath)
                _state.value = if (apkStillExists) {
                    UpdateInstallState.Ready(pending.manifest, pending.apkFilePath)
                } else {
                    UpdateInstallState.Failed(
                        AppError.UnknownError("Скачанный файл обновления не найден"),
                        pending.manifest,
                        pending.apkFilePath
                    )
                }
            }
        }
    }

    companion object {
        /**
         * Создаёт координатор, начинает слушать результаты системного установщика
         * и согласует сохранённую попытку с установленной версией. Обычный
         * конструктор годится только для тестов.
         */
        fun create(
            scope: CoroutineScope,
            installPort: UpdateInstallPort,
            store: UpdateInstallPersistencePort,
            cleaner: UpdateApkCleanupPort,
            installedVersionCode: () -> Int,
            apkExists: (String) -> Boolean = { File(it).exists() },
            nextAttemptId: () -> Long = defaultAttemptIdGenerator()
        ): UpdateInstallCoordinator {
            val coordinator =
                UpdateInstallCoordinator(installPort, store, cleaner, installedVersionCode, apkExists, nextAttemptId)
            scope.launch { installPort.callbacks.collect { coordinator.onInstallCallback(it) } }
            coordinator.restore(scope)
            return coordinator
        }
    }
}

/**
 * Идентификаторы попыток не должны повторяться между перезапусками процесса:
 * тот же `requestCode` PendingIntent иначе принял бы чужой callback за активную
 * попытку.
 */
private fun defaultAttemptIdGenerator(): () -> Long {
    val counter = AtomicLong(System.currentTimeMillis())
    return { counter.incrementAndGet() }
}

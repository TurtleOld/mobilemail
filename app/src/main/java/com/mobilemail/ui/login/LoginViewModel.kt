package com.mobilemail.ui.login

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobilemail.BuildConfig
import com.mobilemail.MainActivity
import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.data.jmap.AndroidTokenStoreAccess
import com.mobilemail.data.local.LocalAccountIdentity
import com.mobilemail.domain.model.Account
import com.mobilemail.domain.common.Result
import com.mobilemail.data.oauth.DeviceFlowClient
import com.mobilemail.data.oauth.DeviceFlowState
import com.mobilemail.data.oauth.OAuthCallbackResult
import com.mobilemail.data.oauth.OAuthDeviceFlowError
import com.mobilemail.data.oauth.OAuthDiscovery
import com.mobilemail.data.oauth.OAuthDynamicClientRegistration
import com.mobilemail.data.oauth.OAuthException
import com.mobilemail.data.oauth.OAuthFlow
import com.mobilemail.data.oauth.OAuthPkceClient
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.PendingPkceStore
import com.mobilemail.data.oauth.SecurePendingPkceStore
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.oauth.selectOAuthFlow
import com.mobilemail.data.preferences.PreferencesManager
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.data.repository.IncomingAttachmentStorage
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.data.security.ComposeDraftCleanup
import com.mobilemail.ui.messagedetail.content.RemoteContentAllowanceStore
import com.mobilemail.domain.common.fold
import com.mobilemail.ui.common.AppError
import com.mobilemail.ui.common.ErrorMapper
import com.mobilemail.ui.common.FeatureScreenUiState
import com.mobilemail.ui.common.NotificationState
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.normalizeServerUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LoginUiState(
    val server: String = "",
    val customClientId: String = "",
    val selectedOAuthFlow: OAuthFlow? = null,
    val isLoading: Boolean = false,
    override val error: AppError? = null,
    override val notification: NotificationState = NotificationState.None,
    val account: Account? = null,
    val loggedInSession: SavedSession? = null,
    val oauthAuthorizationUrl: String? = null,
    val isWaitingForBrowserCallback: Boolean = false,
    val oauthUserCode: String? = null,
    val oauthVerificationUri: String? = null,
    val oauthVerificationUriComplete: String? = null,
    val oauthExpiresAt: Long? = null
) : FeatureScreenUiState

interface LoginSessionStore {
    suspend fun getServerUrl(): String?
    suspend fun saveServerUrl(url: String)
    suspend fun getSavedSession(): SavedSession?
    suspend fun saveSession(server: String, email: String, accountId: String)
    suspend fun clearSession()
    suspend fun getOAuthMetadata(server: String): OAuthServerMetadata?
    suspend fun saveOAuthMetadata(server: String, metadata: OAuthServerMetadata)
    suspend fun clearOAuthMetadata(server: String, expectedTokenEndpoint: String? = null) {}
    suspend fun getOAuthClientId(server: String): String? = null
    suspend fun saveOAuthClientId(server: String, clientId: String) {}
    suspend fun clearOAuthClientId(server: String) {}
}

fun interface LoginAccountLoader {
    suspend fun load(
        serverUrl: String,
        email: String,
        accountId: String,
        tokenStore: TokenStoreAccess,
        metadata: OAuthServerMetadata
    ): Result<Account>
}

private class PreferencesLoginSessionStore(
    private val preferencesManager: PreferencesManager
) : LoginSessionStore {
    override suspend fun getServerUrl(): String? = preferencesManager.getServerUrl()
    override suspend fun saveServerUrl(url: String) = preferencesManager.saveServerUrl(url)
    override suspend fun getSavedSession(): SavedSession? = preferencesManager.getSavedSession()
    override suspend fun saveSession(server: String, email: String, accountId: String) =
        preferencesManager.saveSession(server, email, accountId)
    override suspend fun clearSession() = preferencesManager.clearSession()
    override suspend fun getOAuthMetadata(server: String): OAuthServerMetadata? =
        preferencesManager.getOAuthMetadata(server)
    override suspend fun saveOAuthMetadata(server: String, metadata: OAuthServerMetadata) =
        preferencesManager.saveOAuthMetadata(server, metadata)
    override suspend fun clearOAuthMetadata(server: String, expectedTokenEndpoint: String?) =
        preferencesManager.clearOAuthMetadata(server, expectedTokenEndpoint)
    override suspend fun getOAuthClientId(server: String): String? =
        preferencesManager.getOAuthClientId(server)
    override suspend fun saveOAuthClientId(server: String, clientId: String) =
        preferencesManager.saveOAuthClientId(server, clientId)
    override suspend fun clearOAuthClientId(server: String) =
        preferencesManager.clearOAuthClientId(server)
}

@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
class LoginViewModel(
    application: Application,
    private val autoLoginEnabled: Boolean = true,
    private val sessionStore: LoginSessionStore = PreferencesLoginSessionStore(PreferencesManager(application)),
    private val tokenStore: TokenStoreAccess = AndroidTokenStoreAccess(TokenStore(application)),
    private val accountLoader: LoginAccountLoader = LoginAccountLoader { serverUrl, email, accountId, tokens, metadata ->
        val clientId = sessionStore.getOAuthClientId(serverUrl) ?: BuildConfig.OAUTH_CLIENT_ID
        val jmapClient = JmapOAuthClient.getOrCreate(
            serverUrl = serverUrl,
            email = email,
            accountId = accountId,
            tokenStore = tokens,
            metadata = metadata,
            clientId = clientId,
            onMetadataInvalidated = { failedTokenEndpoint ->
                sessionStore.clearOAuthMetadata(serverUrl, failedTokenEndpoint)
            }
        )
        MailRepository(jmapClient).getAccount()
    },
    private val beforeSaveSession: suspend () -> Boolean = { true },
    private val pkceStore: PendingPkceStore = SecurePendingPkceStore(application),
    private val pkceClient: OAuthPkceClient = OAuthPkceClient(),
    private val dcrClient: OAuthDynamicClientRegistration = OAuthDynamicClientRegistration(),
    private val discoveryClientProvider: () -> OAuthDiscovery = { OAuthDiscovery(OAuthDiscovery.createClient()) },
    private val redirectUri: String = OAuthPkceClient.DEFAULT_REDIRECT_URI,
    private val defaultClientId: String = BuildConfig.OAUTH_CLIENT_ID
) : AndroidViewModel(application) {
    private val app = getApplication<Application>()
    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState

    private var deviceFlowClient: DeviceFlowClient? = null
    private var discovery: OAuthDiscovery? = null

    init {
        val pendingPkce = pkceStore.load()
        if (pendingPkce != null) {
            if (pendingPkce.isExpired()) {
                pkceStore.clear()
            } else {
                _uiState.value = _uiState.value.copy(
                    server = pendingPkce.serverUrl,
                    isWaitingForBrowserCallback = true
                )
            }
        }
        if (!autoLoginEnabled) {
            viewModelScope.launch {
                val savedServer = sessionStore.getServerUrl()?.let { it.normalizeServerUrl() }
                if (!savedServer.isNullOrBlank()) {
                    val savedClientId = sessionStore.getOAuthClientId(savedServer).orEmpty()
                    _uiState.value = _uiState.value.copy(
                        server = _uiState.value.server.ifBlank { savedServer },
                        customClientId = savedClientId
                    )
                }
            }
        } else {
            viewModelScope.launch {
                val savedSession = sessionStore.getSavedSession()?.let { session ->
                    session.copy(server = session.server.normalizeServerUrl())
                }
                if (savedSession != null) {
                    val tokens = tokenStore.getTokens(savedSession.server, savedSession.email)
                    if (tokens?.canRestoreSession() == true) {
                        Log.d("LoginViewModel", "Найдена сохраненная OAuth сессия: ${savedSession.email}")
                        _uiState.value = _uiState.value.copy(server = savedSession.server)
                        autoOAuthLogin(savedSession.server, savedSession.email, savedSession.accountId)
                    } else {
                        Log.d("LoginViewModel", "Сохраненная сессия найдена, но OAuth токены отсутствуют")
                        _uiState.value = _uiState.value.copy(server = savedSession.server)
                    }
                } else {
                    val savedServer = sessionStore.getServerUrl()?.let { it.normalizeServerUrl() }
                    if (!savedServer.isNullOrBlank()) {
                        val savedClientId = sessionStore.getOAuthClientId(savedServer).orEmpty()
                        _uiState.value = _uiState.value.copy(
                            server = _uiState.value.server.ifBlank { savedServer },
                            customClientId = savedClientId
                        )
                        Log.d("LoginViewModel", "Загружен сохраненный адрес сервера: $savedServer")
                    } else {
                        Log.d("LoginViewModel", "Сохраненный адрес сервера не найден")
                    }
                }
            }
        }
    }

    private fun autoOAuthLogin(server: String, email: String, accountId: String) {
        val normalizedServer = server.normalizeServerUrl()
        _uiState.value = _uiState.value.copy(server = normalizedServer, isLoading = true, error = null)

        viewModelScope.launch {
            try {
                val tokens = tokenStore.getTokens(normalizedServer, email)
                if (tokens == null) {
                    Log.w("LoginViewModel", "OAuth токены не найдены для автовхода")
                    _uiState.value = _uiState.value.copy(isLoading = false)
                    return@launch
                }

                Log.d(
                    "LoginViewModel",
                    "Найдены OAuth токены, попытка автовхода: expired=${tokens.isExpired()}, has_refresh=${tokens.refreshToken != null}"
                )
                Log.d("LoginViewModel", LogRedactor.redact("Нормализованный URL сервера для автовхода: $normalizedServer"))

                val metadata = fetchOrDiscoverMetadata(normalizedServer)
                setupAutoLoginJmapClient(normalizedServer, email, accountId, metadata)
            } catch (e: com.mobilemail.data.jmap.OAuthTokenExpiredException) {
                Log.e("LoginViewModel", "Ошибка OAuth автовхода", e)
                _uiState.value = _uiState.value.copy(isLoading = false, error = ErrorMapper.mapException(e))
                sessionStore.clearSession()
                tokenStore.clearTokens(normalizedServer, email)
                clearRemovedAccountCache(normalizedServer, email)
            } catch (e: Exception) {
                Log.e("LoginViewModel", "Ошибка OAuth автовхода", e)
                _uiState.value = _uiState.value.copy(isLoading = false, error = ErrorMapper.mapException(e))
            }
        }
    }

    private suspend fun clearRemovedAccountCache(server: String, email: String) {
        withContext(Dispatchers.IO) {
            val accountKey = LocalAccountIdentity.of(server, email)
            IncomingAttachmentStorage.forContext(app).clearAccount(accountKey)
            ComposeDraftCleanup.forApplication(app).clearAccount(accountKey)
            RemoteContentAllowanceStore.clearAccount(accountKey)
        }
    }

    private suspend fun fetchOrDiscoverMetadata(serverUrl: String): OAuthServerMetadata {
        return sessionStore.getOAuthMetadata(serverUrl) ?: run {
            val discoveryClient = discoveryClientProvider()
            val discovered = discoveryClient.discover(serverUrl)
            sessionStore.saveOAuthMetadata(serverUrl, discovered)
            Log.d("LoginViewModel", "OAuth metadata discovered:")
            Log.d("LoginViewModel", LogRedactor.redact("  Issuer: ${discovered.issuer}"))
            Log.d("LoginViewModel", LogRedactor.redact("  Device Authorization Endpoint: ${discovered.deviceAuthorizationEndpoint}"))
            Log.d("LoginViewModel", LogRedactor.redact("  Token Endpoint: ${discovered.tokenEndpoint}"))
            Log.d("LoginViewModel", LogRedactor.redact("  Authorization Endpoint: ${discovered.authorizationEndpoint}"))
            Log.d("LoginViewModel", "  Grant Types: ${discovered.grantTypesSupported.joinToString(", ")}")
            discovered
        }
    }

    private suspend fun setupAutoLoginJmapClient(
        server: String,
        email: String,
        accountId: String,
        metadata: OAuthServerMetadata
    ) {
        Log.d("LoginViewModel", "Using OAuth metadata:")
        Log.d("LoginViewModel", LogRedactor.redact("  Issuer: ${metadata.issuer}"))
        Log.d("LoginViewModel", LogRedactor.redact("  Device Authorization Endpoint: ${metadata.deviceAuthorizationEndpoint}"))
        Log.d("LoginViewModel", LogRedactor.redact("  Token Endpoint: ${metadata.tokenEndpoint}"))

        accountLoader.load(server, email, accountId, tokenStore, metadata).fold(
            onError = { e ->
                Log.w("LoginViewModel", "OAuth автовход не удался", e)
                _uiState.value = _uiState.value.copy(isLoading = false, error = ErrorMapper.mapException(e))
                if (e is com.mobilemail.data.jmap.OAuthTokenExpiredException) {
                    sessionStore.clearSession()
                    clearRemovedAccountCache(server, email)
                }
            },
            onSuccess = { account ->
                Log.d("LoginViewModel", "OAuth автовход успешен, account: ${account.id}")
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    account = account,
                    loggedInSession = SavedSession(server, email, accountId)
                )
            }
        )
    }

    fun updateServer(server: String) {
        _uiState.value = _uiState.value.copy(server = server)
        viewModelScope.launch {
            val normalized = server.normalizeServerUrl()
            if (normalized.isNotBlank()) {
                sessionStore.saveServerUrl(normalized)
                Log.d("LoginViewModel", LogRedactor.redact("Сохранен адрес сервера: $normalized"))
            }
        }
    }

    fun updateCustomClientId(clientId: String) {
        _uiState.value = _uiState.value.copy(customClientId = clientId)
    }

    fun selectOAuthFlow(flow: OAuthFlow?) {
        _uiState.value = _uiState.value.copy(selectedOAuthFlow = flow)
    }

    fun clearOAuthAuthorizationUrl() {
        _uiState.value = _uiState.value.copy(oauthAuthorizationUrl = null)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun clearNotification() {
        _uiState.value = _uiState.value.copy(notification = NotificationState.None)
    }

    fun onAuthorizationPageOpenFailed(message: String?) {
        OAuthBrowserSession.clear()
        _uiState.value = _uiState.value.copy(
            oauthAuthorizationUrl = null,
            isWaitingForBrowserCallback = false,
            notification = NotificationState.Snackbar(
                message = message ?: "Не удалось открыть страницу авторизации"
            )
        )
    }

    fun startOAuthLogin(onSuccess: (Account) -> Unit) {
        val state = _uiState.value

        Log.d("LoginViewModel", "=== STARTING OAuth LOGIN PROCESS ===")
        Log.d("LoginViewModel", LogRedactor.redact("Current server: '${state.server}'"))

        if (state.server.isBlank()) {
            Log.w("LoginViewModel", "Server is blank, showing error")
            _uiState.value = state.copy(error = AppError.UnknownError("Введите адрес сервера"))
            return
        }

        Log.d("LoginViewModel", "Server validation passed, starting OAuth login")
        val serverUrl = state.server.normalizeServerUrl()
        _uiState.value = state.copy(
            server = serverUrl,
            isLoading = true,
            error = null,
            loggedInSession = null,
            oauthAuthorizationUrl = null,
            isWaitingForBrowserCallback = false
        )

        viewModelScope.launch {
            try {
                Log.d("LoginViewModel", LogRedactor.redact("Нормализованный URL сервера: $serverUrl"))

                val metadata = discoverAndValidateMetadata(serverUrl) ?: return@launch
                val chosenFlow = selectOAuthFlow(metadata, _uiState.value.selectedOAuthFlow)
                if (chosenFlow == null) {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = AppError.AuthError("Сервер не поддерживает Authorization Code + PKCE или Device Flow.")
                    )
                    return@launch
                }

                val clientId = resolveClientIdForLogin(serverUrl, metadata, _uiState.value.customClientId)
                when (chosenFlow) {
                    OAuthFlow.AUTHORIZATION_CODE_PKCE -> startPkceFlow(serverUrl, metadata, clientId)
                    OAuthFlow.DEVICE_CODE -> startDeviceFlowLogin(serverUrl, metadata, clientId, onSuccess)
                }
            } catch (e: OAuthException) {
                Log.e("LoginViewModel", "Ошибка OAuth", e)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isWaitingForBrowserCallback = false,
                    error = AppError.NetworkError(
                        errorMessage = "Ошибка OAuth: ${e.message}",
                        errorCause = e,
                        isConnectionError = e.statusCode == null
                    )
                )
            } catch (e: Exception) {
                Log.e("LoginViewModel", "Ошибка OAuth авторизации", e)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isWaitingForBrowserCallback = false,
                    error = ErrorMapper.mapException(e)
                )
            }
        }
    }

    private suspend fun resolveClientIdForLogin(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        customClientIdInput: String
    ): String {
        val custom = customClientIdInput.trim()
        if (custom.isNotBlank()) {
            sessionStore.saveOAuthClientId(serverUrl, custom)
            return custom
        }
        val stored = sessionStore.getOAuthClientId(serverUrl)?.trim()?.takeIf { it.isNotBlank() }
        if (stored != null) {
            return stored
        }
        if (metadata.supportsDynamicClientRegistration) {
            val registered = dcrClient.registerClient(
                serverUrl = serverUrl,
                metadata = metadata,
                redirectUri = redirectUri
            )
            sessionStore.saveOAuthClientId(serverUrl, registered.clientId)
            return registered.clientId
        }
        return defaultClientId
    }

    private fun startPkceFlow(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        clientId: String
    ) {
        val authRequest = pkceClient.buildAuthorizationRequest(
            serverUrl = serverUrl,
            metadata = metadata,
            clientId = clientId,
            redirectUri = redirectUri
        )
        if (!pkceStore.save(authRequest.session)) {
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                error = AppError.UnknownError("Не удалось сохранить состояние безопасности PKCE.")
            )
            return
        }
        _uiState.value = _uiState.value.copy(
            isLoading = false,
            oauthAuthorizationUrl = authRequest.authorizationUrl,
            isWaitingForBrowserCallback = true,
            oauthUserCode = null,
            oauthVerificationUri = null,
            oauthVerificationUriComplete = null,
            oauthExpiresAt = null
        )
    }

    private suspend fun startDeviceFlowLogin(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        clientId: String,
        onSuccess: (Account) -> Unit
    ) {
        setupDeviceFlow(metadata, clientId)
        val deviceCode = requestDeviceCode(metadata)
        val expiresAt = System.currentTimeMillis() + (deviceCode.expiresIn * 1000L)

        _uiState.value = _uiState.value.copy(
            isLoading = false,
            oauthUserCode = deviceCode.userCode,
            oauthVerificationUri = deviceCode.verificationUri,
            oauthVerificationUriComplete = deviceCode.verificationUriComplete,
            oauthExpiresAt = expiresAt
        )

        startTokenPolling(serverUrl, metadata, deviceCode, expiresAt, onSuccess)
    }

    fun handleAuthorizationCallback(
        callbackUri: String,
        onSuccess: (Account) -> Unit = {}
    ) {
        viewModelScope.launch {
            processAuthorizationCallback(callbackUri, onSuccess)
        }
    }

    internal suspend fun processAuthorizationCallback(
        callbackUri: String,
        onSuccess: (Account) -> Unit = {}
    ) {
        val session = pkceStore.load()
        if (session == null) {
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isWaitingForBrowserCallback = false,
                error = AppError.AuthError("Сессия авторизации не найдена или истекла. Начните вход заново.")
            )
            return
        }
        if (session.isExpired()) {
            pkceStore.clear()
            OAuthBrowserSession.clear()
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isWaitingForBrowserCallback = false,
                error = AppError.AuthError("Время ожидания авторизации истекло. Начните вход заново.")
            )
            return
        }

        when (val result = OAuthPkceClient.parseCallbackUri(callbackUri, session.redirectUri)) {
            is OAuthCallbackResult.Invalid -> {
                pkceStore.clear()
                OAuthBrowserSession.clear()
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isWaitingForBrowserCallback = false,
                    error = AppError.AuthError(result.reason)
                )
            }
            is OAuthCallbackResult.Error -> {
                pkceStore.clear()
                OAuthBrowserSession.clear()
                val message = when {
                    result.state != null && !OAuthPkceClient.validateCallbackState(session.state, result.state) ->
                        "Ошибка безопасности OAuth: несовпадение параметра state."
                    result.error == "access_denied" ->
                        "Авторизация отклонена пользователем."
                    else ->
                        result.description ?: "Ошибка авторизации: ${result.error}"
                }
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isWaitingForBrowserCallback = false,
                    error = AppError.AuthError(message)
                )
            }
            is OAuthCallbackResult.Code -> {
                if (!OAuthPkceClient.validateCallbackState(session.state, result.state)) {
                    pkceStore.clear()
                    OAuthBrowserSession.clear()
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isWaitingForBrowserCallback = false,
                        error = AppError.AuthError("Ошибка безопасности OAuth: несовпадение параметра state.")
                    )
                    return
                }
                exchangePkceCode(session, result.code, result.state, onSuccess)
            }
        }
    }

    private suspend fun exchangePkceCode(
        session: com.mobilemail.data.oauth.PendingPkceSession,
        code: String,
        receivedState: String,
        onSuccess: (Account) -> Unit
    ) {
        pkceStore.clear()
        _uiState.value = _uiState.value.copy(
            server = session.serverUrl,
            isLoading = true,
            isWaitingForBrowserCallback = false,
            error = null
        )
        try {
            val metadata = fetchOrDiscoverMetadata(session.serverUrl)
            val tokenResponse = pkceClient.exchangeCodeForToken(
                session = session,
                code = code,
                receivedState = receivedState,
                metadata = metadata
            )
            handleOAuthTokenSuccess(
                server = session.serverUrl,
                metadata = metadata,
                tokenResponse = tokenResponse,
                onSuccess = onSuccess
            )
        } catch (e: OAuthException) {
            Log.e("LoginViewModel", "Ошибка обмена PKCE authorization code", e)
            OAuthBrowserSession.clear()
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isWaitingForBrowserCallback = false,
                error = AppError.AuthError(e.message)
            )
        } catch (e: Exception) {
            Log.e("LoginViewModel", "Ошибка обмена PKCE authorization code", e)
            OAuthBrowserSession.clear()
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isWaitingForBrowserCallback = false,
                error = ErrorMapper.mapException(e)
            )
        }
    }

    private suspend fun discoverAndValidateMetadata(serverUrl: String): OAuthServerMetadata? {
        Log.d("LoginViewModel", "Creating HTTP client and discovery service")
        discovery = discoveryClientProvider()
        Log.d("LoginViewModel", "Discovery service created")

        Log.d("LoginViewModel", "Checking for cached OAuth metadata")
        val metadata = sessionStore.getOAuthMetadata(serverUrl) ?: run {
            Log.d("LoginViewModel", "No cached metadata found, starting discovery")
            val discovered = discovery?.discover(serverUrl)
                ?: error("OAuth discovery service not initialized")
            sessionStore.saveOAuthMetadata(serverUrl, discovered)
            Log.d("LoginViewModel", "Discovery completed successfully")
            discovered
        }
        Log.d("LoginViewModel", LogRedactor.redact("Using metadata: ${metadata.issuer}"))
        Log.d("LoginViewModel", LogRedactor.redact("Authorization Endpoint: ${metadata.authorizationEndpoint}"))
        Log.d("LoginViewModel", LogRedactor.redact("Device Auth Endpoint: ${metadata.deviceAuthorizationEndpoint}"))
        Log.d("LoginViewModel", LogRedactor.redact("Token Endpoint: ${metadata.tokenEndpoint}"))
        Log.d("LoginViewModel", "Grant Types: ${metadata.grantTypesSupported.joinToString(", ")}")

        val hasSupportedEndpoint =
            !metadata.deviceAuthorizationEndpoint.isNullOrBlank() ||
                !metadata.authorizationEndpoint.isNullOrBlank()
        if (!hasSupportedEndpoint || metadata.tokenEndpoint.isBlank()) {
            Log.e("LoginViewModel", "OAuth metadata is incomplete - cannot proceed with OAuth flow")
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                error = AppError.NetworkError(
                    errorMessage = "Ошибка настройки OAuth: сервер вернул неполные метаданные.",
                    isConnectionError = true
                )
            )
            return null
        }
        return metadata
    }

    private fun setupDeviceFlow(metadata: OAuthServerMetadata, clientId: String) {
        deviceFlowClient = DeviceFlowClient(
            metadata = metadata,
            clientId = clientId,
            client = DeviceFlowClient.createClient()
        )
    }

    private suspend fun requestDeviceCode(
        metadata: OAuthServerMetadata
    ): com.mobilemail.data.oauth.DeviceCodeResponse {
        Log.d("LoginViewModel", "Requesting device code via DeviceFlowClient")
        val deviceCode = deviceFlowClient!!.requestDeviceCode(
            scopes = com.mobilemail.data.oauth.OAuthScopeResolver.resolve(metadata.scopesSupported)
        )
        Log.d(
            "LoginViewModel",
            "Device code received: user_code=[REDACTED], expires_in=${deviceCode.expiresIn}, interval=${deviceCode.interval}"
        )
        return deviceCode
    }

    private suspend fun startTokenPolling(
        serverUrl: String,
        metadata: OAuthServerMetadata,
        deviceCode: com.mobilemail.data.oauth.DeviceCodeResponse,
        expiresAt: Long,
        onSuccess: (Account) -> Unit
    ) {
        Log.d("LoginViewModel", "Starting token polling")
        deviceFlowClient!!.pollForToken(
            deviceCode = deviceCode.deviceCode,
            interval = deviceCode.interval,
            expiresAt = expiresAt
        ) { flowState ->
            when (flowState) {
                is DeviceFlowState.Success -> {
                    viewModelScope.launch {
                        handleOAuthTokenSuccess(
                            server = serverUrl,
                            metadata = metadata,
                            tokenResponse = flowState.tokenResponse,
                            onSuccess = onSuccess
                        )
                    }
                }
                is DeviceFlowState.Error -> {
                    viewModelScope.launch {
                        Log.e("LoginViewModel", "OAuth device flow error: ${LogRedactor.redact(flowState.error.toString())}")
                        handleOAuthTokenError(flowState.error)
                    }
                }
                is DeviceFlowState.WaitingForUser -> {
                    _uiState.value = _uiState.value.copy(oauthExpiresAt = flowState.expiresAt)
                }
                else -> {}
            }
        }
    }

    internal suspend fun handleOAuthTokenSuccess(
        server: String,
        metadata: OAuthServerMetadata,
        tokenResponse: com.mobilemail.data.oauth.TokenResponse,
        onSuccess: (Account) -> Unit
    ) {
        try {
            if (!beforeSaveSession()) {
                deviceFlowClient?.cancel()
                OAuthBrowserSession.clear()
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = AppError.UnknownError("Не удалось сбросить старый PIN. Повторите вход."),
                    oauthUserCode = null,
                    oauthVerificationUri = null,
                    oauthVerificationUriComplete = null,
                    oauthExpiresAt = null
                )
                return
            }
            val normalizedServer = server.normalizeServerUrl()
            val tempEmail = normalizedServer
            Log.d(
                "LoginViewModel",
                "Сохранение OAuth токенов: expires_in=${tokenResponse.expiresIn}s, has_refresh=${tokenResponse.refreshToken != null}"
            )
            tokenStore.saveTokens(normalizedServer, tempEmail, tokenResponse)

            val savedTokens = tokenStore.getTokens(normalizedServer, tempEmail)
            if (savedTokens == null) {
                error("Не удалось сохранить OAuth токены")
            }
            Log.d("LoginViewModel", "OAuth токены сохранены успешно: has_refresh=${savedTokens.refreshToken != null}")

            val accountResult = try {
                accountLoader.load(normalizedServer, tempEmail, tempEmail, tokenStore, metadata)
            } finally {
                JmapOAuthClient.evict(normalizedServer, tempEmail)
            }

            accountResult.fold(
                onError = { e ->
                    Log.w("LoginViewModel", "Не удалось получить аккаунт через OAuth", e)
                    _uiState.value = _uiState.value.copy(isLoading = false, error = ErrorMapper.mapException(e))
                },
                onSuccess = { account ->
                    Log.d("LoginViewModel", "OAuth вход успешен, account: ${account.id}, сохранение сессии")
                    val accountEmail = account.email.ifBlank { tempEmail }
                    if (accountEmail != tempEmail) {
                        tokenStore.saveTokens(normalizedServer, accountEmail, tokenResponse)
                        tokenStore.clearTokens(normalizedServer, tempEmail)
                    }
                    val savedSession = SavedSession(normalizedServer, accountEmail, account.id)
                    Log.d(
                        "LoginViewModel",
                        "Сохранение сессии: server=$normalizedServer, accountEmail=$accountEmail, " +
                            "tempEmail=$tempEmail, accountId=${account.id}"
                    )
                    sessionStore.saveSession(savedSession.server, savedSession.email, savedSession.accountId)
                    deviceFlowClient?.cancel()
                    OAuthBrowserSession.clear()
                    bringAppToForeground()
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        account = account,
                        loggedInSession = savedSession,
                        oauthUserCode = null,
                        oauthVerificationUri = null,
                        oauthVerificationUriComplete = null,
                        oauthExpiresAt = null
                    )
                    onSuccess(account)
                }
            )
        } catch (e: Exception) {
            Log.e("LoginViewModel", "Ошибка после получения OAuth токена", e)
            _uiState.value = _uiState.value.copy(isLoading = false, error = ErrorMapper.mapException(e))
        }
    }

    private suspend fun handleOAuthTokenError(error: OAuthDeviceFlowError) {
        val appError = when (error) {
            is OAuthDeviceFlowError.AuthorizationPending -> return
            is OAuthDeviceFlowError.SlowDown -> return
            is OAuthDeviceFlowError.ExpiredToken -> AppError.AuthError("Время ожидания истекло. Начните авторизацию заново.")
            is OAuthDeviceFlowError.AccessDenied -> AppError.AuthError("Авторизация отклонена пользователем.")
            is OAuthDeviceFlowError.NetworkError -> AppError.NetworkError(
                errorMessage = error.message,
                errorCause = error.cause,
                isConnectionError = true
            )
            is OAuthDeviceFlowError.ServerError -> AppError.ServerError(
                errorMessage = error.message,
                statusCode = error.statusCode
            )
            is OAuthDeviceFlowError.UnknownError -> AppError.UnknownError(error.message, error.cause)
        }

        _uiState.value = _uiState.value.copy(
            isLoading = false,
            error = appError,
            oauthUserCode = null,
            oauthVerificationUri = null,
            oauthVerificationUriComplete = null,
            oauthExpiresAt = null
        )
        OAuthBrowserSession.clear()
    }

    private fun bringAppToForeground() {
        try {
            val launchIntent = Intent(app, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            app.startActivity(launchIntent)
        } catch (e: Exception) {
            Log.w("LoginViewModel", "Не удалось вернуть приложение на передний план", e)
        }
    }

    fun cancelOAuthLogin() {
        deviceFlowClient?.cancel()
        pkceStore.clear()
        OAuthCallbackStore.clear()
        OAuthBrowserSession.clear()
        _uiState.value = _uiState.value.copy(
            oauthAuthorizationUrl = null,
            isWaitingForBrowserCallback = false,
            oauthUserCode = null,
            oauthVerificationUri = null,
            oauthVerificationUriComplete = null,
            oauthExpiresAt = null
        )
    }

    override fun onCleared() {
        deviceFlowClient?.cancel()
        OAuthBrowserSession.onLoginCleared()
        super.onCleared()
    }
}

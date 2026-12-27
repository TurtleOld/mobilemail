package com.mobilemail.data.preferences
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mobilemail.BuildConfig
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.security.PinLockState
import com.mobilemail.util.normalizeServerUrl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Suppress("TooManyFunctions")
class PreferencesManager(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.dataStore)

    companion object {
        private val SERVER_URL_KEY = stringPreferencesKey("server_url")
        private val SAVED_EMAIL_KEY = stringPreferencesKey("saved_email")
        private val SAVED_ACCOUNT_ID_KEY = stringPreferencesKey("saved_account_id")
        private val SESSION_SAVED_KEY = booleanPreferencesKey("session_saved")
        private val SAVED_ACCOUNTS_KEY = stringPreferencesKey("saved_accounts")
        private val NOTIFICATION_PERMISSION_REQUESTED_KEY = booleanPreferencesKey("notification_permission_requested")
        private val BLOCK_REMOTE_CONTENT_KEY = booleanPreferencesKey("block_remote_content")
        private val NOTIFICATION_PRIVACY_KEY = booleanPreferencesKey("notification_privacy")
        private val NOTIFICATION_PRIVACY_MODE_KEY = stringPreferencesKey("notification_privacy_mode")
        private val CLEAR_CACHE_ON_LOGOUT_KEY = booleanPreferencesKey("clear_cache_on_logout")
        private val SWIPE_RIGHT_ACTION_KEY = stringPreferencesKey("swipe_right_action")
        private val SWIPE_LEFT_ACTION_KEY  = stringPreferencesKey("swipe_left_action")
        private val COLLAPSE_THREADS_KEY = booleanPreferencesKey("collapse_threads")
        private val REALTIME_SYNC_ENABLED_KEY = booleanPreferencesKey("realtime_sync_enabled")
        private val PUSH_TRANSPORT_MODE_KEY = stringPreferencesKey("push_transport_mode")
        private val SYNC_INTERVAL_MINUTES_KEY = longPreferencesKey("sync_interval_minutes")
        private val NTFY_SERVER_URL_KEY = stringPreferencesKey("ntfy_server_url")
        private val NTFY_TOPIC_KEY = stringPreferencesKey("ntfy_topic")
        private val UNIFIED_PUSH_ENDPOINT_KEY = stringPreferencesKey("unified_push_endpoint")
        private val FCM_RELAY_URL_KEY = stringPreferencesKey("fcm_relay_url")
        private val FCM_CHANNEL_ID_KEY = stringPreferencesKey("fcm_channel_id")
        private val JMAP_PUSH_SUBSCRIPTION_ID_KEY = stringPreferencesKey("jmap_push_subscription_id")
        private val UNDO_SEND_DELAY_SECONDS_KEY = longPreferencesKey("undo_send_delay_seconds")
        private val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        private val DYNAMIC_COLOR_KEY = booleanPreferencesKey("dynamic_color")
        const val DEFAULT_SYNC_INTERVAL_MINUTES = 15L
        const val DEFAULT_UNDO_SEND_DELAY_SECONDS = 5L
        const val OAUTH_METADATA_TTL_MILLIS = 24 * 60 * 60 * 1000L
    }

    private fun signatureKey(server: String, email: String) =
        stringPreferencesKey("signature_${server}_$email")

    private fun identitySignatureKey(server: String, email: String, identityId: String) =
        stringPreferencesKey("signature_${server}_${email}_identity_$identityId")

    val serverUrl: Flow<String?> = dataStore.data.map { preferences ->
        preferences[SERVER_URL_KEY]?.let { it.normalizeServerUrl() }?.takeIf { it.isNotBlank() }
    }

    suspend fun saveServerUrl(url: String) {
        val normalized = url.normalizeServerUrl()
        dataStore.edit { preferences ->
            val previous = preferences[SERVER_URL_KEY]?.normalizeServerUrl()
            if (!previous.isNullOrBlank() && previous != normalized) {
                preferences.remove(stringPreferencesKey("oauth_metadata_$previous"))
            }
            if (normalized.isBlank()) {
                preferences.remove(SERVER_URL_KEY)
            } else {
                preferences[SERVER_URL_KEY] = normalized
            }
        }
    }

    suspend fun getServerUrl(): String? {
        return dataStore.data.first()[SERVER_URL_KEY]
            ?.let { it.normalizeServerUrl() }
            ?.takeIf { it.isNotBlank() }
    }

    suspend fun saveSession(server: String, email: String, accountId: String) {
        val normalizedServer = server.normalizeServerUrl()
        dataStore.edit { preferences ->
            preferences[SERVER_URL_KEY] = normalizedServer
            preferences[SAVED_EMAIL_KEY] = email
            preferences[SAVED_ACCOUNT_ID_KEY] = accountId
            preferences[SESSION_SAVED_KEY] = true
            preferences.remove(SAVED_ACCOUNTS_KEY)
        }
    }

    suspend fun setActiveSessionIfUnlocked(
        session: SavedSession?,
        isPinLocked: () -> Boolean,
    ): Boolean {
        var updated = false
        dataStore.edit { preferences ->
            if (isPinLocked()) return@edit
            if (session == null) {
                preferences.remove(SAVED_EMAIL_KEY)
                preferences.remove(SAVED_ACCOUNT_ID_KEY)
                preferences.remove(SERVER_URL_KEY)
                preferences[SESSION_SAVED_KEY] = false
            } else {
                preferences[SERVER_URL_KEY] = session.server
                preferences[SAVED_EMAIL_KEY] = session.email
                preferences[SAVED_ACCOUNT_ID_KEY] = session.accountId
                preferences[SESSION_SAVED_KEY] = true
            }
            updated = true
        }
        return updated
    }

    val savedSession: Flow<SavedSession?> = dataStore.data.map { preferences ->
        readActiveSession(preferences)?.normalized()
            ?: parseAccounts(preferences[SAVED_ACCOUNTS_KEY]).firstOrNull()?.normalized()
    }

    suspend fun getSavedSession(): SavedSession? = savedSession.first()

    private fun readActiveSession(preferences: Preferences): SavedSession? {
        val server = preferences[SERVER_URL_KEY]
        val email = preferences[SAVED_EMAIL_KEY]
        val accountId = preferences[SAVED_ACCOUNT_ID_KEY]
        val isSaved = preferences[SESSION_SAVED_KEY] ?: false

        val hasCredentials = !server.isNullOrBlank() && !email.isNullOrBlank()
        return if (isSaved && hasCredentials && !accountId.isNullOrBlank()) {
            SavedSession(server, email, accountId)
        } else {
            null
        }
    }

    private fun SavedSession.normalized(): SavedSession = copy(server = server.normalizeServerUrl())

    internal suspend fun getLegacySavedAccounts(): List<SavedSession> {
        val preferences = dataStore.data.first()
        val legacyAccounts = parseAccounts(preferences[SAVED_ACCOUNTS_KEY])
        if (legacyAccounts.isNotEmpty()) return legacyAccounts
        return listOfNotNull(readActiveSession(preferences)?.normalized())
    }

    suspend fun isNotificationPermissionRequested(): Boolean {
        return dataStore.data.first()[NOTIFICATION_PERMISSION_REQUESTED_KEY] ?: false
    }

    suspend fun markNotificationPermissionRequested() {
        dataStore.edit { preferences ->
            preferences[NOTIFICATION_PERMISSION_REQUESTED_KEY] = true
        }
    }

    suspend fun clearSession() {
        dataStore.edit { preferences ->
            preferences.remove(SAVED_EMAIL_KEY)
            preferences.remove(SAVED_ACCOUNT_ID_KEY)
            preferences.remove(SAVED_ACCOUNTS_KEY)
            preferences[SESSION_SAVED_KEY] = false
        }
    }

    suspend fun clearAllSessions() {
        dataStore.edit { preferences ->
            preferences.remove(SAVED_EMAIL_KEY)
            preferences.remove(SAVED_ACCOUNT_ID_KEY)
            preferences.remove(SERVER_URL_KEY)
            preferences.remove(SAVED_ACCOUNTS_KEY)
            preferences[SESSION_SAVED_KEY] = false
        }
    }

    val blockRemoteContent: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[BLOCK_REMOTE_CONTENT_KEY] ?: true
    }

    suspend fun isBlockRemoteContentEnabled(): Boolean {
        return dataStore.data.first()[BLOCK_REMOTE_CONTENT_KEY] ?: true
    }

    suspend fun setBlockRemoteContent(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[BLOCK_REMOTE_CONTENT_KEY] = enabled
        }
    }

    val notificationPrivacyMode: Flow<NotificationPrivacyMode> = combine(
        dataStore.data,
        PinLockState.isPinEnabled
    ) { preferences, isPinEnabled ->
        notificationPrivacyMode(preferences, isPinEnabled)
    }

    val notificationPrivacy: Flow<Boolean> = notificationPrivacyMode.map { mode ->
        mode == NotificationPrivacyMode.PRIVATE_CONTENT
    }

    suspend fun isNotificationPrivacyEnabled(
        isPinEnabled: Boolean = PinLockState.isPinEnabled.value
    ): Boolean {
        return getNotificationPrivacyMode(isPinEnabled) == NotificationPrivacyMode.PRIVATE_CONTENT
    }

    suspend fun setNotificationPrivacy(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[NOTIFICATION_PRIVACY_KEY] = enabled
            preferences[NOTIFICATION_PRIVACY_MODE_KEY] = if (enabled) {
                NotificationPrivacyMode.PRIVATE_CONTENT.name
            } else {
                NotificationPrivacyMode.SHOW_DETAILS.name
            }
        }
    }

    suspend fun getNotificationPrivacyMode(
        isPinEnabled: Boolean = PinLockState.isPinEnabled.value
    ): NotificationPrivacyMode {
        return notificationPrivacyMode(dataStore.data.first(), isPinEnabled)
    }

    suspend fun getNotificationPrivacyMode(
        isPinEnabledProvider: () -> Boolean,
    ): NotificationPrivacyMode {
        val preferences = dataStore.data.first()
        return notificationPrivacyMode(preferences, isPinEnabledProvider())
    }

    suspend fun setNotificationPrivacyMode(mode: NotificationPrivacyMode) {
        dataStore.edit { preferences ->
            preferences[NOTIFICATION_PRIVACY_MODE_KEY] = mode.name
            preferences[NOTIFICATION_PRIVACY_KEY] = mode == NotificationPrivacyMode.PRIVATE_CONTENT
        }
    }

    private fun notificationPrivacyMode(
        preferences: Preferences,
        isPinEnabled: Boolean,
    ): NotificationPrivacyMode {
        return defaultNotificationPrivacyMode(
            storedModeName = preferences[NOTIFICATION_PRIVACY_MODE_KEY],
            legacyPrivacyEnabled = preferences[NOTIFICATION_PRIVACY_KEY],
            isPinEnabled = isPinEnabled,
        )
    }

    val clearCacheOnLogout: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[CLEAR_CACHE_ON_LOGOUT_KEY] ?: true
    }

    suspend fun isClearCacheOnLogoutEnabled(): Boolean {
        return dataStore.data.first()[CLEAR_CACHE_ON_LOGOUT_KEY] ?: true
    }

    suspend fun setClearCacheOnLogout(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[CLEAR_CACHE_ON_LOGOUT_KEY] = enabled
        }
    }

    val collapseThreads: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[COLLAPSE_THREADS_KEY] ?: true
    }

    suspend fun isCollapseThreadsEnabled(): Boolean {
        return dataStore.data.first()[COLLAPSE_THREADS_KEY] ?: true
    }

    suspend fun setCollapseThreads(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[COLLAPSE_THREADS_KEY] = enabled
        }
    }

    val realtimeSyncEnabled: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[REALTIME_SYNC_ENABLED_KEY] ?: true
    }

    suspend fun isRealtimeSyncEnabled(): Boolean =
        dataStore.data.first()[REALTIME_SYNC_ENABLED_KEY] ?: true

    suspend fun setRealtimeSyncEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[REALTIME_SYNC_ENABLED_KEY] = enabled
        }
    }

    val pushTransportMode: Flow<PushTransportMode> = dataStore.data.map { preferences ->
        preferences[PUSH_TRANSPORT_MODE_KEY]
            ?.let { runCatching { PushTransportMode.valueOf(it) }.getOrNull() }
            ?: PushTransportMode.POLLING_ONLY
    }

    suspend fun getPushTransportMode(): PushTransportMode = pushTransportMode.first()

    suspend fun setPushTransportMode(mode: PushTransportMode) {
        dataStore.edit { preferences ->
            preferences[PUSH_TRANSPORT_MODE_KEY] = mode.name
        }
    }

    val syncIntervalMinutes: Flow<Long> = dataStore.data.map { preferences ->
        (preferences[SYNC_INTERVAL_MINUTES_KEY] ?: DEFAULT_SYNC_INTERVAL_MINUTES)
            .coerceAtLeast(DEFAULT_SYNC_INTERVAL_MINUTES)
    }

    suspend fun getSyncIntervalMinutes(): Long = syncIntervalMinutes.first()

    suspend fun setSyncIntervalMinutes(minutes: Long) {
        dataStore.edit { preferences ->
            preferences[SYNC_INTERVAL_MINUTES_KEY] = minutes.coerceAtLeast(DEFAULT_SYNC_INTERVAL_MINUTES)
        }
    }

    suspend fun getNtfyServerUrl(): String? =
        dataStore.data.first()[NTFY_SERVER_URL_KEY]?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun setNtfyServerUrl(url: String?) {
        val trimmed = url?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(NTFY_SERVER_URL_KEY)
            } else {
                preferences[NTFY_SERVER_URL_KEY] = trimmed
            }
        }
    }

    suspend fun getNtfyTopic(): String? =
        dataStore.data.first()[NTFY_TOPIC_KEY]?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun setNtfyTopic(topic: String?) {
        val trimmed = topic?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(NTFY_TOPIC_KEY)
            } else {
                preferences[NTFY_TOPIC_KEY] = trimmed
            }
        }
    }

    suspend fun getUnifiedPushEndpoint(): String? =
        dataStore.data.first()[UNIFIED_PUSH_ENDPOINT_KEY]?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun setUnifiedPushEndpoint(endpoint: String?) {
        val trimmed = endpoint?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(UNIFIED_PUSH_ENDPOINT_KEY)
            } else {
                preferences[UNIFIED_PUSH_ENDPOINT_KEY] = trimmed
            }
        }
    }

    suspend fun getFcmRelayUrl(): String? {
        val stored = dataStore.data.first()[FCM_RELAY_URL_KEY]?.trim()?.takeIf { it.isNotEmpty() }
        return stored ?: BuildConfig.MOBILE_PUSH_PROXY_URL.trim().takeIf { it.isNotEmpty() }
    }

    suspend fun setFcmRelayUrl(url: String?) {
        val trimmed = url?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(FCM_RELAY_URL_KEY)
            } else {
                preferences[FCM_RELAY_URL_KEY] = trimmed
            }
        }
    }

    suspend fun getFcmChannelId(): String? =
        dataStore.data.first()[FCM_CHANNEL_ID_KEY]?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun setFcmChannelId(channelId: String?) {
        val trimmed = channelId?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(FCM_CHANNEL_ID_KEY)
            } else {
                preferences[FCM_CHANNEL_ID_KEY] = trimmed
            }
        }
    }

    suspend fun getJmapPushSubscriptionId(): String? =
        dataStore.data.first()[JMAP_PUSH_SUBSCRIPTION_ID_KEY]?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun setJmapPushSubscriptionId(id: String?) {
        val trimmed = id?.trim().orEmpty()
        dataStore.edit { preferences ->
            if (trimmed.isEmpty()) {
                preferences.remove(JMAP_PUSH_SUBSCRIPTION_ID_KEY)
            } else {
                preferences[JMAP_PUSH_SUBSCRIPTION_ID_KEY] = trimmed
            }
        }
    }

    suspend fun clearPushConfiguration() {
        dataStore.edit { preferences ->
            preferences[PUSH_TRANSPORT_MODE_KEY] = PushTransportMode.POLLING_ONLY.name
            preferences.remove(NTFY_TOPIC_KEY)
            preferences.remove(UNIFIED_PUSH_ENDPOINT_KEY)
            preferences.remove(FCM_CHANNEL_ID_KEY)
            preferences.remove(JMAP_PUSH_SUBSCRIPTION_ID_KEY)
        }
    }

    val swipeRightAction: Flow<SwipeAction> = dataStore.data.map { preferences ->
        preferences[SWIPE_RIGHT_ACTION_KEY]
            ?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() }
            ?: SwipeAction.ARCHIVE
    }

    val swipeLeftAction: Flow<SwipeAction> = dataStore.data.map { preferences ->
        preferences[SWIPE_LEFT_ACTION_KEY]
            ?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() }
            ?: SwipeAction.DELETE
    }

    suspend fun setSwipeRightAction(action: SwipeAction) {
        dataStore.edit { it[SWIPE_RIGHT_ACTION_KEY] = action.name }
    }

    suspend fun setSwipeLeftAction(action: SwipeAction) {
        dataStore.edit { it[SWIPE_LEFT_ACTION_KEY] = action.name }
    }

    val undoSendDelaySeconds: Flow<Long> = dataStore.data.map { preferences ->
        (preferences[UNDO_SEND_DELAY_SECONDS_KEY] ?: DEFAULT_UNDO_SEND_DELAY_SECONDS)
            .coerceIn(0L, 30L)
    }

    suspend fun getUndoSendDelaySeconds(): Long = undoSendDelaySeconds.first()

    suspend fun setUndoSendDelaySeconds(seconds: Long) {
        dataStore.edit { it[UNDO_SEND_DELAY_SECONDS_KEY] = seconds.coerceIn(0L, 30L) }
    }

    val themeMode: Flow<ThemeMode> = dataStore.data.map { preferences ->
        preferences[THEME_MODE_KEY]
            ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
            ?: ThemeMode.SYSTEM
    }

    suspend fun getThemeMode(): ThemeMode = themeMode.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[THEME_MODE_KEY] = mode.name }
    }

    val dynamicColor: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[DYNAMIC_COLOR_KEY] ?: true
    }

    suspend fun isDynamicColorEnabled(): Boolean = dynamicColor.first()

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[DYNAMIC_COLOR_KEY] = enabled }
    }

    fun signature(server: String, email: String): Flow<String?> = dataStore.data.map { preferences ->
        preferences[signatureKey(server, email)]
    }

    suspend fun saveSignature(
        server: String,
        email: String,
        signature: String,
        identityId: String? = null
    ) {
        dataStore.edit { preferences ->
            if (identityId.isNullOrBlank()) {
                preferences[signatureKey(server, email)] = signature
            } else {
                preferences[identitySignatureKey(server, email, identityId)] = signature
            }
        }
    }

    suspend fun getSignature(
        server: String,
        email: String,
        identityId: String? = null
    ): String? {
        val preferences = dataStore.data.first()
        val accountSignature = preferences[signatureKey(server, email)]
        if (identityId.isNullOrBlank()) return accountSignature
        return preferences[identitySignatureKey(server, email, identityId)] ?: accountSignature
    }

    suspend fun saveOAuthMetadata(
        server: String,
        metadata: OAuthServerMetadata,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val key = stringPreferencesKey("oauth_metadata_${server.normalizeServerUrl()}")
        val json = serializeOAuthMetadata(metadata, nowMillis)
        dataStore.edit { preferences ->
            preferences[key] = json
        }
    }

    suspend fun getOAuthMetadata(
        server: String,
        nowMillis: Long = System.currentTimeMillis(),
        maxAgeMillis: Long = OAUTH_METADATA_TTL_MILLIS
    ): OAuthServerMetadata? {
        val key = stringPreferencesKey("oauth_metadata_${server.normalizeServerUrl()}")
        val jsonStr = dataStore.data.first()[key] ?: return null
        val metadata = deserializeOAuthMetadata(jsonStr, server, nowMillis, maxAgeMillis)
        if (metadata == null) {
            dataStore.edit { preferences ->
                if (preferences[key] == jsonStr) {
                    preferences.remove(key)
                }
            }
        }
        return metadata
    }

    suspend fun clearOAuthMetadata(server: String, expectedTokenEndpoint: String? = null) {
        val key = stringPreferencesKey("oauth_metadata_${server.normalizeServerUrl()}")
        dataStore.edit { preferences ->
            if (expectedTokenEndpoint == null) {
                preferences.remove(key)
                return@edit
            }
            val jsonStr = preferences[key] ?: return@edit
            val storedEndpoint = runCatching {
                JSONObject(jsonStr).optString("tokenEndpoint")
            }.getOrNull()
            if (storedEndpoint == expectedTokenEndpoint) {
                preferences.remove(key)
            }
        }
    }

    suspend fun saveOAuthClientId(server: String, clientId: String) {
        val key = oauthClientIdKey(server)
        val trimmed = clientId.trim()
        dataStore.edit { preferences ->
            if (trimmed.isBlank()) {
                preferences.remove(key)
            } else {
                preferences[key] = trimmed
            }
        }
    }

    suspend fun getOAuthClientId(server: String): String? {
        val key = oauthClientIdKey(server)
        return dataStore.data.first()[key]?.trim()?.takeIf { it.isNotBlank() }
    }

    suspend fun clearOAuthClientId(server: String) {
        val key = oauthClientIdKey(server)
        dataStore.edit { preferences ->
            preferences.remove(key)
        }
    }

    suspend fun resolveOAuthClientId(server: String): String =
        getOAuthClientId(server) ?: BuildConfig.OAUTH_CLIENT_ID

    private fun oauthClientIdKey(server: String) =
        stringPreferencesKey("oauth_client_id_${server.normalizeServerUrl()}")
}

data class SavedSession(
    val server: String,
    val email: String,
    val accountId: String
)

private fun parseAccounts(raw: String?): List<SavedSession> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val server = item.optString("server")
                val email = item.optString("email")
                val accountId = item.optString("accountId")
                if (server.isNotBlank() && email.isNotBlank() && accountId.isNotBlank()) {
                    add(SavedSession(server, email, accountId))
                }
            }
        }
    }.getOrDefault(emptyList())
}

internal fun serializeOAuthMetadata(
    metadata: OAuthServerMetadata,
    cachedAtMillis: Long
): String = JSONObject().apply {
    put("issuer", metadata.issuer)
    put("deviceAuthorizationEndpoint", metadata.deviceAuthorizationEndpoint)
    put("tokenEndpoint", metadata.tokenEndpoint)
    put("authorizationEndpoint", metadata.authorizationEndpoint)
    put("registrationEndpoint", metadata.registrationEndpoint)
    put("introspectionEndpoint", metadata.introspectionEndpoint)
    put("revocationEndpoint", metadata.revocationEndpoint)
    put("grantTypesSupported", metadata.grantTypesSupported.joinToString(","))
    put("responseTypesSupported", metadata.responseTypesSupported?.joinToString(","))
    put("scopesSupported", metadata.scopesSupported?.joinToString(","))
    put("codeChallengeMethodsSupported", metadata.codeChallengeMethodsSupported?.joinToString(","))
    put("cachedAt", cachedAtMillis)
}.toString()

internal fun deserializeOAuthMetadata(
    jsonStr: String,
    server: String,
    nowMillis: Long,
    maxAgeMillis: Long = PreferencesManager.OAUTH_METADATA_TTL_MILLIS
): OAuthServerMetadata? = try {
    val json = JSONObject(jsonStr)
    val cachedAt = if (json.has("cachedAt") && !json.isNull("cachedAt")) {
        json.getLong("cachedAt")
    } else {
        return null
    }
    if (cachedAt <= 0L || nowMillis - cachedAt > maxAgeMillis) {
        return null
    }
    val issuer = json.getString("issuer")
    val deviceAuthorizationEndpoint = json.optNullableString("deviceAuthorizationEndpoint")
    val tokenEndpoint = json.getString("tokenEndpoint")
    val authorizationEndpoint = json.optNullableString("authorizationEndpoint")
    val registrationEndpoint = json.optNullableString("registrationEndpoint")
    val introspectionEndpoint = json.optNullableString("introspectionEndpoint")
    val revocationEndpoint = json.optNullableString("revocationEndpoint")
    val grantTypesSupported = json.optString("grantTypesSupported", "").split(",").filter { it.isNotBlank() }
    val responseTypesSupported = json.optNullableString("responseTypesSupported")?.split(",")?.filter { it.isNotBlank() }
    val scopesSupported = json.optNullableString("scopesSupported")?.split(",")?.filter { it.isNotBlank() }
    val codeChallengeMethodsSupported = json.optNullableString("codeChallengeMethodsSupported")
        ?.split(",")
        ?.filter { it.isNotBlank() }

    if (tokenEndpoint.isBlank() || (deviceAuthorizationEndpoint == null && authorizationEndpoint == null)) {
        return null
    }
    val metadata = OAuthServerMetadata(
        issuer = issuer,
        deviceAuthorizationEndpoint = deviceAuthorizationEndpoint,
        tokenEndpoint = tokenEndpoint,
        authorizationEndpoint = authorizationEndpoint,
        registrationEndpoint = registrationEndpoint,
        introspectionEndpoint = introspectionEndpoint,
        revocationEndpoint = revocationEndpoint,
        grantTypesSupported = grantTypesSupported,
        responseTypesSupported = responseTypesSupported,
        scopesSupported = scopesSupported,
        codeChallengeMethodsSupported = codeChallengeMethodsSupported
    )
    if (!OAuthOriginValidator.isMetadataValid(metadata, server)) {
        return null
    }
    metadata
} catch (_: Exception) {
    null
}

private fun JSONObject.optNullableString(key: String): String? {
    val value = optString(key, "")
    return value.takeIf { it.isNotBlank() }
}

enum class SwipeAction {
    ARCHIVE, DELETE, MARK_READ, NONE
}

internal fun defaultNotificationPrivacyMode(
    storedModeName: String?,
    legacyPrivacyEnabled: Boolean?,
    isPinEnabled: Boolean,
): NotificationPrivacyMode {
    val storedMode = storedModeName
        ?.let { runCatching { NotificationPrivacyMode.valueOf(it) }.getOrNull() }
    if (storedMode != null) return storedMode

    return if (legacyPrivacyEnabled == true || isPinEnabled) {
        NotificationPrivacyMode.PRIVATE_CONTENT
    } else {
        NotificationPrivacyMode.SHOW_DETAILS
    }
}

enum class NotificationPrivacyMode {
    SHOW_DETAILS,
    PRIVATE_CONTENT,
    HIDE_ON_LOCK_SCREEN,
    DISABLED
}

enum class PushTransportMode {
    FCM_RELAY,
    UNIFIED_PUSH,
    NTFY_DIRECT,
    POLLING_ONLY
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

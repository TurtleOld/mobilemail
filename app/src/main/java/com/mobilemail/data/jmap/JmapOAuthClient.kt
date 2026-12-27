package com.mobilemail.data.jmap

import android.util.Log
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.BatchEmailSetResult
import com.mobilemail.data.model.BodyPart
import com.mobilemail.data.model.BodyValue
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapBodyPart
import com.mobilemail.data.model.JmapCoreCapabilities
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapIdentity
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapQuota
import com.mobilemail.data.model.JmapSearchSnippet
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.model.JmapThread
import com.mobilemail.data.model.JmapVacationResponse
import com.mobilemail.data.model.PrimaryAccounts
import com.mobilemail.data.oauth.OAuthAccessTokenProvider
import com.mobilemail.data.oauth.OAuthHttpClientFactory
import com.mobilemail.data.oauth.OAuthOriginValidator
import com.mobilemail.data.oauth.OAuthRefreshFailure
import com.mobilemail.data.oauth.OAuthRefreshFailureClassifier
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.OAuthTokenRefresh
import com.mobilemail.data.oauth.OAuthTransientRefreshException
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenStore
import com.mobilemail.data.oauth.asOneShot
import com.mobilemail.data.oauth.isAmbiguousRefreshTransportFailure
import com.mobilemail.data.security.WipeEpoch
import com.mobilemail.util.LogRedactor
import com.mobilemail.util.normalizeServerUrl
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
class JmapOAuthClient(
    private val baseUrl: String,
    private val email: String,
    private val accountId: String,
    private val tokenStoreAccess: TokenStoreAccess,
    private val metadata: OAuthServerMetadata,
    private val clientId: String,
    baseHttpClient: OkHttpClient = OAuthHttpClientFactory.sharedClient,
    private val onMetadataInvalidated: (suspend (failedTokenEndpoint: String) -> Unit)? = null
) : JmapApi {
    companion object {
        private const val HTTP_SERVER_ERROR = 500
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
        private const val MAX_SAME_ORIGIN_REDIRECTS = 5
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private val SAFE_REDIRECT_METHODS = setOf("GET", "HEAD")
        private val AUTH_ERROR_STATUS_CODES = setOf(400, 401, 403)
        private const val CAPABILITY_CORE = "urn:ietf:params:jmap:core"
        private const val CAPABILITY_MAIL = "urn:ietf:params:jmap:mail"
        private const val CAPABILITY_SUBMISSION = "urn:ietf:params:jmap:submission"
        private const val CAPABILITY_VACATION = "urn:ietf:params:jmap:vacationresponse"
        private const val CAPABILITY_QUOTA = "urn:ietf:params:jmap:quota"
        private const val DEFAULT_MAX_OBJECTS_IN_SET = 500
        private val HEADER_FOLDING_REGEX = Regex("\\r?\\n[ \\t]+")
        private val INTERESTING_HEADER_NAMES = listOf(
            "List-Unsubscribe",
            "List-Unsubscribe-Post",
            "Authentication-Results",
            "Received-SPF",
            "DKIM-Signature",
            "Return-Path",
            "Reply-To",
            "List-Id"
        )
        private val clientCache = mutableMapOf<String, JmapOAuthClient>()
        private val accountTokenMutexes = ConcurrentHashMap<String, Mutex>()
        private val lock = Any()
        private val BODY_PROPERTIES = setOf("bodyStructure", "bodyValues", "textBody", "htmlBody")
        private val DEFAULT_EMAIL_PROPERTIES = listOf(
            "id", "threadId", "mailboxIds", "keywords", "size",
            "receivedAt", "hasAttachment", "preview", "subject",
            "from", "to", "cc", "bcc", "bodyStructure", "bodyValues",
            "textBody", "htmlBody", "messageId", "inReplyTo", "references",
            "attachments"
        )

        private fun tokenMutexFor(serverUrl: String, email: String): Mutex {
            val key = "${serverUrl.normalizeServerUrl()}:$email"
            return accountTokenMutexes.getOrPut(key) { Mutex() }
        }

        fun getOrCreate(
            serverUrl: String,
            email: String,
            accountId: String,
            tokenStore: TokenStore,
            metadata: OAuthServerMetadata,
            clientId: String,
            onMetadataInvalidated: (suspend (failedTokenEndpoint: String) -> Unit)? = null
        ): JmapOAuthClient {
            val normalizedServer = serverUrl.normalizeServerUrl()
            val key = "$normalizedServer:$email"
            synchronized(lock) {
                val existing = clientCache[key]
                if (existing != null && existing.metadata == metadata) {
                    return existing
                }
                return JmapOAuthClient(
                    normalizedServer,
                    email,
                    accountId,
                    AndroidTokenStoreAccess(tokenStore),
                    metadata,
                    clientId,
                    onMetadataInvalidated = onMetadataInvalidated
                ).also { clientCache[key] = it }
            }
        }

        fun getOrCreate(
            serverUrl: String,
            email: String,
            accountId: String,
            tokenStore: TokenStoreAccess,
            metadata: OAuthServerMetadata,
            clientId: String,
            onMetadataInvalidated: (suspend (failedTokenEndpoint: String) -> Unit)? = null
        ): JmapOAuthClient {
            val normalizedServer = serverUrl.normalizeServerUrl()
            val key = "$normalizedServer:$email"
            synchronized(lock) {
                val existing = clientCache[key]
                if (existing != null && existing.metadata == metadata) {
                    return existing
                }
                return JmapOAuthClient(
                    normalizedServer,
                    email,
                    accountId,
                    tokenStore,
                    metadata,
                    clientId,
                    onMetadataInvalidated = onMetadataInvalidated
                ).also { clientCache[key] = it }
            }
        }

        fun evict(serverUrl: String, email: String) {
            val key = "${serverUrl.normalizeServerUrl()}:$email"
            synchronized(lock) {
                clientCache.remove(key)
            }
        }

        private fun evictIfSame(serverUrl: String, email: String, instance: JmapOAuthClient) {
            val key = "${serverUrl.normalizeServerUrl()}:$email"
            synchronized(lock) {
                if (clientCache[key] === instance) {
                    clientCache.remove(key)
                }
            }
        }

        fun clearCache() {
            synchronized(lock) {
                clientCache.clear()
            }
        }
    }

    private val serverUrl = baseUrl.normalizeServerUrl()
    private val trustedOrigin = OAuthOriginValidator.requireHttpsOrigin(serverUrl, "serverUrl")
    private val tokenRefresh = OAuthTokenRefresh(
        metadata,
        clientId,
        OAuthHttpClientFactory.forTokenRefresh(baseHttpClient)
    )
    private val accessTokenProvider = JmapAccessTokenProvider()
    private val client = OAuthHttpClientFactory.authorizedClient(
        tokenProvider = accessTokenProvider,
        trustedOrigin = trustedOrigin,
        baseClient = baseHttpClient
    )
    private val sendClient = OAuthHttpClientFactory.forSend(client)

    private var session: JmapSession? = null

    private val sessionMutex = Mutex()
    private val tokenMutex = tokenMutexFor(serverUrl, email)
    private val requestSemaphore = Semaphore(permits = 2)

    private suspend fun resolveAccessToken(): String = tokenMutex.withLock {
        val stored = tokenStoreAccess.getTokens(serverUrl, email)

        if (stored != null && stored.isValid()) return@withLock stored.accessToken

        if (stored?.refreshToken != null) {
            return@withLock refreshAndStore(stored.refreshToken)
        }

        throw OAuthTokenExpiredException("Токен отсутствует или истёк. Требуется авторизация.")
    }

    /**
     * Возвращает access-токен, действующий не меньше [refreshWindowMillis].
     * Обновление выполняется под [tokenMutex], поэтому параллельные вызовы делают один запрос.
     */
    suspend fun getValidAccessToken(refreshWindowMillis: Long = 0L): String = tokenMutex.withLock {
        val stored = tokenStoreAccess.getTokens(serverUrl, email)

        if (stored != null && !needsRefresh(stored, refreshWindowMillis)) {
            return@withLock stored.accessToken
        }

        val refreshToken = stored?.refreshToken
            ?: throw OAuthTokenExpiredException("Токен отсутствует или истёк. Требуется авторизация.")

        refreshAndStore(refreshToken)
    }

    private fun saveTokensIfEpochCurrent(startEpoch: Long, newToken: com.mobilemail.data.oauth.TokenResponse) {
        WipeEpoch.withWriteGuard(startEpoch) {
            tokenStoreAccess.saveTokens(serverUrl, email, newToken)
        } ?: throw SessionResetDuringRefreshException("Сессия сброшена во время обновления токена.")
    }

    private fun needsRefresh(stored: StoredToken, refreshWindowMillis: Long): Boolean {
        if (stored.isExpired()) return true
        val expiresAt = stored.expiresAt ?: return refreshWindowMillis > 0
        return refreshWindowMillis > 0 && expiresAt - System.currentTimeMillis() <= refreshWindowMillis
    }

    // Token at the time the 401 was observed; passed so we can detect a concurrent refresh.
    private suspend fun refreshAccessToken(staleToken: String? = null): String = tokenMutex.withLock {
        val stored = tokenStoreAccess.getTokens(serverUrl, email)

        // Another coroutine already refreshed while we were waiting for the lock.
        val alreadyRefreshed = staleToken != null && stored != null &&
            stored.accessToken != staleToken && stored.isValid()
        if (alreadyRefreshed) {
            return@withLock stored.accessToken
        }

        if (stored?.refreshToken != null) {
            return@withLock refreshAndStore(stored.refreshToken)
        }

        throw OAuthTokenExpiredException("Токен отсутствует. Требуется авторизация.")
    }

    /**
     * Транзиентный сбой (таймаут, обрыв сети, 5xx) пробрасывается как есть —
     * токены остаются на месте, чтобы следующая попытка могла повторить
     * обновление. Только подтверждённый терминальный отказ сервера
     * авторизации (400/401/403, см. [OAuthRefreshFailureClassifier]) очищает
     * хранилище и переводит приложение в состояние «нужен повторный вход».
     */
    private suspend fun refreshAndStore(refreshToken: String): String {
        val current = tokenStoreAccess.getTokens(serverUrl, email)
        if (current?.refreshToken == refreshToken && current.refreshOutcomeUnknown) {
            throw OAuthTransientRefreshException(
                "Предыдущая попытка обновления токена завершилась с неизвестным исходом; повтор заблокирован."
            )
        }
        val startEpoch = WipeEpoch.current()
        markRefreshInFlightOrThrow(startEpoch, refreshToken)
        try {
            val newToken = tokenRefresh.refreshToken(refreshToken)
            saveTokensIfEpochCurrent(startEpoch, newToken)
            return newToken.accessToken
        } catch (e: com.mobilemail.data.oauth.OAuthException) {
            if (e.statusCode == HTTP_NOT_FOUND) {
                onMetadataInvalidated?.invoke(metadata.tokenEndpoint)
                evictIfSame(serverUrl, email, this)
            }
            handleRefreshFailure(e, startEpoch, refreshToken)
        } catch (e: Exception) {
            handleRefreshFailure(e, startEpoch, refreshToken)
        }
    }

    private fun markRefreshInFlightOrThrow(startEpoch: Long, refreshToken: String) {
        // WAL: persist unknown-outcome marker before sending POST so a process kill in-flight
        // cannot cause the same rotated refresh token to be re-sent later.
        val marked = WipeEpoch.withWriteGuard(startEpoch) {
            tokenStoreAccess.markRefreshOutcomeUnknown(serverUrl, email, refreshToken)
        } ?: throw SessionResetDuringRefreshException("Сессия сброшена перед обновлением токена.")
        if (!marked) {
            throw OAuthTransientRefreshException(
                "Не удалось зафиксировать состояние обновления токена перед отправкой."
            )
        }
    }

    private fun handleRefreshFailure(
        error: Exception,
        startEpoch: Long,
        rejectedRefreshToken: String
    ): Nothing {
        val toThrow: Throwable = when {
            error is SessionResetDuringRefreshException -> error
            !WipeEpoch.isCurrent(startEpoch) ->
                SessionResetDuringRefreshException("Сессия сброшена во время обновления токена.", error)
            else -> when (val outcome = OAuthRefreshFailureClassifier.classify(error)) {
                is OAuthRefreshFailure.TerminalAuthFailure -> {
                    if (error is com.mobilemail.data.oauth.OAuthException) {
                        WipeEpoch.withWriteGuard(startEpoch) {
                            tokenStoreAccess.clearTokensIfRefreshTokenMatches(
                                serverUrl,
                                email,
                                rejectedRefreshToken
                            )
                        }
                    }
                    OAuthTokenExpiredException("Не удалось обновить токен: ${outcome.reason}", outcome.cause)
                }
                is OAuthRefreshFailure.Transient -> {
                    if (!isAmbiguousRefreshTransportFailure(outcome.cause)) {
                        WipeEpoch.withWriteGuard(startEpoch) {
                            tokenStoreAccess.clearRefreshOutcomeUnknown(serverUrl, email, rejectedRefreshToken)
                        }
                    }
                    wrapIfTransientAuthStatus(outcome.cause)
                }
            }
        }
        throw toThrow
    }

    private fun wrapIfTransientAuthStatus(cause: Throwable): Throwable {
        if (cause is com.mobilemail.data.oauth.OAuthException &&
            cause.statusCode in AUTH_ERROR_STATUS_CODES
        ) {
            return OAuthTransientRefreshException(
                "Временная ошибка обновления OAuth-токена: ${cause.message}",
                cause
            )
        }
        return cause
    }

    private inner class JmapAccessTokenProvider : OAuthAccessTokenProvider {
        override fun getAccessToken(): String = kotlinx.coroutines.runBlocking {
            this@JmapOAuthClient.resolveAccessToken()
        }

        override fun refreshAccessToken(staleToken: String?): String = kotlinx.coroutines.runBlocking {
            this@JmapOAuthClient.refreshAccessToken(staleToken)
        }
    }

    override suspend fun getSession(): JmapSession {
        return sessionMutex.withLock {
            session?.let { return@withLock it }

            val sessionUrl = "$serverUrl/.well-known/jmap"

            val request = Request.Builder()
                .url(sessionUrl)
                .header("Accept", "application/json")
                .get()
                .build()

            val (code, contentType, body) = executeCancellable(request) { response ->
                Triple(response.code, response.header("Content-Type"), response.body.string())
            }

            if (code != HTTP_OK) {
                val problemDetail = JmapResponseValidator.extractProblemDetail(contentType, body)
                val message = if (problemDetail != null) {
                    "JMAP session failed: код $code, $problemDetail"
                } else {
                    "JMAP session failed: код $code"
                }
                throw JmapHttpException(code, message)
            }

            val created = parseSession(JSONObject(body))
            session = created
            return@withLock created
        }
    }


    private suspend fun resolveAccountId(accountId: String?): String {
        val session = getSession()
        return accountId ?: session.primaryAccounts?.mail
            ?: session.accounts.keys.firstOrNull() ?: this.accountId
    }

    private fun parseSession(json: JSONObject): JmapSession {
        val accountsJson = json.optJSONObject("accounts") ?: JSONObject()
        val accounts = mutableMapOf<String, JmapAccount>()

        accountsJson.keys().forEach { accountId ->
            val accountJson = accountsJson.optJSONObject(accountId)
            if (accountJson != null) {
                accounts[accountId] = JmapAccount(
                    id = accountId,
                    name = accountJson.optString("name", accountId),
                    username = accountJson.optStringOrNull("username"),
                    isPersonal = accountJson.optBoolean("isPersonal", true),
                    isReadOnly = accountJson.optBoolean("isReadOnly", false),
                    accountCapabilities = accountJson.optJSONObject("accountCapabilities")?.toMap()
                )
            }
        }

        val primaryAccountsJson = json.optJSONObject("primaryAccounts")
        val primaryAccounts = primaryAccountsJson?.let {
            PrimaryAccounts(
                mail = it.optStringOrNull(CAPABILITY_MAIL) ?: it.optStringOrNull("mail")
            )
        }

        val capabilitiesJson = json.optJSONObject("capabilities")
        val coreJson = capabilitiesJson?.optJSONObject(CAPABILITY_CORE)
        val coreLimits = coreJson?.let { core ->
            JmapCoreCapabilities(
                maxSizeUpload = core.optLongOrNull("maxSizeUpload"),
                maxConcurrentUpload = core.optIntOrNull("maxConcurrentUpload"),
                maxSizeRequest = core.optLongOrNull("maxSizeRequest"),
                maxConcurrentRequests = core.optIntOrNull("maxConcurrentRequests"),
                maxCallsInRequest = core.optIntOrNull("maxCallsInRequest"),
                maxObjectsInGet = core.optIntOrNull("maxObjectsInGet"),
                maxObjectsInSet = core.optIntOrNull("maxObjectsInSet")
            )
        }

        return JmapSession(
            apiUrl = OAuthOriginValidator.requireSameOriginHttps(
                json.getString("apiUrl"),
                trustedOrigin,
                "apiUrl"
            ),
            downloadUrl = OAuthOriginValidator.requireSameOriginHttps(
                json.getString("downloadUrl"),
                trustedOrigin,
                "downloadUrl"
            ),
            uploadUrl = OAuthOriginValidator.requireSameOriginHttps(
                json.getString("uploadUrl"),
                trustedOrigin,
                "uploadUrl"
            ),
            eventSourceUrl = json.optStringOrNull("eventSourceUrl")?.let {
                OAuthOriginValidator.requireSameOriginHttps(it, trustedOrigin, "eventSourceUrl")
            },
            username = json.optStringOrNull("username"),
            state = json.optStringOrNull("state"),
            accounts = accounts,
            primaryAccounts = primaryAccounts,
            capabilities = capabilitiesJson?.toMap(),
            coreLimits = coreLimits
        )
    }

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key) else null

    private fun JSONObject.optIntOrNull(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null

    private suspend fun getApiUrl(): String {
        val session = getSession()
        return session.apiUrl
    }

    override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> =
        getMailboxesWithState(accountId).mailboxes

    override suspend fun getMailboxesWithState(accountId: String?): JmapMailboxListResult =
        fetchMailboxes(ids = null, accountId = accountId)

    override suspend fun getMailboxesByIds(
        ids: List<String>,
        accountId: String?
    ): JmapMailboxListResult = fetchMailboxes(ids = ids, accountId = accountId)

    private suspend fun fetchMailboxes(
        ids: List<String>?,
        accountId: String?
    ): JmapMailboxListResult {
        Log.d("JmapOAuthClient", "getMailboxes вызван для accountId: $accountId, ids=${ids?.size}")
        val targetAccountId = resolveAccountId(accountId)

        val params = JSONObject().apply {
            put("accountId", targetAccountId)
            if (ids != null) {
                put("ids", JSONArray().apply { ids.forEach { put(it) } })
            }
        }
        val methodCallArray = JSONArray().apply {
            put("Mailbox/get")
            put(params)
            put("0")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        Log.d("JmapOAuthClient", "Отправка запроса Mailbox/get на $apiUrl")
        val response = makeRequest(apiUrl, requestJson)
        Log.d("JmapOAuthClient", "Получен ответ Mailbox/get")
        val methodResponses = response.getJSONArray("methodResponses")
        val mailboxResponse = methodResponses.getJSONArray(0)

        val mailboxData = mailboxResponse.getJSONObject(1)
        val state = mailboxData.optStringOrNull("state")
        val list = mailboxData.getJSONArray("list")
        val mailboxes = mutableListOf<JmapMailbox>()

        for (i in 0 until list.length()) {
            val mailboxJson = list.getJSONObject(i)
            mailboxes.add(JmapMailbox(
                id = mailboxJson.getString("id"),
                name = mailboxJson.getString("name"),
                parentId = mailboxJson.optStringOrNull("parentId"),
                role = mailboxJson.optStringOrNull("role"),
                sortOrder = mailboxJson.optInt("sortOrder", 0),
                totalEmails = mailboxJson.optInt("totalEmails", 0),
                unreadEmails = mailboxJson.optInt("unreadEmails", 0),
                totalThreads = mailboxJson.optInt("totalThreads", 0),
                unreadThreads = mailboxJson.optInt("unreadThreads", 0)
            ))
        }

        return JmapMailboxListResult(mailboxes = mailboxes, state = state)
    }

    override suspend fun createMailbox(
        name: String,
        parentId: String?,
        accountId: String?
    ): String {
        val targetAccountId = resolveAccountId(accountId)
        val createObject = JSONObject().apply {
            put("name", name.trim())
            if (!parentId.isNullOrBlank()) put("parentId", parentId)
        }
        val methodCall = JSONArray().apply {
            put("Mailbox/set")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("create", JSONObject().apply { put("new1", createObject) })
            })
            put("0")
        }
        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val rejection = data.optJSONObject("notCreated")?.optJSONObject("new1")
        if (rejection != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(rejection) ?: "unknown error"
            error("Не удалось создать папку: $reason")
        }
        val created = data.optJSONObject("created")?.optJSONObject("new1")
        return created?.optStringOrNull("id") ?: error("Сервер не вернул id созданной папки")
    }

    override suspend fun updateMailbox(
        mailboxId: String,
        name: String,
        accountId: String?
    ): Boolean {
        val targetAccountId = resolveAccountId(accountId)
        val methodCall = JSONArray().apply {
            put("Mailbox/set")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("update", JSONObject().apply {
                    put(mailboxId, JSONObject().apply { put("name", name.trim()) })
                })
            })
            put("0")
        }
        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val rejection = data.optJSONObject("notUpdated")?.optJSONObject(mailboxId)
        if (rejection != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(rejection) ?: "unknown error"
            error("Не удалось переименовать папку: $reason")
        }
        val updated = data.optJSONObject("updated")
        if (updated == null || !updated.has(mailboxId)) {
            error("Сервер не подтвердил переименование папки")
        }
        return true
    }

    override suspend fun deleteMailbox(mailboxId: String, accountId: String?): Boolean {
        val targetAccountId = resolveAccountId(accountId)
        val methodCall = JSONArray().apply {
            put("Mailbox/set")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("destroy", JSONArray().apply { put(mailboxId) })
            })
            put("0")
        }
        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val rejection = data.optJSONObject("notDestroyed")?.optJSONObject(mailboxId)
        if (rejection != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(rejection) ?: "unknown error"
            error("Не удалось удалить папку: $reason")
        }
        val destroyed = data.optJSONArray("destroyed")
        if (destroyed == null || (0 until destroyed.length()).none { destroyed.optString(it) == mailboxId }) {
            error("Сервер не подтвердил удаление папки")
        }
        return true
    }

    override suspend fun getIdentities(accountId: String?): List<JmapIdentity> {
        val targetAccountId = resolveAccountId(accountId)
        val methodCall = JSONArray().apply {
            put("Identity/get")
            put(JSONObject().apply { put("accountId", targetAccountId) })
            put("i1")
        }
        val response = makeRequest(
            getApiUrl(),
            buildJmapRequest(methodCall, extraCapabilities = listOf(CAPABILITY_SUBMISSION))
        )
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val list = data.optJSONArray("list") ?: return emptyList()
        return List(list.length()) { index -> parseIdentity(list.getJSONObject(index)) }
    }

    private fun parseIdentity(json: JSONObject): JmapIdentity {
        val replyToArray = json.optJSONArray("replyTo")
        val replyTo = if (replyToArray == null) {
            emptyList()
        } else {
            List(replyToArray.length()) { index ->
                replyToArray.getJSONObject(index).optStringOrNull("email") ?: ""
            }.filter { it.isNotBlank() }
        }
        return JmapIdentity(
            id = json.optString("id"),
            name = json.optStringOrNull("name"),
            email = json.optStringOrNull("email") ?: "",
            replyTo = replyTo
        )
    }

    override suspend fun getMailboxChanges(
        sinceState: String,
        accountId: String?,
        maxChanges: Int?
    ): JmapChangesResult = fetchChanges("Mailbox/changes", sinceState, accountId, maxChanges)

    override suspend fun getEmailChanges(
        sinceState: String,
        accountId: String?,
        maxChanges: Int?
    ): JmapChangesResult = fetchChanges("Email/changes", sinceState, accountId, maxChanges)

    private suspend fun fetchChanges(
        methodName: String,
        sinceState: String,
        accountId: String?,
        maxChanges: Int?
    ): JmapChangesResult {
        val targetAccountId = resolveAccountId(accountId)
        val params = JSONObject().apply {
            put("accountId", targetAccountId)
            put("sinceState", sinceState)
            if (maxChanges != null) put("maxChanges", maxChanges)
        }
        val methodCall = JSONArray().apply {
            put(methodName)
            put(params)
            put("c0")
        }
        val response = makeRequest(
            url = getApiUrl(),
            requestJson = buildJmapRequest(methodCall),
            validateMethodErrors = false
        )
        val methodResponse = response.getJSONArray("methodResponses").getJSONArray(0)
        val responseName = methodResponse.optString(0)
        val payload = methodResponse.getJSONObject(1)
        if (responseName == "error") {
            val type = payload.optString("type")
            if (type == "cannotCalculateChanges") {
                return JmapChangesResult.CannotCalculateChanges
            }
            JmapResponseValidator.ensureNoMethodError(response)
        }
        return JmapChangesResult.Changes(
            oldState = payload.optString("oldState", sinceState),
            newState = payload.getString("newState"),
            hasMoreChanges = payload.optBoolean("hasMoreChanges", false),
            created = payload.optJSONArray("created").toStringList(),
            updated = payload.optJSONArray("updated").toStringList(),
            destroyed = payload.optJSONArray("destroyed").toStringList()
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { index -> getString(index) }
    }

    override suspend fun queryEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?
    ): EmailQueryResult {
        val targetAccountId = resolveAccountId(accountId)

        val methodCall = buildQueryMethodCall(targetAccountId, mailboxId, searchText, filter, position, limit, callId = "0")
        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        return parseQueryResponse(response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1))
    }

    override suspend fun getEmails(
        ids: List<String>,
        accountId: String?,
        properties: List<String>?
    ): List<JmapEmail> {
        val targetAccountId = resolveAccountId(accountId)

        val requestedProperties = properties ?: DEFAULT_EMAIL_PROPERTIES
        val idsArray = JSONArray().apply { ids.forEach { put(it) } }
        val propertiesArray = JSONArray().apply { requestedProperties.forEach { put(it) } }

        val getParams = JSONObject().apply {
            put("accountId", targetAccountId)
            put("ids", idsArray)
            put("properties", propertiesArray)
            withBodyFetchOptions(requestedProperties)
        }

        val methodCallArray = JSONArray().apply {
            put("Email/get")
            put(getParams)
            put("0")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val getResponse = methodResponses.getJSONArray(0)
        val emailData = getResponse.getJSONObject(1)
        val list = emailData.getJSONArray("list")
        val emails = mutableListOf<JmapEmail>()

        for (i in 0 until list.length()) {
            val emailJson = list.getJSONObject(i)
            emails.add(parseEmail(emailJson))
        }

        return emails
    }

    override suspend fun getThreads(ids: List<String>, accountId: String?): List<JmapThread> {
        if (ids.isEmpty()) return emptyList()
        val targetAccountId = resolveAccountId(accountId)
        val params = JSONObject().apply {
            put("accountId", targetAccountId)
            put("ids", JSONArray().apply { ids.forEach { put(it) } })
        }
        val methodCall = JSONArray().apply {
            put("Thread/get")
            put(params)
            put("0")
        }
        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val list = data.optJSONArray("list") ?: return emptyList()
        return List(list.length()) { index ->
            val thread = list.getJSONObject(index)
            JmapThread(
                id = thread.optString("id"),
                emailIds = parseStringArray(thread.optJSONArray("emailIds"))
            )
        }
    }

    override suspend fun getThread(threadId: String, accountId: String?): JmapThread? =
        getThreads(listOf(threadId), accountId).firstOrNull()

    override suspend fun queryAndGetEmails(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?
    ): Pair<EmailQueryResult, List<JmapEmail>> {
        val batch = queryAndGetEmailsWithState(
            mailboxId = mailboxId,
            accountId = accountId,
            position = position,
            limit = limit,
            filter = filter,
            searchText = searchText,
            properties = properties
        )
        return batch.queryResult to batch.emails
    }

    override suspend fun queryAndGetEmailsWithState(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?
    ): JmapEmailBatchResult = queryAndGetEmailsBatch(
        mailboxId = mailboxId,
        accountId = accountId,
        position = position,
        limit = limit,
        filter = filter,
        searchText = searchText,
        properties = properties,
        collapseThreads = false
    )

    @Suppress("LongParameterList")
    override suspend fun queryAndGetEmailsWithState(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?,
        collapseThreads: Boolean
    ): JmapEmailBatchResult = queryAndGetEmailsBatch(
        mailboxId = mailboxId,
        accountId = accountId,
        position = position,
        limit = limit,
        filter = filter,
        searchText = searchText,
        properties = properties,
        collapseThreads = collapseThreads
    )

    @Suppress("LongParameterList")
    private suspend fun queryAndGetEmailsBatch(
        mailboxId: String?,
        accountId: String?,
        position: Int,
        limit: Int,
        filter: Map<String, Any>?,
        searchText: String?,
        properties: List<String>?,
        collapseThreads: Boolean
    ): JmapEmailBatchResult {
        val session = getSession()
        val targetAccountId = resolveAccountId(accountId)
        val effectiveLimit = session.coreLimits?.maxObjectsInGet?.takeIf { it > 0 }
            ?.let { limit.coerceAtMost(it) } ?: limit

        val queryMethodCall = buildQueryMethodCall(
            targetAccountId,
            mailboxId,
            searchText,
            filter,
            position,
            effectiveLimit,
            callId = "q0",
            collapseThreads = collapseThreads
        )
        val getMethodCall = buildGetMethodCall(targetAccountId, properties, backReferenceCallId = "q0")

        val methodResponses = makeRequest(getApiUrl(), buildJmapRequest(queryMethodCall, getMethodCall))
            .getJSONArray("methodResponses")

        val queryResult = parseQueryResponse(methodResponses.getJSONArray(0).getJSONObject(1))
        val getResponseData = methodResponses.getJSONArray(1).getJSONObject(1)
        val emailState = getResponseData.optStringOrNull("state")
        val emails = if (queryResult.ids.isEmpty()) emptyList() else {
            parseEmailList(getResponseData.getJSONArray("list"))
        }

        return JmapEmailBatchResult(
            queryResult = queryResult,
            emails = emails,
            emailState = emailState
        )
    }

    @Suppress("LongParameterList")
    private fun buildQueryMethodCall(
        accountId: String,
        mailboxId: String?,
        searchText: String?,
        filter: Map<String, Any>?,
        position: Int,
        limit: Int,
        callId: String,
        calculateTotal: Boolean = true,
        collapseThreads: Boolean = false
    ): JSONArray {
        val filterJson = filter?.let { JSONObject(it) } ?: JSONObject().apply {
            if (mailboxId != null) put("inMailbox", mailboxId)
            if (!searchText.isNullOrBlank()) put("text", searchText)
        }
        val sortArray = JSONArray().apply {
            put(JSONObject().apply {
                put("property", "receivedAt")
                put("isAscending", false)
            })
        }
        val params = JSONObject().apply {
            put("accountId", accountId)
            put("filter", filterJson)
            put("sort", sortArray)
            put("position", position)
            put("limit", limit)
            if (calculateTotal) put("calculateTotal", true)
            if (collapseThreads) put("collapseThreads", true)
        }
        return JSONArray().apply { put("Email/query"); put(params); put(callId) }
    }

    private fun buildGetMethodCall(
        accountId: String,
        properties: List<String>?,
        backReferenceCallId: String
    ): JSONArray {
        val requestedProperties = properties ?: DEFAULT_EMAIL_PROPERTIES
        val propertiesArray = JSONArray().apply { requestedProperties.forEach { put(it) } }
        val params = JSONObject().apply {
            put("accountId", accountId)
            put("#ids", JSONObject().apply {
                put("resultOf", backReferenceCallId)
                put("name", "Email/query")
                put("path", "/ids")
            })
            put("properties", propertiesArray)
            withBodyFetchOptions(requestedProperties)
        }
        return JSONArray().apply { put("Email/get"); put(params); put("g0") }
    }

    private fun JSONObject.withBodyFetchOptions(properties: List<String>) {
        if (properties.none { it in BODY_PROPERTIES }) return
        put("fetchTextBodyValues", true)
        put("fetchHTMLBodyValues", true)
    }

    private fun parseQueryResponse(data: JSONObject): EmailQueryResult {
        val idsArray = data.getJSONArray("ids")
        val ids = List(idsArray.length()) { i -> idsArray.getString(i) }
        return EmailQueryResult(
            ids = ids,
            position = data.getInt("position"),
            total = if (data.has("total") && !data.isNull("total")) data.getInt("total") else null,
            queryState = data.optStringOrNull("queryState")
        )
    }

    private fun parseEmailList(list: JSONArray): List<JmapEmail> =
        List(list.length()) { i -> parseEmail(list.getJSONObject(i)) }

    private fun parseStringArray(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return List(array.length()) { i -> array.optString(i) }.filter { it.isNotBlank() }
    }

    private fun parseEmail(json: JSONObject): JmapEmail {
        fun parseEmailAddresses(array: JSONArray?): List<EmailAddress>? {
            if (array == null) return null
            val addresses = mutableListOf<EmailAddress>()
            for (i in 0 until array.length()) {
                val addrJson = array.getJSONObject(i)
                val name = addrJson.optStringOrNull("name")
                val email = addrJson.optStringOrNull("email") ?: "unknown"
                addresses.add(EmailAddress(name = name, email = email))
            }
            return addresses
        }

        val subject = json.optStringOrNull("subject")

        return JmapEmail(
            id = json.getString("id"),
            threadId = json.optStringOrNull("threadId").orEmpty(),
            mailboxIds = json.optJSONObject("mailboxIds")?.let { obj ->
                val map = mutableMapOf<String, Boolean>()
                obj.keys().forEach { key -> map[key] = obj.getBoolean(key) }
                map
            } ?: emptyMap(),
            keywords = json.optJSONObject("keywords")?.let { obj ->
                val map = mutableMapOf<String, Boolean>()
                obj.keys().forEach { key -> map[key] = obj.getBoolean(key) }
                map
            },
            size = json.optLong("size", 0),
            receivedAt = json.optStringOrNull("receivedAt").orEmpty(),
            hasAttachment = json.optBoolean("hasAttachment", false),
            preview = json.optStringOrNull("preview"),
            subject = subject,
            from = parseEmailAddresses(json.optJSONArray("from")),
            to = parseEmailAddresses(json.optJSONArray("to")),
            cc = parseEmailAddresses(json.optJSONArray("cc")),
            bcc = parseEmailAddresses(json.optJSONArray("bcc")),
            messageId = parseStringArray(json.optJSONArray("messageId")),
            inReplyTo = parseStringArray(json.optJSONArray("inReplyTo")),
            references = parseStringArray(json.optJSONArray("references")),
            bodyStructure = json.opt("bodyStructure"),
            bodyValues = json.optJSONObject("bodyValues")?.let { obj ->
                val map = mutableMapOf<String, BodyValue>()
                obj.keys().forEach { key ->
                    val valueJson = obj.getJSONObject(key)
                    map[key] = BodyValue(
                        value = valueJson.getString("value"),
                        isEncodingProblem = valueJson.optBoolean("isEncodingProblem", false),
                        isTruncated = valueJson.optBoolean("isTruncated", false)
                    )
                }
                map
            },
            textBody = json.optJSONArray("textBody")?.let { array ->
                val list = mutableListOf<BodyPart>()
                for (i in 0 until array.length()) {
                    val partJson = array.getJSONObject(i)
                    list.add(BodyPart(
                        partId = partJson.getString("partId"),
                        type = partJson.getString("type")
                    ))
                }
                list
            },
            htmlBody = json.optJSONArray("htmlBody")?.let { array ->
                val list = mutableListOf<BodyPart>()
                for (i in 0 until array.length()) {
                    val partJson = array.getJSONObject(i)
                    list.add(BodyPart(
                        partId = partJson.getString("partId"),
                        type = partJson.getString("type")
                    ))
                }
                list
            },
            attachments = json.optJSONArray("attachments")?.let { array ->
                List(array.length()) { index -> parseBodyPart(array.getJSONObject(index)) }
            },
            headers = parseEmailHeaders(json)
        )
    }

    private fun parseEmailHeaders(json: JSONObject): Map<String, String> {
        val result = linkedMapOf<String, String>()
        json.optJSONArray("headers")?.let { headersArray ->
            for (i in 0 until headersArray.length()) {
                val entry = headersArray.optJSONObject(i)
                val name = entry?.optStringOrNull("name")
                val value = entry?.optStringOrNull("value")
                if (name != null && value != null) {
                    val existing = result[name]
                    result[name] = if (existing == null) value else "$existing\n$value"
                }
            }
        }
        INTERESTING_HEADER_NAMES.forEach { headerName ->
            val rawValue = json.optStringOrNull("header:$headerName")
                ?: json.optStringOrNull("header:$headerName:asText")
            val value = rawValue?.replace(HEADER_FOLDING_REGEX, " ")?.trim()
            if (!value.isNullOrBlank() && headerName !in result) {
                result[headerName] = value
            }
        }
        return result
    }

    private fun parseBodyPart(part: JSONObject): JmapBodyPart {
        val dispositionObject = part.optJSONObject("disposition")
        val disposition = dispositionObject?.optStringOrNull("disposition")
            ?: part.optStringOrNull("disposition")
        val name = part.optStringOrNull("name")
            ?: dispositionObject?.optJSONObject("params")?.optStringOrNull("filename")
        return JmapBodyPart(
            partId = part.optStringOrNull("partId"),
            blobId = part.optStringOrNull("blobId"),
            size = part.optLong("size", 0),
            name = name,
            type = part.optString("type", "").lowercase(),
            subtype = part.optString("subtype", "").lowercase(),
            disposition = disposition,
            cid = part.optStringOrNull("cid")
        )
    }

    private suspend fun makeRequest(
        url: String,
        requestJson: JSONObject,
        ambiguousOnTransportFailure: Boolean = false,
        validateMethodErrors: Boolean = true
    ): JSONObject = requestSemaphore.withPermit {
        val rawBody = requestJson.toString().replace("\\/", "/")
            .toRequestBody("application/json".toMediaType())
        val requestBody = if (ambiguousOnTransportFailure) rawBody.asOneShot() else rawBody

        val request = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(requestBody)
            .build()

        val requestClient = if (ambiguousOnTransportFailure) sendClient else client
        val httpResponse = try {
            withContext(Dispatchers.IO) {
                requestClient.newCall(request).execute().use { resp ->
                    HttpTextResponse(
                        code = resp.code,
                        isSuccessful = resp.isSuccessful,
                        message = resp.message,
                        contentType = resp.header("Content-Type"),
                        body = resp.body?.string() ?: "{}"
                    )
                }
            }
        } catch (error: IOException) {
            if (ambiguousOnTransportFailure && !isSendDefinitelyNotDispatched(error)) {
                throw SendOutcomeUnknownException(
                    "Ответ на JMAP-запрос потерян: результат неизвестен",
                    error
                )
            }
            throw error
        }

        if (!httpResponse.isSuccessful) {
            val problemDetail = JmapResponseValidator.extractProblemDetail(
                httpResponse.contentType,
                httpResponse.body
            )
            val detailSuffix = problemDetail?.let { ", $it" }.orEmpty()
            if (ambiguousOnTransportFailure && httpResponse.code >= HTTP_SERVER_ERROR) {
                throw SendOutcomeUnknownException(
                    "JMAP-сервер ответил ${httpResponse.code}: результат запроса неизвестен$detailSuffix"
                )
            }
            throw JmapHttpException(
                httpResponse.code,
                "JMAP request failed: код ${httpResponse.code}, " +
                    "сообщение: ${LogRedactor.redact(httpResponse.message)}$detailSuffix"
            )
        }

        val json = JSONObject(httpResponse.body)
        return if (validateMethodErrors) JmapResponseValidator.ensureNoMethodError(json) else json
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = optString(key, "").trim()
        return if (v.isBlank() || v == "null") null else v
    }

    private fun escapeJsonPointer(segment: String): String =
        segment.replace("~", "~0").replace("/", "~1")

    private fun percentEncodeUriSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%7E", "~")
            .replace("*", "%2A")

    private fun expandUriTemplate(template: String, params: Map<String, String>): String {
        var expanded = template
        params.forEach { (key, value) ->
            expanded = expanded.replace("{$key}", percentEncodeUriSegment(value))
        }
        return expanded
    }

    override suspend fun updateEmailKeywords(
        emailId: String,
        keywords: Map<String, Boolean>,
        accountId: String?
    ): Boolean {
        val targetAccountId = resolveAccountId(accountId)

        // Patch one keyword at a time: replacing the whole map drops flags set by other clients.
        // JMAP removes a keyword with null because false is not a valid map value.
        val keywordPatch = JSONObject()
        keywords.forEach { (keyword, value) ->
            val path = "keywords/" + escapeJsonPointer(keyword)
            keywordPatch.put(path, if (value) true else JSONObject.NULL)
        }

        val updateObject = JSONObject().apply {
            put(emailId, keywordPatch)
        }

        val setParams = JSONObject().apply {
            put("accountId", targetAccountId)
            put("update", updateObject)
        }

        val methodCallArray = JSONArray().apply {
            put("Email/set")
            put(setParams)
            put("0")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val setResponse = methodResponses.getJSONArray(0)
        val setData = setResponse.getJSONObject(1)
        val notUpdated = setData.optJSONObject("notUpdated")?.optJSONObject(emailId)
        if (notUpdated != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(notUpdated) ?: "unknown error"
            error("Не удалось обновить письмо $emailId: $reason")
        }
        val updated = setData.optJSONObject("updated")
        return updated != null && updated.has(emailId)
    }

    private suspend fun resolveMaxObjectsInSet(): Int {
        val coreLimits = runCatching { getSession().coreLimits }.getOrNull()
        return coreLimits?.maxObjectsInSet?.takeIf { it > 0 } ?: DEFAULT_MAX_OBJECTS_IN_SET
    }

    override suspend fun batchUpdateEmailKeywords(
        emailIds: List<String>,
        keywords: Map<String, Boolean>,
        accountId: String?
    ): BatchEmailSetResult {
        val uniqueIds = emailIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return BatchEmailSetResult()
        val targetAccountId = resolveAccountId(accountId)
        val chunkSize = resolveMaxObjectsInSet()
        val succeeded = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()

        uniqueIds.chunked(chunkSize).forEach { chunk ->
            val updateObject = JSONObject()
            chunk.forEach { emailId ->
                val keywordPatch = JSONObject()
                keywords.forEach { (keyword, value) ->
                    val path = "keywords/" + escapeJsonPointer(keyword)
                    keywordPatch.put(path, if (value) true else JSONObject.NULL)
                }
                updateObject.put(emailId, keywordPatch)
            }

            val setParams = JSONObject().apply {
                put("accountId", targetAccountId)
                put("update", updateObject)
            }
            val methodCallArray = JSONArray().apply {
                put("Email/set")
                put(setParams)
                put("0")
            }

            val response = makeRequest(getApiUrl(), buildJmapRequest(methodCallArray))
            val setData = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
            val chunkResult = parseBatchUpdateResponse(chunk, setData)
            succeeded += chunkResult.succeeded
            failed += chunkResult.failed
        }
        return BatchEmailSetResult(succeeded = succeeded, failed = failed)
    }

    override suspend fun batchDeleteEmails(
        emailIds: List<String>,
        accountId: String?
    ): BatchEmailSetResult {
        val uniqueIds = emailIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return BatchEmailSetResult()
        val targetAccountId = resolveAccountId(accountId)
        val chunkSize = resolveMaxObjectsInSet()
        val destroyed = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()

        uniqueIds.chunked(chunkSize).forEach { chunk ->
            val destroyArray = JSONArray().apply { chunk.forEach { put(it) } }
            val methodCallArray = JSONArray().apply {
                put("Email/set")
                put(JSONObject().apply {
                    put("accountId", targetAccountId)
                    put("destroy", destroyArray)
                })
                put("0")
            }

            val response = makeRequest(getApiUrl(), buildJmapRequest(methodCallArray))
            val setData = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
            val chunkDestroyed = mutableSetOf<String>()
            setData.optJSONArray("destroyed")?.let { arr ->
                for (i in 0 until arr.length()) chunkDestroyed += arr.getString(i)
            }
            destroyed += chunkDestroyed
            setData.optJSONObject("notDestroyed")?.let { notDestroyed ->
                notDestroyed.keys().forEach { id ->
                    failed[id] = JmapResponseValidator.extractSetErrorReason(notDestroyed.optJSONObject(id))
                        ?: "unknown error"
                }
            }
            chunk.forEach { id ->
                if (id !in chunkDestroyed && id !in failed) failed[id] = "not destroyed"
            }
        }
        return BatchEmailSetResult(succeeded = destroyed, failed = failed)
    }

    override suspend fun batchMoveEmails(
        emailIds: List<String>,
        fromMailboxId: String,
        toMailboxId: String,
        accountId: String?
    ): BatchEmailSetResult {
        val uniqueIds = emailIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return BatchEmailSetResult()
        val targetAccountId = resolveAccountId(accountId)
        val chunkSize = resolveMaxObjectsInSet()
        val succeeded = mutableSetOf<String>()
        val failed = mutableMapOf<String, String>()

        uniqueIds.chunked(chunkSize).forEach { chunk ->
            val updateObject = JSONObject()
            chunk.forEach { emailId ->
                updateObject.put(
                    emailId,
                    JSONObject().apply {
                        put("mailboxIds/${escapeJsonPointer(fromMailboxId)}", JSONObject.NULL)
                        put("mailboxIds/${escapeJsonPointer(toMailboxId)}", true)
                    }
                )
            }

            val setParams = JSONObject().apply {
                put("accountId", targetAccountId)
                put("update", updateObject)
            }
            val methodCallArray = JSONArray().apply {
                put("Email/set")
                put(setParams)
                put("0")
            }

            val response = makeRequest(getApiUrl(), buildJmapRequest(methodCallArray))
            val setData = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
            val chunkResult = parseBatchUpdateResponse(chunk, setData)
            succeeded += chunkResult.succeeded
            failed += chunkResult.failed
        }
        return BatchEmailSetResult(succeeded = succeeded, failed = failed)
    }

    private fun parseBatchUpdateResponse(
        requestedIds: List<String>,
        setData: JSONObject
    ): BatchEmailSetResult {
        val updated = mutableSetOf<String>()
        setData.optJSONObject("updated")?.let { obj ->
            obj.keys().forEach { id -> updated += id }
        }
        val failed = mutableMapOf<String, String>()
        setData.optJSONObject("notUpdated")?.let { notUpdated ->
            notUpdated.keys().forEach { id ->
                failed[id] = JmapResponseValidator.extractSetErrorReason(notUpdated.optJSONObject(id))
                    ?: "unknown error"
            }
        }
        requestedIds.forEach { id ->
            if (id !in updated && id !in failed) failed[id] = "not updated"
        }
        return BatchEmailSetResult(succeeded = updated, failed = failed)
    }

    override suspend fun getSearchSnippets(
        emailIds: List<String>,
        filter: Map<String, Any>,
        accountId: String?
    ): List<JmapSearchSnippet> {
        val uniqueIds = emailIds.distinct().filter { it.isNotBlank() }
        if (uniqueIds.isEmpty()) return emptyList()
        val targetAccountId = resolveAccountId(accountId)

        val methodCall = JSONArray().apply {
            put("SearchSnippet/get")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("filter", JSONObject(filter))
                put("emailIds", JSONArray(uniqueIds))
            })
            put("0")
        }

        val response = makeRequest(getApiUrl(), buildJmapRequest(methodCall))
        val list = response.getJSONArray("methodResponses")
            .getJSONArray(0)
            .getJSONObject(1)
            .optJSONArray("list")
            ?: return emptyList()
        return buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i)
                val emailId = item?.optStringOrNull("emailId")
                if (item != null && emailId != null) {
                    add(
                        JmapSearchSnippet(
                            emailId = emailId,
                            subject = item.optStringOrNull("subject"),
                            preview = item.optStringOrNull("preview")
                        )
                    )
                }
            }
        }
    }

    override suspend fun getVacationResponse(accountId: String?): JmapVacationResponse? {
        val targetAccountId = resolveAccountId(accountId)
        val methodCall = JSONArray().apply {
            put("VacationResponse/get")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("ids", JSONArray().put("singleton"))
            })
            put("0")
        }
        val response = makeRequest(
            getApiUrl(),
            buildJmapRequest(methodCall, extraCapabilities = listOf(CAPABILITY_VACATION))
        )
        val list = response.getJSONArray("methodResponses")
            .getJSONArray(0)
            .getJSONObject(1)
            .optJSONArray("list")
            ?: return null
        val item = list.optJSONObject(0) ?: return null
        return JmapVacationResponse(
            id = item.optStringOrNull("id") ?: "singleton",
            isEnabled = item.optBoolean("isEnabled", false),
            fromDate = item.optStringOrNull("fromDate"),
            toDate = item.optStringOrNull("toDate"),
            subject = item.optStringOrNull("subject"),
            textBody = item.optStringOrNull("textBody"),
            htmlBody = item.optStringOrNull("htmlBody")
        )
    }

    override suspend fun setVacationResponse(
        vacation: JmapVacationResponse,
        accountId: String?
    ): Boolean {
        val targetAccountId = resolveAccountId(accountId)
        val patch = JSONObject().apply {
            put("isEnabled", vacation.isEnabled)
            put("fromDate", vacation.fromDate?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("toDate", vacation.toDate?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("subject", vacation.subject?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("textBody", vacation.textBody?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("htmlBody", vacation.htmlBody?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
        }
        val methodCall = JSONArray().apply {
            put("VacationResponse/set")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("update", JSONObject().put(vacation.id, patch))
            })
            put("0")
        }
        val response = makeRequest(
            getApiUrl(),
            buildJmapRequest(methodCall, extraCapabilities = listOf(CAPABILITY_VACATION))
        )
        val setData = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
        val notUpdated = setData.optJSONObject("notUpdated")?.optJSONObject(vacation.id)
        if (notUpdated != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(notUpdated) ?: "unknown error"
            error("Не удалось обновить автоответчик: $reason")
        }
        val updated = setData.optJSONObject("updated")
        return updated != null && updated.has(vacation.id)
    }

    override suspend fun getQuotas(accountId: String?): List<JmapQuota> {
        val targetAccountId = resolveAccountId(accountId)
        val methodCall = JSONArray().apply {
            put("Quota/get")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
            })
            put("0")
        }
        val response = makeRequest(
            getApiUrl(),
            buildJmapRequest(methodCall, extraCapabilities = listOf(CAPABILITY_QUOTA))
        )
        val list = response.getJSONArray("methodResponses")
            .getJSONArray(0)
            .getJSONObject(1)
            .optJSONArray("list")
            ?: return emptyList()
        return buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i)
                val id = item?.optStringOrNull("id")
                if (item != null && id != null) {
                    val used = item.optLong("used", 0L)
                    val hardLimit = if (item.has("hardLimit") && !item.isNull("hardLimit")) {
                        item.optLong("hardLimit")
                    } else {
                        null
                    }
                    val warnLimit = if (item.has("warnLimit") && !item.isNull("warnLimit")) {
                        item.optLong("warnLimit")
                    } else {
                        null
                    }
                    add(
                        JmapQuota(
                            id = id,
                            name = item.optStringOrNull("name") ?: id,
                            used = used,
                            hardLimit = hardLimit,
                            warnLimit = warnLimit,
                            resourceType = item.optStringOrNull("resourceType") ?: "octets",
                            scope = item.optStringOrNull("scope") ?: "account"
                        )
                    )
                }
            }
        }
    }

    override suspend fun deleteEmail(
        emailId: String,
        accountId: String?
    ): Boolean {
        val targetAccountId = resolveAccountId(accountId)

        val methodCallArray = JSONArray().apply {
            put("Email/set")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("destroy", JSONArray().apply { put(emailId) })
            })
            put("0")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val setResponse = methodResponses.getJSONArray(0)
        val setData = setResponse.getJSONObject(1)
        val notDestroyed = setData.optJSONObject("notDestroyed")?.optJSONObject(emailId)
        if (notDestroyed != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(notDestroyed) ?: "unknown error"
            error("Не удалось удалить письмо $emailId: $reason")
        }
        val destroyed = setData.optJSONArray("destroyed")
        return destroyed != null && (0 until destroyed.length()).any { destroyed.getString(it) == emailId }
    }

    override suspend fun moveEmail(
        emailId: String,
        fromMailboxId: String,
        toMailboxId: String,
        accountId: String?
    ): Boolean {
        val targetAccountId = resolveAccountId(accountId)

        val updateObject = JSONObject().apply {
            put(emailId, JSONObject().apply {
                put("mailboxIds/${escapeJsonPointer(fromMailboxId)}", JSONObject.NULL)
                put("mailboxIds/${escapeJsonPointer(toMailboxId)}", true)
            })
        }

        val setParams = JSONObject().apply {
            put("accountId", targetAccountId)
            put("update", updateObject)
        }

        val methodCallArray = JSONArray().apply {
            put("Email/set")
            put(setParams)
            put("0")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val setResponse = methodResponses.getJSONArray(0)
        val setData = setResponse.getJSONObject(1)
        val notUpdated = setData.optJSONObject("notUpdated")?.optJSONObject(emailId)
        if (notUpdated != null) {
            val reason = JmapResponseValidator.extractSetErrorReason(notUpdated) ?: "unknown error"
            error("Не удалось переместить письмо $emailId: $reason")
        }
        val updated = setData.optJSONObject("updated")
        return updated != null && updated.has(emailId)
    }

    private suspend fun getDownloadUrl(accountId: String, blobId: String): String {
        val session = getSession()
        return expandUriTemplate(
            session.downloadUrl,
            mapOf(
                "accountId" to accountId,
                "blobId" to blobId,
                "name" to "attachment",
                "type" to "application/octet-stream"
            )
        )
    }

    private fun mapDownloadErrorCode(code: Int): String = when (code) {
        404 -> "Вложение не найдено"
        403 -> "Доступ запрещён"
        401 -> "Ошибка аутентификации"
        else -> "Ошибка загрузки вложения: код $code"
    }

    override suspend fun downloadAttachment(
        blobId: String,
        accountId: String?,
        destination: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit
    ) = requestSemaphore.withPermit {
        if (blobId.isBlank() || blobId == "null") {
            Log.e("JmapOAuthClient", "blobId пустой или null: '$blobId'")
            throw IllegalArgumentException("blobId не может быть пустым")
        }

        val targetAccountId = resolveAccountId(accountId)
        val downloadUrl = getDownloadUrl(targetAccountId, blobId)
        Log.d("JmapOAuthClient", "Загрузка вложения с URL: $downloadUrl")

        val request = Request.Builder()
            .url(downloadUrl)
            .get()
            .build()

        try {
            executeCancellable(request) { response ->
                if (response.code != HTTP_OK) {
                    val errorBody = response.body.string()
                    val problemDetail = JmapResponseValidator.extractProblemDetail(
                        response.header("Content-Type"),
                        errorBody
                    )
                    val baseMessage = mapDownloadErrorCode(response.code)
                    val errorMessage = if (problemDetail != null) "$baseMessage: $problemDetail" else baseMessage
                    Log.e("JmapOAuthClient", errorMessage)
                    throw JmapHttpException(response.code, errorMessage)
                }

                val body = response.body
                val totalBytes = body.contentLength().takeIf { it >= 0 }
                var downloadedBytes = 0L
                onProgress(downloadedBytes, totalBytes)
                body.byteStream().use { input ->
                    FileOutputStream(destination).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var read = input.read(buffer)
                        while (read >= 0) {
                            currentCoroutineContext().ensureActive()
                            if (read > 0) {
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                onProgress(downloadedBytes, totalBytes)
                            }
                            read = input.read(buffer)
                        }
                        output.flush()
                    }
                }
                if (totalBytes != null && downloadedBytes != totalBytes) {
                    throw IOException("Загрузка вложения прервана: получено $downloadedBytes из $totalBytes байт")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.net.UnknownHostException) {
            Log.e("JmapOAuthClient", "Ошибка подключения к серверу: ${LogRedactor.redact(e.message)}")
            throw IllegalStateException("Сервер не найден. Проверьте адрес сервера.", e)
        } catch (e: java.net.ConnectException) {
            Log.e("JmapOAuthClient", "Ошибка подключения: ${LogRedactor.redact(e.message)}")
            throw IllegalStateException("Не удалось подключиться к серверу. Проверьте адрес сервера.", e)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.e("JmapOAuthClient", "Ошибка загрузки вложения: ${LogRedactor.redact(e.message)}")
            throw e
        }
    }

    private fun resolveSameOriginRedirect(currentRequest: Request, response: Response): HttpUrl? {
        val canRedirect = response.code in REDIRECT_STATUS_CODES &&
            currentRequest.method in SAFE_REDIRECT_METHODS
        val location = if (canRedirect) {
            response.header("Location")?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val targetUrl = location?.let { currentRequest.url.resolve(it) } ?: return null
        if (!OAuthOriginValidator.isSameOriginHttps(targetUrl, trustedOrigin)) {
            Log.w(
                "JmapOAuthClient",
                "Blocked redirect to untrusted origin: " +
                    "${targetUrl.scheme}://${targetUrl.host}:${targetUrl.port}"
            )
            return null
        }
        return targetUrl
    }

    private suspend fun <T> executeCancellable(
        request: Request,
        block: suspend (Response) -> T
    ): T = withContext(Dispatchers.IO) {
        val activeCall = AtomicReference<Call?>(null)
        val cancellationWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                activeCall.get()?.cancel()
            }
        }
        try {
            var currentRequest = request
            var hop = 0
            var finalResponse: Response? = null
            while (finalResponse == null) {
                val call = client.newCall(currentRequest)
                activeCall.set(call)
                currentCoroutineContext().ensureActive()
                val response = call.execute()
                val redirectUrl = if (hop < MAX_SAME_ORIGIN_REDIRECTS) {
                    resolveSameOriginRedirect(currentRequest, response)
                } else {
                    null
                }
                if (redirectUrl == null) {
                    finalResponse = response
                } else {
                    response.close()
                    hop++
                    currentRequest = currentRequest.newBuilder().url(redirectUrl).build()
                }
            }
            finalResponse.use { block(it) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            cancellationWatcher.cancel()
        }
    }

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String,
        accountId: String?
    ): Attachment {
        val session = getSession()
        val targetAccountId = resolveAccountId(accountId)

        val uploadUrl = expandUriTemplate(
            session.uploadUrl,
            mapOf(
                "accountId" to targetAccountId,
                "name" to filename,
                "type" to mimeType
            )
        )

        val request = Request.Builder()
            .url(uploadUrl)
            .post(data.toRequestBody(mimeType.toMediaType()))
            .build()

        val httpResponse = withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { resp ->
                HttpTextResponse(
                    code = resp.code,
                    isSuccessful = resp.isSuccessful,
                    message = resp.message,
                    contentType = resp.header("Content-Type"),
                    body = resp.body?.string().orEmpty()
                )
            }
        }

        if (!httpResponse.isSuccessful) {
            val problemDetail = JmapResponseValidator.extractProblemDetail(
                httpResponse.contentType,
                httpResponse.body
            )
            val message = if (problemDetail != null) {
                "Upload failed: код ${httpResponse.code}, $problemDetail"
            } else {
                "Upload failed: код ${httpResponse.code}"
            }
            throw JmapHttpException(httpResponse.code, message)
        }

        val json = JSONObject(httpResponse.body)
        val blobId = json.optString("blobId")
        val size = json.optLong("size", data.size.toLong())
        val type = json.optString("type", mimeType)

        if (blobId.isBlank()) {
            error("Upload failed: blobId отсутствует")
        }

        return Attachment(
            id = blobId,
            filename = filename,
            mime = type,
            size = size
        )
    }

    private fun buildDraftEmailJson(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftsMailboxId: String,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        replyTo: List<String> = emptyList()
    ): JSONObject {
        val toArray = emailAddressArray(to)
        val ccArray = emailAddressArray(cc)
        val bccArray = emailAddressArray(bcc)
        val fromArray = JSONArray().apply {
            put(JSONObject().apply { put("email", from.trim()) })
        }

        val bodyParts = buildBodyParts(attachments)
        val bodyValues = JSONObject().apply {
            put("text", JSONObject().apply { put("value", body) })
        }

        val bodyStructure = if (bodyParts.length() == 1) {
            bodyParts.getJSONObject(0)
        } else {
            JSONObject().apply {
                put("type", "multipart/mixed")
                put("subParts", bodyParts)
            }
        }

        return JSONObject().apply {
            put("mailboxIds", JSONObject().apply { put(draftsMailboxId, true) })
            put("keywords", JSONObject().apply {
                put("\$seen", true)
                put("\$draft", true)
            })
            put("from", fromArray)
            put("to", toArray)
            if (ccArray.length() > 0) put("cc", ccArray)
            if (bccArray.length() > 0) put("bcc", bccArray)
            put("subject", subject)
            if (inReplyTo.isNotEmpty()) {
                put("inReplyTo", JSONArray().apply { inReplyTo.forEach { put(it) } })
            }
            if (references.isNotEmpty()) {
                put("references", JSONArray().apply { references.forEach { put(it) } })
            }
            if (replyTo.isNotEmpty()) {
                put("replyTo", emailAddressArray(replyTo))
            }
            put("bodyStructure", bodyStructure)
            put("bodyValues", bodyValues)
        }
    }

    private fun emailAddressArray(addresses: List<String>): JSONArray = JSONArray().apply {
        addresses.filter { it.isNotBlank() }.forEach { address ->
            put(JSONObject().apply { put("email", address.trim()) })
        }
    }

    private fun buildBodyParts(attachments: List<Attachment>): JSONArray {
        val bodyParts = JSONArray().apply {
            put(JSONObject().apply {
                put("partId", "text")
                put("type", "text/plain")
            })
        }
        attachments.forEach { attachment ->
            bodyParts.put(JSONObject().apply {
                put("type", attachment.mime)
                put("name", attachment.filename)
                put("disposition", "attachment")
                put("blobId", attachment.id)
            })
        }
        return bodyParts
    }

    override suspend fun saveDraft(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftId: String?,
        accountId: String?,
        cc: List<String>,
        bcc: List<String>,
        inReplyTo: List<String>,
        references: List<String>
    ): String = saveDraftWithMailboxes(
        from = from,
        to = to,
        subject = subject,
        body = body,
        attachments = attachments,
        draftId = draftId,
        accountId = accountId,
        cc = cc,
        bcc = bcc,
        inReplyTo = inReplyTo,
        references = references
    ).draftId

    @Suppress("LongParameterList")
    private suspend fun saveDraftWithMailboxes(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftId: String?,
        accountId: String?,
        cc: List<String> = emptyList(),
        bcc: List<String> = emptyList(),
        inReplyTo: List<String> = emptyList(),
        references: List<String> = emptyList(),
        replyTo: List<String> = emptyList()
    ): DraftSaveResult {
        Log.d(
            "JmapOAuthClient",
            "saveDraft: from=$from, toCount=${to.size}, ccCount=${cc.size}, bccCount=${bcc.size}, " +
                "subject=${subject.length}ch, body=${body.length}ch, attachments=${attachments.size}, draftId=$draftId"
        )
        val targetAccountId = resolveAccountId(accountId)

        val mailboxes = getMailboxes(targetAccountId)
        val draftsMailbox = mailboxes.firstOrNull { it.role == "drafts" }
            ?: error("Drafts mailbox not found")
        val sentMailbox = mailboxes.firstOrNull { it.role == "sent" }

        val createEmailObject = buildDraftEmailJson(
            from = from,
            to = to,
            subject = subject,
            body = body,
            attachments = attachments,
            draftsMailboxId = draftsMailbox.id,
            cc = cc,
            bcc = bcc,
            inReplyTo = inReplyTo,
            references = references,
            replyTo = replyTo
        )

        val setParams = JSONObject().apply {
            put("accountId", targetAccountId)
            put("create", JSONObject().apply { put("draft", createEmailObject) })
        }

        val methodCallArray = JSONArray().apply {
            put("Email/set")
            put(setParams)
            put("d1")
        }

        val requestJson = buildJmapRequest(methodCallArray)

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val setResponse = methodResponses.getJSONArray(0).getJSONObject(1)
        Log.d("JmapOAuthClient", "saveDraft response: $setResponse")

        val created = setResponse.optJSONObject("created")?.optJSONObject("draft")
        val createdId = created?.optString("id")
        if (createdId.isNullOrBlank()) {
            val rejection = setResponse.optJSONObject("notCreated")?.optJSONObject("draft")
            val reason = JmapResponseValidator.extractSetErrorReason(rejection)
            error(if (reason.isNullOrBlank()) "Не удалось создать черновик" else "Не удалось создать черновик: $reason")
        }

        if (!draftId.isNullOrBlank()) {
            destroyDraft(targetAccountId, draftId)
        }
        return DraftSaveResult(
            draftId = createdId,
            draftsMailboxId = draftsMailbox.id,
            sentMailboxId = sentMailbox?.id
        )
    }

    /**
     * Удаляет предыдущую версию черновика отдельным запросом после подтверждённого создания новой.
     * В RFC 8620 §5.3 операции create и destroy в одном Email/set независимы, поэтому при
     * отказе create старый черновик мог бы удалиться. Ошибка удаления не прерывает сохранение.
     */
    private suspend fun destroyDraft(targetAccountId: String, draftId: String) {
        try {
            val methodCallArray = JSONArray().apply {
                put("Email/set")
                put(JSONObject().apply {
                    put("accountId", targetAccountId)
                    put("destroy", JSONArray().apply { put(draftId) })
                })
                put("d2")
            }

            val response = makeRequest(getApiUrl(), buildJmapRequest(methodCallArray))
            val setResponse = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)
            val destroyedIds = setResponse.optJSONArray("destroyed")
            val destroyed = destroyedIds != null &&
                (0 until destroyedIds.length()).any { destroyedIds.optString(it) == draftId }
            if (!destroyed) {
                val notDestroyed = setResponse.optJSONObject("notDestroyed")?.optJSONObject(draftId)
                val reason = JmapResponseValidator.extractSetErrorReason(notDestroyed) ?: "ответ=$setResponse"
                Log.w(
                    "JmapOAuthClient",
                    "Старая версия черновика не удалена: ${LogRedactor.redact("id=$draftId, $reason")}"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                "JmapOAuthClient",
                "Не удалось удалить старую версию черновика: ${LogRedactor.redact("id=$draftId, error=${e.message}")}"
            )
        }
    }

    private fun buildSubmissionRequest(
        targetAccountId: String,
        resolvedDraftId: String,
        identityId: String,
        from: String,
        recipients: List<String>,
        draftsMailboxId: String?,
        sentMailboxId: String?,
        sendAt: String? = null
    ): JSONObject {
        val onSuccessPatch = JSONObject().apply {
            put("keywords/\$draft", JSONObject.NULL)
            put("keywords/\$seen", true)
            if (!sentMailboxId.isNullOrBlank()) {
                if (!draftsMailboxId.isNullOrBlank() && draftsMailboxId != sentMailboxId) {
                    put("mailboxIds/${escapeJsonPointer(draftsMailboxId)}", JSONObject.NULL)
                }
                put("mailboxIds/${escapeJsonPointer(sentMailboxId)}", true)
            }
        }

        val submitObject = JSONObject().apply {
            put("emailId", resolvedDraftId)
            put("identityId", identityId)
            if (!sendAt.isNullOrBlank()) {
                put("sendAt", sendAt)
            }
            put("envelope", JSONObject().apply {
                put("mailFrom", JSONObject().apply { put("email", from.trim()) })
                put("rcptTo", JSONArray().apply {
                    recipients.map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinctBy { it.lowercase() }
                        .forEach { address -> put(JSONObject().apply { put("email", address) }) }
                })
            })
        }

        val submissionParams = JSONObject().apply {
            put("accountId", targetAccountId)
            put("create", JSONObject().apply {
                put("submit", submitObject)
            })
            put("onSuccessUpdateEmail", JSONObject().apply {
                put("#submit", onSuccessPatch)
            })
        }

        return JSONObject().apply {
            put("using", JSONArray().apply {
                put(CAPABILITY_CORE)
                put(CAPABILITY_MAIL)
                put(CAPABILITY_SUBMISSION)
            })
            put("methodCalls", JSONArray().apply {
                put(JSONArray().apply {
                    put("EmailSubmission/set")
                    put(submissionParams)
                    put("c2")
                })
            })
        }
    }

    override suspend fun sendEmail(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftId: String?,
        accountId: String?,
        onBeforeSubmission: (suspend () -> Unit)?,
        cc: List<String>,
        bcc: List<String>,
        inReplyTo: List<String>,
        references: List<String>
    ): String = sendEmailWithResult(
        from = from,
        to = to,
        subject = subject,
        body = body,
        attachments = attachments,
        draftId = draftId,
        accountId = accountId,
        onBeforeSubmission = onBeforeSubmission,
        cc = cc,
        bcc = bcc,
        inReplyTo = inReplyTo,
        references = references
    ).submissionId

    @Suppress("LongParameterList")
    override suspend fun sendEmailWithResult(
        from: String,
        to: List<String>,
        subject: String,
        body: String,
        attachments: List<Attachment>,
        draftId: String?,
        accountId: String?,
        onBeforeSubmission: (suspend () -> Unit)?,
        cc: List<String>,
        bcc: List<String>,
        inReplyTo: List<String>,
        references: List<String>,
        identityId: String?,
        replyTo: List<String>,
        sendAt: String?
    ): JmapSendResult {
        Log.d(
            "JmapOAuthClient",
            "sendEmail: from=$from, toCount=${to.size}, ccCount=${cc.size}, bccCount=${bcc.size}, " +
                "subject=${subject.length}ch, body=${body.length}ch, attachments=${attachments.size}, draftId=$draftId"
        )
        val targetAccountId = resolveAccountId(accountId)

        val draftResult = saveDraftWithMailboxes(
            from = from,
            to = to,
            subject = subject,
            body = body,
            attachments = attachments,
            draftId = draftId,
            accountId = targetAccountId,
            cc = cc,
            bcc = bcc,
            inReplyTo = inReplyTo,
            references = references,
            replyTo = replyTo
        )
        val resolvedDraftId = draftResult.draftId

        val resolvedIdentityId = identityId?.takeIf { it.isNotBlank() }
            ?: getIdentityId(targetAccountId, from)
        if (resolvedIdentityId.isBlank()) error("Не удалось определить identityId для отправки")
        if (resolvedDraftId.isBlank()) error("Не удалось определить emailId для отправки")

        val requestJson = buildSubmissionRequest(
            targetAccountId = targetAccountId,
            resolvedDraftId = resolvedDraftId,
            identityId = resolvedIdentityId,
            from = from,
            recipients = to + cc + bcc,
            draftsMailboxId = draftResult.draftsMailboxId,
            sentMailboxId = draftResult.sentMailboxId,
            sendAt = sendAt
        )

        val apiUrl = getApiUrl()
        onBeforeSubmission?.invoke()
        val response = makeRequest(
            apiUrl,
            requestJson,
            ambiguousOnTransportFailure = true,
            validateMethodErrors = false
        )
        val methodResponses = response.getJSONArray("methodResponses")
        val firstEntry = methodResponses.getJSONArray(0)
        if (firstEntry.optString(0) == "error") {
            JmapResponseValidator.ensureNoMethodError(
                JSONObject().put("methodResponses", JSONArray().put(firstEntry))
            )
        }

        val submissionResponse = firstEntry.getJSONObject(1)
        Log.d("JmapOAuthClient", "sendEmail response: $submissionResponse")
        val createdSubmission = submissionResponse.optJSONObject("created")?.optJSONObject("submit")
        val submissionId = createdSubmission?.optString("id")

        if (submissionId.isNullOrBlank()) {
            val rejection = submissionResponse.optJSONObject("notCreated")?.optJSONObject("submit")
            if (rejection != null) {
                val reason = JmapResponseValidator.extractSetErrorReason(rejection) ?: "rejected"
                error("Не удалось отправить письмо: $reason")
            }
            throw SendOutcomeUnknownException(
                "Ответ EmailSubmission/set без id: отправка могла быть принята сервером"
            )
        }

        Log.d("JmapOAuthClient", "EmailSubmission создан: submissionId=$submissionId, emailId=$resolvedDraftId")
        val updateWarning = collectImplicitEmailUpdateWarning(methodResponses, resolvedDraftId)

        return JmapSendResult(submissionId = submissionId, updateWarning = updateWarning)
    }

    private fun collectImplicitEmailUpdateWarning(methodResponses: JSONArray, emailId: String): String? {
        val warnings = mutableListOf<String>()
        for (i in 1 until methodResponses.length()) {
            val entry = methodResponses.optJSONArray(i)
            val methodName = entry?.optString(0)
            if (methodName == "error") {
                val reason = JmapResponseValidator.extractSetErrorReason(entry.optJSONObject(1)) ?: "unknown error"
                warnings += reason
                Log.w(
                    "JmapOAuthClient",
                    "onSuccessUpdateEmail завершился ошибкой метода: ${LogRedactor.redact("emailId=$emailId, reason=$reason")}"
                )
            } else {
                val notUpdated = entry
                    ?.takeIf { methodName == "Email/set" }
                    ?.optJSONObject(1)
                    ?.optJSONObject("notUpdated")
                    ?.optJSONObject(emailId)
                if (notUpdated != null) {
                    val reason = JmapResponseValidator.extractSetErrorReason(notUpdated) ?: "unknown error"
                    warnings += reason
                    Log.w(
                        "JmapOAuthClient",
                        "onSuccessUpdateEmail не обновил письмо: ${LogRedactor.redact("emailId=$emailId, reason=$reason")}"
                    )
                }
            }
        }
        return warnings.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private fun parseDeliveryStatus(obj: JSONObject): String? {
        val deliveryStatusObj = obj.optJSONObject("deliveryStatus") ?: return null
        val it = deliveryStatusObj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val ds = deliveryStatusObj.optJSONObject(k) ?: continue
            val reply = ds.optStringOrNull("smtpReply")
                ?: ds.optStringOrNull("description")
                ?: ds.optStringOrNull("message")
            if (!reply.isNullOrBlank()) return reply
        }
        return null
    }

    override suspend fun getEmailSubmission(
        submissionId: String,
        accountId: String?
    ): EmailSubmissionStatus {
        val targetAccountId = resolveAccountId(accountId)

        val methodCallArray = JSONArray().apply {
            put("EmailSubmission/get")
            put(JSONObject().apply {
                put("accountId", targetAccountId)
                put("ids", JSONArray().apply { put(submissionId) })
            })
            put("s1")
        }

        val requestJson = JSONObject().apply {
            put("using", JSONArray().apply {
                put("urn:ietf:params:jmap:core")
                put("urn:ietf:params:jmap:mail")
                put("urn:ietf:params:jmap:submission")
            })
            put("methodCalls", JSONArray().apply { put(methodCallArray) })
        }

        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val data = response.getJSONArray("methodResponses").getJSONArray(0).getJSONObject(1)

        val list = data.optJSONArray("list") ?: JSONArray()
        if (list.length() == 0) {
            return EmailSubmissionStatus(id = submissionId, raw = emptyMap())
        }

        return parseEmailSubmissionObject(list.getJSONObject(0), submissionId)
    }

    private fun summarizeDeliveryStatus(deliveryStatusObj: JSONObject?): DeliverySummary {
        if (deliveryStatusObj == null) return DeliverySummary(delivered = null, failed = null, statusText = null)

        var anyFailed = false
        var deliveredCount = 0
        var totalCount = 0
        var failureReply: String? = null
        var firstReply: String? = null

        val keys = deliveryStatusObj.keys()
        while (keys.hasNext()) {
            val ds = deliveryStatusObj.optJSONObject(keys.next()) ?: continue
            totalCount += 1
            val reply = extractRecipientReply(ds)
            if (firstReply == null) firstReply = reply
            when (ds.optStringOrNull("delivered")?.lowercase()) {
                "no" -> {
                    anyFailed = true
                    if (failureReply == null) failureReply = reply
                }
                "yes" -> deliveredCount += 1
            }
        }

        val allDelivered = totalCount > 0 && deliveredCount == totalCount
        return DeliverySummary(
            delivered = if (anyFailed) false else true.takeIf { allDelivered },
            failed = if (anyFailed) true else false.takeIf { allDelivered },
            statusText = failureReply ?: firstReply
        )
    }

    private fun extractRecipientReply(ds: JSONObject): String? =
        ds.optStringOrNull("smtpReply")
            ?: ds.optStringOrNull("description")
            ?: ds.optStringOrNull("message")

    private fun parseEmailSubmissionObject(obj: JSONObject, fallbackId: String): EmailSubmissionStatus {
        val summary = summarizeDeliveryStatus(obj.optJSONObject("deliveryStatus"))
        return EmailSubmissionStatus(
            id = obj.optString("id", fallbackId),
            emailId = obj.optStringOrNull("emailId"),
            delivered = summary.delivered,
            failed = summary.failed,
            lastStatusText = summary.statusText ?: parseDeliveryStatus(obj),
            raw = obj.toMap()
        )
    }

    private fun buildJmapRequest(
        vararg methodCallArrays: JSONArray,
        extraCapabilities: List<String> = emptyList()
    ): JSONObject = JSONObject().apply {
        put("using", JSONArray().apply {
            put(CAPABILITY_CORE)
            put(CAPABILITY_MAIL)
            extraCapabilities.forEach { put(it) }
        })
        put("methodCalls", JSONArray().apply { methodCallArrays.forEach { put(it) } })
    }

    private fun JSONObject.toMap(): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        val it = keys()
        while (it.hasNext()) {
            val k = it.next()
            result[k] = when (val v = opt(k)) {
                is JSONObject -> v.toMap()
                is JSONArray -> v.toList()
                JSONObject.NULL -> null
                else -> v
            }
        }
        return result
    }

    private fun JSONArray.toList(): List<Any?> {
        val result = mutableListOf<Any?>()
        for (i in 0 until length()) {
            result += when (val v = opt(i)) {
                is JSONObject -> v.toMap()
                is JSONArray -> v.toList()
                JSONObject.NULL -> null
                else -> v
            }
        }
        return result
    }

    private suspend fun getIdentityId(accountId: String, from: String): String {
        val identities = getIdentities(accountId)
        if (identities.isEmpty()) return ""
        val normalizedFrom = from.trim().lowercase()
        return identities.firstOrNull { it.email.trim().lowercase() == normalizedFrom }?.id
            ?: identities.first().id
    }

    /**
     * Подписывается на нативный JMAP `eventSourceUrl` (SSE) с проверкой доверенного origin
     * и переиспользованием защищённого OAuth HTTP-клиента (mutex + WAL).
     */
    suspend fun listenForStateChanges(
        eventSourceClient: JmapEventSourceClient = JmapEventSourceClient(),
        onStateChange: suspend (JmapStateChange) -> Unit
    ) {
        val currentSession = getSession()
        eventSourceClient.listen(
            eventSourceUrl = currentSession.eventSourceUrl,
            trustedOrigin = trustedOrigin,
            authorizedHttpClient = client,
            onStateChange = onStateChange
        )
    }

    override suspend fun setPushSubscription(
        deviceClientId: String,
        url: String,
        types: List<String>
    ): Result<String> = runCatching {
        val normalizedUrl = OAuthOriginValidator.requireHttpsOrigin(url, "pushSubscriptionUrl").toString()
        val createSpec = JSONObject().apply {
            put("deviceClientId", deviceClientId.trim())
            put("url", normalizedUrl)
            put("types", JSONArray().apply { types.forEach { put(it) } })
        }
        val params = JSONObject().apply {
            put("create", JSONObject().apply {
                put("sub1", createSpec)
            })
        }
        val methodCall = JSONArray().apply {
            put("PushSubscription/set")
            put(params)
            put("ps0")
        }
        val requestJson = buildJmapRequest(methodCall)
        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val first = methodResponses.getJSONArray(0)
        val methodName = first.getString(0)
        val body = first.getJSONObject(1)
        if (methodName == "error") {
            val type = body.optString("type", "unknown")
            val desc = body.optString("description", "")
            error("PushSubscription/set failed: $type $desc".trim())
        }
        val created = body.optJSONObject("created")?.optJSONObject("sub1")
        if (created != null) {
            val id = created.optString("id", "").trim()
            if (id.isNotEmpty()) return@runCatching id
        }
        val notCreated = body.optJSONObject("notCreated")?.optJSONObject("sub1")
        if (notCreated != null) {
            val type = notCreated.optString("type", "unknown")
            val desc = notCreated.optString("description", "")
            error("PushSubscription notCreated: $type $desc".trim())
        }
        error("PushSubscription/set returned no subscription id")
    }

    override suspend fun destroyPushSubscription(subscriptionId: String): Result<Unit> = runCatching {
        val trimmedId = subscriptionId.trim()
        require(trimmedId.isNotEmpty()) { "subscriptionId must not be blank" }
        val params = JSONObject().apply {
            put("destroy", JSONArray().apply { put(trimmedId) })
        }
        val methodCall = JSONArray().apply {
            put("PushSubscription/set")
            put(params)
            put("ps1")
        }
        val requestJson = buildJmapRequest(methodCall)
        val apiUrl = getApiUrl()
        val response = makeRequest(apiUrl, requestJson)
        val methodResponses = response.getJSONArray("methodResponses")
        val first = methodResponses.getJSONArray(0)
        val methodName = first.getString(0)
        val body = first.getJSONObject(1)
        if (methodName == "error") {
            val type = body.optString("type", "unknown")
            val desc = body.optString("description", "")
            error("PushSubscription/set destroy failed: $type $desc".trim())
        }
        val notDestroyed = body.optJSONObject("notDestroyed")?.optJSONObject(trimmedId)
        if (notDestroyed != null && notDestroyed.optString("type") != "notFound") {
            val type = notDestroyed.optString("type", "unknown")
            val desc = notDestroyed.optString("description", "")
            error("PushSubscription notDestroyed: $type $desc".trim())
        }
    }
}

private data class HttpTextResponse(
    val code: Int,
    val isSuccessful: Boolean,
    val message: String,
    val contentType: String?,
    val body: String
)

private data class DeliverySummary(
    val delivered: Boolean?,
    val failed: Boolean?,
    val statusText: String?
)

private data class DraftSaveResult(
    val draftId: String,
    val draftsMailboxId: String,
    val sentMailboxId: String?
)

class OAuthTokenExpiredException(message: String, cause: Throwable? = null) : Exception(message, cause)

class SessionResetDuringRefreshException(message: String, cause: Throwable? = null) : Exception(message, cause)

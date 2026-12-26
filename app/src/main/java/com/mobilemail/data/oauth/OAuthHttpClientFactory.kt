package com.mobilemail.data.oauth

import com.mobilemail.data.jmap.OAuthTokenExpiredException
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.Route
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit

class OAuthTransientRefreshException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

internal fun isSafeToClearRefreshOutcomeUnknown(error: Throwable): Boolean {
    val target = if (error is OAuthTransientRefreshException) error.cause ?: error else error
    if (target is OAuthException) {
        return target.statusCode in SAFE_RETRY_HTTP_CODES
    }
    var current: Throwable? = target
    while (current != null) {
        when (current) {
            is java.net.ConnectException,
            is java.net.UnknownHostException,
            is java.net.NoRouteToHostException,
            is javax.net.ssl.SSLHandshakeException -> return true
            else -> current = current.cause
        }
    }
    return false
}

internal fun isAmbiguousRefreshTransportFailure(error: Throwable): Boolean =
    !isSafeToClearRefreshOutcomeUnknown(error)

private val SAFE_RETRY_HTTP_CODES = setOf(400, 401, 403, 404, 429)

internal fun RequestBody.asOneShot(): RequestBody {
    val delegate = this
    return object : RequestBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()
        override fun isOneShot(): Boolean = true
        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    }
}

interface OAuthAccessTokenProvider {
    fun getAccessToken(): String
    fun refreshAccessToken(staleToken: String?): String
}

object OAuthHttpClientFactory {
    private val connectionPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionPool(connectionPool)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()
    }

    private fun sharedClient(
        connectTimeoutSeconds: Long,
        readTimeoutSeconds: Long,
        writeTimeoutSeconds: Long,
        retryOnConnectionFailure: Boolean,
        baseClient: OkHttpClient = sharedClient,
        followRedirects: Boolean = false
    ): OkHttpClient = baseClient.newBuilder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
        .retryOnConnectionFailure(retryOnConnectionFailure)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .build()

    /**
     * Проверка обновлений с GitHub Releases: до двух последовательных запросов
     * (список релизов, затем manifest-ассет). Таймаут держит только один
     * round-trip — общий бюджет всей операции держит вызывающий код
     * ([com.mobilemail.data.update.GithubReleaseUpdateRepository]) через
     * `withTimeout`, а не этот клиент.
     */
    fun forUpdateCheck(): OkHttpClient = sharedClient(
        connectTimeoutSeconds = 15,
        readTimeoutSeconds = 15,
        writeTimeoutSeconds = 15,
        retryOnConnectionFailure = true,
        followRedirects = false
    )

    /** Обновление access token: не повторяем автоматически при обрыве соединения,
     * чтобы не спровоцировать повторное использование ротированного refresh token. */
    fun forTokenRefresh(baseClient: OkHttpClient = sharedClient): OkHttpClient = sharedClient(
        connectTimeoutSeconds = 30,
        readTimeoutSeconds = 30,
        writeTimeoutSeconds = 30,
        retryOnConnectionFailure = false,
        baseClient = baseClient,
        followRedirects = false
    )

    /** Неидемпотентная отправка писем: отключаем автоповтор при обрыве соединения,
     * сохраняя остальные настройки (таймауты, авторизацию) из [baseClient]. */
    fun forSend(baseClient: OkHttpClient = sharedClient): OkHttpClient = baseClient.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** Отзыв токена при выходе — best-effort, не должен надолго блокировать logout. */
    fun forRevocation(baseClient: OkHttpClient = sharedClient): OkHttpClient = sharedClient(
        connectTimeoutSeconds = 10,
        readTimeoutSeconds = 10,
        writeTimeoutSeconds = 10,
        retryOnConnectionFailure = false,
        baseClient = baseClient,
        followRedirects = false
    )

    fun authorizedClient(
        tokenProvider: OAuthAccessTokenProvider,
        trustedOrigin: HttpUrl,
        baseClient: OkHttpClient = sharedClient
    ): OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(OAuthAuthorizationInterceptor(tokenProvider, trustedOrigin))
        .authenticator(OAuthRefreshAuthenticator(tokenProvider, trustedOrigin))
        .build()
}

class OAuthAuthorizationInterceptor(
    private val tokenProvider: OAuthAccessTokenProvider,
    private val trustedOrigin: HttpUrl
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!OAuthOriginValidator.isSameOriginHttps(request.url, trustedOrigin)) {
            throw IOException(
                "Refusing to attach Authorization header to untrusted origin: " +
                    "${request.url.scheme}://${request.url.host}:${request.url.port}"
            )
        }
        if (request.header(AUTHORIZATION) != null) {
            return chain.proceed(request)
        }

        return chain.proceed(
            request.newBuilder()
                .header(AUTHORIZATION, bearer(tokenProvider.getAccessToken()))
                .build()
        )
    }
}

class OAuthRefreshAuthenticator(
    private val tokenProvider: OAuthAccessTokenProvider,
    private val trustedOrigin: HttpUrl
) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (responseCount(response) >= MAX_AUTH_ATTEMPTS) return null
        if (!OAuthOriginValidator.isSameOriginHttps(response.request.url, trustedOrigin)) {
            return null
        }

        val staleToken = response.request.header(AUTHORIZATION)
            ?.removePrefix(BEARER_PREFIX)
            ?.takeIf { it != response.request.header(AUTHORIZATION) }

        val refreshedToken = try {
            tokenProvider.refreshAccessToken(staleToken)
        } catch (e: OAuthTokenExpiredException) {
            throw e
        } catch (e: Exception) {
            throw OAuthTransientRefreshException(
                "Временная ошибка обновления OAuth-токена: ${e.message}",
                e
            )
        }

        return response.request.newBuilder()
            .header(AUTHORIZATION, bearer(refreshedToken))
            .build()
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    private companion object {
        const val MAX_AUTH_ATTEMPTS = 2
    }
}

private const val AUTHORIZATION = "Authorization"
private const val BEARER_PREFIX = "Bearer "

private fun bearer(accessToken: String): String = "$BEARER_PREFIX$accessToken"

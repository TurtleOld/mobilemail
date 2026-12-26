package com.mobilemail.data.repository

import com.mobilemail.data.jmap.JmapOAuthClient
import com.mobilemail.data.oauth.OAuthServerMetadata
import com.mobilemail.data.oauth.StoredToken
import com.mobilemail.data.oauth.TokenResponse
import com.mobilemail.data.jmap.TokenStoreAccess
import com.mobilemail.domain.common.Result
import com.mobilemail.testing.TestTls
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse as MockResponse3
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer as MockWebServer3
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.BufferedSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AttachmentRepositoryIntegrationTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `downloads chunked attachment to cache with progress and unknown total size`() = kotlinx.coroutines.runBlocking {
        val server = MockWebServer3().apply {
            protocols = listOf(Protocol.HTTP_1_1)
            useHttps(TestTls.serverSocketFactory)
        }
        server.start()
        val releaseLastChunk = CountDownLatch(1)
        try {
            server.enqueue(MockResponse3.Builder().code(200).body(sessionResponse(server)).build())
            val payload = "0123456789abcdef".repeat(1024)
            val expectedBytes = payload.toByteArray()
            val firstPart = payload.substring(0, 4096)
            val lastPart = payload.substring(4096)
            val responseBody = object : MockResponseBody {
                override val contentLength: Long = -1L

                override fun writeTo(sink: BufferedSink) {
                    val firstBytes = firstPart.toByteArray()
                    sink.writeUtf8(firstBytes.size.toString(16))
                        .writeUtf8("\r\n")
                        .write(firstBytes)
                        .writeUtf8("\r\n")
                    sink.flush()
                    releaseLastChunk.await()
                    val lastBytes = lastPart.toByteArray()
                    sink.writeUtf8(lastBytes.size.toString(16))
                        .writeUtf8("\r\n")
                        .write(lastBytes)
                        .writeUtf8("\r\n")
                        .writeUtf8("0\r\n")
                    sink.flush()
                }
            }
            server.enqueue(
                MockResponse3.Builder()
                    .code(200)
                    .addHeader("Transfer-Encoding", "chunked")
                    .body(responseBody)
                    .build()
            )

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(
                jmapClient = client(server),
                cache = cache,
                accountKey = ACCOUNT_A
            )
            val progress = CopyOnWriteArrayList<Pair<Long, Long?>>()
            val firstBytesWritten = CompletableDeferred<Unit>()

            val download = async(Dispatchers.Default) {
                repository.downloadAttachment("blob-1", "report.pdf") { downloaded, total ->
                    progress += downloaded to total
                    if (downloaded > 0) firstBytesWritten.complete(Unit)
                }
            }
            withTimeout(5000) { firstBytesWritten.await() }

            val temporary = root.walkTopDown().firstOrNull { it.isFile && it.name.startsWith(".download-") }
            assertNotNull("временный файл должен существовать во время загрузки", temporary)
            assertTrue("первые байты должны быть записаны до завершения ответа", temporary!!.length() > 0)
            assertFalse("загрузка ещё не должна завершиться", download.isCompleted)
            assertTrue("у chunked-ответа нет Content-Length", progress.all { it.second == null })

            releaseLastChunk.countDown()
            val file = download.await().getOrThrow()

            assertEquals("report.pdf", file.name)
            assertArrayEquals(expectedBytes, file.readBytes())
            assertEquals(expectedBytes.size.toLong(), progress.last().first)
        } finally {
            releaseLastChunk.countDown()
            server.close()
        }
    }

    @Test
    fun `downloads attachment with content length and complete progress`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            val payload = "abcdefghij".repeat(1024)
            val expectedBytes = payload.toByteArray()
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))

            val cache = IncomingAttachmentCache(temporaryFolder.newFolder("cache"))
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)
            val progress = mutableListOf<Pair<Long, Long?>>()

            val file = repository.downloadAttachment("blob-size", "doc.txt") { downloaded, total ->
                progress += downloaded to total
            }.getOrThrow()

            assertArrayEquals(expectedBytes, file.readBytes())
            assertEquals(expectedBytes.size.toLong(), progress.last().first)
            assertEquals(expectedBytes.size.toLong(), progress.last().second)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `repeated open reuses local cache by blob id and isolates accounts`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            val firstPayload = "first-account-payload"
            server.enqueue(MockResponse().setResponseCode(200).setBody(firstPayload))

            val cache = IncomingAttachmentCache(temporaryFolder.newFolder("cache"))
            val client = client(server)
            val firstAccount = AttachmentRepository(client, cache, ACCOUNT_A)

            val firstFile = firstAccount.downloadAttachment("shared-blob", "report.pdf") { _, _ -> }.getOrThrow()
            val requestsAfterFirstDownload = server.requestCount

            val cachedProgress = mutableListOf<Pair<Long, Long?>>()
            val secondFile = firstAccount.downloadAttachment("shared-blob", "renamed.pdf") { downloaded, total ->
                cachedProgress += downloaded to total
            }.getOrThrow()

            assertEquals(firstFile, secondFile)
            assertEquals(requestsAfterFirstDownload, server.requestCount)
            assertEquals(firstFile.length(), cachedProgress.last().first)
            assertEquals(firstFile.length(), cachedProgress.last().second)

            val secondPayload = "second-account-payload"
            server.enqueue(MockResponse().setResponseCode(200).setBody(secondPayload))
            val secondAccount = AttachmentRepository(client, cache, ACCOUNT_B)
            val secondAccountFile = secondAccount
                .downloadAttachment("shared-blob", "report.pdf") { _, _ -> }
                .getOrThrow()

            assertEquals(requestsAfterFirstDownload + 1, server.requestCount)
            assertNotEquals(firstFile.parentFile, secondAccountFile.parentFile)
            assertEquals(firstPayload, firstFile.readText())
            assertEquals(secondPayload, secondAccountFile.readText())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `failed download leaves no cached or temporary file`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)

            val result = repository.downloadAttachment("missing-blob", "missing.pdf") { _, _ -> }

            assertTrue(result is Result.Error)
            assertNull(cache.cachedFile(ACCOUNT_A, "missing-blob"))
            assertTrue(root.walkTopDown().none { it.isFile })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `interrupted download does not leave a broken cached file`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("partial-body-".repeat(8192))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            )

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)

            val result = repository.downloadAttachment("broken-blob", "broken.pdf") { _, _ -> }

            assertTrue(result is Result.Error)
            assertNull(cache.cachedFile(ACCOUNT_A, "broken-blob"))
            assertTrue(root.walkTopDown().none { it.isFile })
        } finally {
            server.shutdown()
        }
    }


    @Test
    fun `partial content response is rejected and not cached`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            server.enqueue(MockResponse().setResponseCode(206).setBody("partial"))

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)

            val result = repository.downloadAttachment("partial-blob", "partial.pdf") { _, _ -> }

            assertTrue(result is Result.Error)
            assertNull(cache.cachedFile(ACCOUNT_A, "partial-blob"))
            assertTrue(root.walkTopDown().none { it.isFile })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `empty no content response is rejected and not cached`() = runTest {
        val server = TestTls.httpsServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(sessionResponse(server)))
            server.enqueue(MockResponse().setResponseCode(204))

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)

            val result = repository.downloadAttachment("empty-blob", "empty.pdf") { _, _ -> }

            assertTrue(result is Result.Error)
            assertNull(cache.cachedFile(ACCOUNT_A, "empty-blob"))
            assertTrue(root.walkTopDown().none { it.isFile })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `overlapping downloads of the same blob share one request and cache result`() = runTest {
        val server = MockWebServer3().apply {
            protocols = listOf(Protocol.HTTP_1_1)
            useHttps(TestTls.serverSocketFactory)
        }
        server.start()
        val firstResponseStarted = CountDownLatch(1)
        val releaseFirstResponse = CountDownLatch(1)
        val payload = "shared-payload"
        val payloadBytes = payload.toByteArray()
        val firstPart = payloadBytes.copyOfRange(0, payloadBytes.size / 2)
        val lastPart = payloadBytes.copyOfRange(payloadBytes.size / 2, payloadBytes.size)
        try {
            server.enqueue(MockResponse3.Builder().code(200).body(sessionResponse(server)).build())
            val responseBody = object : MockResponseBody {
                override val contentLength: Long = payloadBytes.size.toLong()

                override fun writeTo(sink: BufferedSink) {
                    sink.write(firstPart)
                    sink.flush()
                    firstResponseStarted.countDown()
                    releaseFirstResponse.await()
                    sink.write(lastPart)
                    sink.flush()
                }
            }
            server.enqueue(MockResponse3.Builder().code(200).body(responseBody).build())
            server.enqueue(MockResponse3.Builder().code(200).body(payload).build())

            val cache = IncomingAttachmentCache(temporaryFolder.newFolder("cache"))
            val client = client(server)
            val firstRepository = AttachmentRepository(client, cache, ACCOUNT_A)
            val secondRepository = AttachmentRepository(client, cache, ACCOUNT_A)

            val firstDeferred = async(Dispatchers.Default) {
                firstRepository.downloadAttachment("shared-blob", "one.pdf") { _, _ -> }.getOrThrow()
            }
            assertTrue(withContext(Dispatchers.IO) { firstResponseStarted.await(5, TimeUnit.SECONDS) })
            val secondDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                secondRepository.downloadAttachment("shared-blob", "two.pdf") { _, _ -> }.getOrThrow()
            }
            try {
                assertFalse("второй вызов должен войти в загрузку до завершения первого", secondDeferred.isCompleted)
                releaseFirstResponse.countDown()
                val first = firstDeferred.await()
                val second = secondDeferred.await()

                assertEquals(first, second)
                assertEquals(payload, first.readText())
                assertEquals(2, server.requestCount)
            } finally {
                releaseFirstResponse.countDown()
            }
        } finally {
            releaseFirstResponse.countDown()
            server.close()
        }
    }

    @Test
    fun `cancelled download aborts request and leaves no cached or temporary file`() = kotlinx.coroutines.runBlocking {
        val server = MockWebServer3().apply {
            protocols = listOf(Protocol.HTTP_1_1)
            useHttps(TestTls.serverSocketFactory)
        }
        server.start()
        val releaseRest = CountDownLatch(1)
        val firstChunk = "partial-chunk".toByteArray()
        try {
            server.enqueue(MockResponse3.Builder().code(200).body(sessionResponse(server)).build())
            val responseBody = object : MockResponseBody {
                override val contentLength: Long = -1L

                override fun writeTo(sink: BufferedSink) {
                    try {
                        sink.writeUtf8(firstChunk.size.toString(16))
                            .writeUtf8("\r\n")
                            .write(firstChunk)
                            .writeUtf8("\r\n")
                        sink.flush()
                        releaseRest.await()
                        sink.writeUtf8("0\r\n")
                        sink.flush()
                    } catch (_: java.io.IOException) {
                        // Клиент отменил загрузку и закрыл соединение.
                    }
                }
            }
            server.enqueue(
                MockResponse3.Builder()
                    .code(200)
                    .addHeader("Transfer-Encoding", "chunked")
                    .body(responseBody)
                    .build()
            )

            val root = temporaryFolder.newFolder("cache")
            val cache = IncomingAttachmentCache(root)
            val repository = AttachmentRepository(client(server), cache, ACCOUNT_A)
            val firstBytesReceived = CompletableDeferred<Unit>()

            val job = launch(Dispatchers.Default) {
                repository.downloadAttachment("slow-blob", "slow.pdf") { downloaded, _ ->
                    if (downloaded > 0) firstBytesReceived.complete(Unit)
                }
            }
            val sessionRequest = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull("запрос сессии не получен", sessionRequest)
            assertEquals("GET", sessionRequest!!.method)
            assertEquals("/.well-known/jmap", sessionRequest.url.encodedPath)
            val downloadRequest = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull("запрос вложения не получен", downloadRequest)
            assertEquals("GET", downloadRequest!!.method)
            assertEquals("/jmap/download", downloadRequest.url.encodedPath)

            withTimeout(5_000) { firstBytesReceived.await() }
            val temporary = root.walkTopDown().firstOrNull { it.isFile && it.name.startsWith(".download-") }
            assertNotNull("временный файл должен существовать во время загрузки", temporary)
            assertEquals(firstChunk.size.toLong(), temporary!!.length())
            assertFalse("загрузка ещё не должна завершиться", job.isCompleted)

            withTimeout(5_000) {
                job.cancel()
                job.join()
            }

            assertNull(cache.cachedFile(ACCOUNT_A, "slow-blob"))
            assertTrue(root.walkTopDown().none { it.isFile })
        } finally {
            releaseRest.countDown()
            server.close()
        }
    }

    private fun client(server: MockWebServer): JmapOAuthClient = client(
        baseUrl = server.url("/").toString(),
        deviceUrl = server.url("/device").toString(),
        tokenUrl = server.url("/token").toString()
    )

    private fun client(server: MockWebServer3): JmapOAuthClient = client(
        baseUrl = server.url("/").toString(),
        deviceUrl = server.url("/device").toString(),
        tokenUrl = server.url("/token").toString()
    )

    private fun client(baseUrl: String, deviceUrl: String, tokenUrl: String): JmapOAuthClient {
        val tokenAccess = FakeTokenStoreAccess(
            StoredToken(
                accessToken = "access",
                tokenType = "Bearer",
                expiresAt = System.currentTimeMillis() + 60_000,
                refreshToken = "refresh"
            )
        )
        return JmapOAuthClient(
            baseUrl = baseUrl,
            email = "user@example.com",
            accountId = "acc1",
            tokenStoreAccess = tokenAccess,
            metadata = OAuthServerMetadata(
                issuer = baseUrl.trimEnd('/'),
                deviceAuthorizationEndpoint = deviceUrl,
                tokenEndpoint = tokenUrl,
                authorizationEndpoint = null,
                registrationEndpoint = null,
                introspectionEndpoint = null,
                revocationEndpoint = null,
                grantTypesSupported = emptyList(),
                responseTypesSupported = null,
                scopesSupported = null
            ),
            clientId = "mobilemail-test",
            baseHttpClient = TestTls.trustedClient()
        )
    }

    private fun sessionResponse(server: MockWebServer): String = sessionResponse(
        apiUrl = server.url("/jmap/api").toString(),
        downloadUrl = server.url("/jmap/download").toString(),
        uploadUrl = server.url("/jmap/upload").toString()
    )

    private fun sessionResponse(server: MockWebServer3): String = sessionResponse(
        apiUrl = server.url("/jmap/api").toString(),
        downloadUrl = server.url("/jmap/download").toString(),
        uploadUrl = server.url("/jmap/upload").toString()
    )

    private fun sessionResponse(apiUrl: String, downloadUrl: String, uploadUrl: String): String = """
        {
          "apiUrl": "$apiUrl",
          "downloadUrl": "$downloadUrl",
          "uploadUrl": "$uploadUrl",
          "accounts": {
            "acc1": {
              "name": "Personal"
            }
          },
          "primaryAccounts": {
            "mail": "acc1"
          }
        }
    """.trimIndent()

    private companion object {
        const val ACCOUNT_A = "https://mail.example.com|user@example.com"
        const val ACCOUNT_B = "https://mail.example.com|other@example.com"
    }
}

private class FakeTokenStoreAccess(initialToken: StoredToken?) : TokenStoreAccess {
    var currentToken: StoredToken? = initialToken
    val savedTokens = mutableListOf<TokenResponse>()

    override fun getTokens(server: String, email: String): StoredToken? = currentToken

    override fun saveTokens(server: String, email: String, tokenResponse: TokenResponse) {
        savedTokens += tokenResponse
        currentToken = StoredToken(
            accessToken = tokenResponse.accessToken,
            tokenType = tokenResponse.tokenType,
            expiresAt = tokenResponse.expiresIn?.let { System.currentTimeMillis() + it * 1000L },
            refreshToken = tokenResponse.refreshToken
        )
    }

    override fun clearTokens(server: String, email: String) {
        currentToken = null
    }
}

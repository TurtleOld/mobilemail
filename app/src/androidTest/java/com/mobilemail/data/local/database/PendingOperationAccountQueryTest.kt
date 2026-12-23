package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.data.local.entity.PendingOperationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingOperationAccountQueryTest {
    private lateinit var database: AppDatabase

    private val server = "https://mail.example.com"
    private val email = "user@example.com"
    private val otherServer = "https://other.example.com"
    private val otherEmail = "other@example.com"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { AppDatabase.createMessageFtsTriggers(it.openHelper.writableDatabase) }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `getForAccount returns only rows of current server and email`() = runBlocking {
        val dao = database.pendingOperationDao()
        val firstId = dao.insert(pendingOperation(server, email, status = "pending"))
        dao.insert(pendingOperation(server, otherEmail, status = "failed"))
        dao.insert(pendingOperation(otherServer, email, status = "failed"))
        dao.insert(pendingOperation(otherServer, otherEmail, status = "unknown_outcome"))

        val rows = dao.getForAccount(server, email)

        assertEquals(listOf(firstId), rows.map { it.id })
        assertEquals(listOf("pending"), rows.map { it.status })
        assertEquals(0, dao.getForAccount(server, "missing@example.com").size)
    }

    @Test
    fun `observeForAccount emits current account rows and updates after queue writes`() = runBlocking {
        val dao = database.pendingOperationDao()
        val firstId = dao.insert(pendingOperation(server, email, status = "pending"))
        dao.insert(pendingOperation(server, otherEmail, status = "pending"))
        dao.insert(pendingOperation(otherServer, email, status = "pending"))
        val emissions = Channel<List<PendingOperationEntity>>(Channel.UNLIMITED)
        val subscription = launch(Dispatchers.IO) {
            dao.observeForAccount(server, email).collect { rows -> emissions.send(rows) }
        }
        try {
            val initial = emissions.awaitRows()
            assertEquals("initial snapshot is isolated", listOf(firstId), initial.map { it.id })

            val insertedId = dao.insert(pendingOperation(server, email, status = "running"))
            val afterInsert = emissions.awaitRows { rows -> rows.size == 2 }
            assertEquals(
                "inserted row appears without other accounts",
                setOf(firstId, insertedId),
                afterInsert.map { it.id }.toSet()
            )
            assertTrue(afterInsert.all { it.server == server && it.email == email })

            dao.updateStatus(
                id = insertedId,
                status = "failed",
                attemptCount = 1,
                lastError = "timeout",
                updatedAt = 2_000
            )
            val afterUpdate = emissions.awaitRows { rows ->
                rows.any { it.id == insertedId && it.status == "failed" }
            }
            assertEquals(setOf(firstId, insertedId), afterUpdate.map { it.id }.toSet())
            assertTrue(afterUpdate.all { it.server == server && it.email == email })

            dao.deleteById(firstId)
            val afterDelete = emissions.awaitRows { rows -> rows.none { it.id == firstId } }
            assertEquals(listOf(insertedId), afterDelete.map { it.id })
            assertTrue(afterDelete.all { it.server == server && it.email == email })
        } finally {
            subscription.cancel()
        }
    }

    private suspend fun ReceiveChannel<List<PendingOperationEntity>>.awaitRows(
        predicate: (List<PendingOperationEntity>) -> Boolean = { true }
    ): List<PendingOperationEntity> = withTimeout(5_000) {
        var rows = receive()
        while (!predicate(rows)) {
            rows = receive()
        }
        rows
    }

    private fun pendingOperation(
        server: String,
        email: String,
        status: String
    ) = PendingOperationEntity(
        type = "delete",
        server = server,
        email = email,
        accountId = "account",
        payload = """{"messageId":"m-1"}""",
        status = status,
        attemptCount = 0,
        lastError = null,
        createdAt = 1_000,
        updatedAt = 1_000
    )
}

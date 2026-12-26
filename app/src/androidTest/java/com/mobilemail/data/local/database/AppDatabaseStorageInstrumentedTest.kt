package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.data.local.entity.PendingOperationEntity
import com.mobilemail.data.sync.OfflineQueueManager
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseStorageInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseNames = mutableListOf<String>()

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
    }

    @After
    fun tearDown() {
        databaseNames.forEach { context.deleteDatabase(it) }
    }

    @Test
    fun `wrong passphrase preserves queue and original key reopens it`() = runBlocking {
        val name = newDatabaseName("wrong_passphrase")
        val passphrase = passphrase(1)
        val wrongPassphrase = passphrase(2)
        val operation = sendOperation(id = 1, status = OfflineQueueManager.STATUS_PENDING)

        val created = openEncrypted(name, passphrase)
        try {
            created.openHelper.writableDatabase
            created.pendingOperationDao().insert(operation)
        } finally {
            created.close()
        }
        val databaseFile = context.getDatabasePath(name)
        assertTrue(databaseFile.exists())

        val error = assertThrows(DatabaseOpenException::class.java) {
            AppDatabase.openExistingDatabase(databaseFile) {
                val wrong = openEncrypted(name, wrongPassphrase)
                try {
                    wrong.openHelper.writableDatabase
                } finally {
                    wrong.close()
                }
            }
        }

        assertTrue(error.isWrongPassphrase)
        assertTrue(databaseFile.exists())

        val reopened = AppDatabase.openExistingDatabase(databaseFile) {
            openEncrypted(name, passphrase).also { it.openHelper.writableDatabase }
        }
        try {
            val stored = reopened.pendingOperationDao().getById(operation.id)
            assertNotNull(stored)
            assertEquals(operation, stored)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `submitting operation is marked unknown outcome after reopening and queue processing`() = runBlocking {
        val name = newDatabaseName("unknown_outcome")
        val passphrase = passphrase(3)
        val operation = sendOperation(id = 2, status = OfflineQueueManager.STATUS_SUBMITTING)

        val created = openEncrypted(name, passphrase)
        try {
            created.openHelper.writableDatabase
            created.pendingOperationDao().insert(operation)
        } finally {
            created.close()
        }
        val databaseFile = context.getDatabasePath(name)

        val reopened = AppDatabase.openExistingDatabase(databaseFile) {
            openEncrypted(name, passphrase).also { it.openHelper.writableDatabase }
        }
        try {
            val executed = mutableListOf<Long>()
            val summary = OfflineQueueManager.processOperations(
                dao = reopened.pendingOperationDao(),
                limit = 25
            ) { pending, _ ->
                executed += pending.id
                Result.Success(Unit)
            }

            assertTrue("submitting operation must not be resent automatically", executed.isEmpty())
            assertEquals(1, summary.unknownOutcomeCount)
            val stored = reopened.pendingOperationDao().getById(operation.id)
            assertNotNull(stored)
            assertEquals(OfflineQueueManager.STATUS_UNKNOWN_OUTCOME, stored!!.status)
        } finally {
            reopened.close()
        }
    }

    private fun newDatabaseName(prefix: String): String =
        "test_${prefix}_${System.nanoTime()}".also { databaseNames += it }

    private fun passphrase(seed: Int): ByteArray = ByteArray(32) { index -> (seed * 31 + index).toByte() }

    private fun openEncrypted(name: String, passphrase: ByteArray): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, name)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addMigrations(*AppDatabase.migrations { emptyMap() })
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    AppDatabase.createMessageFtsTriggers(db)
                }
            })
            .build()

    private fun sendOperation(id: Long, status: String) = PendingOperationEntity(
        id = id,
        type = OfflineQueueManager.TYPE_SEND,
        server = "https://mail.example.com",
        email = "user@example.com",
        accountId = "acc-1",
        payload = """{"to":["rcpt@example.com"],"subject":"Subject","body":"Body","draftId":null,"attachments":[]}""",
        status = status,
        attemptCount = 1,
        lastError = null,
        createdAt = 1_700_000_000_000L,
        updatedAt = 1_700_000_000_000L
    )
}

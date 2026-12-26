package com.mobilemail.data.local.database

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppDatabaseOpenPreservesDataTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `other open errors keep the database file and are reported`() {
        val databaseFile = temporaryFolder.newFile(DATABASE_FILE_NAME)
        val originalContent = DATABASE_WITH_PENDING_QUEUE.toByteArray()
        databaseFile.writeBytes(originalContent)

        val error = assertThrows(DatabaseOpenException::class.java) {
            AppDatabase.openExistingDatabase(databaseFile) {
                throw IllegalStateException("no such table: messages")
            }
        }

        assertFalse(error.isWrongPassphrase)
        assertTrue(databaseFile.exists())
        assertArrayEquals(originalContent, databaseFile.readBytes())
    }

    private companion object {
        const val DATABASE_FILE_NAME = "mobilemail_db"

        // The queue lives in the same encrypted file, so keeping the bytes intact keeps it too.
        const val DATABASE_WITH_PENDING_QUEUE =
            "SQLite format 3\u0000 pending_operations: send move"
    }
}

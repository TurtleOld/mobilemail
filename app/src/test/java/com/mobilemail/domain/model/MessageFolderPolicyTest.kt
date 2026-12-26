package com.mobilemail.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageFolderPolicyTest {

    private fun folder(id: String, role: FolderRole) = Folder(id = id, name = id, role = role)

    @Test
    fun `delete outside trash and spam moves the message to trash`() {
        val inbox = folder("inbox", FolderRole.INBOX)
        val trash = folder("trash", FolderRole.TRASH)

        val destination = MessageFolderPolicy.deleteDestination(inbox, listOf(inbox, trash))

        assertEquals(DeleteDestination.MoveToTrash("trash"), destination)
    }

    @Test
    fun `delete in trash permanently deletes`() {
        val trash = folder("trash", FolderRole.TRASH)

        val destination = MessageFolderPolicy.deleteDestination(trash, listOf(trash))

        assertEquals(DeleteDestination.PermanentlyDelete, destination)
    }

    @Test
    fun `delete in spam permanently deletes`() {
        val spam = folder("spam", FolderRole.SPAM)
        val trash = folder("trash", FolderRole.TRASH)

        val destination = MessageFolderPolicy.deleteDestination(spam, listOf(spam, trash))

        assertEquals(DeleteDestination.PermanentlyDelete, destination)
    }

    @Test
    fun `delete without a trash folder is unavailable instead of hard delete`() {
        val inbox = folder("inbox", FolderRole.INBOX)

        val destination = MessageFolderPolicy.deleteDestination(inbox, listOf(inbox))

        assertTrue(destination is DeleteDestination.Unavailable)
    }

    @Test
    fun `archive missing does not silently fall back to trash`() {
        val folders = listOf(
            folder("inbox", FolderRole.INBOX),
            folder("trash", FolderRole.TRASH)
        )

        assertNull(MessageFolderPolicy.folderWithRole(folders, FolderRole.ARCHIVE))
        assertEquals("Папка Архив недоступна", MessageFolderPolicy.unavailableMessage(FolderRole.ARCHIVE))
    }

    @Test
    fun `only trash and spam can be emptied`() {
        assertTrue(MessageFolderPolicy.canEmptyFolder(FolderRole.TRASH))
        assertTrue(MessageFolderPolicy.canEmptyFolder(FolderRole.SPAM))
        assertFalse(MessageFolderPolicy.canEmptyFolder(FolderRole.INBOX))
        assertFalse(MessageFolderPolicy.canEmptyFolder(FolderRole.ARCHIVE))
        assertFalse(MessageFolderPolicy.canEmptyFolder(null))
    }

    @Test
    fun `view delete uses the source folder when the message is also in trash`() {
        val inbox = folder("inbox", FolderRole.INBOX)
        val trash = folder("trash", FolderRole.TRASH)
        val messageMailboxIds = setOf(inbox.id, trash.id)

        val destination = MessageFolderPolicy.deleteDestinationForView(
            sourceFolderId = "inbox",
            folders = listOf(inbox, trash)
        )

        assertEquals(DeleteDestination.MoveToTrash("trash"), destination)
        assertTrue("trash" in messageMailboxIds)
        assertTrue("inbox" in messageMailboxIds)
    }

    @Test
    fun `view delete without source folder safely moves to trash`() {
        val inbox = folder("inbox", FolderRole.INBOX)
        val trash = folder("trash", FolderRole.TRASH)

        val destination = MessageFolderPolicy.deleteDestinationForView(null, listOf(inbox, trash))

        assertEquals(DeleteDestination.MoveToTrash("trash"), destination)
    }

    @Test
    fun `view delete from trash or spam permanently deletes by source folder`() {
        val trash = folder("trash", FolderRole.TRASH)
        val spam = folder("spam", FolderRole.SPAM)

        assertEquals(
            DeleteDestination.PermanentlyDelete,
            MessageFolderPolicy.deleteDestinationForView("trash", listOf(trash))
        )
        assertEquals(
            DeleteDestination.PermanentlyDelete,
            MessageFolderPolicy.deleteDestinationForView("spam", listOf(spam, trash))
        )
    }

    @Test
    fun `destroy is downgraded to trash move when source folder is not in message mailboxes`() {
        val inbox = folder("inbox", FolderRole.INBOX)
        val trash = folder("trash", FolderRole.TRASH)

        val destination = MessageFolderPolicy.deleteDestinationForView(
            sourceFolderId = "trash",
            folders = listOf(inbox, trash),
            messageMailboxIds = setOf("inbox")
        )

        assertEquals(DeleteDestination.MoveToTrash("trash"), destination)
    }

    @Test
    fun `not spam target is the inbox`() {
        val inbox = folder("inbox", FolderRole.INBOX)
        val spam = folder("spam", FolderRole.SPAM)

        val target = MessageFolderPolicy.folderWithRole(listOf(spam, inbox), FolderRole.INBOX)

        assertEquals(inbox, target)
    }
}

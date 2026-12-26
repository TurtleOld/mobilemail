package com.mobilemail.ui.messages

import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderTreeTest {

    @Test
    fun `custom folders are nested by parentId with sorted siblings`() {
        val folders = listOf(
            Folder(id = "inbox", name = "Inbox", role = FolderRole.INBOX),
            Folder(id = "projects", name = "Projects", role = FolderRole.CUSTOM),
            Folder(id = "alpha", name = "Alpha", role = FolderRole.CUSTOM, parentId = "projects"),
            Folder(id = "beta", name = "Beta", role = FolderRole.CUSTOM, parentId = "projects"),
            Folder(id = "beta-child", name = "Child", role = FolderRole.CUSTOM, parentId = "beta"),
            Folder(id = "zeta", name = "Zeta", role = FolderRole.CUSTOM)
        )

        val flattened = flattenFolderTree(folders, Locale.US)

        assertEquals(
            listOf("projects", "alpha", "beta", "beta-child", "zeta"),
            flattened.map { it.folder.id }
        )
        assertEquals(listOf(0, 1, 1, 2, 0), flattened.map { it.depth })
    }

    @Test
    fun `orphaned and system-parented custom folders become roots`() {
        val folders = listOf(
            Folder(id = "inbox", name = "Inbox", role = FolderRole.INBOX),
            Folder(id = "orphan", name = "Orphan", role = FolderRole.CUSTOM, parentId = "missing"),
            Folder(id = "under-inbox", name = "Under Inbox", role = FolderRole.CUSTOM, parentId = "inbox")
        )

        val flattened = flattenFolderTree(folders, Locale.US)

        assertEquals(listOf("orphan", "under-inbox"), flattened.map { it.folder.id })
        assertEquals(listOf(0, 0), flattened.map { it.depth })
    }

    @Test
    fun `parent cycles still return every folder`() {
        val folders = listOf(
            Folder(id = "a", name = "A", role = FolderRole.CUSTOM, parentId = "b"),
            Folder(id = "b", name = "B", role = FolderRole.CUSTOM, parentId = "a"),
            Folder(id = "c", name = "C", role = FolderRole.CUSTOM, parentId = "a")
        )

        val flattened = flattenFolderTree(folders, Locale.US)

        assertEquals(setOf("a", "b", "c"), flattened.map { it.folder.id }.toSet())
        assertEquals(3, flattened.size)
    }
}

package com.mobilemail.ui.messages

import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole
import java.util.Locale

internal data class FolderTreeItem(
    val folder: Folder,
    val depth: Int
)

/** Flattens custom folders depth-first by parentId; orphaned or cyclic nodes become roots of their level. */
internal fun flattenFolderTree(
    folders: List<Folder>,
    locale: Locale = Locale.getDefault()
): List<FolderTreeItem> {
    val customFolders = folders.filter { it.role == FolderRole.CUSTOM }
    val customIds = customFolders.mapTo(mutableSetOf()) { it.id }
    val childrenByParent = customFolders
        .filter { it.parentId != null && it.parentId != it.id && it.parentId in customIds }
        .groupBy { it.parentId.orEmpty() }
    val sorted = { list: List<Folder> -> list.sortedBy { it.name.lowercase(locale) } }
    val roots = customFolders.filter { it.parentId == null || it.parentId !in customIds || it.parentId == it.id }
    val result = mutableListOf<FolderTreeItem>()
    val visited = mutableSetOf<String>()

    fun visit(folder: Folder, depth: Int) {
        if (!visited.add(folder.id)) return
        result += FolderTreeItem(folder, depth)
        sorted(childrenByParent[folder.id].orEmpty()).forEach { child -> visit(child, depth + 1) }
    }

    sorted(roots).forEach { visit(it, 0) }
    // Nodes in a parent cycle are unreachable from roots; show them so no folder disappears.
    sorted(customFolders.filter { it.id !in visited }).forEach { visit(it, 0) }
    return result
}

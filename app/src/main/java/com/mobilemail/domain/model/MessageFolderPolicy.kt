package com.mobilemail.domain.model

sealed interface DeleteDestination {
    data class MoveToTrash(val trashFolderId: String) : DeleteDestination
    data object PermanentlyDelete : DeleteDestination
    data class Unavailable(val message: String) : DeleteDestination
}

object MessageFolderPolicy {
    fun isTrashOrSpam(role: FolderRole?): Boolean =
        role == FolderRole.TRASH || role == FolderRole.SPAM

    fun canEmptyFolder(role: FolderRole?): Boolean = isTrashOrSpam(role)

    fun folderWithRole(folders: List<Folder>, role: FolderRole): Folder? =
        folders.firstOrNull { it.role == role }

    fun deleteDestination(currentFolder: Folder?, folders: List<Folder>): DeleteDestination {
        if (currentFolder == null) {
            return DeleteDestination.Unavailable("Не выбрана исходная папка")
        }
        if (isTrashOrSpam(currentFolder.role)) {
            return DeleteDestination.PermanentlyDelete
        }
        val trash = folderWithRole(folders, FolderRole.TRASH)
            ?: return DeleteDestination.Unavailable("Папка Корзина недоступна")
        return DeleteDestination.MoveToTrash(trash.id)
    }

    /**
     * Решение об удалении из карточки просмотра, где известна только папка открытия.
     * Если исходная папка не передана или не найдена (например, глобальный поиск),
     * выбирается безопасное мягкое удаление в Trash.
     */
    fun deleteDestinationForView(
        sourceFolderId: String?,
        folders: List<Folder>,
        messageMailboxIds: Set<String>? = null
    ): DeleteDestination {
        val sourceFolder = sourceFolderId?.let { id -> folders.firstOrNull { it.id == id } }
        val sourceConfirmed = messageMailboxIds == null ||
            (sourceFolderId != null && sourceFolderId in messageMailboxIds)
        if (sourceFolder != null && isTrashOrSpam(sourceFolder.role) && sourceConfirmed) {
            return DeleteDestination.PermanentlyDelete
        }
        val trash = folderWithRole(folders, FolderRole.TRASH)
            ?: return DeleteDestination.Unavailable("Папка Корзина недоступна")
        return DeleteDestination.MoveToTrash(trash.id)
    }

    fun unavailableMessage(role: FolderRole): String = when (role) {
        FolderRole.ARCHIVE -> "Папка Архив недоступна"
        FolderRole.SPAM -> "Папка Спам недоступна"
        FolderRole.INBOX -> "Папка Входящие недоступна"
        FolderRole.TRASH -> "Папка Корзина недоступна"
        FolderRole.SENT -> "Папка Отправленные недоступна"
        FolderRole.DRAFTS -> "Папка Черновики недоступна"
        FolderRole.CUSTOM -> "Целевая папка недоступна"
    }
}

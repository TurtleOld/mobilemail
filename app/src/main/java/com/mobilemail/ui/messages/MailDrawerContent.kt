package com.mobilemail.ui.messages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Drafts
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mobilemail.R
import com.mobilemail.data.preferences.SavedSession
import com.mobilemail.domain.model.Folder
import com.mobilemail.domain.model.FolderRole
import com.mobilemail.ui.common.MonogramAvatar

private val primaryFolderOrder = listOf(
    FolderRole.INBOX,
    FolderRole.DRAFTS,
    FolderRole.SENT,
    FolderRole.ARCHIVE,
    FolderRole.SPAM,
    FolderRole.TRASH,
)

private fun folderIcon(role: FolderRole): ImageVector = when (role) {
    FolderRole.INBOX   -> Icons.Default.Inbox
    FolderRole.SENT    -> Icons.AutoMirrored.Filled.Send
    FolderRole.DRAFTS  -> Icons.Default.Drafts
    FolderRole.TRASH   -> Icons.Default.Delete
    FolderRole.SPAM    -> Icons.Default.Shield
    FolderRole.ARCHIVE -> Icons.Default.Archive
    FolderRole.CUSTOM  -> Icons.Default.Inbox
}

@Composable
fun MailDrawerContent(
    currentSession: SavedSession,
    folders: List<Folder>,
    selectedFolderId: String?,
    onFolderSelected: (Folder) -> Unit,
    onCompose: () -> Unit,
    onOutbox: () -> Unit,
    onSettings: () -> Unit,
    onCreateFolder: (name: String, parentId: String?) -> Unit = { _, _ -> },
    onRenameFolder: (Folder, String) -> Unit = { _, _ -> },
    onDeleteFolder: (Folder) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val accountName = currentSession.email.substringBefore("@")
    var showCreateDialog by remember { mutableStateOf(false) }
    var createParentId by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<Folder?>(null) }
    var deleteTarget by remember { mutableStateOf<Folder?>(null) }

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
    ) {
        // Заголовок аккаунта
        Column(
            Modifier.padding(
                start = 22.dp, top = 24.dp, end = 22.dp, bottom = 14.dp
            )
        ) {
            MonogramAvatar(name = accountName, size = 52.dp)
            Text(
                text = accountName,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            Text(
                text = currentSession.email,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = cs.outlineVariant,
        )

        // Действия
        Spacer(Modifier.padding(4.dp))
        DrawerActionItem(stringResource(R.string.drawer_compose), Icons.Default.Edit, onClick = onCompose)
        DrawerActionItem(stringResource(R.string.drawer_outbox), Icons.Default.Refresh, onClick = onOutbox)
        DrawerActionItem(stringResource(R.string.drawer_settings), Icons.Default.Settings, onClick = onSettings)

        HorizontalDivider(
            modifier = Modifier.padding(16.dp),
            color = cs.outlineVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawerSectionLabel(
                text = stringResource(R.string.drawer_folders),
                modifier = Modifier.weight(1f).padding(top = 4.dp, bottom = 8.dp, start = 0.dp),
            )
            IconButton(onClick = {
                createParentId = null
                showCreateDialog = true
            }) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.drawer_folder_new),
                )
            }
        }

        val locale = LocalConfiguration.current.locales[0]
        val primaryFolders = primaryFolderOrder.mapNotNull { role ->
            folders.firstOrNull { it.role == role }
        }
        val customFolders = flattenFolderTree(folders, locale)

        primaryFolders.forEach { folder ->
            DrawerFolderItem(
                folder = folder,
                isSelected = folder.id == selectedFolderId,
                onClick = { onFolderSelected(folder) },
            )
        }

        if (customFolders.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                color = cs.outlineVariant.copy(alpha = 0.4f),
            )
            customFolders.forEach { item ->
                DrawerFolderItem(
                    folder = item.folder,
                    isSelected = item.folder.id == selectedFolderId,
                    onClick = { onFolderSelected(item.folder) },
                    depth = item.depth,
                    onCreateSubfolder = {
                        createParentId = item.folder.id
                        showCreateDialog = true
                    },
                    onRename = { renameTarget = item.folder },
                    onDelete = { deleteTarget = item.folder },
                )
            }
        }

        Spacer(Modifier.padding(8.dp))
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text(stringResource(R.string.drawer_folder_new_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.drawer_folder_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = name.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreateFolder(trimmed, createParentId)
                            showCreateDialog = false
                        }
                    },
                    enabled = name.isNotBlank(),
                ) {
                    Text(stringResource(R.string.common_create))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.drawer_folder_rename_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.drawer_folder_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = name.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameFolder(target, trimmed)
                            renameTarget = null
                        }
                    },
                    enabled = name.isNotBlank(),
                ) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = {
                Text(stringResource(R.string.drawer_folder_delete_title, target.name))
            },
            text = { Text(stringResource(R.string.drawer_folder_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteFolder(target)
                        deleteTarget = null
                    }
                ) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun DrawerActionItem(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    NavigationDrawerItem(
        label = { Text(label) },
        selected = false,
        onClick = onClick,
        icon = { Icon(icon, null) },
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
    )
}

@Composable
private fun DrawerFolderItem(
    folder: Folder,
    isSelected: Boolean,
    onClick: () -> Unit,
    depth: Int = 0,
    onCreateSubfolder: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = (depth * 16).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavigationDrawerItem(
            label = { Text(folder.name) },
            selected = isSelected,
            onClick = onClick,
            icon = { Icon(folderIcon(folder.role), null) },
            badge = if (folder.unreadCount > 0) {
                { Text(folder.unreadCount.toString()) }
            } else null,
            modifier = Modifier.weight(1f).padding(NavigationDrawerItemDefaults.ItemPadding),
        )
        if (onRename != null && onDelete != null) {
            var menuExpanded by remember { mutableStateOf(false) }
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.drawer_folder_actions),
                )
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                if (onCreateSubfolder != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drawer_folder_new_subfolder)) },
                        onClick = {
                            menuExpanded = false
                            onCreateSubfolder()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_folder_rename)) },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_folder_delete)) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

package id.narutama.devkit.feature.workspace

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.copyPlainText
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.model.FileEntry

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WorkspaceFileTreePane(
    files: List<FileEntry>,
    selectedPath: String?,
    modifier: Modifier = Modifier,
    gitChangesByPath: Map<String, String> = emptyMap(),
    onSelectFile: (String) -> Unit,
    onNewFileClick: () -> Unit,
    onNewFolderClick: () -> Unit,
    onRenameFile: (String, String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onRefreshTree: () -> Unit
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboard.current.nativeClipboard
    var collapsedDirs by remember { mutableStateOf(setOf<String>()) }
    var deleteConfirmTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var contextMenuPath by remember { mutableStateOf<String?>(null) }

    deleteConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = { Text("Delete '${target.name}'?") },
            text = {
                Text(
                    if (target.isDirectory) "This will permanently delete folder '${target.relativePath}' and all files inside it."
                    else "This will permanently delete '${target.relativePath}' from the workspace."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = forge.coralError),
                    onClick = {
                        onDeleteFile(target.relativePath)
                        deleteConfirmTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteConfirmTarget = null }) { Text("Cancel") }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename '${target.name}'") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("New relative path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank() && renameInput.trim() != target.relativePath,
                    onClick = {
                        onRenameFile(target.relativePath, renameInput.trim())
                        renameTarget = null
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                OutlinedButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    val visibleEntries = remember(files, collapsedDirs) {
        if (collapsedDirs.isEmpty()) files
        else files.filter { entry ->
            collapsedDirs.none { dir -> entry.relativePath.startsWith("$dir/") }
        }
    }

    Column(
        modifier = modifier
            .background(forge.panelBg)
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("PROJECT FILES", style = MaterialTheme.typography.labelMedium, color = forge.mutedText)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onNewFileClick, modifier = Modifier.size(28.dp)) {
                    Icon(NarutamaIcons.FileNew, contentDescription = "Create new file", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onNewFolderClick, modifier = Modifier.size(28.dp)) {
                    Icon(NarutamaIcons.FolderNew, contentDescription = "Create new folder", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onRefreshTree, modifier = Modifier.size(28.dp)) {
                    Icon(NarutamaIcons.Refresh, contentDescription = "Refresh file tree", modifier = Modifier.size(15.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(visibleEntries, key = { it.relativePath }) { entry ->
                val depth = entry.relativePath.count { it == '/' }
                val isSelected = entry.relativePath == selectedPath
                val isCollapsed = entry.isDirectory && entry.relativePath in collapsedDirs
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isSelected) forge.cyanBg else androidx.compose.ui.graphics.Color.Transparent,
                                RoundedCornerShape(6.dp)
                            )
                            .pointerInput(entry.relativePath) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.buttons.isSecondaryPressed) {
                                            contextMenuPath = entry.relativePath
                                        }
                                    }
                                }
                            }
                            .combinedClickable(
                                onClick = {
                                    if (entry.isDirectory) {
                                        collapsedDirs = if (isCollapsed) collapsedDirs - entry.relativePath else collapsedDirs + entry.relativePath
                                    } else {
                                        onSelectFile(entry.relativePath)
                                    }
                                },
                                onLongClick = { contextMenuPath = entry.relativePath }
                            )
                            .padding(start = (depth * 10 + 6).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (entry.isDirectory) {
                            Icon(
                                imageVector = if (isCollapsed) NarutamaIcons.ChevronRight else NarutamaIcons.ChevronDown,
                                contentDescription = if (isCollapsed) "Expand ${entry.name}" else "Collapse ${entry.name}",
                                tint = forge.mutedText,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Icon(
                            imageVector = if (entry.isDirectory) NarutamaIcons.Folder else NarutamaIcons.FileCode,
                            contentDescription = null,
                            tint = if (entry.isDirectory) forge.amberWarning else forge.cyanFocus,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            color = if (isSelected) forge.cyanFocus else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        val gitBadge = gitChangesByPath[entry.relativePath]
                        if (gitBadge != null) {
                            Text(
                                text = gitBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (gitBadge == "A") forge.emeraldVerified else forge.amberWarning,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                renameInput = entry.relativePath
                                renameTarget = entry
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                NarutamaIcons.Edit,
                                contentDescription = "Rename ${entry.name}",
                                tint = forge.mutedText,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        IconButton(
                            onClick = { deleteConfirmTarget = entry },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                NarutamaIcons.Trash,
                                contentDescription = "Delete ${entry.name}",
                                tint = forge.mutedText,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = contextMenuPath == entry.relativePath,
                        onDismissRequest = { contextMenuPath = null }
                    ) {
                        if (!entry.isDirectory) {
                            DropdownMenuItem(
                                text = { Text("Open in Editor") },
                                onClick = {
                                    contextMenuPath = null
                                    onSelectFile(entry.relativePath)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Copy Relative Path") },
                            onClick = {
                                contextMenuPath = null
                                clipboard.copyPlainText(entry.relativePath)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename…") },
                            onClick = {
                                contextMenuPath = null
                                renameInput = entry.relativePath
                                renameTarget = entry
                            }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Delete", color = forge.coralError) },
                            onClick = {
                                contextMenuPath = null
                                deleteConfirmTarget = entry
                            }
                        )
                    }
                }
            }
        }
    }
}

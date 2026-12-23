package id.narutama.devkit.feature.workspace

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.ProjectSearchMatch

@Composable
internal fun QuickOpenFileDialog(
    files: List<FileEntry>,
    onDismiss: () -> Unit,
    onSelectFile: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val filtered = remember(files, query) {
        val term = query.trim()
        if (term.isEmpty()) files
        else files.filter { it.relativePath.contains(term, ignoreCase = true) }
            .sortedBy {
                when {
                    it.name.equals(term, ignoreCase = true) -> 0
                    it.name.startsWith(term, ignoreCase = true) -> 1
                    it.name.contains(term, ignoreCase = true) -> 2
                    else -> 3
                }
            }
    }
    val openFirstMatch: () -> Unit = { filtered.firstOrNull()?.let { onSelectFile(it.relativePath) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick Open File (Ctrl+P)") },
        text = {
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        listState.requestScrollToItem(0)
                    },
                    label = { Text("Filename or path") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { openFirstMatch() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                )
                if (filtered.isEmpty()) {
                    Text(if (files.isEmpty()) "No project files available." else "No matching files.")
                } else {
                    LazyColumn(state = listState, modifier = Modifier.height(240.dp)) {
                        items(filtered, key = { it.relativePath }) { entry ->
                            val directory = entry.relativePath.substringBeforeLast('/', "")
                            ListItem(
                                headlineContent = { Text(entry.name) },
                                supportingContent = if (directory.isEmpty()) null else {
                                    { Text(directory, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier = Modifier.clickable { onSelectFile(entry.relativePath) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = filtered.isNotEmpty(), onClick = openFirstMatch) { Text("Open first match") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
internal fun NewFileDialog(
    defaultPrefix: String,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var relativePath by remember { mutableStateOf("${defaultPrefix}NewComponent.kt") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Workspace File") },
        text = {
            OutlinedTextField(
                value = relativePath,
                onValueChange = { relativePath = it },
                label = { Text("Relative Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = relativePath.isNotBlank(),
                onClick = { onCreate(relativePath.trim()) }
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun NewFolderDialog(
    defaultPrefix: String,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var relativePath by remember { mutableStateOf("${defaultPrefix}ui") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Workspace Folder") },
        text = {
            OutlinedTextField(
                value = relativePath,
                onValueChange = { relativePath = it },
                label = { Text("Relative Folder Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = relativePath.isNotBlank(),
                onClick = { onCreate(relativePath.trim()) }
            ) { Text("Create") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun SearchInFilesDialog(
    results: List<ProjectSearchMatch>,
    inProgress: Boolean,
    onSearch: (query: String, caseSensitive: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSelectMatch: (ProjectSearchMatch) -> Unit
) {
    val forge = LocalForgeColors.current
    var query by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search in Files") },
        text = {
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Text to find across project") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch(query, caseSensitive) }),
                        modifier = Modifier.weight(1f).focusRequester(focusRequester)
                    )
                    FilterChip(
                        selected = caseSensitive,
                        onClick = { caseSensitive = !caseSensitive },
                        label = { Text("Aa") }
                    )
                }
                if (inProgress) {
                    Text("Searching project files…", style = MaterialTheme.typography.bodySmall, color = forge.cyanFocus)
                } else if (results.isEmpty()) {
                    Text(
                        if (query.isBlank()) "Enter text and tap Search." else "No matches found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                } else {
                    Text("${results.size} match(es)", style = MaterialTheme.typography.labelSmall, color = forge.mutedText)
                    LazyColumn(modifier = Modifier.height(240.dp)) {
                        items(results) { match ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        "${match.relativePath}:${match.line}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                        color = forge.cyanFocus
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        match.preview,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.clickable { onSelectMatch(match) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = query.isNotBlank() && !inProgress, onClick = { onSearch(query, caseSensitive) }) {
                Text("Search")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

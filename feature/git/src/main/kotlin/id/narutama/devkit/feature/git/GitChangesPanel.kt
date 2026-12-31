package id.narutama.devkit.feature.git

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.devkit.core.common.UnifiedDiffHunkSplitter
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitChangeType
import id.narutama.devkit.core.model.GitCheckpoint
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitStashEntry
import id.narutama.devkit.core.model.GitStatus

@Composable
private fun RemoteBranchesDialog(
    info: GitRemoteBranchesInfo?,
    loading: Boolean,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (GitRemoteBranch) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val branches = remember(info, query) {
        info?.branches.orEmpty().filter { it.displayName.contains(query.trim(), ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remote branches") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (info?.branches?.isNotEmpty() == true) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search branches") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (loading) Text("Loading remote branches…")
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(info?.errors.orEmpty()) { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 4.dp))
                    }
                    if (!loading && branches.isEmpty() && info?.errors.isNullOrEmpty()) {
                        item { Text(if (query.isBlank()) "No remote branches found." else "No matching branches.") }
                    }
                    items(branches, key = { it.remote to it.name }) { branch ->
                        DropdownMenuItem(
                            text = { Text(branch.displayName) },
                            onClick = { onSelect(branch) }
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = onRefresh, enabled = !loading) { Text("Refresh") } }
    )
}

@Composable
fun GitChangesPanel(
    gitStatus: GitStatus?,
    gitDiff: GitDiff?,
    modifier: Modifier = Modifier,
    gitBranches: GitBranchesInfo? = null,
    gitRemoteBranches: GitRemoteBranchesInfo? = null,
    gitRemoteBranchesLoading: Boolean = false,
    gitCommits: List<GitCommitSummary> = emptyList(),
    gitCheckpoints: List<GitCheckpoint> = emptyList(),
    gitStashes: List<GitStashEntry> = emptyList(),
    onRefreshGit: () -> Unit,
    onStageAll: () -> Unit,
    onStageFile: (String) -> Unit = {},
    onUnstageFile: (String) -> Unit = {},
    onDiscardFile: (String) -> Unit = {},
    onCommitChanges: (String) -> Unit,
    onCheckoutBranch: (branch: String, create: Boolean) -> Unit = { _, _ -> },
    onLoadRemoteBranches: () -> Unit = {},
    onCheckoutRemoteBranch: (GitRemoteBranch) -> Unit = {},
    onPullGit: () -> Unit = {},
    onPushGit: () -> Unit = {},
    onCreateCheckpoint: () -> Unit = {},
    onRecoverCheckpoint: (String) -> Unit = {},
    onAcceptHunk: (String) -> Unit = {},
    onDiscardHunk: (String) -> Unit = {},
    onStashSave: () -> Unit = {},
    onStashPop: () -> Unit = {},
    onUnshallow: () -> Unit = {},
    onResolveConflict: (relativePath: String, keepOurs: Boolean) -> Unit = { _, _ -> },
    onOpenFileInEditor: (String) -> Unit
) {
    val forge = LocalForgeColors.current
    var commitMessage by remember(gitStatus?.projectId) { mutableStateOf("") }
    var reviewCommit by remember(gitStatus?.projectId) { mutableStateOf(false) }
    var showHistory by remember(gitStatus?.projectId) { mutableStateOf(false) }
    var branchMenuOpen by remember { mutableStateOf(false) }
    var showRemoteBranches by remember(gitStatus?.projectId) { mutableStateOf(false) }
    var showCreateBranchDialog by remember { mutableStateOf(false) }
    var newBranchName by remember { mutableStateOf("") }
    var discardTarget by remember { mutableStateOf<String?>(null) }
    var expandedHunks by remember(gitStatus?.projectId) { mutableStateOf(setOf<String>()) }
    val changes = gitStatus?.changes.orEmpty()
    val staged = changes.filter { it.staged }

    if (reviewCommit) {
        AlertDialog(
            onDismissRequest = { reviewCommit = false },
            title = { Text("Commit ${staged.size} staged files?") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                    items(staged) { change -> Text(change.relativePath, modifier = Modifier.padding(vertical = 4.dp)) }
                }
            },
            confirmButton = {
                TextButton(enabled = staged.isNotEmpty(), onClick = {
                    val msg = commitMessage.trim()
                    reviewCommit = false
                    commitMessage = ""
                    onCommitChanges(msg)
                }) { Text("Commit staged files") }
            },
            dismissButton = { TextButton(onClick = { reviewCommit = false }) { Text("Cancel") } }
        )
    }

    discardTarget?.let { path ->
        AlertDialog(
            onDismissRequest = { discardTarget = null },
            title = { Text("Discard changes in ${path.substringAfterLast('/')}?") },
            text = { Text("Uncommitted edits in '$path' will be permanently reverted.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = forge.coralError),
                    onClick = {
                        discardTarget = null
                        onDiscardFile(path)
                    }
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { discardTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (showRemoteBranches) {
        RemoteBranchesDialog(
            info = gitRemoteBranches,
            loading = gitRemoteBranchesLoading,
            onRefresh = onLoadRemoteBranches,
            onDismiss = { showRemoteBranches = false },
            onSelect = { branch ->
                showRemoteBranches = false
                onCheckoutRemoteBranch(branch)
            }
        )
    }

    if (showCreateBranchDialog) {
        AlertDialog(
            onDismissRequest = { showCreateBranchDialog = false },
            title = { Text("Create and switch branch") },
            text = {
                OutlinedTextField(
                    value = newBranchName,
                    onValueChange = { newBranchName = it },
                    label = { Text("Branch name (e.g. feat/login)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newBranchName.isNotBlank(),
                    onClick = {
                        val target = newBranchName.trim()
                        showCreateBranchDialog = false
                        newBranchName = ""
                        onCheckoutBranch(target, true)
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateBranchDialog = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ForgeCard(contentPadding = PaddingValues(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box {
                        Surface(
                            onClick = { branchMenuOpen = true },
                            shape = RoundedCornerShape(999.dp),
                            color = forge.violetBg
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(NarutamaIcons.GitBranch, contentDescription = null, tint = forge.violetGit, modifier = Modifier.size(14.dp))
                                Text(
                                    text = gitBranches?.current ?: gitStatus?.branch ?: "main",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = forge.violetGit,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        DropdownMenu(expanded = branchMenuOpen, onDismissRequest = { branchMenuOpen = false }) {
                            if (gitBranches?.hasRemotes == true) {
                                DropdownMenuItem(
                                    text = { Text("Remote branches…") },
                                    leadingIcon = {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    onClick = {
                                        branchMenuOpen = false
                                        showRemoteBranches = true
                                        onLoadRemoteBranches()
                                    }
                                )
                            }
                            gitBranches?.branches.orEmpty().forEach { br ->
                                DropdownMenuItem(
                                    text = { Text(if (br == gitBranches?.current) "● $br" else br) },
                                    onClick = {
                                        branchMenuOpen = false
                                        if (br != gitBranches?.current) onCheckoutBranch(br, false)
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("+ New branch…") },
                                leadingIcon = { Icon(NarutamaIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                onClick = {
                                    branchMenuOpen = false
                                    showCreateBranchDialog = true
                                }
                            )
                        }
                    }

                    Text(
                        text = "${staged.size} staged · ${changes.size} changed",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showHistory = !showHistory }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            NarutamaIcons.History,
                            contentDescription = "Toggle commit history",
                            tint = if (showHistory) forge.cyanFocus else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    IconButton(onClick = onRefreshGit, modifier = Modifier.size(34.dp)) {
                        Icon(NarutamaIcons.Refresh, contentDescription = "Refresh Git status", modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    enabled = changes.isNotEmpty(),
                    shape = RoundedCornerShape(8.dp),
                    onClick = onStageAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(NarutamaIcons.StageAll, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stage All")
                }
                OutlinedButton(
                    shape = RoundedCornerShape(8.dp),
                    onClick = onPullGit,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(NarutamaIcons.CloneRepo, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pull")
                }
                OutlinedButton(
                    shape = RoundedCornerShape(8.dp),
                    onClick = onPushGit,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(NarutamaIcons.ExportSaf, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Push")
                }
                OutlinedButton(
                    enabled = changes.isNotEmpty(),
                    shape = RoundedCornerShape(8.dp),
                    onClick = onStashSave,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Stash", style = MaterialTheme.typography.labelMedium)
                }
                if (gitStashes.isNotEmpty()) {
                    OutlinedButton(
                        shape = RoundedCornerShape(8.dp),
                        onClick = onStashPop,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Pop (${gitStashes.size})", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (gitStatus?.isShallow == true) {
                    OutlinedButton(
                        shape = RoundedCornerShape(8.dp),
                        onClick = onUnshallow,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Unshallow", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // Pre-Agent Git Checkpoints Strip (IDE-04)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onCreateCheckpoint,
                    shape = RoundedCornerShape(8.dp),
                    color = forge.cyanBg,
                    border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "+ Checkpoint",
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.cyanFocus,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
                val latestCheckpoint = gitCheckpoints.firstOrNull()
                if (latestCheckpoint != null) {
                    Surface(
                        onClick = { onRecoverCheckpoint(latestCheckpoint.refName) },
                        shape = RoundedCornerShape(8.dp),
                        color = forge.amberBg,
                        border = BorderStroke(1.dp, forge.amberWarning.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "Recover to branch · ${latestCheckpoint.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = forge.amberWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (gitStatus?.hasConflicts == true) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(forge.coralBg, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(NarutamaIcons.AlertTriangle, contentDescription = null, tint = forge.coralError, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Merge conflicts detected. Resolve conflicted files below (Keep Ours / Keep Theirs) or open in editor.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.coralError
                    )
                }
            }

            if (gitStatus?.requiresTrustRevalidation == true) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(forge.amberBg, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(NarutamaIcons.AlertTriangle, contentDescription = null, tint = forge.amberWarning, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Gradle build scripts or wrapper files were modified. Review the diff before running a build.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.amberWarning
                    )
                }
            }

            if (!showHistory) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = commitMessage,
                        onValueChange = { commitMessage = it },
                        placeholder = { Text("Commit message (never auto-pushed)...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = commitMessage.isNotBlank() && staged.isNotEmpty(),
                        onClick = { reviewCommit = true }
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Commit")
                    }
                }
            }
        }

        if (showHistory) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (gitCommits.isEmpty()) {
                    item {
                        ForgeCard {
                            Text("No commit history yet", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text("Make your first commit to see history here.", style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
                        }
                    }
                } else {
                    items(gitCommits, key = { it.hash }) { commit ->
                        ForgeCard(contentPadding = PaddingValues(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(commit.subject, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Spacer(Modifier.width(8.dp))
                                StatusPill(label = commit.shortHash, fgColor = forge.cyanFocus, bgColor = forge.cyanBg, showDot = false)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${commit.author} · ${commit.dateIso.take(10)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = forge.mutedText
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Per-file Staging & Discard Controls
                if (changes.isNotEmpty()) {
                    item {
                        ForgeCard(contentPadding = PaddingValues(12.dp)) {
                            Text("Changed Files", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(6.dp))
                            changes.forEach { change ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    StatusPill(
                                        label = change.changeType.code,
                                        fgColor = if (change.staged) forge.emeraldVerified else forge.amberWarning,
                                        bgColor = if (change.staged) forge.emeraldBg else forge.amberBg,
                                        showDot = false
                                    )
                                    Text(
                                        text = change.relativePath,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    FilterChip(
                                        selected = change.staged,
                                        onClick = {
                                            if (change.staged) onUnstageFile(change.relativePath)
                                            else onStageFile(change.relativePath)
                                        },
                                        label = { Text(if (change.staged) "Staged" else "Stage", style = MaterialTheme.typography.labelSmall) }
                                    )
                                    if (change.changeType == GitChangeType.CONFLICTED) {
                                        TextButton(
                                            onClick = { onResolveConflict(change.relativePath, true) },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) { Text("Ours", style = MaterialTheme.typography.labelSmall, color = forge.emeraldVerified) }
                                        TextButton(
                                            onClick = { onResolveConflict(change.relativePath, false) },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) { Text("Theirs", style = MaterialTheme.typography.labelSmall, color = forge.cyanFocus) }
                                    }
                                    IconButton(
                                        enabled = change.changeType != GitChangeType.UNTRACKED && !change.staged,
                                        onClick = { discardTarget = change.relativePath },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            NarutamaIcons.Discard,
                                            contentDescription = "Discard ${change.relativePath}",
                                            tint = forge.coralError,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Unified Diff Viewer
                val hunks = gitDiff?.hunks.orEmpty()
                if (hunks.isEmpty() && changes.isEmpty()) {
                    item {
                        ForgeCard {
                            Text("Working Tree Clean", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Edits made in the Code Editor or by AI CLI agents appear here for review.",
                                style = MaterialTheme.typography.bodySmall,
                                color = forge.mutedText
                            )
                        }
                    }
                } else {
                    items(hunks, key = { it.relativePath }) { hunk ->
                        val parsedHunks = remember(hunk.unifiedPatch) {
                            UnifiedDiffHunkSplitter.split(hunk.unifiedPatch)
                        }
                        val allLines = remember(hunk.unifiedPatch) { hunk.unifiedPatch.lines() }
                        val isExpanded = hunk.relativePath in expandedHunks
                        ForgeCard(
                            contentPadding = PaddingValues(12.dp),
                            onClick = { onOpenFileInEditor(hunk.relativePath) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "[${hunk.changeType.code}] ${hunk.relativePath}",
                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = NarutamaMonoFont),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "+${hunk.additions} / -${hunk.deletions}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = forge.emeraldVerified
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            if (parsedHunks.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    parsedHunks.forEach { parsed ->
                                        Surface(
                                            color = forge.diffBg,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, forge.hairlineBorder),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(8.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = parsed.headerLine,
                                                        color = forge.violetGit,
                                                        fontFamily = NarutamaMonoFont,
                                                        fontSize = 10.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Surface(
                                                            onClick = { onAcceptHunk(parsed.standalonePatch) },
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = forge.emeraldBg,
                                                            border = BorderStroke(1.dp, forge.emeraldVerified.copy(alpha = 0.5f))
                                                        ) {
                                                            Text(
                                                                text = "Accept",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = forge.emeraldVerified,
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                                            )
                                                        }
                                                        Surface(
                                                            onClick = { onDiscardHunk(parsed.standalonePatch) },
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = forge.coralBg,
                                                            border = BorderStroke(1.dp, forge.coralError.copy(alpha = 0.5f))
                                                        ) {
                                                            Text(
                                                                text = "Discard",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = forge.coralError,
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(4.dp))
                                                val displayLines = if (isExpanded) parsed.bodyLines else parsed.bodyLines.take(40)
                                                displayLines.forEach { line ->
                                                    val (lineColor, lineBg) = when {
                                                        line.startsWith("+") -> forge.emeraldVerified to forge.emeraldBg.copy(alpha = 0.35f)
                                                        line.startsWith("-") -> forge.coralError to forge.coralBg.copy(alpha = 0.35f)
                                                        else -> forge.diffContextText to Color.Transparent
                                                    }
                                                    Text(
                                                        text = line,
                                                        color = lineColor,
                                                        fontFamily = NarutamaMonoFont,
                                                        fontSize = 11.sp,
                                                        lineHeight = 15.sp,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(lineBg)
                                                            .padding(horizontal = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (!isExpanded && allLines.size > 80) {
                                        TextButton(onClick = { expandedHunks = expandedHunks + hunk.relativePath }) {
                                            Text("Expand full diff…")
                                        }
                                    }
                                }
                            } else {
                                Surface(
                                    color = forge.diffBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, forge.hairlineBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        val visibleLines = if (isExpanded) allLines else allLines.take(80)
                                        visibleLines.forEach { line ->
                                            val (lineColor, lineBg) = when {
                                                line.startsWith("+++") || line.startsWith("---") -> forge.mutedText to Color.Transparent
                                                line.startsWith("@@") -> forge.violetGit to forge.violetBg.copy(alpha = 0.35f)
                                                line.startsWith("+") -> forge.emeraldVerified to forge.emeraldBg.copy(alpha = 0.35f)
                                                line.startsWith("-") -> forge.coralError to forge.coralBg.copy(alpha = 0.35f)
                                                else -> forge.diffContextText to Color.Transparent
                                            }
                                            Text(
                                                text = line,
                                                color = lineColor,
                                                fontFamily = NarutamaMonoFont,
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(lineBg)
                                                    .padding(horizontal = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

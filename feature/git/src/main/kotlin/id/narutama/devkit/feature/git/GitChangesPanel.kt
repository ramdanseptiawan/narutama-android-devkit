package id.narutama.devkit.feature.git

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitStatus

@Composable
fun GitChangesPanel(
    gitStatus: GitStatus?,
    gitDiff: GitDiff?,
    onRefreshGit: () -> Unit,
    onStageAll: () -> Unit,
    onCommitChanges: (String) -> Unit,
    onOpenFileInEditor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    var commitMessage by remember { mutableStateOf("") }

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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(
                        label = "branch: ${gitStatus?.branch ?: "main"}",
                        fgColor = forge.violetGit,
                        bgColor = forge.violetBg
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${gitStatus?.changes?.size ?: 0} changed files",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Row {
                    FilledTonalButton(
                        enabled = !gitStatus?.changes.isNullOrEmpty(),
                        onClick = onStageAll
                    ) {
                        Icon(Icons.Default.DoneAll, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Stage All")
                    }
                    IconButton(onClick = onRefreshGit) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Git diff")
                    }
                }
            }

            // Build script modification trust reminder (architecture.md §12)
            if (gitStatus?.requiresTrustRevalidation == true) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(forge.amberBg, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = forge.amberWarning)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Gradle build scripts or wrapper files were modified! Review diff carefully before running a managed build.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.amberWarning
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = commitMessage,
                    onValueChange = { commitMessage = it },
                    placeholder = { Text("Explicit commit message (no auto-push)...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    enabled = commitMessage.isNotBlank() && !gitStatus?.changes.isNullOrEmpty(),
                    onClick = {
                        onCommitChanges(commitMessage.trim())
                        commitMessage = ""
                    }
                ) {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Commit")
                }
            }
        }

        // Unified Diff Viewer
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val hunks = gitDiff?.hunks.orEmpty()
            if (hunks.isEmpty()) {
                item {
                    ForgeCard {
                        Text("Working Tree Clean", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Edits made in the Code Editor or by AI CLI agents (agy, codex, claude) appear here immediately for review.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                }
            } else {
                items(hunks, key = { it.relativePath }) { hunk ->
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
                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = NarutamaMonoFont)
                            )
                            Text(
                                text = "+${hunk.additions} / -${hunk.deletions}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                color = forge.emeraldVerified
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = Color(0xFF080B11),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, forge.hairlineBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                hunk.unifiedPatch.lines().take(80).forEach { line ->
                                    val (lineColor, lineBg) = when {
                                        line.startsWith("+++") || line.startsWith("---") -> forge.mutedText to Color.Transparent
                                        line.startsWith("@@") -> forge.violetGit to forge.violetBg.copy(alpha = 0.35f)
                                        line.startsWith("+") -> forge.emeraldVerified to forge.emeraldBg.copy(alpha = 0.35f)
                                        line.startsWith("-") -> forge.coralError to forge.coralBg.copy(alpha = 0.35f)
                                        else -> Color(0xFFCBD5E1) to Color.Transparent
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

package id.narutama.devkit.feature.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.copyPlainText
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TerminalSessionState
import id.narutama.devkit.core.terminal.NarutamaTerminalView

@Composable
fun TerminalCenterPanel(
    sessions: List<TerminalSession>,
    activeSessionId: TerminalId?,
    renderedLines: List<AnnotatedString>,
    plainTranscript: String,
    fontSizeSp: Int,
    showAccessoryBar: Boolean,
    openAiAgentAvailable: Boolean,
    onSelectSession: (TerminalId) -> Unit,
    onStartAgentSession: (AgentId) -> Unit,
    onStopActiveSession: (TerminalId) -> Unit,
    onSendBytes: (ByteArray) -> Unit,
    onResizeGrid: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    onCopiedTranscript: () -> Unit = {},
    onOpenFileReference: ((rawPath: String, line: Int, column: Int) -> Unit)? = null,
    projectFiles: List<String> = emptyList(),
    latestBuildError: String? = null,
    latestLogcatSnippet: String? = null
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboard.current.nativeClipboard
    val activeSession = sessions.firstOrNull { it.id == activeSessionId }
    var launchMenuOpen by remember { mutableStateOf(false) }
    var mentionMenuOpen by remember { mutableStateOf(false) }
    var showFileMentionPicker by remember { mutableStateOf(false) }
    var fileMentionFilter by remember { mutableStateOf("") }
    val launchableAgents = remember(openAiAgentAvailable) {
        AgentId.entries.filter { openAiAgentAvailable || it != AgentId.OPENAI_COMPATIBLE }
    }

    if (showFileMentionPicker) {
        val filteredFiles = remember(projectFiles, fileMentionFilter) {
            if (fileMentionFilter.isBlank()) projectFiles.take(40)
            else projectFiles.filter { it.contains(fileMentionFilter.trim(), ignoreCase = true) }.take(40)
        }
        AlertDialog(
            onDismissRequest = { showFileMentionPicker = false },
            title = { Text("Insert @file reference") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = fileMentionFilter,
                        onValueChange = { fileMentionFilter = it },
                        label = { Text("Filter project files") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                        items(filteredFiles, key = { it }) { relPath ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = relPath,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont)
                                    )
                                },
                                onClick = {
                                    showFileMentionPicker = false
                                    fileMentionFilter = ""
                                    onSendBytes("@$relPath ".toByteArray(Charsets.UTF_8))
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFileMentionPicker = false }) { Text("Close") }
            }
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Single-Row Merged Session Tab Bar + Quick-Launch Agent Popover (Obsidian Forge v2)
        Surface(
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    items(sessions, key = { it.id.value }) { sess ->
                        val isActive = sess.id == activeSessionId
                        val isRunning = sess.state == TerminalSessionState.RUNNING
                        Surface(
                            onClick = { onSelectSession(sess.id) },
                            shape = RoundedCornerShape(7.dp),
                            color = if (isActive) forge.cyanBg else forge.elevatedCardBg,
                            border = BorderStroke(
                                1.dp,
                                if (isActive) forge.cyanFocus.copy(alpha = 0.7f) else forge.hairlineBorder
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (isRunning) "●" else "○",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isRunning) forge.emeraldVerified else forge.amberWarning
                                )
                                Text(
                                    text = sess.agentId.cliBinary,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = if (isActive) forge.cyanFocus else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    item {
                        Box {
                            Surface(
                                onClick = { launchMenuOpen = true },
                                shape = RoundedCornerShape(7.dp),
                                color = forge.cyanBg,
                                border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        NarutamaIcons.Plus,
                                        contentDescription = "New terminal or AI agent session",
                                        tint = forge.cyanFocus,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "Agent",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = forge.cyanFocus
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = launchMenuOpen,
                                onDismissRequest = { launchMenuOpen = false }
                            ) {
                                launchableAgents.forEach { agent ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = "+ ${agent.cliBinary}",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = NarutamaMonoFont),
                                                    color = forge.cyanFocus
                                                )
                                                Text(
                                                    text = agent.displayName,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = forge.mutedText
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (agent == AgentId.SHELL) NarutamaIcons.TerminalPty else NarutamaIcons.AiAgents,
                                                contentDescription = null,
                                                tint = forge.cyanFocus,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        },
                                        onClick = {
                                            launchMenuOpen = false
                                            onStartAgentSession(agent)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // Right Controls: @Mention + Grid Pill + Copy + Stop
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (activeSession != null && activeSession.state == TerminalSessionState.RUNNING) {
                        Box {
                            Surface(
                                onClick = { mentionMenuOpen = true },
                                shape = RoundedCornerShape(7.dp),
                                color = forge.violetBg,
                                border = BorderStroke(1.dp, forge.violetGit.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = "@",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = forge.violetGit,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = mentionMenuOpen,
                                onDismissRequest = { mentionMenuOpen = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("@file — Insert project file path") },
                                    enabled = projectFiles.isNotEmpty(),
                                    onClick = {
                                        mentionMenuOpen = false
                                        showFileMentionPicker = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("@build-error — Insert latest build diagnostic") },
                                    enabled = !latestBuildError.isNullOrBlank(),
                                    onClick = {
                                        mentionMenuOpen = false
                                        val redacted = SecretRedactor.redact(latestBuildError.orEmpty()).replace("\n", " ")
                                        onSendBytes("Fix this build error: $redacted ".toByteArray(Charsets.UTF_8))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("@logcat — Insert recent crash/error logcat") },
                                    enabled = !latestLogcatSnippet.isNullOrBlank(),
                                    onClick = {
                                        mentionMenuOpen = false
                                        val redacted = SecretRedactor.redact(latestLogcatSnippet.orEmpty()).replace("\n", " ")
                                        onSendBytes("Investigate this logcat output: $redacted ".toByteArray(Charsets.UTF_8))
                                    }
                                )
                            }
                        }
                    }
                    activeSession?.let { sess ->
                        StatusPill(
                            label = "${sess.cols}x${sess.rows}",
                            fgColor = if (sess.state == TerminalSessionState.RUNNING) forge.emeraldVerified else forge.amberWarning,
                            bgColor = if (sess.state == TerminalSessionState.RUNNING) forge.emeraldBg else forge.amberBg
                        )
                        if (sess.state != TerminalSessionState.EXITED) {
                            Surface(
                                onClick = { onStopActiveSession(sess.id) },
                                shape = RoundedCornerShape(7.dp),
                                color = forge.coralBg,
                                border = BorderStroke(1.dp, forge.coralError.copy(alpha = 0.5f)),
                                modifier = Modifier.size(28.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        NarutamaIcons.StopSquare,
                                        contentDescription = "Stop terminal session",
                                        tint = forge.coralError,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                    Surface(
                        onClick = {
                            clipboard.copyPlainText(SecretRedactor.redact(plainTranscript))
                            onCopiedTranscript()
                        },
                        shape = RoundedCornerShape(7.dp),
                        color = forge.elevatedCardBg,
                        border = BorderStroke(1.dp, forge.hairlineBorder),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                NarutamaIcons.Copy,
                                contentDescription = "Copy sanitized transcript",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }

        // Embedded VT100/ANSI Canvas Cell-Grid PTY Renderer
        NarutamaTerminalView(
            lines = renderedLines,
            fontSizeSp = fontSizeSp,
            showAccessoryBar = showAccessoryBar,
            onSendBytes = onSendBytes,
            onResizeGrid = onResizeGrid,
            onOpenFileReference = onOpenFileReference,
            modifier = Modifier.weight(1f)
        )
    }
}

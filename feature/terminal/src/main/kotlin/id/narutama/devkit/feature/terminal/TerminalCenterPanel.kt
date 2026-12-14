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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.LocalForgeColors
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
    onCopiedTranscript: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboardManager.current
    val activeSession = sessions.firstOrNull { it.id == activeSessionId }
    var launchMenuOpen by remember { mutableStateOf(false) }
    val launchableAgents = remember(openAiAgentAvailable) {
        AgentId.entries.filter { openAiAgentAvailable || it != AgentId.OPENAI_COMPATIBLE }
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

                // Right Controls: Grid Pill + Copy + Stop
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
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
                            clipboard.setText(AnnotatedString(SecretRedactor.redact(plainTranscript)))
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

        // Embedded VT100/ANSI PTY Renderer
        NarutamaTerminalView(
            lines = renderedLines,
            fontSizeSp = fontSizeSp,
            showAccessoryBar = showAccessoryBar,
            onSendBytes = onSendBytes,
            onResizeGrid = onResizeGrid,
            modifier = Modifier.weight(1f)
        )
    }
}

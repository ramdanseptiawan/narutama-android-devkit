package id.narutama.devkit.feature.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.LocalForgeColors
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
    termuxInstalled: Boolean,
    onSelectSession: (TerminalId) -> Unit,
    onStartAgentSession: (AgentId) -> Unit,
    onStopActiveSession: (TerminalId) -> Unit,
    onSendBytes: (ByteArray) -> Unit,
    onResizeGrid: (Int, Int) -> Unit,
    onOpenTermuxFallback: () -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboardManager.current
    val activeSession = sessions.firstOrNull { it.id == activeSessionId }

    Column(modifier = modifier.fillMaxSize()) {
        // Multi-Session & Quick Agent Selector Strip (AI-04 / AI-06 / AI-09)
        Surface(
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(sessions, key = { it.id.value }) { sess ->
                            FilterChip(
                                selected = sess.id == activeSessionId,
                                onClick = { onSelectSession(sess.id) },
                                label = { Text("${sess.agentId.cliBinary} (${sess.state.label})") }
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        activeSession?.let { sess ->
                            StatusPill(
                                label = "${sess.connectionState.label} • ${sess.cols}x${sess.rows}",
                                fgColor = if (sess.state == TerminalSessionState.RUNNING) forge.emeraldVerified else forge.amberWarning,
                                bgColor = if (sess.state == TerminalSessionState.RUNNING) forge.emeraldBg else forge.amberBg
                            )
                            Spacer(Modifier.width(6.dp))
                            if (sess.state != TerminalSessionState.EXITED) {
                                OutlinedButton(
                                    onClick = { onStopActiveSession(sess.id) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = forge.coralError)
                                ) {
                                    Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Stop")
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(SecretRedactor.redact(plainTranscript)))
                            }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy sanitized transcript")
                        }
                    }
                }

                // Quick launch for terminal agents
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(AgentId.entries.filter { openAiAgentAvailable || it != AgentId.OPENAI_COMPATIBLE }) { agent ->
                        FilledTonalButton(
                            onClick = { onStartAgentSession(agent) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("+ ${agent.cliBinary}", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (termuxInstalled) {
                        item {
                            OutlinedButton(
                                onClick = onOpenTermuxFallback,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Termux Fallback", style = MaterialTheme.typography.labelMedium)
                            }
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

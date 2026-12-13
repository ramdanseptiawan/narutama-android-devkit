package id.narutama.devkit.feature.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.CompatibilityBadge
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.AuthState
import id.narutama.devkit.core.model.InstallerState

/**
 * Multi-Provider AI CLI Agent Manager (prd.md §8.4 AI-01..AI-11; architecture.md §10):
 * Codex CLI, Claude Code, Google Antigravity (`agy`), OpenCode, and POSIX Shell.
 * Strictly BYOA/BYOK with honest compatibility and same-UID disclosure.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentsManagerScreen(
    agents: List<AgentAdapterInfo>,
    activeProjectName: String?,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onInstallAgent: (AgentId) -> Unit,
    onToggleAuthReady: (AgentId, Boolean) -> Unit,
    onConfigureOpenAiAgent: () -> Unit,
    onLaunchAgentPty: (AgentId) -> Unit,
    modifier: Modifier = Modifier,
    embeddedRuntime: Boolean = false
) {
    val forge = LocalForgeColors.current

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 330.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AI Coding CLI Agents & Adapters", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Real CLI processes running in your canonical workspace PTY. Authentication stays 100% provider-owned (BYOA/BYOK) with zero Narutama credential proxy.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = forge.mutedText
                )

                ForgeCard(accentBorder = forge.amberWarning.copy(alpha = 0.5f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = forge.amberWarning)
                        Spacer(Modifier.width(8.dp))
                        Text("Same-UID & Cloud Context Transparency (AI-07 / AI-08)", style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Agent processes share the runtime's Android app UID. " +
                            "AI CLIs transmit inspected source files directly to your chosen provider. Always review Git Diff before committing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                }
            }
        }

        items(agents, key = { it.agentId.id }) { agent ->
            ForgeCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(agent.agentId.displayName, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "cmd: ${agent.agentId.cliBinary} • pin: ${agent.pinnedVersion}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            color = forge.cyanFocus
                        )
                    }
                    CompatibilityBadge(status = agent.compatibility)
                }

                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        label = agent.installerState.label,
                        fgColor = if (agent.installerState == InstallerState.READY) forge.emeraldVerified else forge.amberWarning,
                        bgColor = if (agent.installerState == InstallerState.READY) forge.emeraldBg else forge.amberBg
                    )
                    if (agent.agentId != AgentId.OPENAI_COMPATIBLE) {
                        StatusPill(
                            label = agent.authState.badge,
                            fgColor = if (agent.authState == AuthState.READY || agent.authState == AuthState.NOT_REQUIRED) forge.emeraldVerified else forge.cyanFocus,
                            bgColor = if (agent.authState == AuthState.READY || agent.authState == AuthState.NOT_REQUIRED) forge.emeraldBg else forge.cyanBg
                        )
                    }
                    if (!agent.sandboxVerified && agent.agentId != AgentId.SHELL) {
                        StatusPill(
                            label = "No Hard Sandbox",
                            fgColor = forge.amberWarning,
                            bgColor = forge.amberBg
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "Runtime: ${agent.runtimeStrategy}\nSource: ${agent.installSource}",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Auth: ${agent.authInstructions}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    agent.transparencyNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (agent.installerState != InstallerState.READY) {
                        Button(
                            onClick = { onInstallAgent(agent.agentId) },
                            enabled = !embeddedRuntime,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (embeddedRuntime) "Unavailable" else "Approve & Install", maxLines = 1)
                        }
                    } else {
                        Button(
                            onClick = { onLaunchAgentPty(agent.agentId) },
                            enabled = agent.agentId != AgentId.OPENAI_COMPATIBLE || activeProjectName != null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (activeProjectName != null) "Open PTY (${agent.agentId.cliBinary})" else "Launch PTY",
                                maxLines = 1
                            )
                        }
                    }

                    if (agent.agentId == AgentId.OPENAI_COMPATIBLE) {
                        OutlinedButton(onClick = onConfigureOpenAiAgent) {
                            Text("Configure", maxLines = 1)
                        }
                    } else if (!embeddedRuntime && agent.agentId != AgentId.SHELL) {
                        val isAuthed = agent.authState == AuthState.READY
                        if (isAuthed) {
                            OutlinedButton(onClick = { onToggleAuthReady(agent.agentId, false) }) {
                                Text("Sign Out", maxLines = 1)
                            }
                        } else {
                            FilledTonalButton(onClick = { onToggleAuthReady(agent.agentId, true) }) {
                                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Confirm Login", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

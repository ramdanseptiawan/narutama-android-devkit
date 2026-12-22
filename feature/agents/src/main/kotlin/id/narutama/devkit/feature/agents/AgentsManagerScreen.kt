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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.CompatibilityBadge
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.AgentPackCatalogEntry
import id.narutama.devkit.core.model.AgentPackInstallState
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
    modifier: Modifier = Modifier,
    mcpServerEnabled: Boolean = false,
    mcpEndpointUrl: String = "",
    onToggleMcpServer: (Boolean) -> Unit = {},
    companionAgentPackSummary: String? = null,
    downloadableAgents: Map<AgentId, AgentPackCatalogEntry> = emptyMap(),
    installStates: Map<AgentId, AgentPackInstallState> = emptyMap(),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onConfigureOpenAiAgent: () -> Unit,
    onLaunchAgentPty: (AgentId) -> Unit,
    onRequestDownloadAgent: (AgentId) -> Unit = {},
    onCancelDownloadAgent: (AgentId) -> Unit = {},
    onUninstallAgentPack: (AgentId) -> Unit = {},
) {
    val forge = LocalForgeColors.current
    var pendingDownload by remember { mutableStateOf<AgentPackCatalogEntry?>(null) }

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
                        Icon(NarutamaIcons.ShieldTrust, contentDescription = null, tint = forge.amberWarning, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Same-UID & Cloud Context Disclosure", style = MaterialTheme.typography.titleSmall, color = forge.amberWarning)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Agent processes share the runtime's Android app UID. " +
                            "AI CLIs transmit inspected source files directly to your chosen provider. Always review Git Diff before committing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                }

                // Local MCP / ACP Workspace Server Card (prd.md IDE-07)
                ForgeCard(accentBorder = if (mcpServerEnabled) forge.cyanFocus.copy(alpha = 0.55f) else forge.hairlineBorder) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Local MCP / ACP Workspace Broker", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (mcpServerEnabled && mcpEndpointUrl.isNotBlank()) {
                                    "Active on $mcpEndpointUrl (256-bit ephemeral bearer token)"
                                } else {
                                    "Opt-in loopback MCP server exposing redacted build diagnostics, logcat, and Git checkpoints to PTY agents."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (mcpServerEnabled) forge.cyanFocus else forge.mutedText
                            )
                        }
                        Switch(
                            checked = mcpServerEnabled,
                            onCheckedChange = onToggleMcpServer
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "narutama.get_project_model",
                            "narutama.get_build_diagnostics",
                            "narutama.get_logcat_errors",
                            "narutama.create_checkpoint"
                        ).forEach { toolName ->
                            StatusPill(
                                label = toolName,
                                fgColor = if (mcpServerEnabled) forge.emeraldVerified else forge.mutedText,
                                bgColor = if (mcpServerEnabled) forge.emeraldBg else forge.elevatedCardBg,
                                showDot = false
                            )
                        }
                    }
                }

                if (!companionAgentPackSummary.isNullOrBlank()) {
                    ForgeCard(accentBorder = forge.emeraldVerified.copy(alpha = 0.45f)) {
                        Text("Signed Companion Agent Pack", style = MaterialTheme.typography.titleSmall, color = forge.emeraldVerified)
                        Spacer(Modifier.height(4.dp))
                        Text(companionAgentPackSummary, style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
                    }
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
                    val catalogEntry = downloadableAgents[agent.agentId]
                    val installState = installStates[agent.agentId]
                    if (agent.installerState == InstallerState.READY) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(
                                onClick = { onLaunchAgentPty(agent.agentId) },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(NarutamaIcons.PlayRun, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Open PTY (${agent.agentId.cliBinary})", maxLines = 1)
                            }
                            if (activeProjectName == null) {
                                Text(
                                    "Open a project in Projects first to launch a PTY session.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = forge.amberWarning
                                )
                            }
                        }
                        if (agent.installSource.startsWith("On-Device Companion Pack")) {
                            OutlinedButton(
                                onClick = { onUninstallAgentPack(agent.agentId) },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Uninstall", maxLines = 1)
                            }
                        }
                    } else if (installState?.isWorking == true) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    installState.phaseLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = forge.cyanFocus,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!installState.detail.isNullOrBlank()) {
                                    Text(
                                        installState.detail!!,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                                        color = forge.mutedText
                                    )
                                }
                            }
                            val frac = installState.progress
                            if (frac != null) {
                                LinearProgressIndicator(
                                    progress = { frac.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            OutlinedButton(
                                onClick = { onCancelDownloadAgent(agent.agentId) },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Cancel", maxLines = 1)
                            }
                        }
                    } else if (catalogEntry != null) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { pendingDownload = catalogEntry },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(NarutamaIcons.InstallApk, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Download & Install (${catalogEntry.approxDownloadSize})", maxLines = 1)
                            }
                            installState?.error?.takeIf { it.isNotBlank() }?.let { errorMessage ->
                                Text(
                                    errorMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = forge.amberWarning
                                )
                            }
                        }
                    } else {
                        Text("Unavailable in this build", modifier = Modifier.weight(1f))
                    }

                    if (agent.agentId == AgentId.OPENAI_COMPATIBLE) {
                        OutlinedButton(
                            onClick = onConfigureOpenAiAgent,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Configure", maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    pendingDownload?.let { entry ->
        AgentPackDownloadDialog(
            entry = entry,
            onDismiss = { pendingDownload = null },
            onConfirm = {
                pendingDownload = null
                onRequestDownloadAgent(entry.agentId)
            }
        )
    }
}

@Composable
fun AgentPackDownloadDialog(
    entry: AgentPackCatalogEntry,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val forge = LocalForgeColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install ${entry.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Narutama will download the pinned binary directly from upstream, verify its SHA-256 digest, " +
                        "and package + sign it locally on this device as a 16 KB-aligned companion APK. " +
                        "Android will then ask you to confirm installing it so it runs under W^X without root.",
                    style = MaterialTheme.typography.bodySmall
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Version: ${entry.version}",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                    )
                    Text(
                        "Download: ${entry.approxDownloadSize} · Installed: ${entry.approxInstalledSize}",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    Text(
                        "Source: ${entry.upstreamLabel}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                        color = forge.cyanFocus
                    )
                    Text(
                        "Package: ${entry.packageName}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                        color = forge.mutedText
                    )
                }
                if (!entry.hardwareNote.isNullOrBlank()) {
                    Text(
                        entry.hardwareNote!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.amberWarning
                    )
                }
                Text(
                    entry.licenseNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = forge.mutedText
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, shape = RoundedCornerShape(8.dp)) {
                Text("Download & Build APK")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

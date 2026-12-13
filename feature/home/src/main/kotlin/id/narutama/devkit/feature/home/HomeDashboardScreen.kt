package id.narutama.devkit.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.designsystem.TelemetryStatusBar
import id.narutama.devkit.core.designsystem.TrustBadge
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.StandaloneGateCheck

@Composable
fun HomeDashboardScreen(
    telemetry: DeviceTelemetry,
    runtimeMode: RuntimeMode,
    projects: List<Project>,
    recentArtifacts: List<Artifact>,
    doctorReport: DoctorReport?,
    standaloneChecks: List<StandaloneGateCheck>,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onOpenWorkspace: (Project) -> Unit,
    onCreateProjectClick: () -> Unit,
    onCloneProjectClick: () -> Unit,
    onOpenAgentsClick: () -> Unit,
    onOpenEnvironmentClick: () -> Unit,
    onOpenOnboardingClick: () -> Unit,
    onQuickBuildProject: (Project) -> Unit,
    embeddedRuntime: Boolean = false,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 310.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        // Header + Telemetry Bar spanning all columns
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (embeddedRuntime) "Narutama Standalone" else "Narutama Android DevKit",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = if (embeddedRuntime) "Build Android apps on this device" else "Local ARM64 Android IDE",
                            style = MaterialTheme.typography.bodyMedium,
                            color = forge.mutedText
                        )
                    }
                    OutlinedButton(onClick = onOpenOnboardingClick) {
                        Text(if (embeddedRuntime) "Toolchain" else "Setup Wizard")
                    }
                }

                TelemetryStatusBar(
                    telemetry = telemetry,
                    runtimeMode = runtimeMode,
                    onEnvironmentClick = onOpenEnvironmentClick
                )
            }
        }

        // Quick Actions Hero Card
        item {
            ForgeCard(accentBorder = forge.cyanFocus.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Quick Actions", style = MaterialTheme.typography.titleMedium)
                    StatusPill(
                        label = if (doctorReport?.overallHealthy == true) "Toolchain Healthy" else "Doctor Ready",
                        fgColor = forge.emeraldVerified,
                        bgColor = forge.emeraldBg
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionTile(
                        icon = Icons.Default.Add,
                        title = "New App",
                        subtitle = "Compose / XML",
                        onClick = onCreateProjectClick,
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionTile(
                        icon = Icons.Default.CloudDownload,
                        title = "Git Clone",
                        subtitle = "HTTPS Guarded",
                        onClick = onCloneProjectClick,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionTile(
                        icon = Icons.Default.SmartToy,
                        title = "AI CLI Agents",
                        subtitle = "agy • codex • claude",
                        onClick = onOpenAgentsClick,
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionTile(
                        icon = Icons.Default.HealthAndSafety,
                        title = "Env Doctor",
                        subtitle = "JDK 17 • AAPT2",
                        onClick = onOpenEnvironmentClick,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Environment & Build Summary Card
        item {
            ForgeCard {
                Text("Toolchain & Artifact Status", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (embeddedRuntime) "JDK 17 · Gradle 9.1 · AGP 9.0.1 · SDK 36"
                    else "JDK 17 · Gradle 8.9 · AGP 8.7.3 · SDK 35",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Verified Build Artifacts: ${recentArtifacts.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = forge.emeraldVerified
                )
                recentArtifacts.firstOrNull()?.let { latest ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Latest: ${latest.fileName} (${latest.sizeBytes / 1024} KiB • SHA-256 ${latest.sha256.take(12)}…)",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                        color = forge.mutedText
                    )
                }
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = onOpenEnvironmentClick) {
                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Manage SDK Profiles & TLS Bridge")
                }
            }
        }

        // Section Header: Canonical Workspaces
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Recent Workspaces (${projects.size})", style = MaterialTheme.typography.titleLarge)
                FilledTonalButton(onClick = onCreateProjectClick) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Create Project")
                }
            }
        }

        items(projects, key = { it.id }) { project ->
            ForgeCard(onClick = { onOpenWorkspace(project) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = project.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TrustBadge(trustState = project.trustState)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${project.packageName} • branch:${project.gitBranch}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                    color = forge.mutedText
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Profile: ${project.profileId}",
                    style = MaterialTheme.typography.labelSmall,
                    color = forge.cyanFocus
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onOpenWorkspace(project) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open IDE")
                    }
                    FilledTonalButton(
                        onClick = { onQuickBuildProject(project) }
                    ) {
                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Build")
                    }
                }
            }
        }

        // V1.0 Standalone Runtime R&D Feasibility Gate Card (prd.md §6 V1.0; architecture.md §19)
        if (!embeddedRuntime) item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard(accentBorder = forge.violetGit.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Science, contentDescription = null, tint = forge.violetGit)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "V1.0 Standalone Runtime R&D Gate Report",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    StatusPill(
                        label = "Companion Retained (Compliant)",
                        fgColor = forge.violetGit,
                        bgColor = forge.violetBg
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Evaluated live against Android API 29+ W^X SELinux rules, ADR-010 (no targetSdk downgrade/root), and GPLv3 licensing:",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(10.dp))
                standaloneChecks.forEach { gate ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${gate.id}: ${gate.title}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = gate.technicalFinding,
                                style = MaterialTheme.typography.bodySmall,
                                color = forge.mutedText
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        StatusPill(
                            label = gate.statusBadge,
                            fgColor = if (gate.passed) forge.emeraldVerified else forge.amberWarning,
                            bgColor = if (gate.passed) forge.emeraldBg else forge.amberBg
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    ForgeCard(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        onClick = onClick
    ) {
        Icon(icon, contentDescription = null, tint = forge.cyanFocus)
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.labelLarge)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
    }
}

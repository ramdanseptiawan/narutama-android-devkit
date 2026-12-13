package id.narutama.devkit.feature.environment

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.BuildCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.CompatibilityBadge
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.HealthBadge
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.InstallerState
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.ToolchainProfile

@Composable
fun EnvironmentScreen(
    runtimeMode: RuntimeMode,
    profiles: List<ToolchainProfile>,
    components: List<InstalledComponent>,
    doctorReport: DoctorReport?,
    pairedEndpoint: String?,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onSwitchRuntimeMode: (RuntimeMode) -> Unit,
    onRunDoctor: () -> Unit,
    onInstallOrRepairComponent: (String) -> Unit,
    onOpenPairingWizard: () -> Unit,
    onRevokeBridgePairing: () -> Unit,
    embeddedRuntime: Boolean = false,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboardManager.current

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 330.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Environment", style = MaterialTheme.typography.headlineMedium)
                Text(
                    if (embeddedRuntime) "Manage the build tools bundled with Narutama." else "Manage Android toolchains and check runtime health.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = forge.mutedText
                )

                if (!embeddedRuntime) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(RuntimeMode.SANDBOX_SIMULATION, RuntimeMode.COMPANION_NATIVE).forEach { mode ->
                        FilterChip(
                            selected = runtimeMode == mode,
                            onClick = { onSwitchRuntimeMode(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }
        }

        // Runtime Bridge Connection Card
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard(accentBorder = forge.cyanFocus.copy(alpha = 0.4f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(if (embeddedRuntime) "Built-in runtime" else "Runtime connection", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (embeddedRuntime) {
                                if (pairedEndpoint != null) "Ready to build on this device" else "Preparing the runtime"
                            } else if (pairedEndpoint != null) "Paired Loopback TLS Bridge: $pairedEndpoint"
                            else "Active Backend: ${runtimeMode.label}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            color = forge.mutedText
                        )
                    }
                    if (!embeddedRuntime) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onOpenPairingWizard) {
                            Text("Pair Termux Bridge")
                        }
                        if (pairedEndpoint != null) {
                            OutlinedButton(onClick = onRevokeBridgePairing) {
                                Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Revoke")
                            }
                        }
                    }
                }
            }
        }

        // Doctor Probe Section
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.HealthAndSafety, contentDescription = null, tint = forge.emeraldVerified)
                    Spacer(Modifier.width(8.dp))
                    Text("Executable Doctor Report", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRunDoctor) {
                        Text("Run Doctor Probe", maxLines = 1)
                    }
                    if (doctorReport != null) {
                        OutlinedButton(
                            onClick = {
                                val exported = buildString {
                                    appendLine("# Narutama Sanitized Doctor Report")
                                    appendLine("Mode: ${doctorReport.runtimeMode.label}")
                                    appendLine("ABI: ${doctorReport.hostAbi} | API: ${doctorReport.androidApiLevel}")
                                    doctorReport.checks.forEach { ch ->
                                        appendLine("- [${ch.status}] ${ch.componentName}: ${ch.detectedVersion} — ${ch.sanitizedMessage}")
                                    }
                                }
                                clipboard.setText(AnnotatedString(SecretRedactor.redact(exported)))
                            }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Redacted", maxLines = 1)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                doctorReport?.checks?.forEach { check ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(check.componentName, style = MaterialTheme.typography.labelLarge)
                            Text(
                                "${check.commandProbed} → ${check.detectedVersion ?: "n/a"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = forge.cyanFocus
                            )
                            Text(check.sanitizedMessage, style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
                            check.remediation?.let { rem ->
                                Text("Fix: $rem", style = MaterialTheme.typography.bodySmall, color = forge.amberWarning)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        HealthBadge(status = check.status)
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        // Toolchain Profiles
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Toolchain Compatibility Profiles (ENV-07)", style = MaterialTheme.typography.titleLarge)
        }

        items(profiles, key = { it.id }) { profile ->
            ForgeCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(profile.id, style = MaterialTheme.typography.titleMedium.copy(fontFamily = NarutamaMonoFont))
                    CompatibilityBadge(status = profile.verificationState)
                }
                Spacer(Modifier.height(6.dp))
                Text(profile.displayName, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    "JDK ${profile.jdkVersion} • Gradle ${profile.gradleVersion} • AGP ${profile.agpVersion} • API ${profile.compileSdk} • AAPT2 ${profile.aapt2Arm64Version}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                    color = forge.cyanFocus
                )
                Spacer(Modifier.height(6.dp))
                Text(profile.notes, style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
            }
        }

        // Pinned Components Inventory
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Pinned Toolchain Components & Provenance", style = MaterialTheme.typography.titleLarge)
        }

        items(components, key = { it.id }) { comp ->
            ForgeCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(comp.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusPill(
                        label = comp.state.label,
                        fgColor = if (comp.state == InstallerState.READY) forge.emeraldVerified else forge.amberWarning,
                        bgColor = if (comp.state == InstallerState.READY) forge.emeraldBg else forge.amberBg
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Version: ${comp.version} • ~${comp.estimatedSizeMiB} MiB • Source: ${comp.sourceProvenance}",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Text(
                    "SHA-256: ${comp.sha256Digest.take(24)}…",
                    style = MaterialTheme.typography.labelSmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = { onInstallOrRepairComponent(comp.id) }
                ) {
                    Icon(
                        if (comp.state == InstallerState.READY) Icons.Default.BuildCircle else Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (comp.state == InstallerState.READY) "Verify / Repair" else "Approve & Install")
                }
            }
        }
    }
}

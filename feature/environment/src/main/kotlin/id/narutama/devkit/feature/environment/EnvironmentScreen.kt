package id.narutama.devkit.feature.environment

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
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
import id.narutama.devkit.core.designsystem.NarutamaIcons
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
    runtimeReady: Boolean,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onRunDoctor: () -> Unit,
    onInstallOrRepairComponent: (String) -> Unit,
    onCopiedDoctorReport: () -> Unit = {},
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
                    "Manage the build tools bundled with Narutama.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = forge.mutedText
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard(accentBorder = forge.cyanFocus.copy(alpha = 0.4f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Built-in runtime", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (!runtimeReady) "Preparing the built-in runtime" else runtimeMode.label,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            color = forge.mutedText
                        )
                    }
                }
            }
        }

        // Doctor Probe Section
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard(accentBorder = forge.emeraldVerified.copy(alpha = 0.4f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(NarutamaIcons.Doctor, contentDescription = null, tint = forge.emeraldVerified, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Executable Doctor Report", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRunDoctor, shape = RoundedCornerShape(8.dp)) {
                        Text("Run Doctor Probe", maxLines = 1)
                    }
                    if (doctorReport != null) {
                        OutlinedButton(
                            shape = RoundedCornerShape(8.dp),
                            onClick = {
                                val exported = buildString {
                                    appendLine("# Narutama Sanitized Doctor Report")
                                    appendLine("Mode: ${doctorReport.runtimeMode.label}")
                                    appendLine("ABI: ${doctorReport.hostAbi} | API: ${doctorReport.androidApiLevel}")
                                    doctorReport.checks.forEach { ch ->
                                        appendLine("- [${ch.status}] ${ch.componentName}: ${ch.detectedVersion} - ${ch.sanitizedMessage}")
                                    }
                                }
                                clipboard.setText(AnnotatedString(SecretRedactor.redact(exported)))
                                onCopiedDoctorReport()
                            }
                        ) {
                            Icon(NarutamaIcons.Copy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Redacted", maxLines = 1)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                doctorReport?.checks?.forEach { check ->
                    Surface(
                        color = forge.panelBg,
                        border = BorderStroke(1.dp, forge.hairlineBorder),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(check.componentName, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${check.commandProbed} -> ${check.detectedVersion ?: "n/a"}",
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
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        // Toolchain Profiles
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Toolchain Compatibility Profiles", style = MaterialTheme.typography.titleLarge)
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
                    shape = RoundedCornerShape(8.dp),
                    onClick = { onInstallOrRepairComponent(comp.id) }
                ) {
                    Icon(
                        if (comp.state == InstallerState.READY) NarutamaIcons.Build else NarutamaIcons.CloneRepo,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (comp.state == InstallerState.READY) "Verify / Repair" else "Approve & Install")
                }
            }
        }
    }
}

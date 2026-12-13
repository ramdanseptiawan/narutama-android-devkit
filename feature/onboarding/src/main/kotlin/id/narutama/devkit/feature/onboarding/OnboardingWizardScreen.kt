package id.narutama.devkit.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.HealthBadge
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.RuntimeMode

/**
 * Guided 4-Step Diagnostic Onboarding Wizard (prd.md §7.3 First Run, ENV-01..ENV-06):
 * 1. Host ABI / RAM / Storage / OS preflight
 * 2. Companion Termux & Audited Bootstrap review (no blind curl | sh)
 * 3. Loopback Pinned-TLS Pairing OR Interactive Local Sandbox activation
 * 4. Toolchain Doctor Verification & Enter IDE
 */
@Composable
fun OnboardingWizardScreen(
    telemetry: DeviceTelemetry,
    termuxInstalled: Boolean,
    runCommandGranted: Boolean,
    bootstrapScript: String,
    doctorReport: DoctorReport?,
    pairingStatusMessage: String?,
    initialStep: Int = 0,
    prefillEndpoint: String = "127.0.0.1:49152",
    prefillCertSha256: String = "",
    prefillSecret: String = "",
    onLaunchTermuxApp: () -> Unit,
    onStartBridgeViaIntent: () -> Unit,
    onPairTlsBridge: (endpoint: String, certSha256: String, oneTimeSecret: String) -> Unit,
    onRunDoctor: () -> Unit,
    onFinishOnboarding: (RuntimeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboardManager.current
    var step by rememberSaveable(initialStep) { mutableIntStateOf(initialStep) }
    var showScript by rememberSaveable { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    LaunchedEffect(step) { scrollState.scrollTo(0) }

    var bridgeEndpoint by remember(prefillEndpoint) { mutableStateOf(prefillEndpoint) }
    var certFingerprint by remember(prefillCertSha256) { mutableStateOf(prefillCertSha256) }
    var oneTimeSecret by remember(prefillSecret) { mutableStateOf(prefillSecret) }

    val stepTitles = listOf(
        "Device check",
        "Termux setup",
        "Connect bridge",
        "Toolchain check"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Narutama setup", style = MaterialTheme.typography.headlineMedium)
        Text(
            text = "Step ${step + 1} of ${stepTitles.size} · ${stepTitles[step]}",
            style = MaterialTheme.typography.labelLarge,
            color = forge.cyanFocus
        )

        LinearProgressIndicator(
            progress = { (step + 1).toFloat() / stepTitles.size },
            modifier = Modifier.fillMaxWidth(),
            color = forge.cyanFocus
        )

        when (step) {
            0 -> {
                ForgeCard(accentBorder = forge.cyanFocus.copy(alpha = 0.5f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Memory, contentDescription = null, tint = forge.cyanFocus)
                        Spacer(Modifier.width(10.dp))
                        Text("Device details", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(12.dp))
                    PreflightRow("Model", telemetry.deviceModel)
                    PreflightRow("Android", "${telemetry.androidRelease} (API ${telemetry.sdkInt})")
                    PreflightRow("CPU", telemetry.hostAbi)
                    PreflightRow("Free RAM", "${telemetry.availableRamMiB} / ${telemetry.totalRamMiB} MiB")
                    PreflightRow("Free storage", "${telemetry.freeStorageMiB / 1024} GiB")
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Recommended for local builds · Android 12+ on ARM64, 6 GB RAM, 15 GB free storage. Use 8 GB RAM for Compose and AI tools.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                }
            }

            1 -> {
                ForgeCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Terminal, contentDescription = null, tint = forge.emeraldVerified)
                        Spacer(Modifier.width(10.dp))
                        Text("Prepare Termux", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    PreflightRow("Termux", if (termuxInstalled) "Installed" else "Missing")
                    PreflightRow("Run permission", if (runCommandGranted) "Granted" else "Off")
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Review the setup script before running it in Termux.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    TextButton(onClick = { showScript = !showScript }) {
                        Text(if (showScript) "Hide script" else "View script")
                    }
                    if (showScript) Surface(
                        color = forge.codeGutterBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, forge.hairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = bootstrapScript,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { clipboard.setText(AnnotatedString(bootstrapScript)) }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Copy script")
                        }
                        if (termuxInstalled) {
                            OutlinedButton(onClick = onLaunchTermuxApp) {
                                Text("Open Termux")
                            }
                        }
                    }
                }
            }

            2 -> {
                ForgeCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = forge.cyanFocus)
                        Spacer(Modifier.width(10.dp))
                        Text("Pair with Termux", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Enter the pairing details shown by devkitd in Termux.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = bridgeEndpoint,
                        onValueChange = { bridgeEndpoint = it },
                        label = { Text("Local address") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = certFingerprint,
                        onValueChange = { certFingerprint = it },
                        label = { Text("SHA-256 fingerprint") },
                        supportingText = { Text("64 hexadecimal characters") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = oneTimeSecret,
                        onValueChange = { oneTimeSecret = it },
                        label = { Text("One-time secret") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!pairingStatusMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = pairingStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.amberWarning
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = certFingerprint.length >= 32 && oneTimeSecret.isNotBlank(),
                            onClick = { onPairTlsBridge(bridgeEndpoint, certFingerprint, oneTimeSecret) }
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Pair bridge")
                        }
                        if (termuxInstalled && runCommandGranted) {
                            OutlinedButton(onClick = onStartBridgeViaIntent) {
                                Text("Start devkitd")
                            }
                        }
                    }
                }
            }

            3 -> {
                ForgeCard(accentBorder = forge.emeraldVerified.copy(alpha = 0.5f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = forge.emeraldVerified)
                            Spacer(Modifier.width(10.dp))
                            Text("Toolchain status", style = MaterialTheme.typography.titleMedium)
                        }
                        FilledTonalButton(onClick = onRunDoctor) {
                            Text("Recheck")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    doctorReport?.checks?.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.componentName, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = "${item.detectedVersion ?: "n/a"} • ${item.sanitizedMessage}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = forge.mutedText
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            HealthBadge(status = item.status)
                        }
                    }
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
        ) {
            if (step > 0) {
                OutlinedButton(onClick = { step-- }) {
                    Text("Back")
                }
            } else {
                OutlinedButton(
                    onClick = { onFinishOnboarding(RuntimeMode.SANDBOX_SIMULATION) }
                ) {
                    Text("Try sandbox")
                }
            }

            if (step < 3) {
                Button(
                    onClick = {
                        step++
                        if (step == 3) onRunDoctor()
                    }
                ) {
                    Text("Continue")
                }
            } else {
                Button(
                    onClick = { onFinishOnboarding(RuntimeMode.SANDBOX_SIMULATION) }
                ) {
                    Text("Open IDE")
                }
            }
        }
    }
}

@Composable
private fun PreflightRow(label: String, value: String) {
    val forge = LocalForgeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = forge.mutedText)
        Text(
            value,
            modifier = Modifier.weight(1.5f),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = NarutamaMonoFont),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

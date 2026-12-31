package id.narutama.devkit.feature.build

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.common.BuildLogLocations
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildDiagnostic
import id.narutama.devkit.core.model.BuildPhaseProgress
import id.narutama.devkit.core.model.BuildPhaseStage
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.QueuedBuild
import id.narutama.devkit.core.model.RunTarget
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.model.WirelessAdbSummary

private data class DiagnosticPreview(val diagnostic: BuildDiagnostic, val job: JobId, val terminal: TerminalSession)

private fun artifactLabel(artifact: Artifact): String = when {
    artifact.signatureVerified -> "Signature verified"
    else -> "Unsigned or unverified"
}

@Composable
fun BuildCenterPanel(
    activeProject: Project?,
    buildModel: ProjectBuildModel?,
    runTarget: RunTarget?,
    activeJob: JobSnapshot?,
    buildProjectName: String?,
    queuedBuilds: List<QueuedBuild>,
    jobEvents: List<JobEvent>,
    artifacts: List<Artifact>,
    diagnosticTerminal: TerminalSession?,
    maxHeapMiB: Int,
    workers: Int,
    modifier: Modifier = Modifier,
    offlineMode: Boolean = false,
    onToggleOfflineMode: (Boolean) -> Unit = {},
    aiFixIterationsUsed: Int,
    maxAiFixIterations: Int = 2,
    onRunTask: (BuildTask, Boolean) -> Unit,
    onRunCustomTask: (String, Boolean) -> Unit = { _, _ -> },
    onSelectRunTarget: (RunTarget) -> Unit,
    onCancelJob: (JobId) -> Unit,
    onRemoveQueuedBuild: (String) -> Unit,
    onSendRedactedDiagnosticToAi: (JobId, TerminalId, String) -> Unit,
    onStartAiForDiagnostic: () -> Unit = {},
    onInstallArtifactApk: (Artifact) -> Unit,
    onExportArtifactSaf: (Artifact) -> Unit,
    logcatLines: List<String> = emptyList(),
    onRefreshLogcat: () -> Unit = {},
    onClearLogcat: () -> Unit = {},
    wirelessAdb: WirelessAdbSummary = WirelessAdbSummary(),
    onStartWirelessAdbDiscovery: () -> Unit = {},
    onOpenWirelessAdbPairingNotification: () -> Unit = {},
    onPairWirelessAdb: (code: String, port: Int?) -> Unit = { _, _ -> },
    onConnectWirelessAdb: (port: Int?) -> Unit = {},
    onDisconnectWirelessAdb: () -> Unit = {},
    onRunArtifactViaAdb: (Artifact) -> Unit = {},
    onPreviewApk: ((Artifact) -> Unit)? = null,
    buildPhaseProgress: BuildPhaseProgress? = null,
    projectFiles: Set<String>,
    onOpenSource: (BuildLogLocation) -> Unit
) {
    val forge = LocalForgeColors.current
    var selectedTask by remember { mutableStateOf(BuildTask.ASSEMBLE_DEBUG) }
    var generateMenuOpen by remember { mutableStateOf(false) }
    var queueMenuOpen by remember { mutableStateOf(false) }
    var targetsMenuOpen by remember(activeProject?.id) { mutableStateOf(false) }
    var showLogFilter by rememberSaveable { mutableStateOf(false) }
    var showLogcat by rememberSaveable { mutableStateOf(false) }
    var showCustomTaskDialog by remember { mutableStateOf(false) }
    var customTaskInput by remember { mutableStateOf("lintDebug") }
    var showWirelessAdbDialog by remember { mutableStateOf(false) }
    var pairingCodeInput by remember { mutableStateOf("") }
    var pairingPortInput by remember { mutableStateOf("") }
    var connectPortInput by remember { mutableStateOf("") }
    val isRunning = activeJob != null && !activeJob.status.isTerminal
    var pendingAiPreviewDiagnostic by remember(activeProject?.id, activeJob?.id, diagnosticTerminal?.id) {
        mutableStateOf<DiagnosticPreview?>(null)
    }

    if (showWirelessAdbDialog) {
        AlertDialog(
            onDismissRequest = { showWirelessAdbDialog = false },
            title = { Text("Localhost Wireless ADB") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = wirelessAdb.lastMessage
                            ?: "Pair with Android 11+ Wireless Debugging on 127.0.0.1 for 1-tap APK install & target PID Logcat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    if (wirelessAdb.discoveredPairingPort != null || wirelessAdb.discoveredConnectPort != null) {
                        Text(
                            text = buildString {
                                wirelessAdb.discoveredPairingPort?.let { append("Pairing port: $it  ") }
                                wirelessAdb.discoveredConnectPort?.let { append("Debug port: $it") }
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            color = forge.cyanFocus
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            onStartWirelessAdbDiscovery()
                            onOpenWirelessAdbPairingNotification()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Developer Options + Reply Notification")
                    }
                    OutlinedTextField(
                        value = pairingCodeInput,
                        onValueChange = { pairingCodeInput = it.filter(Char::isDigit).take(6) },
                        label = { Text("6-digit Pairing Code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pairingPortInput,
                        onValueChange = { pairingPortInput = it.filter(Char::isDigit).take(5) },
                        label = {
                            Text(
                                wirelessAdb.discoveredPairingPort?.let { "Pairing Port (auto: $it)" }
                                    ?: "Pairing Port (e.g. 37123)"
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = connectPortInput,
                            onValueChange = { connectPortInput = it.filter(Char::isDigit).take(5) },
                            label = {
                                Text(
                                    wirelessAdb.discoveredConnectPort?.let { "Debug Port ($it)" }
                                        ?: "Debug Port"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                onConnectWirelessAdb(connectPortInput.toIntOrNull())
                                showWirelessAdbDialog = false
                            },
                            modifier = Modifier.align(Alignment.CenterVertically)
                        ) { Text("Connect") }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = pairingCodeInput.length == 6,
                    onClick = {
                        onPairWirelessAdb(pairingCodeInput, pairingPortInput.toIntOrNull())
                        showWirelessAdbDialog = false
                    }
                ) { Text("Pair") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (wirelessAdb.isConnected) {
                        OutlinedButton(onClick = {
                            onDisconnectWirelessAdb()
                            showWirelessAdbDialog = false
                        }) { Text("Disconnect") }
                    }
                    OutlinedButton(onClick = { showWirelessAdbDialog = false }) { Text("Close") }
                }
            }
        )
    }

    if (showCustomTaskDialog) {
        AlertDialog(
            onDismissRequest = { showCustomTaskDialog = false },
            title = { Text("Run Custom Gradle Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customTaskInput,
                        onValueChange = { customTaskInput = it },
                        label = { Text("Gradle task (e.g. lintDebug, :app:dependencies)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("lintDebug", "assembleDebug", "testDebugUnitTest", ":app:dependencies").forEach { preset ->
                            FilterChip(
                                selected = customTaskInput == preset,
                                onClick = { customTaskInput = preset },
                                label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = customTaskInput.isNotBlank(),
                    onClick = {
                        val taskName = customTaskInput.trim()
                        showCustomTaskDialog = false
                        onRunCustomTask(taskName, offlineMode)
                    }
                ) { Text("Run Task") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showCustomTaskDialog = false }) { Text("Cancel") }
            }
        )
    }

    // AI-10 Consent & Redacted Preview Modal (capped at max 2 iterations!)
    pendingAiPreviewDiagnostic?.let { preview ->
        val diag = preview.diagnostic
        val redactedPayload = remember(diag) {
            SecretRedactor.redact(
                "Fix ${diag.category.name} in ${activeProject?.displayName ?: "project"}: ${diag.summary} | Excerpt: ${diag.matchedExcerpt}"
            )
        }
        AlertDialog(
            onDismissRequest = { pendingAiPreviewDiagnostic = null },
            title = { Text("Insert diagnostic in ${preview.terminal.agentId.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Review the redacted text below. It will be inserted as one line. Press Enter in the AI terminal to submit."
                    )
                    Surface(
                        color = forge.codeGutterBg,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, forge.hairlineBorder)
                    ) {
                        Text(
                            text = redactedPayload,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = aiFixIterationsUsed < maxAiFixIterations,
                    onClick = {
                        onSendRedactedDiagnosticToAi(preview.job, preview.terminal.id, redactedPayload)
                        pendingAiPreviewDiagnostic = null
                    }
                ) {
                    Text("Insert in AI terminal")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingAiPreviewDiagnostic = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!showLogFilter) ForgeCard(contentPadding = PaddingValues(10.dp)) {
            // Row 1: Run Target / Project Title + Job Status + Primary Run/Cancel CTA
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val targets = remember(buildModel) {
                    buildModel?.modules?.flatMap { module ->
                        module.variants.filter { it.debuggable }.map { RunTarget(module.path, it.name) }
                    }.orEmpty()
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (buildModel != null && !buildModel.stale && targets.isNotEmpty()) {
                        Box {
                            Surface(
                                onClick = { targetsMenuOpen = true },
                                shape = RoundedCornerShape(7.dp),
                                color = forge.panelBg,
                                border = BorderStroke(1.dp, forge.hairlineBorder)
                            ) {
                                Text(
                                    text = runTarget?.let { "${it.module} · ${it.variant} ▾" } ?: "Target ▾",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    maxLines = 1
                                )
                            }
                            DropdownMenu(expanded = targetsMenuOpen, onDismissRequest = { targetsMenuOpen = false }) {
                                targets.forEach { target ->
                                    DropdownMenuItem(
                                        text = { Text("${target.module} · ${target.variant}") },
                                        onClick = {
                                            targetsMenuOpen = false
                                            onSelectRunTarget(target)
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = buildProjectName ?: activeProject?.displayName ?: "Build",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1
                        )
                    }
                    activeJob?.let { job ->
                        val (fg, bg) = when (job.status) {
                            JobStatus.SUCCEEDED -> forge.emeraldVerified to forge.emeraldBg
                            JobStatus.FAILED, JobStatus.INTERRUPTED -> forge.coralError to forge.coralBg
                            JobStatus.RUNNING, JobStatus.QUEUED -> forge.cyanFocus to forge.cyanBg
                            JobStatus.CANCELLING, JobStatus.CANCELLED -> forge.amberWarning to forge.amberBg
                        }
                        StatusPill(label = job.status.name, fgColor = fg, bgColor = bg)
                    }
                }

                Spacer(Modifier.width(6.dp))
                if (isRunning) {
                    Button(
                        enabled = activeJob.status != JobStatus.CANCELLING,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = forge.coralError, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        onClick = { onCancelJob(activeJob.id) }
                    ) {
                        Icon(NarutamaIcons.StopSquare, contentDescription = null, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (activeJob.status == JobStatus.CANCELLING) "Stopping…" else "Cancel", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Button(
                        enabled = activeProject != null,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = forge.emeraldVerified, contentColor = Color(0xFF021D14)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        onClick = { onRunTask(selectedTask, offlineMode) }
                    ) {
                        Icon(NarutamaIcons.PlayRun, contentDescription = null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Run", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            // Row 2: Compact Task Selector + Custom + Generate + Queue
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(BuildTask.ASSEMBLE_DEBUG, BuildTask.CLEAN, BuildTask.TEST_DEBUG_UNIT_TEST).forEach { task ->
                    val active = selectedTask == task
                    Surface(
                        onClick = { selectedTask = task },
                        shape = RoundedCornerShape(7.dp),
                        color = if (active) forge.cyanBg else forge.panelBg,
                        border = BorderStroke(1.dp, if (active) forge.cyanFocus else forge.hairlineBorder)
                    ) {
                        Text(
                            text = if (task == BuildTask.TEST_DEBUG_UNIT_TEST) "test" else task.gradleTask,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) forge.cyanFocus else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
                Surface(
                    onClick = { if (activeProject != null) showCustomTaskDialog = true },
                    shape = RoundedCornerShape(7.dp),
                    color = forge.panelBg,
                    border = BorderStroke(1.dp, forge.hairlineBorder)
                ) {
                    Text(
                        text = "Custom…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
                Box {
                    Surface(
                        onClick = { if (activeProject != null) generateMenuOpen = true },
                        shape = RoundedCornerShape(7.dp),
                        color = forge.panelBg,
                        border = BorderStroke(1.dp, forge.hairlineBorder)
                    ) {
                        Text(
                            text = "Generate ▾",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    DropdownMenu(expanded = generateMenuOpen, onDismissRequest = { generateMenuOpen = false }) {
                        BuildTask.entries.filter { it.isGenerateTask }.forEach { task ->
                            DropdownMenuItem(
                                text = { Text(task.displayTitle) },
                                onClick = {
                                    generateMenuOpen = false
                                    onRunTask(task, offlineMode)
                                }
                            )
                        }
                    }
                }
                if (queuedBuilds.isNotEmpty()) {
                    Box {
                        Surface(
                            onClick = { queueMenuOpen = true },
                            shape = RoundedCornerShape(7.dp),
                            color = forge.amberBg,
                            border = BorderStroke(1.dp, forge.amberWarning.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = "Queue (${queuedBuilds.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = forge.amberWarning,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                        DropdownMenu(expanded = queueMenuOpen, onDismissRequest = { queueMenuOpen = false }) {
                            queuedBuilds.forEach { build ->
                                DropdownMenuItem(
                                    text = { Text("${build.title} · ${build.projectName}") },
                                    trailingIcon = { Icon(NarutamaIcons.Close, contentDescription = "Remove from queue", modifier = Modifier.size(16.dp)) },
                                    onClick = {
                                        queueMenuOpen = false
                                        onRemoveQueuedBuild(build.id)
                                    }
                                )
                            }
                        }
                    }
                }
                if (isRunning) {
                    Surface(
                        onClick = { if (activeProject != null) onRunTask(selectedTask, offlineMode) },
                        shape = RoundedCornerShape(7.dp),
                        color = forge.cyanBg,
                        border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "+ Queue",
                            style = MaterialTheme.typography.labelSmall,
                            color = forge.cyanFocus,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            // Row 3: Toolchain Summary + Sync + Offline Toggle Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val toolchainText = buildList {
                    add("-Xmx${maxHeapMiB}m")
                    add("${workers}w")
                    buildModel?.gradleVersion?.let { add("Gradle $it") }
                    buildModel?.modules?.firstOrNull { it.path == runTarget?.module }?.compileSdk?.let { add("SDK $it") }
                }.joinToString(" · ")
                Text(
                    text = toolchainText,
                    style = MaterialTheme.typography.labelSmall,
                    color = forge.mutedText,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (buildModel != null) {
                        Surface(
                            onClick = {
                                if (activeProject?.trustState == TrustState.TRUSTED_EXECUTION &&
                                    (!isRunning || activeJob.task != BuildTask.SYNC_PROJECT)
                                ) {
                                    onRunTask(BuildTask.SYNC_PROJECT, offlineMode)
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = forge.cyanBg,
                            border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f))
                        ) {
                            Text(
                                text = "Sync",
                                style = MaterialTheme.typography.labelSmall,
                                color = forge.cyanFocus,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Surface(
                        onClick = { onToggleOfflineMode(!offlineMode) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (offlineMode) forge.amberBg else forge.panelBg,
                        border = BorderStroke(1.dp, if (offlineMode) forge.amberWarning.copy(alpha = 0.5f) else forge.hairlineBorder)
                    ) {
                        Text(
                            text = if (offlineMode) "Strict Offline" else "Offline-First",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (offlineMode) forge.amberWarning else forge.emeraldVerified,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            buildModel?.issues?.take(2)?.forEach { issue ->
                Spacer(Modifier.height(4.dp))
                Text(issue, style = MaterialTheme.typography.bodySmall, color = forge.amberWarning)
            }
        }

        // Segmented Console Mode Switcher: Build Output | Logcat
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder),
                shape = RoundedCornerShape(8.dp)
            ) {
                Row(modifier = Modifier.padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Surface(
                        onClick = { showLogcat = false },
                        shape = RoundedCornerShape(6.dp),
                        color = if (!showLogcat) forge.cyanBg else Color.Transparent
                    ) {
                        Text(
                            text = "Build Output",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (!showLogcat) forge.cyanFocus else forge.mutedText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        onClick = {
                            showLogcat = true
                            onRefreshLogcat()
                        },
                        shape = RoundedCornerShape(6.dp),
                        color = if (showLogcat) forge.cyanBg else Color.Transparent
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                NarutamaIcons.Logcat,
                                contentDescription = null,
                                tint = if (showLogcat) forge.cyanFocus else forge.mutedText,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Logcat",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (showLogcat) forge.cyanFocus else forge.mutedText
                            )
                        }
                    }
                }
            }

            Surface(
                onClick = {
                    onStartWirelessAdbDiscovery()
                    showWirelessAdbDialog = true
                },
                shape = RoundedCornerShape(999.dp),
                color = if (wirelessAdb.isConnected) forge.emeraldBg else forge.panelBg,
                border = BorderStroke(
                    1.dp,
                    if (wirelessAdb.isConnected) forge.emeraldVerified.copy(alpha = 0.5f) else forge.hairlineBorder
                )
            ) {
                Text(
                    text = if (wirelessAdb.isConnected) "ADB · ${wirelessAdb.connectedEndpoint?.substringAfter(':') ?: "OK"}" else "Pair ADB",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (wirelessAdb.isConnected) forge.emeraldVerified else forge.cyanFocus,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }

        // Structured 6-Stage Build Phase Pipeline (MUX-04)
        if (!showLogcat && buildPhaseProgress != null && (buildPhaseProgress.activeStage != null || buildPhaseProgress.completedStages.isNotEmpty())) {
            BuildPhasePipelineBar(progress = buildPhaseProgress)
        }

        // Parsed Actionable Diagnostics (BLD-05)
        activeJob?.diagnostics?.takeUnless { showLogFilter }?.forEach { diag ->
            ForgeCard(
                accentBorder = forge.coralError,
                contentPadding = PaddingValues(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = diag.category.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = forge.coralError
                    )
                    StatusPill(
                        label = "${(diag.confidence * 100).toInt()}% match",
                        fgColor = forge.amberWarning,
                        bgColor = forge.amberBg
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(diag.summary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Guidance: ${diag.actionableGuidance}",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.cyanFocus
                )
                Spacer(Modifier.height(8.dp))
                val job = activeJob
                val target = diagnosticTerminal?.takeIf { it.projectId == job.projectId }
                FilledTonalButton(
                    enabled = aiFixIterationsUsed < maxAiFixIterations,
                    onClick = {
                        if (target != null) {
                            pendingAiPreviewDiagnostic = DiagnosticPreview(diag, job.id, target)
                        } else {
                            onStartAiForDiagnostic()
                        }
                    }
                ) {
                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            aiFixIterationsUsed >= maxAiFixIterations -> "Diagnostic limit reached"
                            target == null -> "Start AI Session to Fix"
                            else -> "Insert diagnostic in ${target.agentId.displayName}"
                        }
                    )
                }
            }
        }

        if (showLogcat) {
            LogcatConsole(
                lines = logcatLines,
                packageName = activeProject?.packageName.orEmpty(),
                adbConnected = wirelessAdb.isConnected,
                projectFiles = projectFiles,
                onOpenSource = onOpenSource,
                onRefresh = onRefreshLogcat,
                onClear = onClearLogcat,
                modifier = Modifier.weight(1f)
            )
        } else {
            BuildLogConsole(
                jobEvents = jobEvents,
                projectRootId = activeProject?.takeIf { it.id == activeJob?.projectId }?.relativeRootId,
                projectFiles = projectFiles,
                onOpenSource = onOpenSource,
                showFilter = showLogFilter,
                onToggleFilter = { showLogFilter = !showLogFilter },
                modifier = Modifier.weight(1f)
            )
        }

        // Verified Build Artifacts (BLD-06 / BLD-07)
        if (!showLogFilter && artifacts.isNotEmpty()) {
            val recent = remember(artifacts) { artifacts.sortedByDescending { it.createdAtEpochMs } }
            var selectedId by remember(recent.first().id) { mutableStateOf(recent.first().id) }
            val latest = recent.firstOrNull { it.id == selectedId } ?: recent.first()
            var artifactsMenuOpen by remember { mutableStateOf(false) }
            ForgeCard(
                accentBorder = forge.emeraldVerified.copy(alpha = 0.5f),
                contentPadding = PaddingValues(12.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = latest.fileName,
                            style = MaterialTheme.typography.titleSmall,
                            color = forge.emeraldVerified
                        )
                        Text(
                            text = "${latest.sizeBytes / 1024} KiB · ${latest.variant} · ${artifactLabel(latest)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = forge.mutedText
                        )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (latest.isDirectlyInstallable && latest.signatureVerified) {
                            if (wirelessAdb.isConnected) {
                                Button(
                                    onClick = { onRunArtifactViaAdb(latest) },
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = forge.emeraldVerified,
                                        contentColor = Color(0xFF021D14)
                                    )
                                ) {
                                    Icon(NarutamaIcons.PlayRun, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("1-Tap Run (ADB)")
                                }
                            }
                            Button(
                                onClick = { onInstallArtifactApk(latest) },
                                shape = RoundedCornerShape(8.dp),
                                colors = if (wirelessAdb.isConnected) {
                                    ButtonDefaults.filledTonalButtonColors()
                                } else {
                                    ButtonDefaults.buttonColors(
                                        containerColor = forge.emeraldVerified,
                                        contentColor = Color(0xFF021D14)
                                    )
                                }
                            ) {
                                Icon(NarutamaIcons.InstallApk, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Install APK")
                            }
                            if (onPreviewApk != null) {
                                OutlinedButton(onClick = { onPreviewApk(latest) }) {
                                    Text("Preview in Emulator")
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { onExportArtifactSaf(latest) },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(NarutamaIcons.ExportSaf, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Export")
                        }
                        if (recent.size > 1) Box {
                            OutlinedButton(onClick = { artifactsMenuOpen = true }) { Text("Artifacts") }
                            DropdownMenu(expanded = artifactsMenuOpen, onDismissRequest = { artifactsMenuOpen = false }) {
                                recent.forEach { artifact ->
                                    DropdownMenuItem(
                                        text = {
                                            Text("${artifact.fileName} · ${artifactLabel(artifact)}")
                                        },
                                        onClick = {
                                            selectedId = artifact.id
                                            artifactsMenuOpen = false
                                        }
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

@Composable
private fun BuildPhasePipelineBar(
    progress: BuildPhaseProgress,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = forge.panelBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, forge.hairlineBorder)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BuildPhaseStage.entries.forEachIndexed { idx, stage ->
                    val isDone = stage in progress.completedStages
                    val isActive = progress.activeStage == stage
                    val bg = when {
                        isActive -> forge.cyanBg
                        isDone -> forge.emeraldBg
                        else -> Color.Transparent
                    }
                    val fg = when {
                        isActive -> forge.cyanFocus
                        isDone -> forge.emeraldVerified
                        else -> forge.mutedText
                    }
                    val border = when {
                        isActive -> forge.cyanFocus
                        isDone -> forge.emeraldVerified.copy(alpha = 0.5f)
                        else -> forge.hairlineBorder
                    }
                    val stageDurMs = progress.stageDurationsMs[stage]
                    val stageLabel = if (stageDurMs != null && stageDurMs >= 100L) {
                        "${stage.label} %.1fs".format(stageDurMs / 1000.0)
                    } else stage.label
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = bg,
                        border = BorderStroke(1.dp, border)
                    ) {
                        Text(
                            text = stageLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            color = fg,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    if (idx < BuildPhaseStage.entries.lastIndex) {
                        Text("→", style = MaterialTheme.typography.labelSmall, color = forge.mutedText)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val elapsedSec = progress.totalElapsedMs / 1000.0
                val deltaText = progress.previousTotalDurationMs?.let { prev ->
                    val diffSec = (progress.totalElapsedMs - prev) / 1000.0
                    when {
                        diffSec <= -0.2 -> " (%.1fs faster)".format(-diffSec)
                        diffSec >= 0.2 -> " (+%.1fs slower)".format(diffSec)
                        else -> " (same speed)"
                    }
                }.orEmpty()
                Text(
                    text = "Elapsed %.1fs%s".format(elapsedSec, deltaText),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                    color = forge.mutedText
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (progress.cacheHitCount > 0) {
                        StatusPill(
                            label = "Cache ${progress.cacheHitCount}",
                            fgColor = forge.emeraldVerified,
                            bgColor = forge.emeraldBg
                        )
                    }
                    if (progress.isOfflineRun) {
                        StatusPill(
                            label = "Offline",
                            fgColor = forge.cyanFocus,
                            bgColor = forge.cyanBg
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LogcatConsole(
    lines: List<String>,
    packageName: String,
    modifier: Modifier = Modifier,
    adbConnected: Boolean = false,
    projectFiles: Set<String> = emptySet(),
    onOpenSource: (BuildLogLocation) -> Unit = {},
    onRefresh: () -> Unit,
    onClear: () -> Unit
) {
    val forge = LocalForgeColors.current
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var tagFilter by rememberSaveable { mutableStateOf("") }
    val filtered = remember(lines, errorsOnly, tagFilter) {
        lines.filter { line ->
            val passErr = !errorsOnly || line.contains(" E/") || line.contains(" E ") || line.contains("FATAL") || line.contains("Exception")
            val passTag = tagFilter.isBlank() || line.contains(tagFilter.trim(), ignoreCase = true)
            passErr && passTag
        }
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = buildString {
                    append(if (packageName.isNotBlank()) "Logcat · $packageName" else "Logcat")
                    if (adbConnected) append(" (ADB PID)")
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = errorsOnly,
                onClick = { errorsOnly = !errorsOnly },
                label = { Text("Errors", style = MaterialTheme.typography.labelSmall) }
            )
            OutlinedButton(onClick = onRefresh, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("Refresh")
            }
            OutlinedButton(onClick = onClear, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("Clear")
            }
        }
        OutlinedTextField(
            value = tagFilter,
            onValueChange = { tagFilter = it },
            label = { Text("Filter logcat by tag or message") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = forge.codeGutterBg,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (adbConnected) "No target PID logcat entries yet. Launch the app or tap Refresh."
                        else "No logcat entries yet. Pair Wireless ADB for target-app Logcat, or tap Refresh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered.size) { idx ->
                        val line = filtered[idx]
                        val stackLocation = remember(line, projectFiles) {
                            BuildLogLocations.resolveStackTrace(line, projectFiles)
                        }
                        val color = when {
                            line.contains(" E/") || line.contains(" E ") || line.contains("FATAL") -> forge.coralError
                            line.contains(" W/") || line.contains(" W ") -> forge.amberWarning
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val rowMod = if (stackLocation != null) {
                            Modifier.fillMaxWidth().clickable { onOpenSource(stackLocation) }.padding(vertical = 2.dp)
                        } else Modifier
                        Column(rowMod) {
                            Text(line, color = color, fontFamily = NarutamaMonoFont, fontSize = 11.sp, lineHeight = 15.sp)
                            if (stackLocation != null) {
                                Text(
                                    text = "→ Open ${stackLocation.relativePath.substringAfterLast('/')}:${stackLocation.line}",
                                    color = forge.cyanFocus,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildLogConsole(
    jobEvents: List<JobEvent>,
    projectRootId: String?,
    projectFiles: Set<String>,
    onOpenSource: (BuildLogLocation) -> Unit,
    showFilter: Boolean,
    onToggleFilter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    var filter by rememberSaveable { mutableStateOf("") }
    var followOutput by rememberSaveable { mutableStateOf(true) }
    var focusFilter by remember { mutableStateOf(false) }
    val visibleEvents = remember(jobEvents, filter) {
        if (filter.isBlank()) jobEvents
        else jobEvents.filter { it.message.contains(filter.trim(), ignoreCase = true) }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(visibleEvents.lastOrNull(), followOutput) {
        if (followOutput && visibleEvents.isNotEmpty()) {
            snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { height ->
                if (height > 0) listState.scrollToItem(visibleEvents.lastIndex)
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Build output", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            FilterChip(
                selected = followOutput,
                onClick = { followOutput = !followOutput },
                label = { Text("Follow output") }
            )
            IconButton(onClick = {
                if (showFilter) filter = ""
                focusFilter = !showFilter
                onToggleFilter()
            }) {
                val icon = if (showFilter) Icons.Default.Close else Icons.Default.Search
                Icon(icon, contentDescription = if (showFilter) "Clear log filter" else "Filter build output")
            }
        }
        if (showFilter) {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(focusFilter) {
                if (focusFilter) {
                    focusRequester.requestFocus()
                    focusFilter = false
                }
            }
            OutlinedTextField(
                value = filter,
                onValueChange = {
                    filter = it
                    followOutput = false
                    listState.requestScrollToItem(0)
                },
                label = { Text("Filter build output") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
            )
            Spacer(Modifier.height(4.dp))
        }
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = forge.codeGutterBg,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            if (visibleEvents.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                    val message = if (jobEvents.isEmpty()) "Build output will appear here."
                    else "No lines match this filter."
                    Text(message, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(visibleEvents, key = { "${it.jobId}:${it.seq}" }) { event ->
                        val location = remember(event.message, projectRootId, projectFiles) {
                            projectRootId?.let { BuildLogLocations.resolve(event.message, it, projectFiles) }
                        }
                        val color = when {
                            event.stream == "stderr" || event.message.contains("FAILED") -> forge.coralError
                            event.message.contains("BUILD SUCCESSFUL") -> forge.emeraldVerified
                            event.stream == "system" -> forge.cyanFocus
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val sourceLabel = location?.let { "Open ${it.relativePath.substringAfterLast('/')}:${it.line}" }
                        val rowModifier = if (location != null) {
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(onClickLabel = sourceLabel) { onOpenSource(location) }
                                .padding(vertical = 8.dp)
                        } else Modifier
                        Column(rowModifier) {
                            Text(event.message, color = color, fontFamily = NarutamaMonoFont, fontSize = 11.sp, lineHeight = 16.sp)
                            if (sourceLabel != null) {
                                Text(sourceLabel, color = forge.cyanFocus, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

package id.narutama.devkit.feature.build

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
    projectFiles: Set<String>,
    onOpenSource: (BuildLogLocation) -> Unit,
    modifier: Modifier = Modifier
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
    val isRunning = activeJob != null && !activeJob.status.isTerminal
    var pendingAiPreviewDiagnostic by remember(activeProject?.id, activeJob?.id, diagnosticTerminal?.id) {
        mutableStateOf<DiagnosticPreview?>(null)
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
                val target = diagnosticTerminal?.takeIf { it.projectId == job?.projectId }
                FilledTonalButton(
                    enabled = aiFixIterationsUsed < maxAiFixIterations,
                    onClick = {
                        if (target != null && job != null) {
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
                            Button(
                                onClick = { onInstallArtifactApk(latest) },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = forge.emeraldVerified,
                                    contentColor = Color(0xFF021D14)
                                )
                            ) {
                                Icon(NarutamaIcons.InstallApk, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Install APK")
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
private fun LogcatConsole(
    lines: List<String>,
    packageName: String,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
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
                text = if (packageName.isNotBlank()) "Logcat · $packageName" else "Logcat",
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
                        "No logcat entries yet. Run your app and tap Refresh.",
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
                        val color = when {
                            line.contains(" E/") || line.contains(" E ") || line.contains("FATAL") -> forge.coralError
                            line.contains(" W/") || line.contains(" W ") -> forge.amberWarning
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        Text(line, color = color, fontFamily = NarutamaMonoFont, fontSize = 11.sp, lineHeight = 15.sp)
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

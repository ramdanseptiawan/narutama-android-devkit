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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.common.BuildLogLocations
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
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
import id.narutama.devkit.core.model.TrustState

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
    maxHeapMiB: Int,
    workers: Int,
    aiFixIterationsUsed: Int,
    maxAiFixIterations: Int = 2,
    onRunTask: (BuildTask, Boolean) -> Unit,
    onSelectRunTarget: (RunTarget) -> Unit,
    onCancelJob: (JobId) -> Unit,
    onRemoveQueuedBuild: (String) -> Unit,
    onSendRedactedDiagnosticToAi: (String) -> Unit,
    onInstallArtifactApk: (Artifact) -> Unit,
    onExportArtifactSaf: (Artifact) -> Unit,
    projectFiles: Set<String>,
    onOpenSource: (BuildLogLocation) -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    var selectedTask by remember { mutableStateOf(BuildTask.ASSEMBLE_DEBUG) }
    var offlineMode by remember { mutableStateOf(false) }
    var generateMenuOpen by remember { mutableStateOf(false) }
    var queueMenuOpen by remember { mutableStateOf(false) }
    var targetsMenuOpen by remember(activeProject?.id) { mutableStateOf(false) }
    var showLogFilter by rememberSaveable { mutableStateOf(false) }
    val isRunning = activeJob != null && !activeJob.status.isTerminal
    var pendingAiPreviewDiagnostic by remember { mutableStateOf<BuildDiagnostic?>(null) }

    // AI-10 Consent & Redacted Preview Modal (capped at max 2 iterations!)
    pendingAiPreviewDiagnostic?.let { diag ->
        val redactedPayload = remember(diag) {
            SecretRedactor.redact(
                "Fix ${diag.category.name} in ${activeProject?.displayName ?: "project"}: ${diag.summary} | Excerpt: ${diag.matchedExcerpt}"
            )
        }
        AlertDialog(
            onDismissRequest = { pendingAiPreviewDiagnostic = null },
            title = { Text("Send Redacted Build Diagnostic to AI PTY (AI-10)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Preview sanitized diagnostic before sending to your active AI CLI session " +
                            "(Auto-fix safety cap: ${aiFixIterationsUsed + 1}/$maxAiFixIterations):"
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
                        onSendRedactedDiagnosticToAi(redactedPayload)
                        pendingAiPreviewDiagnostic = null
                    }
                ) {
                    Text("Approve & Send to PTY")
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
        if (!showLogFilter) ForgeCard(contentPadding = PaddingValues(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Build · ${buildProjectName ?: activeProject?.displayName ?: "No project"}",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "-Xmx${maxHeapMiB}m • --max-workers=$workers • --no-daemon • ARM64 AAPT2 Override",
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.mutedText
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

            Spacer(Modifier.height(10.dp))
            if (buildModel != null) {
                val targets = remember(buildModel) {
                    buildModel.modules.flatMap { module ->
                        module.variants.filter { it.debuggable }.map { RunTarget(module.path, it.name) }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = activeProject?.trustState == TrustState.TRUSTED_EXECUTION &&
                            (!isRunning || activeJob.task != BuildTask.SYNC_PROJECT),
                        onClick = { onRunTask(BuildTask.SYNC_PROJECT, offlineMode) }
                    ) { Text("Sync Gradle") }
                    if (!buildModel.stale && targets.isNotEmpty()) {
                        Box {
                            OutlinedButton(onClick = { targetsMenuOpen = true }) {
                                Text(runTarget?.let { "${it.module} · ${it.variant}" } ?: "Select Run target")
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
                    }
                }
                val toolchain = listOfNotNull(
                    buildModel.gradleVersion?.let { "Gradle $it" },
                    buildModel.requiredJdk?.let { "JDK $it required" },
                    buildModel.modules.firstOrNull { it.path == runTarget?.module }?.compileSdk?.let { "SDK $it" }
                )
                if (toolchain.isNotEmpty()) Text(toolchain.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                buildModel.issues.take(2).forEach { issue ->
                    Text(issue, style = MaterialTheme.typography.bodySmall, color = forge.amberWarning)
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(BuildTask.ASSEMBLE_DEBUG, BuildTask.CLEAN, BuildTask.TEST_DEBUG_UNIT_TEST).forEach { task ->
                    FilterChip(
                        selected = selectedTask == task,
                        onClick = { selectedTask = task },
                        label = { Text(task.gradleTask, style = MaterialTheme.typography.labelMedium) }
                    )
                }
                Box {
                    OutlinedButton(
                        enabled = activeProject != null,
                        onClick = { generateMenuOpen = true }
                    ) { Text("Generate") }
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
                        OutlinedButton(onClick = { queueMenuOpen = true }) {
                            Text("Queue (${queuedBuilds.size})")
                        }
                        DropdownMenu(expanded = queueMenuOpen, onDismissRequest = { queueMenuOpen = false }) {
                            queuedBuilds.forEach { build ->
                                DropdownMenuItem(
                                    text = { Text("${build.title} · ${build.projectName}") },
                                    trailingIcon = { Icon(Icons.Default.Cancel, contentDescription = "Remove from queue") },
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
                    OutlinedButton(enabled = activeProject != null, onClick = { onRunTask(selectedTask, offlineMode) }) {
                        Text("Queue ${selectedTask.gradleTask}")
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = offlineMode, onCheckedChange = { offlineMode = it })
                    Spacer(Modifier.width(8.dp))
                    Text("--offline", style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont))
                }

                if (isRunning) {
                    Button(
                        enabled = activeJob.status != JobStatus.CANCELLING,
                        colors = ButtonDefaults.buttonColors(containerColor = forge.coralError),
                        onClick = { onCancelJob(activeJob.id) }
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (activeJob.status == JobStatus.CANCELLING) "Stopping Gradle…" else "Cancel Build")
                    }
                } else {
                    Button(
                        enabled = activeProject != null,
                        onClick = { onRunTask(selectedTask, offlineMode) }
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Run ${selectedTask.gradleTask}")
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
                FilledTonalButton(
                    enabled = aiFixIterationsUsed < maxAiFixIterations,
                    onClick = { pendingAiPreviewDiagnostic = diag }
                ) {
                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (aiFixIterationsUsed < maxAiFixIterations)
                            "Send Redacted Error to AI Agent (${maxAiFixIterations - aiFixIterationsUsed} left)"
                        else "Auto-Fix Cap Reached (Review Manually)"
                    )
                }
            }
        }

        BuildLogConsole(
            jobEvents = jobEvents,
            projectRootId = activeProject?.takeIf { it.id == activeJob?.projectId }?.relativeRootId,
            projectFiles = projectFiles,
            onOpenSource = onOpenSource,
            showFilter = showLogFilter,
            onToggleFilter = { showLogFilter = !showLogFilter },
            modifier = Modifier.weight(1f)
        )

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
                            text = "${latest.sizeBytes / 1024} KiB · ${latest.variant} · ${if (latest.signatureVerified) "Signature verified" else "Unsigned or unverified"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = forge.mutedText
                        )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (latest.isDirectlyInstallable && latest.signatureVerified) {
                            Button(onClick = { onInstallArtifactApk(latest) }) {
                                Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Install APK")
                            }
                        }
                        OutlinedButton(onClick = { onExportArtifactSaf(latest) }) {
                            Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export")
                        }
                        if (recent.size > 1) Box {
                            OutlinedButton(onClick = { artifactsMenuOpen = true }) { Text("Artifacts") }
                            DropdownMenu(expanded = artifactsMenuOpen, onDismissRequest = { artifactsMenuOpen = false }) {
                                recent.forEach { artifact ->
                                    DropdownMenuItem(
                                        text = {
                                            val signing = if (artifact.signatureVerified) "Signed" else "Unsigned or unverified"
                                            Text("${artifact.fileName} · $signing")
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

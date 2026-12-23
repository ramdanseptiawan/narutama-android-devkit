package id.narutama.devkit.feature.projects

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.copyPlainText
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.StatusPill
import id.narutama.devkit.core.designsystem.TelemetryStatusBar
import id.narutama.devkit.core.designsystem.TrustBadge
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.security.GitBrowserAuth
import id.narutama.devkit.core.security.GitDeviceAuthorization
import id.narutama.devkit.core.security.GitOAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ProjectsScreen(
    projects: List<Project>,
    modifier: Modifier = Modifier,
    recentArtifacts: List<Artifact> = emptyList(),
    errorBanner: String?,
    cloneInProgress: Boolean,
    cloneError: String?,
    gitLabCloneSignInPending: Boolean = false,
    telemetry: DeviceTelemetry? = null,
    runtimeMode: RuntimeMode = RuntimeMode.STANDALONE_RND,
    lowResourceMode: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onCreateTemplate: (displayName: String, packageName: String, template: ProjectTemplate) -> Unit,
    onCloneHttps: (displayName: String, httpsUrl: String, branch: String?, accessToken: String?, shallow: Boolean) -> Unit,
    gitBrowserAuth: GitBrowserAuth? = null,
    sshPublicKey: String? = null,
    onEnsureSshKey: () -> Unit = {},
    onResetCloneError: () -> Unit,
    onExportSanitizedZipClick: (Project) -> Unit,
    onChooseProjectFolder: (Project) -> Unit,
    onImportProjectFolder: () -> Unit,
    onImportProjectZip: () -> Unit = {},
    onOpenWorkspace: (Project) -> Unit,
    onQuickBuildProject: (Project) -> Unit = {},
    onInstallRecentArtifact: (Artifact) -> Unit = {},
    onRenameProject: (Project, String) -> Unit = { _, _ -> },
    onToggleTrust: (Project, TrustState) -> Unit,
    onDeleteProject: (Project, Boolean) -> Unit,
    onOpenEnvironmentClick: () -> Unit = {},
    onEnableLowResourceMode: () -> Unit = {}
) {
    val forge = LocalForgeColors.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var showCloneDialog by rememberSaveable { mutableStateOf(false) }
    var trustReviewTarget by remember { mutableStateOf<Project?>(null) }
    var renameTarget by remember { mutableStateOf<Project?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Project?>(null) }

    if (showCreateDialog) {
        CreateTemplateDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, pkg, tpl ->
                onCreateTemplate(name, pkg, tpl)
                showCreateDialog = false
            }
        )
    }

    if (showCloneDialog) {
        CloneHttpsDialog(
            inProgress = cloneInProgress,
            error = cloneError,
            gitLabSignInPending = gitLabCloneSignInPending,
            gitBrowserAuth = gitBrowserAuth,
            sshPublicKey = sshPublicKey,
            onEnsureSshKey = onEnsureSshKey,
            onDismiss = {
                showCloneDialog = false
                onResetCloneError()
            },
            onConfirm = onCloneHttps
        )
    }

    // Per-Project Trust Prompt before Gradle execution or AI CLI access (SEC-01)
    trustReviewTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { trustReviewTarget = null },
            title = { Text("Repository Execution Trust Review") },
            text = {
                Text(
                    "Gradle builds execute arbitrary code defined in build.gradle.kts, plugins, and wrapper JARs. " +
                        "Builds, Git, terminals and AI tools share Narutama’s Android identity. Code can read or change other projects and files accessible to the app.\n\n" +
                        "Workspace: ${target.displayName}\n" +
                        "Origin: ${target.remoteUrl ?: "Local Template / Imported Archive"}\n\n" +
                        "Keep Read-Only to inspect source safely, or grant Trusted Execution to enable builds and AI PTY."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onToggleTrust(target, TrustState.TRUSTED_EXECUTION)
                        trustReviewTarget = null
                    }
                ) {
                    Text("Trust & Enable Execution")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        onToggleTrust(target, TrustState.UNTRUSTED_READ_ONLY)
                        trustReviewTarget = null
                    }
                ) {
                    Text("Keep Read-Only")
                }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Project") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank(),
                    onClick = {
                        onRenameProject(target, renameInput.trim())
                        renameTarget = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                OutlinedButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Remove Workspace '${target.displayName}'?") },
            text = {
                Text("Choose whether to remove IDE list metadata only or permanently delete canonical files from runtime storage.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = forge.coralError),
                    onClick = {
                        onDeleteProject(target, true)
                        deleteTarget = null
                    }
                ) {
                    Text("Delete Canonical Files")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        onDeleteProject(target, false)
                        deleteTarget = null
                    }
                ) {
                    Text("Unlist Metadata Only")
                }
            }
        )
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 320.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Projects", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = if (projects.isEmpty()) "Build, edit, inspect Git diffs, and run AI CLIs on Android."
                            else "${projects.size} local ARM64 workspace${if (projects.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = { showCreateDialog = true },
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Icon(NarutamaIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New App", maxLines = 1)
                    }
                }

                telemetry?.let { tel ->
                    TelemetryStatusBar(
                        telemetry = tel,
                        runtimeMode = runtimeMode,
                        onEnvironmentClick = onOpenEnvironmentClick
                    )
                    val needsWarning = !tel.isArm64Supported || tel.isLowMemoryWarning || tel.isLowStorageWarning ||
                        !tel.thermalStatusLabel.equals("Nominal", ignoreCase = true)
                    if (needsWarning) {
                        Surface(
                            color = forge.amberBg,
                            border = BorderStroke(1.dp, forge.amberWarning.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    NarutamaIcons.AlertTriangle,
                                    contentDescription = null,
                                    tint = forge.amberWarning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Device Resource Notice", style = MaterialTheme.typography.titleSmall, color = forge.amberWarning)
                                    val reasons = buildList {
                                        if (!tel.isArm64Supported) add("Unsupported ABI (${tel.hostAbi}): ARM64 required")
                                        if (tel.isLowMemoryWarning) add("Low RAM (${tel.availableRamMiB} MiB)")
                                        if (tel.isLowStorageWarning) add("Low storage (${tel.freeStorageMiB / 1024} GiB)")
                                        if (!tel.thermalStatusLabel.equals("Nominal", ignoreCase = true)) add("Thermal: ${tel.thermalStatusLabel}")
                                    }.joinToString(" · ")
                                    Text(reasons, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (!lowResourceMode && (tel.isLowMemoryWarning || !tel.thermalStatusLabel.equals("Nominal", ignoreCase = true))) {
                                    FilledTonalButton(
                                        onClick = onEnableLowResourceMode,
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Low-RAM", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }

                // Compact 3-button secondary import strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { showCloneDialog = true },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(NarutamaIcons.CloneRepo, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Clone", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportProjectFolder,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(NarutamaIcons.Folder, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportProjectZip,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(NarutamaIcons.ImportZip, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("ZIP", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                // Consolidated Studio Hub: Recent Verified Artifacts strip (UX-02)
                if (recentArtifacts.isNotEmpty()) {
                    val latest = recentArtifacts.first()
                    Surface(
                        color = forge.emeraldBg,
                        border = BorderStroke(1.dp, forge.emeraldVerified.copy(alpha = 0.4f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Latest Verified Artifact",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = forge.emeraldVerified
                                )
                                Text(
                                    text = "${latest.fileName} · ${String.format(java.util.Locale.getDefault(), "%.1f", latest.sizeBytes / (1024.0 * 1024.0))} MiB",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (latest.type.equals("APK", ignoreCase = true)) {
                                FilledTonalButton(
                                    onClick = { onInstallRecentArtifact(latest) },
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text("Install APK", maxLines = 1)
                                }
                            }
                        }
                    }
                }

                if (!errorBanner.isNullOrBlank()) {
                    ForgeCard(accentBorder = forge.coralError) {
                        Text(errorBanner, color = forge.coralError, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (projects.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                ForgeCard(accentBorder = forge.cyanFocus.copy(alpha = 0.45f)) {
                    StatusPill(
                        label = "READY TO BUILD ON ARM64",
                        fgColor = forge.cyanFocus,
                        bgColor = forge.cyanBg,
                        showDot = false
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Start your first Android workspace", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Create a ready-to-build Kotlin/Compose or Java/XML app preconfigured for JDK 17, Gradle 9.1, AGP 9.0.1, and SDK 36, or clone an HTTPS Git repository.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showCreateDialog = true },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Create Compose App", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = { showCloneDialog = true },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Clone Repo", maxLines = 1)
                        }
                    }
                }
            }
        }

        items(projects, key = { it.id }) { proj ->
            val isTrusted = proj.trustState == TrustState.TRUSTED_EXECUTION
            var menuExpanded by remember(proj.id) { mutableStateOf(false) }

            ForgeCard(
                accentBorder = if (!isTrusted) forge.amberWarning.copy(alpha = 0.45f) else null,
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = proj.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subtitle = proj.remoteUrl?.removePrefix("https://")?.removePrefix("http://")
                            ?: proj.packageName
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                color = if (proj.remoteUrl != null) forge.cyanFocus else forge.mutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    TrustBadge(
                        trustState = proj.trustState,
                        modifier = Modifier.clickable { trustReviewTarget = proj }
                    )
                }

                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        label = proj.gitBranch,
                        fgColor = forge.violetGit,
                        bgColor = forge.violetBg,
                        showDot = false
                    )
                    StatusPill(
                        label = proj.templateId,
                        fgColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        bgColor = MaterialTheme.colorScheme.surfaceVariant,
                        showDot = false
                    )
                    StatusPill(
                        label = proj.profileId,
                        fgColor = forge.mutedText,
                        bgColor = forge.panelBg,
                        showDot = false
                    )
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isTrusted) {
                        Button(
                            onClick = { onOpenWorkspace(proj) },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(NarutamaIcons.IdeCode, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open IDE", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = { onQuickBuildProject(proj) },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = forge.emeraldBg,
                                contentColor = forge.emeraldVerified
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Icon(NarutamaIcons.PlayRun, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Build", maxLines = 1)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onOpenWorkspace(proj) },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(NarutamaIcons.IdeCode, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Inspect Code", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = { trustReviewTarget = proj },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = forge.amberBg,
                                contentColor = forge.amberWarning
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Icon(NarutamaIcons.ShieldTrust, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Trust", maxLines = 1)
                        }
                    }

                    Box {
                        Surface(
                            onClick = { menuExpanded = true },
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, forge.hairlineBorder),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    NarutamaIcons.MoreHorizontal,
                                    contentDescription = "More workspace actions",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Rename Project") },
                                leadingIcon = { Icon(NarutamaIcons.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    menuExpanded = false
                                    renameInput = proj.displayName
                                    renameTarget = proj
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Link Output Folder") },
                                leadingIcon = { Icon(NarutamaIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    menuExpanded = false
                                    onChooseProjectFolder(proj)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Export Sanitized ZIP") },
                                leadingIcon = { Icon(NarutamaIcons.ExportSaf, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    menuExpanded = false
                                    onExportSanitizedZipClick(proj)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Execution Trust Review") },
                                leadingIcon = {
                                    Icon(
                                        NarutamaIcons.ShieldTrust,
                                        contentDescription = null,
                                        tint = forge.amberWarning,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    trustReviewTarget = proj
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Remove Workspace", color = forge.coralError) },
                                leadingIcon = {
                                    Icon(
                                        NarutamaIcons.Trash,
                                        contentDescription = null,
                                        tint = forge.coralError,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    deleteTarget = proj
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateTemplateDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, ProjectTemplate) -> Unit
) {
    var displayName by remember { mutableStateOf("My Compose App") }
    var customPackageName by remember { mutableStateOf<String?>(null) }
    val projectSegment = displayName.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
    val autoPackage = "id.narutama.app_${projectSegment.ifEmpty { "project" }}"
    val packageName = customPackageName ?: autoPackage
    var selectedTemplate by remember { mutableStateOf(ProjectTemplate.KOTLIN_COMPOSE) }

    val pkgValidation = remember(packageName) { SafePathValidator.validatePackageName(packageName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create New Project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Application Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = packageName,
                    onValueChange = { customPackageName = it },
                    label = { Text("Android Package Name") },
                    isError = pkgValidation.isFailure,
                    supportingText = {
                        Text(
                            pkgValidation.exceptionOrNull()?.message
                                ?: "Configured for AGP 9.0.1 · Gradle 9.1 · SDK 36 ARM64."
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProjectTemplate.entries.forEach { tpl ->
                        FilterChip(
                            selected = selectedTemplate == tpl,
                            onClick = { selectedTemplate = tpl },
                            label = { Text(tpl.language) }
                        )
                    }
                }
                Text(
                    text = selectedTemplate.subtitle,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            Button(
                enabled = displayName.isNotBlank() && pkgValidation.isSuccess,
                onClick = { onConfirm(displayName, packageName, selectedTemplate) }
            ) {
                Text("Create Workspace")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun CloneHttpsDialog(
    inProgress: Boolean,
    error: String?,
    gitLabSignInPending: Boolean,
    gitBrowserAuth: GitBrowserAuth?,
    sshPublicKey: String? = null,
    onEnsureSshKey: () -> Unit = {},
    onDismiss: () -> Unit,
    onConfirm: (String, String, String?, String?, Boolean) -> Unit
) {
    var displayName by rememberSaveable { mutableStateOf("") }
    var repoUrl by rememberSaveable { mutableStateOf("") }
    var branch by rememberSaveable { mutableStateOf("") }
    var shallowClone by rememberSaveable { mutableStateOf(true) }
    val trimmedUrl = repoUrl.trim()
    val isSshUrl = trimmedUrl.startsWith("git@") || trimmedUrl.startsWith("ssh://")
    val urlValidation = remember(trimmedUrl) {
        SafePathValidator.validateGitCloneUrl(trimmedUrl)
    }
    val trimmedBranch = branch.trim()
    val branchValidation = remember(trimmedBranch) {
        if (trimmedBranch.isEmpty()) Result.success("")
        else SafePathValidator.validateGitBranchName(trimmedBranch)
    }
    val host = if (isSshUrl) {
        trimmedUrl.removePrefix("git@").removePrefix("ssh://").substringBefore(':').substringBefore('/').lowercase()
    } else {
        urlValidation.getOrNull()?.substringAfter("://")?.substringBefore('/')?.lowercase()
    }
    var accessToken by remember(host) { mutableStateOf("") }
    val oauthProvider = GitOAuthProvider.forHost(host)
    var signingIn by remember(host, isSshUrl) { mutableStateOf(false) }
    val provider = when (host) {
        "gitlab.com" -> "GitLab"
        "github.com" -> "GitHub"
        else -> null
    }
    val loginUrl = when (host) {
        "gitlab.com" -> "https://gitlab.com/-/user_settings/personal_access_tokens?name=Narutama&scopes=read_repository,write_repository"
        "github.com" -> "https://github.com/settings/personal-access-tokens/new"
        else -> null
    }
    val uriHandler = LocalUriHandler.current
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current.nativeClipboard

    AlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        title = { Text("Clone Git Repository (HTTPS / SSH)") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (gitLabSignInPending) {
                    Text("Approve access in the GitLab browser tab. Clone will continue when Narutama opens again.")
                    return@Column
                }
                OutlinedTextField(
                    value = repoUrl,
                    onValueChange = { repoUrl = it },
                    label = { Text("HTTPS or SSH Repository URL") },
                    placeholder = { Text("https://github.com/org/repo.git or git@github.com:org/repo.git") },
                    isError = repoUrl.isNotBlank() && urlValidation.isFailure,
                    supportingText = {
                        Text(
                            urlValidation.exceptionOrNull()?.message?.takeIf { repoUrl.isNotBlank() }
                                ?: "Opens as a read-only workspace. PATs are encrypted in Android Keystore."
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isSshUrl && trimmedUrl.startsWith("https://")) {
                    if (oauthProvider == GitOAuthProvider.GITHUB && gitBrowserAuth != null) {
                        BrowserSignIn(
                            provider = oauthProvider,
                            auth = gitBrowserAuth,
                            enabled = !inProgress,
                            signingIn = signingIn,
                            onSigningInChange = { signingIn = it },
                            onAuthorized = { accessToken = "" }
                        )
                    } else if (oauthProvider == GitOAuthProvider.GITLAB && gitBrowserAuth != null) {
                        Text(
                            if (gitBrowserAuth.isConfigured(oauthProvider)) "Clone opens GitLab in your browser if sign-in is needed."
                            else "GitLab browser sign-in requires an OAuth client ID in this build.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (provider != null && loginUrl != null) {
                        OutlinedButton(onClick = { uriHandler.openUri(loginUrl) }) {
                            Text("Create $provider PAT")
                        }
                    }
                    OutlinedTextField(
                        value = accessToken,
                        onValueChange = { accessToken = it },
                        label = { Text("Personal Access Token (optional)") },
                        supportingText = { Text("Saved in Android Keystore for pull and push.") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = { Text("Branch (optional)") },
                    isError = trimmedBranch.isNotEmpty() && branchValidation.isFailure,
                    supportingText = branchValidation.exceptionOrNull()?.message?.takeIf { trimmedBranch.isNotEmpty() }?.let { msg ->
                        { Text(msg) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = shallowClone,
                        onClick = { shallowClone = true },
                        label = { Text("Shallow (--depth 1)") }
                    )
                    FilterChip(
                        selected = !shallowClone,
                        onClick = { shallowClone = false },
                        label = { Text("Full History") }
                    )
                }
                if (isSshUrl) {
                    if (sshPublicKey.isNullOrBlank()) {
                        OutlinedButton(onClick = onEnsureSshKey, modifier = Modifier.fillMaxWidth()) {
                            Text("Generate Ed25519 SSH Key")
                        }
                    } else {
                        Text(
                            text = sshPublicKey,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        OutlinedButton(
                            onClick = { clipboard.copyPlainText(sshPublicKey) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Copy Ed25519 Public Key") }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = urlValidation.isSuccess && branchValidation.isSuccess &&
                    !inProgress && !signingIn && !gitLabSignInPending,
                onClick = {
                    onConfirm(
                        displayName,
                        urlValidation.getOrThrow(),
                        branch.trim().ifEmpty { null },
                        accessToken.trim().takeIf { !isSshUrl && it.isNotEmpty() },
                        shallowClone
                    )
                }
            ) {
                Text(when {
                    gitLabSignInPending -> "Waiting for GitLab…"
                    inProgress -> "Cloning…"
                    else -> "Clone Read-Only"
                })
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, enabled = !inProgress) { Text("Cancel") }
        }
    )
}

@Composable
private fun BrowserSignIn(
    provider: GitOAuthProvider,
    auth: GitBrowserAuth,
    enabled: Boolean,
    signingIn: Boolean,
    onSigningInChange: (Boolean) -> Unit,
    onAuthorized: () -> Unit
) {
    if (!auth.isConfigured(provider)) {
        Text(
            "${provider.label} browser sign-in requires an OAuth client ID in this build.",
            style = MaterialTheme.typography.bodySmall
        )
        return
    }

    var connected by remember(provider) { mutableStateOf(false) }
    var challenge by remember(provider) { mutableStateOf<GitDeviceAuthorization?>(null) }
    var error by remember(provider) { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current.nativeClipboard
    val scope = rememberCoroutineScope()

    LaunchedEffect(provider) {
        connected = withContext(Dispatchers.IO) { auth.hasSession(provider) }
    }
    LaunchedEffect(provider, signingIn) {
        if (!signingIn) return@LaunchedEffect
        challenge = null
        error = null
        try {
            auth.authorizeGitHub { challenge = it }
            connected = true
            onAuthorized()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: IllegalStateException) {
            error = failure.message ?: "${provider.label} sign-in failed."
        } catch (_: Exception) {
            error = "Could not save ${provider.label} sign-in. Try again."
        }
        challenge = null
        onSigningInChange(false)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val device = challenge
        if (signingIn) {
            if (device == null) {
                Text("Requesting a sign-in code…")
            } else {
                Text("Enter this code in your browser: ${device.userCode}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        runCatching { uriHandler.openUri(device.browserUrl) }
                            .onFailure { error = "Could not open the browser." }
                    }) { Text("Open ${provider.label}") }
                    OutlinedButton(onClick = { clipboard.copyPlainText(device.userCode) }) { Text("Copy code") }
                }
            }
            TextButton(onClick = {
                challenge = null
                onSigningInChange(false)
            }) { Text("Cancel sign-in") }
        } else {
            if (connected) Text("Signed in to ${provider.label}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = enabled, onClick = { onSigningInChange(true) }) {
                    Text(if (connected) "Sign in again" else "Sign in to ${provider.label}")
                }
                if (connected) {
                    TextButton(enabled = enabled, onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { auth.disconnect(provider) }
                            connected = false
                        }
                    }) { Text("Disconnect") }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

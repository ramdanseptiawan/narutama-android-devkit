package id.narutama.devkit.feature.projects

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.TelemetryStatusBar
import id.narutama.devkit.core.designsystem.TrustBadge
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.TrustState

@Composable
fun ProjectsScreen(
    projects: List<Project>,
    errorBanner: String?,
    cloneInProgress: Boolean,
    cloneError: String?,
    telemetry: DeviceTelemetry? = null,
    runtimeMode: RuntimeMode = RuntimeMode.STANDALONE_RND,
    lowResourceMode: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onCreateTemplate: (displayName: String, packageName: String, template: ProjectTemplate) -> Unit,
    onCloneHttps: (displayName: String, httpsUrl: String, branch: String?, accessToken: String?) -> Unit,
    onResetCloneError: () -> Unit,
    onExportSanitizedZipClick: (Project) -> Unit,
    onChooseProjectFolder: (Project) -> Unit,
    onImportProjectFolder: () -> Unit,
    onImportProjectZip: () -> Unit = {},
    onOpenWorkspace: (Project) -> Unit,
    onQuickBuildProject: (Project) -> Unit = {},
    onRenameProject: (Project, String) -> Unit = { _, _ -> },
    onToggleTrust: (Project, TrustState) -> Unit,
    onDeleteProject: (Project, Boolean) -> Unit,
    onOpenEnvironmentClick: () -> Unit = {},
    onEnableLowResourceMode: () -> Unit = {},
    modifier: Modifier = Modifier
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
                        "AI CLI agents also run under the shared runtime UID.\n\n" +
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
                Text("Narutama Projects", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Build, edit, inspect Git diffs, and run AI coding CLIs directly on your Android device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = forge.mutedText
                )
                telemetry?.let { tel ->
                    TelemetryStatusBar(
                        telemetry = tel,
                        runtimeMode = runtimeMode,
                        onEnvironmentClick = onOpenEnvironmentClick
                    )
                    val needsWarning = !tel.isArm64Supported || tel.isLowMemoryWarning || tel.isLowStorageWarning ||
                        !tel.thermalStatusLabel.equals("Nominal", ignoreCase = true)
                    if (needsWarning) {
                        ForgeCard(accentBorder = forge.amberWarning) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = forge.amberWarning)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Device Resource Notice", style = MaterialTheme.typography.titleSmall, color = forge.amberWarning)
                                    val reasons = buildList {
                                        if (!tel.isArm64Supported) add("Unsupported ABI (${tel.hostAbi}): ARM64 required")
                                        if (tel.isLowMemoryWarning) add("Low available RAM (${tel.availableRamMiB} MiB)")
                                        if (tel.isLowStorageWarning) add("Low free storage (${tel.freeStorageMiB / 1024} GiB)")
                                        if (!tel.thermalStatusLabel.equals("Nominal", ignoreCase = true)) add("Thermal state: ${tel.thermalStatusLabel}")
                                    }.joinToString(" · ")
                                    Text(reasons, style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
                                }
                                if (!lowResourceMode && (tel.isLowMemoryWarning || !tel.thermalStatusLabel.equals("Nominal", ignoreCase = true))) {
                                    FilledTonalButton(onClick = onEnableLowResourceMode) {
                                        Text("Low-RAM Mode")
                                    }
                                }
                            }
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New Template")
                    }
                    FilledTonalButton(onClick = { showCloneDialog = true }) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clone HTTPS")
                    }
                    OutlinedButton(onClick = onImportProjectFolder) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import Folder")
                    }
                    OutlinedButton(onClick = onImportProjectZip) {
                        Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import ZIP")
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
                    Text("Start Your First Android Workspace", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Create a ready-to-build Kotlin/Compose or Java/XML app, clone an HTTPS Git repository, or import an existing Android project folder or ZIP archive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showCreateDialog = true }) { Text("Create Compose App") }
                        OutlinedButton(onClick = { showCloneDialog = true }) { Text("Clone Repo") }
                    }
                }
            }
        }

        items(projects, key = { it.id }) { proj ->
            ForgeCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(proj.displayName, style = MaterialTheme.typography.titleMedium)
                        if (proj.packageName.isNotBlank()) {
                            Text(
                                proj.packageName,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                color = forge.mutedText
                            )
                        }
                    }
                    TrustBadge(trustState = proj.trustState)
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Template: ${proj.templateId} • Profile: ${proj.profileId} • Branch: ${proj.gitBranch}",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                proj.remoteUrl?.let { url ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Origin: $url",
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.cyanFocus
                    )
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenWorkspace(proj) }) {
                            Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open")
                        }
                        FilledTonalButton(onClick = { onQuickBuildProject(proj) }) {
                            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Build")
                        }
                        OutlinedButton(onClick = { trustReviewTarget = proj }) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Trust")
                        }
                    }
                    Row {
                        IconButton(onClick = {
                            renameInput = proj.displayName
                            renameTarget = proj
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "Rename project")
                        }
                        IconButton(onClick = { onChooseProjectFolder(proj) }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = "Link output folder for ZIP & APKs")
                        }
                        IconButton(onClick = { onExportSanitizedZipClick(proj) }) {
                            Icon(Icons.Default.Archive, contentDescription = "Export sanitized project ZIP")
                        }
                        IconButton(onClick = { deleteTarget = proj }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete project", tint = forge.coralError)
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
    onDismiss: () -> Unit,
    onConfirm: (String, String, String?, String?) -> Unit
) {
    var displayName by rememberSaveable { mutableStateOf("") }
    var httpsUrl by rememberSaveable { mutableStateOf("") }
    var branch by rememberSaveable { mutableStateOf("") }
    val urlValidation = remember(httpsUrl) { SafePathValidator.validateHttpsGitUrl(httpsUrl) }
    val host = urlValidation.getOrNull()?.substringAfter("://")?.substringBefore('/')?.lowercase()
    var accessToken by remember(host) { mutableStateOf("") }
    val provider = when (host) {
        "gitlab.com" -> "GitLab"
        "github.com" -> "GitHub"
        else -> null
    }
    val loginUrl = when (host) {
        "gitlab.com" -> "https://gitlab.com/-/user_settings/personal_access_tokens?name=Narutama&scopes=read_repository"
        "github.com" -> "https://github.com/settings/personal-access-tokens/new"
        else -> null
    }
    val uriHandler = LocalUriHandler.current

    AlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        title = { Text("Clone HTTPS Git Repository") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = httpsUrl,
                    onValueChange = { httpsUrl = it },
                    label = { Text("HTTPS Repository URL") },
                    isError = httpsUrl.isNotBlank() && urlValidation.isFailure,
                    supportingText = {
                        Text(
                            urlValidation.exceptionOrNull()?.message?.takeIf { httpsUrl.isNotBlank() }
                                ?: "Opens as a read-only workspace."
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = { Text("Branch (optional)") },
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
                if (provider != null && loginUrl != null) {
                    OutlinedTextField(
                        value = accessToken,
                        onValueChange = { accessToken = it },
                        label = { Text("$provider access token (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(onClick = {
                        uriHandler.openUri(loginUrl)
                    }) { Text("Sign in to $provider") }
                }
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = urlValidation.isSuccess && !inProgress,
                onClick = {
                    onConfirm(displayName, urlValidation.getOrThrow(), branch.trim().ifEmpty { null },
                        accessToken.trim().takeIf { provider != null && it.isNotEmpty() })
                }
            ) {
                Text(if (inProgress) "Cloning…" else "Clone Read-Only")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, enabled = !inProgress) { Text("Cancel") }
        }
    )
}

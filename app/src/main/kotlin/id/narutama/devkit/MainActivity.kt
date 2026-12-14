package id.narutama.devkit

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Devices
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import id.narutama.devkit.core.designsystem.NarutamaDevKitTheme
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.CompatibilityStatus
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.feature.agents.AgentsManagerScreen
import id.narutama.devkit.feature.environment.EnvironmentScreen
import id.narutama.devkit.feature.home.HomeDashboardScreen
import id.narutama.devkit.feature.projects.ProjectsScreen
import id.narutama.devkit.feature.settings.SettingsScreen
import id.narutama.devkit.feature.workspace.AdaptiveIdeWorkspaceScreen
import id.narutama.devkit.feature.workspace.WorkspacePhoneTab
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: DevKitMainViewModel by viewModels { DevKitMainViewModel.Factory }
    private var installingPackage: String? = null
    private var installAwaitingPermission: Intent? = null
    private val debugInstaller = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val packageName = installingPackage ?: return@registerForActivityResult
        installingPackage = null

        val message = when (result.resultCode) {
            Activity.RESULT_OK -> runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    val launch = packageManager.getLaunchIntentSenderForPackage(packageName)
                    startIntentSender(launch, null, 0, 0, 0)
                } else {
                    val launch = packageManager.getLaunchIntentForPackage(packageName)
                        ?: error("No launcher activity")
                    startActivity(launch)
                }
            }.exceptionOrNull()?.let { "APK installed, but $packageName could not be opened." }
            Activity.RESULT_CANCELED -> "Debug install cancelled."
            else -> "Android could not install the debug APK."
        }
        vm.finishDebugInstall(message)
    }
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val installer = installAwaitingPermission ?: return@registerForActivityResult
        installAwaitingPermission = null
        if (packageManager.canRequestPackageInstalls()) {
            launchDebugInstaller(installer)
        } else {
            installingPackage = null
            vm.finishDebugInstall("Allow Narutama to install apps to run a debug APK.")
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installingPackage = savedInstanceState?.getString("installingPackage")
        installAwaitingPermission = if (Build.VERSION.SDK_INT >= 33) {
            savedInstanceState?.getParcelable("installAwaitingPermission", Intent::class.java)
        } else {
            savedInstanceState?.getParcelable("installAwaitingPermission")
        }
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.recoverBuildIfNeeded()
                vm.debugApkInstall.collect { request ->
                    if (request != null && installingPackage == null) {
                        installingPackage = request.packageName
                        if (packageManager.canRequestPackageInstalls()) {
                            launchDebugInstaller(request.intent)
                        } else {
                            installAwaitingPermission = request.intent
                            val settings = Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.fromParts("package", packageName, null)
                            )
                            runCatching { installPermission.launch(settings) }.onFailure {
                                installAwaitingPermission = null
                                launchDebugInstaller(request.intent)
                            }
                        }
                    }
                }
            }
        }

        setContent {
            val uiState by vm.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                vm.platformIntents.collect { intent ->
                    runCatching { startActivity(intent) }
                }
            }

            NarutamaDevKitTheme(themeMode = uiState.preferences.themeMode) {
                NarutamaAdaptiveAppShell(uiState = uiState, vm = vm)
            }
        }
    }

    private fun launchDebugInstaller(installer: Intent) {
        runCatching { debugInstaller.launch(installer) }.onFailure {
            installingPackage = null
            vm.finishDebugInstall("Could not open Android's APK installer.")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("installingPackage", installingPackage)
        outState.putParcelable("installAwaitingPermission", installAwaitingPermission)
    }
}

private fun TopLevelDestination.icon(): ImageVector = when (this) {
    TopLevelDestination.PROJECTS -> NarutamaIcons.Projects
    TopLevelDestination.WORKSPACE -> NarutamaIcons.IdeCode
    TopLevelDestination.AGENTS -> NarutamaIcons.AiAgents
    TopLevelDestination.ENVIRONMENT -> NarutamaIcons.Environment
    TopLevelDestination.SETTINGS -> NarutamaIcons.Settings
}

private data class SigningTarget(val task: BuildTask, val offline: Boolean, val project: Project)

@Composable
fun NarutamaAdaptiveAppShell(
    uiState: DevKitUiState,
    vm: DevKitMainViewModel
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val buildOptions = uiState.preferences.buildOptions(uiState.telemetry.availableRamMiB)
    val context = LocalContext.current
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun requestBuildNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !askedForNotifications &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedForNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    var signingTarget by remember { mutableStateOf<SigningTarget?>(null) }

    BackHandler(enabled = uiState.currentDestination != TopLevelDestination.PROJECTS) {
        vm.navigateTo(TopLevelDestination.PROJECTS)
    }

    uiState.openAiAgentSetup?.let { setup ->
        OpenAiAgentSetupDialog(setup, vm::dismissOpenAiAgentSetup, vm::saveOpenAiAgentSetup)
    }

    uiState.pendingCloseTabPath?.let { path ->
        AlertDialog(
            onDismissRequest = vm::cancelCloseFileTab,
            title = { Text("Close ${path.substringAfterLast('/')}?") },
            text = { Text("This file has unsaved changes.") },
            confirmButton = { TextButton(onClick = { vm.confirmCloseFileTab(save = true) }) { Text("Save and close") } },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = vm::cancelCloseFileTab) { Text("Cancel") }
                    TextButton(onClick = { vm.confirmCloseFileTab(save = false) }) { Text("Discard") }
                }
            }
        )
    }

    uiState.diskVersionToReview?.let { file ->
        AlertDialog(
            onDismissRequest = vm::dismissDiskVersion,
            title = { Text("Disk version of ${file.relativePath.substringAfterLast('/')}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This file was modified externally on disk. Choose whether to save your draft as a separate copy or overwrite the disk version.")
                    SelectionContainer {
                        Text(file.content.ifEmpty { "Empty file" }, Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()))
                    }
                }
            },
            confirmButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = vm::saveConflictDraftAsCopy, enabled = !file.isBinary && !file.isReadOnlyLargeFile) {
                        Text("Save As Copy")
                    }
                    TextButton(onClick = vm::useReviewedDiskRevision, enabled = !file.isBinary && !file.isReadOnlyLargeFile) {
                        Text("Overwrite Disk")
                    }
                }
            },
            dismissButton = { TextButton(onClick = vm::dismissDiskVersion) { Text("Cancel") } }
        )
    }

    signingTarget?.let { target ->
        ReleaseSigningDialog(
            title = target.task.displayTitle,
            onDismiss = { signingTarget = null },
            onGenerate = { signing ->
                signingTarget = null
                vm.runBuildTask(target.task, target.offline, target.project, signing = signing)
                requestBuildNotifications()
            }
        )
    }

    val exportProjectZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) vm.exportProjectZipToUri(uri)
    }
    val projectFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        vm.saveProjectFolder(it)
    }

    val importProjectFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.importProjectFolder(uri)
    }

    val importProjectZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importProjectZip(uri)
    }

    val exportDiagnosticsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) vm.exportDiagnosticsToUri(uri)
    }

    val exportArtifactLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) vm.exportStagedArtifactToUri(uri)
    }

    LaunchedEffect(uiState.statusSnackbarMessage) {
        val msg = uiState.statusSnackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.dismissMessage()
        }
    }

    if (!uiState.isReady) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val error = uiState.runtimeStartupError
                if (error == null) {
                    CircularProgressIndicator()
                    Text("Starting Android build runtime…")
                } else {
                    Text("Android build runtime could not start")
                    Text(error)
                    Button(onClick = vm::startWorkspaceRuntime) { Text("Retry") }
                }
            }
        }
        return
    }

    // Obsidian Forge v2 Adaptive Shell:
    // - Tablet / Foldable / Samsung DeX (>= 720.dp): Sleek 60.dp Left Activity Rail (Settings pinned bottom)
    // - Phone (< 720.dp): Custom bottom nav bar, hidden inside active IDE Workspace so the IDE Workbench Dock
    //   reclaims +96.dp vertical code/terminal real estate.
    val forge = LocalForgeColors.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(forge.canvasBg)
    ) {
        val isWideScreen = maxWidth >= 720.dp
        val hidePhoneBottomNav = !isWideScreen &&
            uiState.currentDestination == TopLevelDestination.WORKSPACE &&
            uiState.activeProject != null

        val layoutDir = LocalLayoutDirection.current
        val sysBarPadding = WindowInsets.safeDrawing.asPaddingValues()
        val listContentPadding = PaddingValues(
            start = 16.dp + if (isWideScreen) 0.dp else sysBarPadding.calculateStartPadding(layoutDir),
            top = 16.dp + sysBarPadding.calculateTopPadding(),
            end = 16.dp + sysBarPadding.calculateEndPadding(layoutDir),
            bottom = 20.dp + if (isWideScreen) sysBarPadding.calculateBottomPadding() else 12.dp
        )

        Row(modifier = Modifier.fillMaxSize()) {
            if (isWideScreen) {
                Surface(
                    color = forge.panelBg,
                    modifier = Modifier
                        .width(64.dp)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                TopLevelDestination.PROJECTS,
                                TopLevelDestination.WORKSPACE,
                                TopLevelDestination.AGENTS,
                                TopLevelDestination.ENVIRONMENT
                            ).forEach { dest ->
                                val selected = uiState.currentDestination == dest
                                Surface(
                                    onClick = { vm.navigateTo(dest) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) forge.cyanBg else Color.Transparent,
                                    border = if (selected) BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f)) else null,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = dest.icon(),
                                            contentDescription = dest.title,
                                            tint = if (selected) forge.cyanFocus else forge.mutedText,
                                            modifier = Modifier.size(19.dp)
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = dest.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) forge.cyanFocus else forge.mutedText,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        val settingsSelected = uiState.currentDestination == TopLevelDestination.SETTINGS
                        Surface(
                            onClick = { vm.navigateTo(TopLevelDestination.SETTINGS) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (settingsSelected) forge.cyanBg else forge.elevatedCardBg,
                            border = BorderStroke(
                                1.dp,
                                if (settingsSelected) forge.cyanFocus.copy(alpha = 0.45f) else forge.hairlineBorder
                            ),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = TopLevelDestination.SETTINGS.icon(),
                                    contentDescription = TopLevelDestination.SETTINGS.title,
                                    tint = if (settingsSelected) forge.cyanFocus else forge.mutedText,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(forge.hairlineBorder)
                )
            }

            Scaffold(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                containerColor = forge.canvasBg,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!isWideScreen && !hidePhoneBottomNav) {
                        Surface(
                            color = forge.panelBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TopLevelDestination.entries.forEach { dest ->
                                    val selected = uiState.currentDestination == dest
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { vm.navigateTo(dest) }
                                            .padding(vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (selected) forge.cyanBg else Color.Transparent)
                                                .padding(horizontal = 14.dp, vertical = 4.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = dest.icon(),
                                                contentDescription = dest.title,
                                                tint = if (selected) forge.cyanFocus else forge.mutedText,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        Text(
                                            text = dest.title,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (selected) forge.cyanFocus else forge.mutedText,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            ) { scaffoldPad ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(scaffoldPad)
                ) {
                when (uiState.currentDestination) {
                    TopLevelDestination.PROJECTS -> ProjectsScreen(
                        projects = uiState.projects,
                        errorBanner = null,
                        cloneInProgress = uiState.cloneInProgress,
                        cloneError = uiState.cloneError,
                        telemetry = uiState.telemetry,
                        runtimeMode = uiState.activeRuntimeMode,
                        lowResourceMode = uiState.preferences.lowResourceMode,
                        contentPadding = listContentPadding,
                        onCreateTemplate = vm::createTemplateProject,
                        onCloneHttps = vm::cloneHttpsProject,
                        onResetCloneError = vm::resetCloneError,
                        onExportSanitizedZipClick = { proj ->
                            vm.prepareProjectZipExport(proj)
                            exportProjectZipLauncher.launch("${proj.displayName.lowercase().replace(' ', '-')}-sanitized.zip")
                        },
                        onChooseProjectFolder = { project ->
                            vm.prepareProjectFolder(project)
                            projectFolderLauncher.launch(null)
                        },
                        onImportProjectFolder = { importProjectFolderLauncher.launch(null) },
                        onImportProjectZip = { importProjectZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                        onOpenWorkspace = { proj -> vm.openProjectInIde(proj) },
                        onQuickBuildProject = { proj ->
                            vm.openProjectInIde(proj, initialTab = WorkspacePhoneTab.BUILD)
                            vm.runBuildTask(BuildTask.ASSEMBLE_DEBUG, uiState.preferences.buildOffline, proj)
                            requestBuildNotifications()
                        },
                        onRenameProject = vm::renameProject,
                        onToggleTrust = vm::setProjectTrust,
                        onDeleteProject = vm::deleteProject,
                        onOpenEnvironmentClick = { vm.navigateTo(TopLevelDestination.ENVIRONMENT) },
                        onEnableLowResourceMode = { vm.setLowResourceMode(true) }
                    )

                    TopLevelDestination.WORKSPACE -> AdaptiveIdeWorkspaceScreen(
                        project = uiState.activeProject,
                        telemetry = uiState.telemetry,
                        runtimeMode = uiState.activeRuntimeMode,
                        allFilesFlat = uiState.workspaceFilesFlat,
                        openTabs = uiState.openEditorTabs,
                        activeTabPath = uiState.activeEditorTabPath,
                        editorFontSizeSp = uiState.preferences.editorFontSizeSp,
                        editorTabSpaces = uiState.preferences.editorTabSpaces,
                        editorWordWrap = uiState.preferences.editorWordWrap,
                        terminalSessions = uiState.terminalSessions,
                        activeTerminalId = uiState.activeTerminalId,
                        terminalLines = uiState.terminalRenderedLines,
                        terminalTranscript = uiState.terminalPlainTranscript,
                        terminalFontSizeSp = uiState.preferences.terminalFontSizeSp,
                        showTerminalAccessoryBar = uiState.preferences.showTerminalAccessoryBar,
                        openAiAgentAvailable = uiState.agents.any { it.agentId == AgentId.OPENAI_COMPATIBLE },
                        activeJob = uiState.activeJob,
                        buildProjectName = uiState.activeBuildProjectName,
                        buildModel = uiState.buildModel,
                        runTarget = uiState.runTarget,
                        queuedBuilds = uiState.queuedBuilds,
                        jobEvents = uiState.jobEvents,
                        artifacts = uiState.artifacts,
                        maxHeapMiB = buildOptions.maxHeapMiB,
                        workers = buildOptions.workers,
                        buildOfflineMode = uiState.preferences.buildOffline,
                        onToggleBuildOfflineMode = vm::setBuildOffline,
                        aiFixIterationsUsed = uiState.aiFixIterationsUsed,
                        gitStatus = uiState.gitStatus,
                        gitDiff = uiState.gitDiff,
                        gitBranches = uiState.gitBranches,
                        gitCommits = uiState.gitCommits,
                        searchResults = uiState.searchResults,
                        searchInProgress = uiState.searchInProgress,
                        logcatLines = uiState.logcatLines,
                        requestedTab = uiState.requestedWorkspaceTab,
                        onRequestedTabConsumed = vm::consumeRequestedWorkspaceTab,
                        onGoToProjects = { vm.navigateTo(TopLevelDestination.PROJECTS) },
                        onOpenFile = vm::openFileTab,
                        onCloseTab = vm::closeFileTab,
                        onEditTabContent = vm::editTabContent,
                        onSaveActiveFile = vm::saveActiveFile,
                        onReloadConflictFromDisk = vm::reloadTabFromDisk,
                        onReviewDiskConflict = vm::reviewDiskVersion,
                        onCreateNewFile = vm::createNewWorkspaceFile,
                        onCreateNewFolder = vm::createNewWorkspaceFolder,
                        onRenameFile = vm::renameWorkspaceFile,
                        onDeleteFile = vm::deleteWorkspaceFile,
                        onSearchInFiles = vm::searchInFiles,
                        onGrantProjectTrust = {
                            uiState.activeProject?.let { vm.setProjectTrust(it, TrustState.TRUSTED_EXECUTION) }
                        },
                        onRunBuildTask = { task, offline ->
                            val project = uiState.activeProject
                            if (task.isSignedGenerateTask && project?.trustState == TrustState.TRUSTED_EXECUTION) {
                                signingTarget = SigningTarget(task, offline, project)
                            } else {
                                vm.runBuildTask(task, offline)
                                requestBuildNotifications()
                            }
                        },
                        onRunCustomGradleTask = { customTask, offline ->
                            vm.runCustomGradleTask(customTask, offline)
                            requestBuildNotifications()
                        },
                        onRunDebug = {
                            vm.runDebug()
                            requestBuildNotifications()
                        },
                        onSelectRunTarget = vm::selectRunTarget,
                        onCancelBuildJob = vm::cancelBuildJob,
                        onRemoveQueuedBuild = vm::removeQueuedBuild,
                        onSendRedactedDiagnosticToAi = vm::sendRedactedDiagnosticToAi,
                        onStartAiForDiagnostic = vm::startAiForDiagnostic,
                        onInstallArtifactApk = vm::installArtifactApk,
                        onExportArtifactSaf = { art ->
                            vm.prepareArtifactSafExport(art)
                            exportArtifactLauncher.launch(art.fileName)
                        },
                        onRefreshLogcat = vm::refreshLogcat,
                        onClearLogcat = vm::clearLogcat,
                        onSelectTerminalSession = vm::selectTerminalSession,
                        onStartAgentSession = vm::startTerminalForAgent,
                        onStopTerminalSession = vm::stopTerminalSession,
                        onSendTerminalBytes = vm::sendTerminalBytes,
                        onResizeTerminalGrid = vm::resizeActiveTerminal,
                        onCopiedTerminalTranscript = { vm.notifyCopied("terminal transcript") },
                        onRefreshGit = vm::refreshGit,
                        onStageAllGit = vm::stageAllGit,
                        onStageFileGit = vm::stageGitFile,
                        onUnstageFileGit = vm::unstageGitFile,
                        onDiscardFileGit = vm::discardGitFile,
                        onCommitGit = vm::commitGit,
                        onCheckoutBranchGit = vm::checkoutGitBranch,
                        onPullGit = vm::pullGit,
                        onPushGit = vm::pushGit,
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                            .imePadding()
                    )

                    TopLevelDestination.AGENTS -> AgentsManagerScreen(
                        agents = uiState.agents,
                        activeProjectName = uiState.activeProject?.displayName,
                        contentPadding = listContentPadding,
                        onConfigureOpenAiAgent = vm::configureOpenAiAgent,
                        onLaunchAgentPty = { agentId ->
                            uiState.activeProject?.let { vm.openProjectInIde(it, initialTab = WorkspacePhoneTab.TERMINAL) }
                                ?: vm.navigateTo(TopLevelDestination.WORKSPACE)
                            vm.startTerminalForAgent(agentId)
                        }
                    )

                    TopLevelDestination.ENVIRONMENT -> EnvironmentScreen(
                        runtimeMode = uiState.activeRuntimeMode,
                        profiles = uiState.profiles,
                        components = uiState.components,
                        doctorReport = uiState.doctorReport,
                        runtimeReady = uiState.isReady,
                        contentPadding = listContentPadding,
                        onRunDoctor = vm::runDoctor,
                        onInstallOrRepairComponent = vm::installOrRepairComponent,
                        onCopiedDoctorReport = { vm.notifyCopied("doctor report") }
                    )

                    TopLevelDestination.SETTINGS -> SettingsScreen(
                        preferences = uiState.preferences,
                        availableRamMiB = uiState.telemetry.availableRamMiB,
                        buildJdkVersions = uiState.buildJdkVersions,
                        contentPadding = listContentPadding,
                        onSelectTheme = vm::setThemeMode,
                        onUpdateEditor = vm::updateEditorPrefs,
                        onUpdateTerminal = vm::updateTerminalPrefs,
                        onUpdateResourceBudget = vm::updateResourcePrefs,
                        onSetLowResourceMode = vm::setLowResourceMode,
                        onSelectExtreme = vm::selectExtremeResourceMode,
                        onSelectGradleJdk = vm::selectGradleJdk,
                        onSetBuildOffline = vm::setBuildOffline,
                        onSetUseGradleDaemon = vm::setUseGradleDaemon,
                        onSetLocalAnalyticsOptIn = vm::setLocalAnalytics,
                        onExportDiagnostics = { exportDiagnosticsLauncher.launch("narutama-diagnostics.txt") },
                        onClearAllCaches = vm::clearAllCaches
                    )
                }
            }
        }
        }
    }
}

@Preview(name = "Phone", device = Devices.PHONE, showBackground = true)
@Preview(name = "Foldable", device = Devices.FOLDABLE, showBackground = true)
@Preview(name = "Tablet", device = Devices.TABLET, showBackground = true)
@Preview(name = "Desktop / DeX", device = Devices.DESKTOP, showBackground = true)
annotation class FormFactorPreviews

@FormFactorPreviews
@Composable
fun HomeDashboardFormFactorPreview() {
    NarutamaDevKitTheme {
        HomeDashboardScreen(
            telemetry = DeviceTelemetry(
                hostAbi = "arm64-v8a",
                isArm64Supported = true,
                androidRelease = "Android 15",
                sdkInt = 35,
                deviceModel = "Samsung SM-S918B (Galaxy S23 Ultra)",
                totalRamMiB = 11840,
                availableRamMiB = 6420,
                freeStorageMiB = 84200,
                thermalStatusLabel = "Nominal",
                isLowMemoryWarning = false,
                isLowStorageWarning = false
            ),
            runtimeMode = RuntimeMode.SANDBOX_SIMULATION,
            projects = listOf(
                Project(
                    id = "1",
                    runtimeId = "termux",
                    displayName = "Narutama Field Inspector",
                    packageName = "id.narutama.fieldinspector",
                    relativeRootId = "projects/1",
                    templateId = "kotlin-compose-agp87",
                    profileId = "agp87-api35-arm64",
                    trustState = TrustState.TRUSTED_EXECUTION,
                    createdAtEpochMs = 0L,
                    lastOpenedAtEpochMs = 0L
                )
            ),
            recentArtifacts = emptyList(),
            doctorReport = null,
            onOpenWorkspace = {},
            onCreateProjectClick = {},
            onCloneProjectClick = {},
            onOpenAgentsClick = {},
            onOpenEnvironmentClick = {},
            onQuickBuildProject = {}
        )
    }
}

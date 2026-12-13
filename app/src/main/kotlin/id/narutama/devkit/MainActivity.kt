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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import id.narutama.devkit.core.model.StandaloneGateCheck
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.runtimetermux.TermuxCompanionLauncher
import id.narutama.devkit.feature.agents.AgentsManagerScreen
import id.narutama.devkit.feature.environment.EnvironmentScreen
import id.narutama.devkit.feature.home.HomeDashboardScreen
import id.narutama.devkit.feature.onboarding.OnboardingWizardScreen
import id.narutama.devkit.feature.projects.ProjectsScreen
import id.narutama.devkit.feature.settings.SettingsScreen
import id.narutama.devkit.feature.workspace.AdaptiveIdeWorkspaceScreen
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

            LaunchedEffect(intent) {
                val cert = intent?.getStringExtra("narutama.prefill_cert_sha256").orEmpty()
                val secret = intent?.getStringExtra("narutama.prefill_secret").orEmpty()
                val ep = intent?.getStringExtra("narutama.prefill_endpoint").orEmpty()
                if (cert.isNotBlank() && secret.isNotBlank()) {
                    vm.applyPairingPrefill(ep, cert, secret)
                    intent?.removeExtra("narutama.prefill_cert_sha256")
                    intent?.removeExtra("narutama.prefill_secret")
                }
            }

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
    TopLevelDestination.HOME -> Icons.Default.Dashboard
    TopLevelDestination.PROJECTS -> Icons.Default.FolderCopy
    TopLevelDestination.WORKSPACE -> Icons.Default.Code
    TopLevelDestination.AGENTS -> Icons.Default.SmartToy
    TopLevelDestination.ENVIRONMENT -> Icons.Default.Memory
    TopLevelDestination.SETTINGS -> Icons.Default.Settings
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

    uiState.openAiAgentSetup?.let { setup ->
        OpenAiAgentSetupDialog(setup, vm::dismissOpenAiAgentSetup, vm::saveOpenAiAgentSetup)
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

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importSafZipUri(uri)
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

    if (uiState.showOnboardingOverlay) {
        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { innerPadding ->
            OnboardingWizardScreen(
                telemetry = uiState.telemetry,
                termuxInstalled = uiState.termuxInstalled,
                runCommandGranted = uiState.runCommandGranted,
                bootstrapScript = TermuxCompanionLauncher.AUDITED_BOOTSTRAP_SCRIPT,
                doctorReport = uiState.doctorReport,
                pairingStatusMessage = uiState.pairingMessage,
                initialStep = uiState.onboardingInitialStep,
                prefillEndpoint = uiState.prefillEndpoint,
                prefillCertSha256 = uiState.prefillCertSha256,
                prefillSecret = uiState.prefillSecret,
                onLaunchTermuxApp = vm::openTermuxForegroundApp,
                onStartBridgeViaIntent = vm::startTermuxBridgeService,
                onPairTlsBridge = vm::pairTlsBridge,
                onRunDoctor = vm::runDoctor,
                onFinishOnboarding = vm::completeOnboarding,
                modifier = Modifier.padding(innerPadding)
            )
        }
        return
    }

    // Material 3 Adaptive NavigationSuiteScaffold: Bottom NavigationBar on Phones,
    // Left NavigationRail on Tablets / Foldables / Samsung DeX (adaptive & edge-to-edge skills)
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            TopLevelDestination.entries.forEach { dest ->
                item(
                    selected = uiState.currentDestination == dest,
                    onClick = { vm.navigateTo(dest) },
                    icon = { Icon(dest.icon(), contentDescription = dest.title) },
                    label = { Text(dest.title) }
                )
            }
        }
    ) {
        val layoutDir = LocalLayoutDirection.current
        val sysBarPadding = WindowInsets.systemBars.asPaddingValues()
        val listContentPadding = PaddingValues(
            start = 16.dp + sysBarPadding.calculateStartPadding(layoutDir),
            top = 16.dp + sysBarPadding.calculateTopPadding(),
            end = 16.dp + sysBarPadding.calculateEndPadding(layoutDir),
            bottom = 20.dp
        )

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { scaffoldPad ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(scaffoldPad)
            ) {
                when (uiState.currentDestination) {
                    TopLevelDestination.HOME -> HomeDashboardScreen(
                        telemetry = uiState.telemetry,
                        runtimeMode = uiState.preferences.runtimeMode,
                        projects = uiState.projects,
                        recentArtifacts = uiState.artifacts,
                        doctorReport = uiState.doctorReport,
                        standaloneChecks = uiState.standaloneChecks,
                        contentPadding = listContentPadding,
                        onOpenWorkspace = vm::openProjectInIde,
                        onCreateProjectClick = { vm.navigateTo(TopLevelDestination.PROJECTS) },
                        onCloneProjectClick = { vm.navigateTo(TopLevelDestination.PROJECTS) },
                        onOpenAgentsClick = { vm.navigateTo(TopLevelDestination.AGENTS) },
                        onOpenEnvironmentClick = { vm.navigateTo(TopLevelDestination.ENVIRONMENT) },
                        onOpenOnboardingClick = { vm.setShowOnboarding(true) },
                        embeddedRuntime = BuildConfig.EMBEDDED_RUNTIME,
                        onQuickBuildProject = { proj ->
                            vm.openProjectInIde(proj)
                            vm.runBuildTask(id.narutama.devkit.core.model.BuildTask.ASSEMBLE_DEBUG, false, proj)
                            requestBuildNotifications()
                        }
                    )

                    TopLevelDestination.PROJECTS -> ProjectsScreen(
                        projects = uiState.projects,
                        errorBanner = null,
                        cloneInProgress = uiState.cloneInProgress,
                        cloneError = uiState.cloneError,
                        contentPadding = listContentPadding,
                        onCreateTemplate = vm::createTemplateProject,
                        onCloneHttps = vm::cloneHttpsProject,
                        onResetCloneError = vm::resetCloneError,
                        onImportSafZipClick = {
                            importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                        },
                        onExportSanitizedZipClick = { proj ->
                            vm.prepareProjectZipExport(proj)
                            exportProjectZipLauncher.launch("${proj.displayName.lowercase().replace(' ', '-')}-sanitized.zip")
                        },
                        onChooseProjectFolder = if (BuildConfig.EMBEDDED_RUNTIME) {
                            { proj ->
                                vm.prepareProjectFolder(proj)
                                projectFolderLauncher.launch(null)
                            }
                        } else null,
                        onImportProjectFolder = if (BuildConfig.EMBEDDED_RUNTIME) {
                            { importProjectFolderLauncher.launch(null) }
                        } else null,
                        onOpenWorkspace = vm::openProjectInIde,
                        onToggleTrust = vm::setProjectTrust,
                        onDeleteProject = vm::deleteProject
                    )

                    TopLevelDestination.WORKSPACE -> AdaptiveIdeWorkspaceScreen(
                        project = uiState.activeProject,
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
                        termuxInstalled = !BuildConfig.EMBEDDED_RUNTIME && uiState.termuxInstalled,
                        activeJob = uiState.activeJob,
                        buildProjectName = uiState.activeBuildProjectName,
                        buildModel = uiState.buildModel,
                        runTarget = uiState.runTarget,
                        queuedBuilds = uiState.queuedBuilds,
                        jobEvents = uiState.jobEvents,
                        artifacts = uiState.artifacts,
                        maxHeapMiB = buildOptions.maxHeapMiB,
                        workers = buildOptions.workers,
                        aiFixIterationsUsed = uiState.aiFixIterationsUsed,
                        gitStatus = uiState.gitStatus,
                        gitDiff = uiState.gitDiff,
                        onOpenFile = vm::openFileTab,
                        onCloseTab = vm::closeFileTab,
                        onEditTabContent = vm::editTabContent,
                        onSaveActiveFile = { vm.saveActiveFile(forceOverwrite = false) },
                        onReloadConflictFromDisk = vm::reloadTabFromDisk,
                        onForceOverwriteConflict = { vm.saveActiveFile(forceOverwrite = true) },
                        onCreateNewFile = vm::createNewWorkspaceFile,
                        onDeleteFile = vm::deleteWorkspaceFile,
                        onGrantProjectTrust = {
                            uiState.activeProject?.let { vm.setProjectTrust(it, TrustState.TRUSTED_EXECUTION) }
                        },
                        onRunBuildTask = { task, offline ->
                            val project = uiState.activeProject
                            if (BuildConfig.EMBEDDED_RUNTIME && task.isSignedGenerateTask &&
                                project?.trustState == TrustState.TRUSTED_EXECUTION
                            ) {
                                signingTarget = SigningTarget(task, offline, project)
                            } else {
                                vm.runBuildTask(task, offline)
                                requestBuildNotifications()
                            }
                        },
                        onRunDebug = {
                            vm.runDebug()
                            requestBuildNotifications()
                        },
                        onSelectRunTarget = vm::selectRunTarget,
                        onCancelBuildJob = vm::cancelBuildJob,
                        onRemoveQueuedBuild = vm::removeQueuedBuild,
                        onSendRedactedDiagnosticToAi = vm::sendRedactedDiagnosticToAi,
                        onInstallArtifactApk = vm::installArtifactApk,
                        onExportArtifactSaf = { art ->
                            vm.prepareArtifactSafExport(art)
                            exportArtifactLauncher.launch(art.fileName)
                        },
                        onSelectTerminalSession = vm::selectTerminalSession,
                        onStartAgentSession = vm::startTerminalForAgent,
                        onStopTerminalSession = vm::stopTerminalSession,
                        onSendTerminalBytes = vm::sendTerminalBytes,
                        onResizeTerminalGrid = vm::resizeActiveTerminal,
                        onOpenTermuxFallback = vm::openTermuxForegroundApp,
                        onRefreshGit = vm::refreshGit,
                        onStageAllGit = vm::stageAllGit,
                        onCommitGit = vm::commitGit,
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.systemBars)
                            .imePadding()
                    )

                    TopLevelDestination.AGENTS -> AgentsManagerScreen(
                        agents = uiState.agents,
                        activeProjectName = uiState.activeProject?.displayName,
                        embeddedRuntime = BuildConfig.EMBEDDED_RUNTIME,
                        contentPadding = listContentPadding,
                        onInstallAgent = vm::installAgent,
                        onToggleAuthReady = vm::toggleAgentAuth,
                        onConfigureOpenAiAgent = vm::configureOpenAiAgent,
                        onLaunchAgentPty = { agentId ->
                            vm.navigateTo(TopLevelDestination.WORKSPACE)
                            vm.startTerminalForAgent(agentId)
                        }
                    )

                    TopLevelDestination.ENVIRONMENT -> EnvironmentScreen(
                        runtimeMode = uiState.preferences.runtimeMode,
                        profiles = uiState.profiles,
                        components = uiState.components,
                        doctorReport = uiState.doctorReport,
                        pairedEndpoint = uiState.pairedEndpoint,
                        contentPadding = listContentPadding,
                        onSwitchRuntimeMode = vm::switchRuntimeMode,
                        onRunDoctor = vm::runDoctor,
                        onInstallOrRepairComponent = vm::installOrRepairComponent,
                        onOpenPairingWizard = { vm.setShowOnboarding(true, initialStep = 2) },
                        onRevokeBridgePairing = vm::revokeBridgePairing,
                        embeddedRuntime = BuildConfig.EMBEDDED_RUNTIME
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
                        onSetLocalAnalyticsOptIn = vm::setLocalAnalytics,
                        onRevokeAllPairings = vm::revokeBridgePairing,
                        embeddedRuntime = BuildConfig.EMBEDDED_RUNTIME
                    )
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
            runtimeMode = RuntimeMode.COMPANION_NATIVE,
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
            standaloneChecks = listOf(
                StandaloneGateCheck(
                    id = "RND-01",
                    title = "ARM64 Host ABI Compatibility",
                    passed = true,
                    statusBadge = "PASS (arm64-v8a)",
                    technicalFinding = "64-bit ARMv8 ABI confirmed."
                ),
                StandaloneGateCheck(
                    id = "RND-02",
                    title = "Modern Target SDK W^X Exec Policy (API 29+)",
                    passed = false,
                    statusBadge = "COMPANION RETAINED",
                    technicalFinding = "Android 10+ SELinux denies execve() in writable filesDir; Termux companion retained."
                )
            ),
            onOpenWorkspace = {},
            onCreateProjectClick = {},
            onCloneProjectClick = {},
            onOpenAgentsClick = {},
            onOpenEnvironmentClick = {},
            onOpenOnboardingClick = {},
            onQuickBuildProject = {}
        )
    }
}

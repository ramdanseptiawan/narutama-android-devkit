package id.narutama.devkit

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.core.net.toUri
import androidx.core.content.edit
import id.narutama.devkit.core.database.EditorDraftRecord
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildPhaseProgress
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitCheckpoint
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitStashEntry
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.WirelessAdbSummary
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.AgentPackCatalogEntry
import id.narutama.devkit.core.model.InstallerState
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.ProjectSearchMatch
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.QueuedBuild
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.RunTarget
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TerminalSessionState
import id.narutama.devkit.core.model.ToolchainProfile
import androidx.core.content.FileProvider
import id.narutama.devkit.core.model.AgentPackInstallState
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.common.verifyStagedApk
import id.narutama.devkit.core.preferences.DevKitPreferences
import id.narutama.devkit.core.preferences.DevKitThemeMode
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import id.narutama.devkit.core.terminal.VtAnsiTerminalBuffer
import id.narutama.devkit.feature.workspace.OpenEditorTab
import id.narutama.devkit.feature.workspace.WorkspacePhoneTab
import kotlinx.coroutines.Job
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.editor.ProjectSymbolIndex
import id.narutama.devkit.core.runtimetermux.mcp.LocalWorkspaceMcpContextProvider
import id.narutama.devkit.core.runtimetermux.mcp.LocalWorkspaceMcpServer
import id.narutama.devkit.core.runtimetermux.mcp.McpBuildDiagnosticItem
import id.narutama.devkit.core.runtimetermux.mcp.McpGitStatusSnapshot
import id.narutama.devkit.core.runtimetermux.mcp.McpProjectModelSnapshot
import id.narutama.devkit.core.runtimetermux.standalone.AgentPackCatalog
import id.narutama.devkit.core.runtimetermux.standalone.CompanionAgentLinker
import id.narutama.devkit.core.security.CompanionPackInspection
import id.narutama.devkit.core.security.CompanionToolingPackVerifier
import id.narutama.devkit.core.security.GitLabAuthorization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

data class DebugApkInstall(val intent: Intent, val packageName: String, val stagedFile: File)

enum class TopLevelDestination(@param:StringRes val titleRes: Int) {
    PROJECTS(R.string.nav_projects),
    WORKSPACE(R.string.nav_workspace),
    AGENTS(R.string.nav_agents),
    ENVIRONMENT(R.string.nav_environment),
    SETTINGS(R.string.nav_settings)
}

data class DevKitUiState(
    val isReady: Boolean = false,
    val runtimeStartupError: String? = null,
    val runtimeStartupProgress: RuntimeStartupProgress = RuntimeStartupProgress(
        phaseTitle = "Initializing ARM64 Runtime",
        detail = "Checking bundled OpenJDK, Gradle, and Android SDK",
        progressFraction = null
    ),
    val currentDestination: TopLevelDestination = TopLevelDestination.PROJECTS,
    val requestedWorkspaceTab: WorkspacePhoneTab? = null,
    val preferences: DevKitPreferences = DevKitPreferences(),
    val activeRuntimeMode: RuntimeMode = RuntimeMode.STANDALONE_RND,
    val telemetry: DeviceTelemetry,
    val phantomProcessAtRisk: Boolean = false,
    val phantomProcessStatus: String? = null,
    val phantomProcessDetail: String? = null,
    val statusSnackbarMessage: String? = null,
    val cloneInProgress: Boolean = false,
    val cloneError: String? = null,
    val gitLabCloneSignInPending: Boolean = false,
    val doctorReport: DoctorReport? = null,
    val profiles: List<ToolchainProfile> = emptyList(),
    val buildJdkVersions: List<Int> = emptyList(),
    val components: List<InstalledComponent> = emptyList(),
    val agents: List<AgentAdapterInfo> = emptyList(),
    val openAiAgentSetup: OpenAiAgentSetup? = null,
    val projects: List<Project> = emptyList(),
    val activeProject: Project? = null,
    val buildModel: ProjectBuildModel? = null,
    val runTarget: RunTarget? = null,
    val workspaceFilesFlat: List<FileEntry> = emptyList(),
    val openEditorTabs: List<OpenEditorTab> = emptyList(),
    val activeEditorTabPath: String? = null,
    val pendingCloseTabPath: String? = null,
    val diskVersionToReview: FileSnapshot? = null,
    val gitStatus: GitStatus? = null,
    val gitDiff: GitDiff? = null,
    val gitBranches: GitBranchesInfo? = null,
    val gitRemoteBranches: GitRemoteBranchesInfo? = null,
    val gitRemoteBranchesLoading: Boolean = false,
    val gitCommits: List<GitCommitSummary> = emptyList(),
    val gitCheckpoints: List<GitCheckpoint> = emptyList(),
    val gitStashes: List<GitStashEntry> = emptyList(),
    val sshPublicKey: String? = null,
    val searchResults: List<ProjectSearchMatch> = emptyList(),
    val searchInProgress: Boolean = false,
    val logcatLines: List<String> = emptyList(),
    val wirelessAdb: WirelessAdbSummary = WirelessAdbSummary(),
    val buildPhaseProgress: BuildPhaseProgress? = null,
    val activeJob: JobSnapshot? = null,
    val activeBuildProjectName: String? = null,
    val queuedBuilds: List<QueuedBuild> = emptyList(),
    val jobEvents: List<JobEvent> = emptyList(),
    val artifacts: List<Artifact> = emptyList(),
    val aiFixIterationsUsed: Int = 0,
    val terminalSessions: List<TerminalSession> = emptyList(),
    val activeTerminalId: TerminalId? = null,
    val terminalRenderedLines: List<AnnotatedString> = emptyList(),
    val terminalPlainTranscript: String = "",
    val mcpServerEnabled: Boolean = false,
    val mcpEndpointUrl: String = "",
    val companionPacks: List<CompanionPackInspection> = emptyList(),
    val agentPackInstallStates: Map<AgentId, AgentPackInstallState> = emptyMap(),
    val pendingAgentDownload: AgentPackCatalogEntry? = null,
    val projectSymbols: List<Pair<String, BuildLogLocation>> = emptyList()
)

class DevKitMainViewModel(
    private val appContext: Context,
    private val container: DevKitAppContainer
) : ViewModel() {

    private val backend = container.runtimeBackend
    private val telemetryReader = container.telemetryReader
    private val runTargets = appContext.getSharedPreferences("project_run_targets", Context.MODE_PRIVATE)
    private val savedTabPrefs = appContext.getSharedPreferences("workspace_open_tabs", Context.MODE_PRIVATE)
    private var runtimeStartup: Job? = null
    private var pendingGitLabClone: PendingGitLabClone? = null
    private var thermalListener: android.os.PowerManager.OnThermalStatusChangedListener? = null
    private val localMcpServer by lazy {
        LocalWorkspaceMcpServer(
            object : LocalWorkspaceMcpContextProvider {
                override fun getProjectModel(): McpProjectModelSnapshot? {
                    val proj = _uiState.value.activeProject ?: return null
                    val bm = _uiState.value.buildModel
                    return McpProjectModelSnapshot(
                        displayName = proj.displayName,
                        packageName = proj.packageName,
                        profileId = proj.profileId,
                        modules = bm?.modules?.map { it.path }?.ifEmpty { listOf(":app") } ?: listOf(":app"),
                        variants = bm?.modules?.flatMap { mod -> mod.variants.map { it.name } }?.distinct()?.ifEmpty { listOf("debug", "release") } ?: listOf("debug", "release")
                    )
                }

                override fun getBuildDiagnostics(): List<McpBuildDiagnosticItem> =
                    _uiState.value.activeJob?.diagnostics.orEmpty().map { d ->
                        McpBuildDiagnosticItem(
                            file = null,
                            line = null,
                            column = null,
                            category = d.category.name,
                            summary = d.summary,
                            excerpt = d.matchedExcerpt
                        )
                    }

                override fun getLogcatErrors(limit: Int): List<String> =
                    _uiState.value.logcatLines
                        .filter { it.contains(" E/") || it.contains("FATAL") || it.contains("Exception") }
                        .takeLast(limit)

                override fun getGitStatus(): McpGitStatusSnapshot? {
                    val st = _uiState.value.gitStatus ?: return null
                    return McpGitStatusSnapshot(
                        branch = st.branch,
                        modifiedPaths = st.changes.filter { it.changeType.code == "M" }.map { it.relativePath },
                        stagedPaths = st.changes.filter { it.staged }.map { it.relativePath },
                        untrackedPaths = st.changes.filter { it.changeType.code == "?" || it.changeType.code == "A" }.map { it.relativePath }
                    )
                }

                override fun createCheckpoint(label: String?): String {
                    createGitCheckpoint()
                    return "refs/narutama/checkpoints/${System.currentTimeMillis()}-${label ?: "mcp"}"
                }
            }
        )
    }

    private val _uiState = MutableStateFlow(
        run {
            val phantom = telemetryReader.probePhantomProcessRisk()
            val packs = runCatching {
                CompanionToolingPackVerifier.discoverVerifiedPacks(
                    appContext,
                    container.companionPackKeyVault.readTrustedCertSha256Set()
                )
            }.getOrDefault(emptyList())
            DevKitUiState(
                telemetry = telemetryReader.readDeviceTelemetry(),
                phantomProcessAtRisk = phantom.atRisk,
                phantomProcessStatus = phantom.statusLabel,
                phantomProcessDetail = phantom.detail,
                sshPublicKey = container.gitCredentialVault.readSshPublicKey(),
                companionPacks = packs
            )
        }
    )
    val uiState: StateFlow<DevKitUiState> = _uiState.asStateFlow()

    private val _platformIntents = MutableSharedFlow<Intent>(extraBufferCapacity = 8)
    val platformIntents: SharedFlow<Intent> = _platformIntents.asSharedFlow()

    private val _debugApkInstall = MutableStateFlow<DebugApkInstall?>(null)
    val debugApkInstall = _debugApkInstall.asStateFlow()

    private val agentPackJobs = ConcurrentHashMap<AgentId, Job>()
    private var pendingArtifactForSafExport: Artifact? = null
    private var pendingProjectForSafExport: Project? = null
    private var pendingProjectFolder: Project? = null

    private val editorController: WorkspaceEditorController = WorkspaceEditorController(
        scope = viewModelScope,
        backend = backend,
        draftStore = object : EditorDraftStore {
            override suspend fun readDraft(projectId: String, relativePath: String) =
                container.database.readEditorDraft(projectId, relativePath)

            override suspend fun saveDraft(draft: EditorDraftRecord) {
                container.database.saveEditorDraft(draft)
            }

            override suspend fun clearDraft(projectId: String, relativePath: String) {
                container.database.clearEditorDraft(projectId, relativePath)
            }
        },
        tabPersistence = object : OpenTabPersistence {
            override fun readSavedPaths(projectId: String): List<String> =
                savedTabPrefs.getString(projectId, null)?.split('\n').orEmpty()

            override fun savePaths(projectId: String, paths: List<String>) {
                savedTabPrefs.edit { putString(projectId, paths.joinToString("\n")) }
            }
        },
        uiState = _uiState,
        postMessage = ::postMessage,
        refreshGitAndTree = { projectId -> gitController.refreshGitAndTree(projectId) }
    )

    private val gitController: GitWorkflowController = GitWorkflowController(
        scope = viewModelScope,
        backend = backend,
        uiState = _uiState,
        editorWrites = editorController.editorWrites,
        postMessage = ::postMessage,
        refreshTabsAfterCheckout = editorController::refreshTabsAfterCheckout,
        generateEd25519SshKey = { container.standaloneBackend.generateEd25519SshKey() }
    )

    private val terminalController = TerminalSessionController(
        scope = viewModelScope,
        backend = backend,
        uiState = _uiState,
        readOpenAiConfig = { container.openAiAgentSettings.read() },
        saveOpenAiConfig = { baseUrl, model, apiKey -> container.openAiAgentSettings.save(baseUrl, model, apiKey) },
        selectProjectFirstMessage = { appContext.getString(R.string.agents_select_project_first) },
        downloadInProgressMessage = { name -> appContext.getString(R.string.agents_download_in_progress, name) },
        postMessage = ::postMessage,
        navigateTo = ::navigateTo,
        downloadAndInstallAgentPack = ::downloadAndInstallAgentPack,
        refreshGitAndTree = { projectId -> gitController.refreshGitAndTree(projectId) }
    )

    init {
        viewModelScope.launch {
            container.preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { it.copy(preferences = prefs) }
            }
        }
        viewModelScope.launch {
            container.wirelessAdbManager.state.collect { adb ->
                _uiState.update {
                    it.copy(
                        wirelessAdb = WirelessAdbSummary(
                            statusLabel = adb.status.label,
                            isConnected = adb.status == id.narutama.devkit.core.runtimetermux.adb.WirelessAdbConnectionStatus.CONNECTED,
                            isPaired = adb.isPaired,
                            discoveredPairingPort = adb.discoveredPairingPort,
                            discoveredConnectPort = adb.discoveredConnectPort,
                            connectedEndpoint = adb.connectedEndpoint,
                            lastMessage = adb.lastMessage
                        )
                    )
                }
            }
        }
        thermalListener = telemetryReader.registerThermalListener {
            _uiState.update { it.copy(telemetry = telemetryReader.readDeviceTelemetry()) }
        }
        viewModelScope.launch {
            container.builds.state.collect { build ->
                _uiState.update { current ->
                    val resetAiFixes = build.snapshot?.status == JobStatus.SUCCEEDED &&
                        build.snapshot.projectId == current.activeProject?.id
                    current.copy(
                        activeJob = build.snapshot,
                        activeBuildProjectName = build.projectName,
                        queuedBuilds = build.pending,
                        jobEvents = build.events,
                        buildPhaseProgress = build.phaseProgress,
                        artifacts = build.artifacts?.takeIf { build.snapshot?.projectId == current.activeProject?.id }
                            ?: current.artifacts,
                        aiFixIterationsUsed = if (resetAiFixes) 0 else current.aiFixIterationsUsed
                    )
                }
                build.message?.let { message ->
                    postMessage(message)
                    container.builds.consumeMessage(message)
                }
            }
        }
        viewModelScope.launch {
            container.builds.state.map { build ->
                build.snapshot?.takeIf { it.task == BuildTask.SYNC_PROJECT && it.status.isTerminal }
            }.distinctUntilChanged().collect { job ->
                val project = _uiState.value.activeProject
                if (project != null && project.id == job?.projectId) loadBuildModel(project)
            }
        }
        viewModelScope.launch {
            container.builds.state.collect { build ->
                val finished = build.readyToInstall.firstOrNull() ?: return@collect
                _debugApkInstall.first { it == null }
                try {
                    prepareDebugInstall(finished.snapshot, finished.artifacts)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    postMessage(e.message ?: "Debug APK could not be staged.")
                }
                container.builds.consumeInstaller(finished.snapshot.id)
            }
        }
        startWorkspaceRuntime()
    }

    fun startWorkspaceRuntime() {
        if (_uiState.value.isReady || runtimeStartup?.isActive == true) return
        runtimeStartup = viewModelScope.launch {
            _uiState.update { it.copy(runtimeStartupError = null) }
            loadInitialState()
        }
    }

    private suspend fun loadInitialState() {
        runCatching {
            container.prepareRuntime { progress ->
                _uiState.update { it.copy(runtimeStartupProgress = progress) }
            }
            val projects = backend.listProjects()
            val profiles = backend.listProfiles()
            val capabilities = backend.capabilities()
            val comps = backend.listComponents()
            val agents = backend.listAgents()
            val doctor = backend.doctor()
            val artifacts = backend.listArtifacts()

            val targetProject = _uiState.value.activeProject
                ?.let { curr -> projects.firstOrNull { it.id == curr.id } }

            _uiState.update { st ->
                st.withWorkspace(targetProject).copy(
                    isReady = true,
                    telemetry = telemetryReader.readDeviceTelemetry(),
                    projects = projects,
                    profiles = profiles,
                    buildJdkVersions = capabilities.buildJdkVersions,
                    activeRuntimeMode = capabilities.runtimeMode,
                    components = comps,
                    agents = agents,
                    doctorReport = doctor,
                    artifacts = artifacts
                )
            }
        }.onFailure { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            android.util.Log.e("NarutamaRuntime", "Unable to initialize embedded runtime", err)
            _uiState.update { it.copy(runtimeStartupError = err.message ?: "Could not start the Android runtime.") }
        }
    }

    fun navigateTo(destination: TopLevelDestination) {
        _uiState.update { it.copy(currentDestination = destination) }
    }

    fun consumeRequestedWorkspaceTab() {
        _uiState.update { it.copy(requestedWorkspaceTab = null) }
    }

    fun notifyCopied(label: String) = postMessage("Copied $label to clipboard.")

    fun dismissMessage() {
        _uiState.update { it.copy(statusSnackbarMessage = null) }
    }

    private fun postMessage(msg: String) {
        _uiState.update { it.copy(statusSnackbarMessage = msg) }
    }

    fun openProjectInIde(project: Project, initialTab: WorkspacePhoneTab? = null) {
        viewModelScope.launch {
            _uiState.update {
                it.withWorkspace(project).copy(
                    currentDestination = TopLevelDestination.WORKSPACE,
                    requestedWorkspaceTab = initialTab
                )
            }
            loadWorkspaceForProject(project, openMainFile = true)
        }
    }

    private fun DevKitUiState.withWorkspace(project: Project?): DevKitUiState {
        if (activeProject?.id == project?.id) return copy(activeProject = project)
        gitController.onProjectSwitched()
        val (restoredTabs, restoredActivePath) = editorController.stashAndRestoreForProjectSwitch(
            previousProjectId = activeProject?.id,
            previousTabs = openEditorTabs,
            previousActivePath = activeEditorTabPath,
            nextProjectId = project?.id
        )
        return copy(
            activeProject = project,
            buildModel = null,
            runTarget = null,
            workspaceFilesFlat = emptyList(),
            openEditorTabs = restoredTabs,
            activeEditorTabPath = restoredActivePath,
            pendingCloseTabPath = null,
            diskVersionToReview = null,
            aiFixIterationsUsed = 0,
            terminalSessions = emptyList(),
            activeTerminalId = null,
            terminalRenderedLines = emptyList(),
            terminalPlainTranscript = "",
            gitStatus = null,
            gitDiff = null,
            gitBranches = null,
            gitRemoteBranches = null,
            gitRemoteBranchesLoading = false,
            gitCommits = emptyList(),
            searchResults = emptyList(),
            searchInProgress = false,
            logcatLines = emptyList()
        )
    }

    private suspend fun loadWorkspaceForProject(project: Project, openMainFile: Boolean) {
        val flatFiles = backend.listFiles(project.id, "", recursive = true)
        val gitSt = backend.gitStatus(project.id)
        val gitDf = backend.gitDiff(project.id)
        val gitBr = runCatching { backend.gitBranches(project.id) }.getOrNull()
        val gitLg = runCatching { backend.gitLog(project.id, 25) }.getOrDefault(emptyList())
        val projArtifacts = backend.listArtifacts(project.id)
        val sessions = backend.listTerminalSessions(project.id)

        _uiState.update {
            if (it.activeProject?.id != project.id) it else it.copy(
                workspaceFilesFlat = flatFiles,
                gitStatus = gitSt,
                gitDiff = gitDf,
                gitBranches = gitBr,
                gitCommits = gitLg,
                artifacts = projArtifacts,
                terminalSessions = sessions
            )
        }
        if (_uiState.value.activeProject?.id != project.id) return
        loadBuildModel(project)
        if (_uiState.value.activeProject?.id != project.id) return

        if (openMainFile) {
            editorController.restoreOrOpenDefaultTabs(project, flatFiles)
        }

        if (_uiState.value.activeTerminalId == null) {
            sessions.firstOrNull {
                it.state == TerminalSessionState.RUNNING || it.state == TerminalSessionState.DETACHED
            }?.let { selectTerminalSession(it.id) }
        }
    }

    fun openFileTab(relativePath: String) = editorController.openFileTab(relativePath)
    fun closeFileTab(relativePath: String) = editorController.closeFileTab(relativePath)
    fun cancelCloseFileTab() = editorController.cancelCloseFileTab()
    fun confirmCloseFileTab(save: Boolean) = editorController.confirmCloseFileTab(save)
    fun editTabContent(relativePath: String, newContent: String) = editorController.editTabContent(relativePath, newContent)
    fun saveActiveFile() = editorController.saveActiveFile()
    fun reviewDiskVersion(relativePath: String) = editorController.reviewDiskVersion(relativePath)
    fun dismissDiskVersion() = editorController.dismissDiskVersion()
    fun useReviewedDiskRevision() = editorController.useReviewedDiskRevision()
    fun saveConflictDraftAsCopy() = editorController.saveConflictDraftAsCopy()
    fun reloadTabFromDisk(relativePath: String) = editorController.reloadTabFromDisk(relativePath)
    fun createNewWorkspaceFile(relativePath: String) = editorController.createNewWorkspaceFile(relativePath)
    fun createNewWorkspaceFolder(relativePath: String) = editorController.createNewWorkspaceFolder(relativePath)
    fun renameWorkspaceFile(fromPath: String, toPath: String) = editorController.renameWorkspaceFile(fromPath, toPath)
    fun searchInFiles(query: String, caseSensitive: Boolean) = editorController.searchInFiles(query, caseSensitive)
    fun deleteWorkspaceFile(relativePath: String) = editorController.deleteWorkspaceFile(relativePath)

    fun createGitCheckpoint() = gitController.createGitCheckpoint()
    fun recoverGitCheckpoint(refName: String) = gitController.recoverGitCheckpoint(refName)
    fun acceptGitHunk(patch: String) = gitController.acceptGitHunk(patch)
    fun discardGitHunk(patch: String) = gitController.discardGitHunk(patch)
    fun stashSaveGit() = gitController.stashSaveGit()
    fun stashPopGit() = gitController.stashPopGit()
    fun unshallowGit() = gitController.unshallowGit()
    fun resolveGitConflict(relativePath: String, keepOurs: Boolean) = gitController.resolveGitConflict(relativePath, keepOurs)
    fun ensureEd25519SshKey() = gitController.ensureEd25519SshKey()
    fun refreshGit() = gitController.refreshGit()
    fun stageGitFile(relativePath: String) = gitController.stageGitFile(relativePath)
    fun unstageGitFile(relativePath: String) = gitController.unstageGitFile(relativePath)
    fun discardGitFile(relativePath: String) = gitController.discardGitFile(relativePath)
    fun checkoutGitBranch(branch: String, create: Boolean) = gitController.checkoutGitBranch(branch, create)
    fun checkoutGitRemoteBranch(branch: GitRemoteBranch) = gitController.checkoutGitRemoteBranch(branch)
    fun loadGitRemoteBranches() = gitController.loadGitRemoteBranches()
    fun pullGit() = gitController.pullGit()
    fun pushGit() = gitController.pushGit()
    fun stageAllGit() = gitController.stageAllGit()
    fun commitGit(message: String) = gitController.commitGit(message)

    fun createTemplateProject(name: String, pkg: String, tpl: ProjectTemplate) {
        viewModelScope.launch {
            runCatching {
                val created = backend.createTemplateProject(name, pkg, tpl, "agp90-api36-arm64")
                val projects = backend.listProjects()
                _uiState.update { it.copy(projects = projects) }
                openProjectInIde(created)
                postMessage("Created workspace '${created.displayName}'.")
            }.onFailure { postMessage(it.message ?: "Failed to create template project.") }
        }
    }

    private data class CloneRequest(val name: String, val url: String, val branch: String?, val shallow: Boolean)

    private class PendingGitLabClone(val request: CloneRequest, val authorization: GitLabAuthorization)

    fun cloneHttpsProject(name: String, url: String, branch: String?, accessToken: String?, shallow: Boolean = true) {
        if (_uiState.value.cloneInProgress || pendingGitLabClone != null) return
        val request = CloneRequest(name, url, branch, shallow)
        _uiState.update { it.copy(cloneInProgress = true, cloneError = null) }
        viewModelScope.launch {
            try {
                performClone(request, accessToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DevKitException.GitAuthenticationRequiredException) {
                if (!accessToken.isNullOrBlank() || !beginGitLabCloneSignIn(request)) {
                    _uiState.update { it.copy(cloneError = e.message) }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(cloneError = e.message ?: "Clone failed.") }
            } finally {
                _uiState.update { it.copy(cloneInProgress = false) }
            }
        }
    }

    private suspend fun performClone(request: CloneRequest, accessToken: String?) {
        val cloned = backend.cloneHttpsProject(
            request.name, request.url, "agp90-api36-arm64", request.branch, accessToken, request.shallow
        )
        val projects = backend.listProjects()
        _uiState.update { it.copy(projects = projects) }
        openProjectInIde(cloned)
        postMessage("Cloned '${cloned.displayName}' in Read-Only Untrusted mode (SEC-01).")
    }

    private fun beginGitLabCloneSignIn(request: CloneRequest): Boolean {
        val remote = runCatching { URI(request.url) }.getOrNull() ?: return false
        if (!remote.scheme.equals("https", ignoreCase = true) || !remote.host.equals("gitlab.com", ignoreCase = true) ||
            remote.rawUserInfo != null || (remote.port != -1 && remote.port != 443)
        ) return false
        val authorization = container.gitBrowserAuth.beginGitLabAuthorization() ?: return false
        pendingGitLabClone = PendingGitLabClone(request, authorization)
        _uiState.update { it.copy(gitLabCloneSignInPending = true) }
        try {
            appContext.startActivity(Intent(Intent.ACTION_VIEW, authorization.browserUrl.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: android.content.ActivityNotFoundException) {
            pendingGitLabClone = null
            _uiState.update { it.copy(gitLabCloneSignInPending = false, cloneError = "Could not open a browser for GitLab sign-in.") }
        }
        return true
    }

    fun completeGitLabCloneSignIn(callback: String) {
        val pending = pendingGitLabClone ?: return
        if (!pending.authorization.acceptsCallback(callback)) return
        pendingGitLabClone = null
        _uiState.update { it.copy(gitLabCloneSignInPending = false, cloneInProgress = true, cloneError = null) }
        viewModelScope.launch {
            try {
                container.gitBrowserAuth.completeGitLabAuthorization(pending.authorization, callback)
                performClone(pending.request, accessToken = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(cloneError = e.message ?: "GitLab sign-in failed.") }
            } finally {
                _uiState.update { it.copy(cloneInProgress = false) }
            }
        }
    }

    fun resetCloneError() {
        pendingGitLabClone = null
        _uiState.update { it.copy(cloneError = null, gitLabCloneSignInPending = false) }
    }

    fun prepareProjectZipExport(project: Project) {
        pendingProjectForSafExport = project
    }

    fun exportProjectZipToUri(uri: Uri) {
        val project = pendingProjectForSafExport ?: _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val root = container.projectStorage.workspaceRoot(project)
                val out = appContext.contentResolver.openOutputStream(uri) ?: error("Cannot write destination URI.")
                out.use {
                    val summary = container.exportAndInstaller.exportProjectZipToStream(
                        projectRoot = root,
                        outputStream = it,
                        includeExcludedSecrets = false
                    )
                    postMessage("Exported ${summary.exportedFileCount} files (${summary.excludedSecretOrCacheCount} secret/cache files excluded).")
                }
            }.onFailure { postMessage("Export failed: ${it.message}") }
        }
    }

    fun setProjectTrust(project: Project, trustState: TrustState) {
        viewModelScope.launch {
            val updated = try {
                backend.setProjectTrust(project.id, trustState)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not update project trust.")
                return@launch
            }
            val projects = backend.listProjects()
            _uiState.update { st ->
                st.copy(
                    projects = projects,
                    activeProject = if (st.activeProject?.id == updated.id) updated else st.activeProject
                )
            }
            if (_uiState.value.activeProject?.id == updated.id) {
                runCatching { loadWorkspaceForProject(updated, openMainFile = false) }
                    .onFailure { postMessage(it.message ?: "Refresh workspace to see updated permissions.") }
            }
            postMessage("Trust state for '${updated.displayName}' set to ${trustState.label}.")
        }
    }

    fun renameProject(project: Project, newName: String) {
        viewModelScope.launch {
            runCatching {
                val updated = backend.renameProject(project.id, newName)
                val projects = backend.listProjects()
                _uiState.update { st ->
                    st.copy(
                        projects = projects,
                        activeProject = if (st.activeProject?.id == updated.id) updated else st.activeProject
                    )
                }
                postMessage("Renamed workspace to '${updated.displayName}'.")
            }.onFailure { postMessage("Rename failed: ${it.message}") }
        }
    }

    fun importProjectZip(uri: Uri) {
        viewModelScope.launch {
            try {
                val project = container.projectStorage.importZip(uri)
                val projects = backend.listProjects()
                _uiState.update { it.copy(projects = projects) }
                openProjectInIde(project)
                postMessage("Imported '${project.displayName}' from ZIP in Read-Only mode.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not import the selected ZIP archive.")
            }
        }
    }

    fun deleteProject(project: Project, deleteFiles: Boolean) {
        viewModelScope.launch {
            backend.deleteProject(project.id, deleteFiles)
            val projects = backend.listProjects()
            _uiState.update { st ->
                val next = st.activeProject?.takeUnless { it.id == project.id } ?: projects.firstOrNull()
                st.withWorkspace(next).copy(projects = projects)
            }
            editorController.removeProjectEditor(project.id)
            _uiState.value.activeProject?.let { loadWorkspaceForProject(it, openMainFile = true) }
            postMessage("Removed '${project.displayName}'.")
        }
    }

    private suspend fun loadBuildModel(project: Project): ProjectBuildModel? {
        val model = try {
            backend.projectBuildModel(project.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return _uiState.value.takeIf { it.activeProject?.id == project.id }?.buildModel
        }
        _uiState.update {
            if (it.activeProject?.id == project.id) it.copy(buildModel = model, runTarget = model?.let { resolveRunTarget(it, runTargets.getString(project.id, null)) })
            else it
        }
        return model
    }

    fun selectRunTarget(target: RunTarget) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val model = state.buildModel ?: return
        if (model.stale || target !in debugTargets(model)) return
        runTargets.edit { putString(project.id, "${target.module}/${target.variant}") }
        _uiState.update { it.copy(runTarget = target) }
    }

    fun runDebug() = runBuildTask(BuildTask.ASSEMBLE_DEBUG, launchOnSuccess = true)

    fun runBuildTask(
        task: BuildTask,
        offline: Boolean = false,
        targetProject: Project? = null,
        launchOnSuccess: Boolean = false,
        signing: BuildSigning? = null
    ) {
        val proj = targetProject ?: _uiState.value.activeProject ?: return
        if (proj.trustState != TrustState.TRUSTED_EXECUTION) {
            postMessage("Trust this project before running Gradle.")
            return
        }
        viewModelScope.launch {
            try {
                if (!editorController.flushDirtyTabsForBuild(proj.id)) return@launch
                val model = loadBuildModel(proj)
                val target = model?.let { resolveRunTarget(it, runTargets.getString(proj.id, null)) }
                if (task != BuildTask.SYNC_PROJECT && model != null) {
                    if (model.stale) {
                        postMessage("Gradle configuration changed. Sync the project before building.")
                        return@launch
                    }
                    if (launchOnSuccess && !model.synced && proj.templateId in setOf("git-clone", "folder-import", "imported-zip")) {
                        postMessage(model.issues.firstOrNull() ?: "Sync the imported project in Build before running.")
                        return@launch
                    }
                    if (launchOnSuccess && model.synced && target == null) {
                        postMessage("Select a debuggable module and variant in Build before running.")
                        return@launch
                    }
                }
                container.builds.enqueue(proj, task, offline, launchOnSuccess, signing, target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not prepare the build.")
            }
        }
    }

    fun runCustomGradleTask(customTask: String, offline: Boolean = false) {
        val proj = _uiState.value.activeProject ?: return
        if (proj.trustState != TrustState.TRUSTED_EXECUTION) {
            postMessage("Trust this project before running Gradle.")
            return
        }
        viewModelScope.launch {
            container.builds.enqueue(proj, BuildTask.CUSTOM, offline, install = false, signing = null, target = null, customTask = customTask)
        }
    }

    fun startAiForDiagnostic() {
        val state = _uiState.value
        val candidate = state.agents.firstOrNull {
            it.installerState == InstallerState.READY && it.agentId != AgentId.SHELL
        }?.agentId ?: AgentId.OPENAI_COMPATIBLE
        _uiState.update { it.copy(requestedWorkspaceTab = WorkspacePhoneTab.TERMINAL) }
        startTerminalForAgent(candidate)
    }

    fun refreshLogcat() {
        val project = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val lines = if (container.wirelessAdbManager.isConnected()) {
                container.wirelessAdbManager.readTargetLogcat(project.packageName, maxLines = 250)
                    .getOrElse { listOf(it.message ?: "Target Logcat unavailable.") }
            } else {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "250", "--pid=${android.os.Process.myPid()}")
                            .redirectErrorStream(true).start()
                        val output = proc.inputStream.bufferedReader().useLines { rows ->
                            rows.map(SecretRedactor::redact).toList()
                        }
                        proc.waitFor()
                        listOf("Narutama IDE logs only. Connect Wireless ADB for target logs.") + output
                    }.getOrElse { listOf("Logcat unavailable on this device: ${it.message}") }
                }
            }
            _uiState.update { if (it.activeProject?.id == project.id) it.copy(logcatLines = lines) else it }
        }
    }

    fun startWirelessAdbDiscovery() {
        container.wirelessAdbManager.startDiscovery()
    }

    fun openWirelessAdbPairingNotification() {
        container.wirelessAdbManager.startDiscovery()
        WirelessAdbPairingNotification.showPairingPromptAndOpenDevOptions(
            context = appContext,
            discoveredPort = container.wirelessAdbManager.state.value.discoveredPairingPort
        )
    }

    fun pairWirelessAdb(code: String, port: Int?) {
        viewModelScope.launch {
            val res = container.wirelessAdbManager.pair(code, port)
            postMessage(res.getOrElse { it.message ?: "Wireless ADB pairing failed" })
        }
    }

    fun connectWirelessAdb(port: Int?) {
        viewModelScope.launch {
            val res = container.wirelessAdbManager.connect(port)
            postMessage(res.map { "Connected to Wireless ADB ($it)" }.getOrElse { it.message ?: "Wireless ADB connect failed" })
        }
    }

    fun disconnectWirelessAdb() {
        viewModelScope.launch(Dispatchers.IO) {
            container.wirelessAdbManager.disconnect()
            postMessage("Wireless ADB disconnected.")
        }
    }

    val hasEmulatorPreview by lazy { appContext.assets.list("emudroidlite")?.contains("emudroid.wasm") == true }
    private var previewJob: Job? = null

    fun previewApk(artifact: Artifact) {
        if (!hasEmulatorPreview || previewJob?.isActive == true) return
        previewJob = viewModelScope.launch {
            var staged: File? = null
            try {
                val apk = withContext(Dispatchers.IO) {
                    val file = stageApk(artifact)
                    staged = file
                    verifyStagedApk(file, artifact)
                    val info = appContext.packageManager.getPackageArchiveInfo(file.path, 0)
                    val minSdk = info?.applicationInfo?.minSdkVersion ?: error("Cannot read APK manifest.")
                    require(minSdk <= 30) { "APK needs API $minSdk. EmuDroid Lite supports API 30." }
                    file
                }
                appContext.startActivity(Intent(appContext, EmulatorPreviewActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(EmulatorPreviewActivity.APK_NAME, apk.name)
                })
                staged = null // The activity now owns the temporary file.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("EmuDroid Lite preview failed: ${e.message}")
            } finally {
                staged?.delete()
            }
        }
    }

    fun runArtifactViaAdb(artifact: Artifact) {
        if (!container.wirelessAdbManager.isConnected()) {
            installArtifactApk(artifact)
            return
        }
        viewModelScope.launch {
            try {
                val message = withContext(Dispatchers.IO) {
                    val staged = stageApk(artifact)
                    try {
                        verifyStagedApk(staged, artifact)
                        val pkg = readArchivePackageName(staged) ?: error("Cannot read APK package.")
                        container.wirelessAdbManager.installAndLaunchApk(staged, pkg).getOrThrow()
                    } finally {
                        staged.delete()
                    }
                }
                postMessage(message)
                refreshLogcat()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Wireless ADB run failed: ${e.message}")
            }
        }
    }

    private suspend fun stageApk(artifact: Artifact): File {
        val directory = File(appContext.cacheDir, "staged_apks").apply { mkdirs() }
        val staged = File.createTempFile("install-", ".apk", directory)
        try {
            return backend.stageArtifactToLocalFile(artifact.id, staged)
        } catch (e: Exception) {
            staged.delete()
            throw e
        }
    }

    fun clearLogcat() {
        _uiState.update { it.copy(logcatLines = emptyList()) }
    }

    fun setUseGradleDaemon(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setUseGradleDaemon(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setHapticsEnabled(enabled) }
    }

    fun exportDiagnosticsToUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val st = _uiState.value
                val report = buildString {
                    appendLine("# Narutama Android DevKit — Sanitized Support Bundle")
                    appendLine("Device: ${st.telemetry.deviceModel} (${st.telemetry.androidRelease}, API ${st.telemetry.sdkInt})")
                    appendLine("ABI: ${st.telemetry.hostAbi} | RAM: ${st.telemetry.availableRamMiB}/${st.telemetry.totalRamMiB} MiB | Disk: ${st.telemetry.freeStorageMiB} MiB | Thermal: ${st.telemetry.thermalStatusLabel}")
                    appendLine("Runtime Mode: ${st.activeRuntimeMode.label}")
                    appendLine()
                    appendLine("## Doctor Checks")
                    st.doctorReport?.checks?.forEach { ch ->
                        appendLine("- [${ch.status}] ${ch.componentName}: ${ch.detectedVersion ?: "n/a"} — ${ch.sanitizedMessage}")
                    } ?: appendLine("- Doctor not run yet")
                    appendLine()
                    appendLine("## Recent Build Events (Last 100)")
                    st.jobEvents.takeLast(100).forEach { ev ->
                        appendLine("[${ev.stream}] ${ev.message}")
                    }
                }
                val sanitized = SecretRedactor.redact(report)
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(sanitized.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot write diagnostics file.")
                }
                postMessage("Exported sanitized diagnostics report.")
            }.onFailure { postMessage("Diagnostics export failed: ${it.message}") }
        }
    }

    fun removeQueuedBuild(id: String) = container.builds.remove(id)

    fun recoverBuildIfNeeded() = container.builds.recoverIfNeeded()

    fun selectGradleJdk(major: Int?) {
        viewModelScope.launch { container.preferencesRepository.selectGradleJdk(major) }
    }

    fun setBuildOffline(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setBuildOffline(enabled) }
    }

    fun clearAllCaches() {
        viewModelScope.launch {
            runCatching {
                val bridgeBytes = backend.clearCaches()
                val appBytes = container.clearAppSideCaches()
                val totalMiB = (bridgeBytes + appBytes) / (1024.0 * 1024.0)
                val telemetry = telemetryReader.readDeviceTelemetry()
                val doctor = runCatching { backend.doctor() }.getOrNull()
                _uiState.update { state ->
                    state.copy(
                        telemetry = telemetry,
                        doctorReport = doctor ?: state.doctorReport
                    )
                }
                val formatted = if (totalMiB >= 1.0) "%.1f MiB".format(totalMiB) else "${(bridgeBytes + appBytes) / 1024} KiB"
                postMessage("Cleared $formatted of Gradle, Maven, and temporary build caches.")
            }.onFailure { err ->
                postMessage("Clear cache failed: ${err.message}")
            }
        }
    }

    fun prepareProjectFolder(project: Project) { pendingProjectFolder = project }

    fun importProjectFolder(uri: Uri) {
        viewModelScope.launch {
            try {
                val project = container.projectStorage.importFolder(uri)
                val projects = backend.listProjects()
                _uiState.update { it.copy(projects = projects) }
                openProjectInIde(project)
                postMessage("Opened '${project.displayName}' from the selected folder.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not import the selected project folder.")
            }
        }
    }

    fun saveProjectFolder(uri: Uri?) {
        val project = pendingProjectFolder ?: return
        pendingProjectFolder = null
        if (uri == null) return
        viewModelScope.launch {
            runCatching { container.projectStorage.selectFolder(project, uri) }
                .onSuccess { postMessage("Project ZIP saved. Future build outputs will go into this folder.") }
                .onFailure { postMessage(it.message ?: "Could not save project to the selected folder.") }
        }
    }

    private suspend fun prepareDebugInstall(job: JobSnapshot, artifacts: List<Artifact>) {
        val candidates = artifacts.filter { artifact ->
            artifact.jobId == job.id.value && artifact.id in job.artifactIds &&
                artifact.isDirectlyInstallable && artifact.signatureVerified &&
                "androidTest" !in artifact.relativeRef.split('/') &&
                (job.variant?.let { artifact.variant == it } ?: artifact.variant.endsWith("debug", ignoreCase = true))
        }
        val apk = candidates.singleOrNull()
            ?: candidates.singleOrNull { "-universal-" in it.fileName }
        if (apk == null) {
            postMessage("No single debug APK to run. Check the APK outputs in Build.")
            return
        }

        _debugApkInstall.value = withContext(Dispatchers.IO) {
            val staged = stageApk(apk)
            try {
                val installer = container.exportAndInstaller.buildVerifiedApkInstallIntent(
                    staged, apk, "${appContext.packageName}.fileprovider", returnResult = true
                )
                val packageName = readArchivePackageName(staged) ?: error("Could not read the debug APK package.")
                DebugApkInstall(installer, packageName, staged)
            } catch (e: Exception) {
                staged.delete()
                throw e
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readArchivePackageName(apk: File): String? {
        val packageManager = appContext.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            packageManager.getPackageArchiveInfo(apk.path, 0)
        }
        return info?.packageName
    }

    fun finishDebugInstall(message: String? = null) {
        _debugApkInstall.value?.stagedFile?.delete()
        _debugApkInstall.value = null
        if (message != null) postMessage(message)
        refreshCompanionPacksAndAgents()
    }

    fun refreshCompanionPacksAndAgents() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val packs = CompanionToolingPackVerifier.discoverVerifiedPacks(
                    appContext,
                    container.companionPackKeyVault.readTrustedCertSha256Set()
                )
                container.currentRuntimeConfig()?.let { cfg ->
                    CompanionAgentLinker.syncLinks(cfg.toolchainRoot, cfg.nativeDir, packs)
                }
                val refreshedAgents = if (container.standaloneBackend.isInitialized()) {
                    backend.listAgents()
                } else {
                    _uiState.value.agents
                }
                _uiState.update { state ->
                    val cleanedStates = state.agentPackInstallStates.filterKeys { id ->
                        refreshedAgents.none { it.agentId == id && it.installerState == InstallerState.READY } ||
                            state.agentPackInstallStates[id]?.isWorking == true
                    }
                    state.copy(
                        companionPacks = packs,
                        agents = refreshedAgents,
                        agentPackInstallStates = cleanedStates
                    )
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun downloadAndInstallAgentPack(agentId: AgentId) {
        if (agentPackJobs[agentId]?.isActive == true) return
        val job = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    agentPackInstallStates = state.agentPackInstallStates + (
                        agentId to AgentPackInstallState(agentId, "Preparing runtime", null, null, null, true)
                    )
                )
            }
            try {
                container.prepareRuntime()
                val cfg = container.currentRuntimeConfig()
                    ?: error("Standalone runtime is not ready yet.")
                val result = container.agentPackBuilder.downloadAndBuildApk(agentId, cfg) { progress ->
                    _uiState.update { state ->
                        state.copy(agentPackInstallStates = state.agentPackInstallStates + (agentId to progress))
                    }
                }
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    result.signedApkFile
                )
                val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = contentUri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                }
                _uiState.update { state ->
                    state.copy(agentPackInstallStates = state.agentPackInstallStates - agentId)
                }
                _debugApkInstall.value = DebugApkInstall(installIntent, result.packageName, result.signedApkFile)
            } catch (cancelled: CancellationException) {
                _uiState.update { state ->
                    state.copy(agentPackInstallStates = state.agentPackInstallStates - agentId)
                }
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { state ->
                    state.copy(
                        agentPackInstallStates = state.agentPackInstallStates + (
                            agentId to AgentPackInstallState(
                                agentId = agentId,
                                phaseLabel = "Failed",
                                error = e.message ?: "Could not build companion APK.",
                                isWorking = false
                            )
                        )
                    )
                }
            } finally {
                agentPackJobs.remove(agentId)
            }
        }
        agentPackJobs[agentId] = job
    }

    fun cancelAgentPackDownload(agentId: AgentId) {
        agentPackJobs.remove(agentId)?.cancel()
        _uiState.update { state ->
            state.copy(agentPackInstallStates = state.agentPackInstallStates - agentId)
        }
    }

    fun uninstallAgentPack(agentId: AgentId) {
        val packageName = AgentPackCatalog.packageNameFor(agentId) ?: return
        val intent = Intent(Intent.ACTION_DELETE, "package:$packageName".toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        _platformIntents.tryEmit(intent)
    }

    fun cancelBuildJob(jobId: JobId) {
        viewModelScope.launch {
            runCatching {
                container.builds.cancel(jobId)
            }
        }
    }

    fun sendRedactedDiagnosticToAi(job: JobId, session: TerminalId, prompt: String) =
        terminalController.sendRedactedDiagnosticToAi(job, session, prompt)

    fun installArtifactApk(artifact: Artifact) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val staged = stageApk(artifact)
                try {
                    val intent = container.exportAndInstaller.buildVerifiedApkInstallIntent(
                        staged, artifact, "${appContext.packageName}.fileprovider"
                    )
                    if (!_platformIntents.tryEmit(intent)) staged.delete()
                } catch (e: Exception) {
                    staged.delete()
                    throw e
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("APK install handoff failed: ${e.message}")
            }
        }
    }

    fun prepareArtifactSafExport(artifact: Artifact) {
        pendingArtifactForSafExport = artifact
    }

    fun exportStagedArtifactToUri(uri: Uri) {
        val art = pendingArtifactForSafExport ?: return
        viewModelScope.launch {
            runCatching {
                val tmp = File(appContext.cacheDir, "export_${art.fileName}")
                backend.stageArtifactToLocalFile(art.id, tmp)
                appContext.contentResolver.openOutputStream(uri)?.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                }
                tmp.delete()
                postMessage("Exported verified ${art.fileName} (SHA-256 ${art.sha256.take(12)}…).")
            }.onFailure { postMessage("Artifact export failed: ${it.message}") }
        }
    }

    fun startTerminalForAgent(agentId: AgentId) = terminalController.startTerminalForAgent(agentId)
    fun dismissPendingAgentDownload() = terminalController.dismissPendingAgentDownload()
    fun confirmPendingAgentDownload() = terminalController.confirmPendingAgentDownload()
    fun configureOpenAiAgent() = terminalController.configureOpenAiAgent()
    fun dismissOpenAiAgentSetup() = terminalController.dismissOpenAiAgentSetup()
    fun saveOpenAiAgentSetup(baseUrl: String, model: String, apiKey: String) =
        terminalController.saveOpenAiAgentSetup(baseUrl, model, apiKey)
    fun selectTerminalSession(id: TerminalId) = terminalController.selectTerminalSession(id)
    fun sendTerminalBytes(bytes: ByteArray) = terminalController.sendTerminalBytes(bytes)
    fun resizeActiveTerminal(cols: Int, rows: Int) = terminalController.resizeActiveTerminal(cols, rows)
    fun stopTerminalSession(id: TerminalId) = terminalController.stopTerminalSession(id)

    fun runDoctor() {
        viewModelScope.launch {
            runCatching {
                val rep = backend.doctor()
                _uiState.update { it.copy(doctorReport = rep, telemetry = telemetryReader.readDeviceTelemetry()) }
                postMessage("Doctor executable probe completed.")
            }.onFailure { postMessage("Doctor failed: ${it.message}") }
        }
    }

    fun installOrRepairComponent(componentId: String) {
        viewModelScope.launch {
            runCatching {
                backend.installOrRepairComponent(componentId)
                _uiState.update { it.copy(components = backend.listComponents()) }
                postMessage("Toolchain component '$componentId' verified ready.")
            }.onFailure { postMessage("Install failed: ${it.message}") }
        }
    }

    fun setThemeMode(mode: DevKitThemeMode) {
        viewModelScope.launch { container.preferencesRepository.setThemeMode(mode) }
    }

    fun updateEditorPrefs(fontSp: Int, tabSpaces: Int, wordWrap: Boolean) {
        viewModelScope.launch { container.preferencesRepository.updateEditorSettings(fontSp, tabSpaces, wordWrap) }
    }

    fun updateTerminalPrefs(fontSp: Int, scrollback: Int, showBar: Boolean) {
        viewModelScope.launch { container.preferencesRepository.updateTerminalSettings(fontSp, scrollback, showBar) }
    }

    fun updateResourcePrefs(lowRes: Boolean, heapMiB: Int, workers: Int) {
        viewModelScope.launch { container.preferencesRepository.updateResourceBudget(lowRes, heapMiB, workers) }
    }

    fun setLowResourceMode(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setLowResourceMode(enabled) }
    }

    fun selectExtremeResourceMode() {
        viewModelScope.launch { container.preferencesRepository.selectExtremeResourceMode() }
    }

    fun setLocalAnalytics(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setLocalAnalyticsOptIn(enabled) }
    }

    fun toggleMcpServer(enabled: Boolean) {
        if (enabled) {
            val info = localMcpServer.start()
            _uiState.update { it.copy(mcpServerEnabled = info.active, mcpEndpointUrl = info.url) }
            postMessage("Local MCP/ACP Workspace Broker started on ${info.url}")
        } else {
            localMcpServer.stop()
            _uiState.update { it.copy(mcpServerEnabled = false, mcpEndpointUrl = "") }
            postMessage("Local MCP/ACP Workspace Broker stopped.")
        }
    }

    fun refreshOpenTabSymbols() = editorController.refreshOpenTabSymbols()

    override fun onCleared() {
        super.onCleared()
        localMcpServer.stop()
        thermalListener?.let { telemetryReader.unregisterThermalListener(it) }
        container.wirelessAdbManager.stopDiscovery()
        terminalController.closeAll()
    }

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: androidx.lifecycle.viewmodel.CreationExtras): T {
                val app = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as NarutamaApplication
                return DevKitMainViewModel(app.applicationContext, app.container) as T
            }
        }
    }
}

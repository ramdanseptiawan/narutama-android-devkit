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
    private val editorWrites = Mutex()
    private val diagnosticWrites = Mutex()
    private val terminalAttaches = Mutex()
    private var runtimeStartup: Job? = null
    private var ptyRefreshJob: Job? = null
    private var searchJob: Job? = null
    private var pendingGitLabClone: PendingGitLabClone? = null
    private var remoteBranchRequest = 0
    private var branchCheckout: Job? = null
    private var thermalListener: android.os.PowerManager.OnThermalStatusChangedListener? = null
    private val projectSymbolIndex = ProjectSymbolIndex()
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
            val packs = runCatching { CompanionToolingPackVerifier.discoverVerifiedPacks(appContext) }.getOrDefault(emptyList())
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

    private val terminalBuffers = ConcurrentHashMap<String, VtAnsiTerminalBuffer>()
    private val activeConnections = ConcurrentHashMap<String, TerminalConnection>()
    private data class ProjectEditor(val tabs: List<OpenEditorTab>, val activePath: String?)
    private val inactiveProjectEditors = mutableMapOf<String, ProjectEditor>()
    private var openFileJob: Job? = null
    private var pendingArtifactForSafExport: Artifact? = null
    private var pendingProjectForSafExport: Project? = null
    private var pendingProjectFolder: Project? = null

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
        openFileJob?.cancel()
        remoteBranchRequest += 1
        activeProject?.let { inactiveProjectEditors[it.id] = ProjectEditor(openEditorTabs, activeEditorTabPath) }
        val editor = project?.let { inactiveProjectEditors.remove(it.id) }
        return copy(
            activeProject = project,
            buildModel = null,
            runTarget = null,
            workspaceFilesFlat = emptyList(),
            openEditorTabs = editor?.tabs.orEmpty(),
            activeEditorTabPath = editor?.activePath,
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

    private fun updateEditorTabs(projectId: String, transform: (List<OpenEditorTab>) -> List<OpenEditorTab>) {
        if (_uiState.value.activeProject?.id == projectId) {
            _uiState.update { it.copy(openEditorTabs = transform(it.openEditorTabs)) }
        } else {
            inactiveProjectEditors[projectId]?.let { editor ->
                val tabs = transform(editor.tabs)
                val activePath = editor.activePath?.takeIf { path -> tabs.any { it.relativePath == path } }
                inactiveProjectEditors[projectId] = ProjectEditor(tabs, activePath ?: tabs.lastOrNull()?.relativePath)
            }
        }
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

        if (openMainFile && openFileJob?.isActive != true && _uiState.value.openEditorTabs.isEmpty()) {
            val existingPaths = flatFiles.filterNot { it.isDirectory }.mapTo(mutableSetOf()) { it.relativePath }
            val restoredPaths = savedTabPrefs.getString(project.id, null)
                ?.split('\n')
                ?.filter { it.isNotBlank() && it in existingPaths }
                .orEmpty()
            if (restoredPaths.isNotEmpty()) {
                restoredPaths.take(6).forEach { openFileTab(it) }
            } else {
                val defaultFile = flatFiles.firstOrNull { !it.isDirectory && (it.name == "MainActivity.kt" || it.name == "MainActivity.java") }
                    ?: flatFiles.firstOrNull { !it.isDirectory && it.name == "README.md" }
                    ?: flatFiles.firstOrNull { !it.isDirectory }
                if (defaultFile != null) {
                    openFileTab(defaultFile.relativePath)
                }
            }
        }

        if (_uiState.value.activeTerminalId == null) {
            sessions.firstOrNull {
                it.state == TerminalSessionState.RUNNING || it.state == TerminalSessionState.DETACHED
            }?.let { selectTerminalSession(it.id) }
        }
    }

    fun openFileTab(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        openFileJob?.cancel()
        val existing = _uiState.value.openEditorTabs.firstOrNull { it.relativePath == relativePath }
        if (existing != null) {
            _uiState.update { it.copy(activeEditorTabPath = relativePath) }
            return
        }
        openFileJob = viewModelScope.launch {
            try {
                val tab = editorWrites.withLock {
                    val snap = backend.readFile(proj.id, relativePath)
                    val readOnly = snap.isReadOnlyLargeFile || snap.isBinary
                    val draft = container.database.readEditorDraft(proj.id, snap.relativePath)
                        ?.takeIf { it.draftContent != snap.content }
                    OpenEditorTab(
                        relativePath = snap.relativePath,
                        content = draft?.draftContent ?: snap.content,
                        baseRevision = draft?.baseRevision ?: snap.revision,
                        isDirty = draft != null,
                        isReadOnly = readOnly,
                        conflictExternalRevision = draft?.let { snap.revision.takeIf { revision -> revision != it.baseRevision } }
                    )
                }
                _uiState.update {
                    if (it.activeProject?.id != proj.id) it else {
                        val updatedTabs = it.openEditorTabs + tab
                        savedTabPrefs.edit { putString(proj.id, updatedTabs.joinToString("\n") { t -> t.relativePath }) }
                        it.copy(
                            openEditorTabs = updatedTabs,
                            activeEditorTabPath = tab.relativePath
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.activeProject?.id == proj.id) postMessage("Open file error: ${e.message}")
            }
        }
    }

    fun closeFileTab(relativePath: String) {
        val tab = _uiState.value.openEditorTabs.firstOrNull { it.relativePath == relativePath } ?: return
        if (tab.isDirty) {
            _uiState.update { it.copy(pendingCloseTabPath = relativePath) }
        } else {
            removeActiveTab(relativePath)
        }
    }

    fun cancelCloseFileTab() = _uiState.update { it.copy(pendingCloseTabPath = null) }

    fun confirmCloseFileTab(save: Boolean) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val path = state.pendingCloseTabPath ?: return
        cancelCloseFileTab()
        viewModelScope.launch {
            try {
                editorWrites.withLock {
                    val tab = projectTabs(project.id).firstOrNull { it.relativePath == path } ?: return@withLock
                    if (save && (!writeEditorTab(project.id, tab) || projectTabs(project.id).any { it.relativePath == path && it.isDirty })) {
                        _uiState.update { if (it.activeProject?.id == project.id) it.copy(activeEditorTabPath = path) else it }
                        return@withLock
                    }
                    if (!save) container.database.clearEditorDraft(project.id, path)
                    if (_uiState.value.activeProject?.id == project.id) removeActiveTab(path)
                    else updateEditorTabs(project.id) { tabs -> tabs.filterNot { it.relativePath == path } }
                }
                if (save) refreshGitAndTree(project.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not close the file.")
            }
        }
    }

    private fun removeActiveTab(relativePath: String) {
        _uiState.update { st ->
            val nextTabs = st.openEditorTabs.filterNot { it.relativePath == relativePath }
            st.activeProject?.let { proj ->
                savedTabPrefs.edit { putString(proj.id, nextTabs.joinToString("\n") { t -> t.relativePath }) }
            }
            val nextActive = if (st.activeEditorTabPath == relativePath) {
                nextTabs.lastOrNull()?.relativePath
            } else st.activeEditorTabPath
            st.copy(openEditorTabs = nextTabs, activeEditorTabPath = nextActive)
        }
    }

    fun editTabContent(relativePath: String, newContent: String) {
        val proj = _uiState.value.activeProject ?: return
        _uiState.update { st ->
            st.copy(
                openEditorTabs = st.openEditorTabs.map { tab ->
                    if (tab.relativePath == relativePath) tab.copy(content = newContent, isDirty = true)
                    else tab
                }
            )
        }
        viewModelScope.launch {
            try {
                editorWrites.withLock {
                    val tab = projectTabs(proj.id).firstOrNull { it.relativePath == relativePath && it.isDirty }
                    if (tab?.content == newContent) persistEditorDraft(proj.id, tab)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not preserve the draft.")
            }
        }
    }

    private suspend fun persistEditorDraft(projectId: String, tab: OpenEditorTab) {
        container.database.saveEditorDraft(
            EditorDraftRecord(
                id = "${projectId}_${tab.relativePath}",
                projectId = projectId,
                relativePath = tab.relativePath,
                baseRevision = tab.baseRevision,
                draftContent = tab.content,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    fun saveActiveFile() {
        val proj = _uiState.value.activeProject ?: return
        val activePath = _uiState.value.activeEditorTabPath ?: return
        viewModelScope.launch {
            try {
                val saved = editorWrites.withLock {
                    val tab = projectTabs(proj.id).firstOrNull { it.relativePath == activePath } ?: return@launch
                    writeEditorTab(proj.id, tab)
                }
                if (saved) {
                    refreshGitAndTree(proj.id)
                    postMessage("Saved ${activePath.substringAfterLast('/')}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Save failed: ${e.message}")
            }
        }
    }

    private fun projectTabs(projectId: String): List<OpenEditorTab> =
        _uiState.value.let { state ->
            if (state.activeProject?.id == projectId) state.openEditorTabs
            else inactiveProjectEditors[projectId]?.tabs.orEmpty()
        }

    private suspend fun writeEditorTab(projectId: String, tab: OpenEditorTab): Boolean {
        val revision = try {
            backend.writeFile(projectId, tab.relativePath, tab.content, tab.baseRevision)
        } catch (conflict: DevKitException.ConflictRevisionException) {
            updateEditorTabs(projectId) { tabs ->
                tabs.map { if (it.relativePath == tab.relativePath) it.copy(conflictExternalRevision = conflict.actualRevision) else it }
            }
            return false
        }
        updateEditorTabs(projectId) { tabs ->
            tabs.map {
                if (it.relativePath == tab.relativePath) it.copy(
                    baseRevision = revision.revision, isDirty = it.content != tab.content, conflictExternalRevision = null
                ) else it
            }
        }
        val remainingDraft = projectTabs(projectId).firstOrNull { it.relativePath == tab.relativePath && it.isDirty }
        if (remainingDraft != null) persistEditorDraft(projectId, remainingDraft)
        else container.database.clearEditorDraft(projectId, tab.relativePath)
        return true
    }

    fun reviewDiskVersion(relativePath: String) {
        val project = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            try {
                val file = backend.readFile(project.id, relativePath)
                _uiState.update { if (it.activeProject?.id == project.id) it.copy(diskVersionToReview = file) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not read the file on disk.")
            }
        }
    }

    fun dismissDiskVersion() = _uiState.update { it.copy(diskVersionToReview = null) }

    fun useReviewedDiskRevision() {
        val file = _uiState.value.diskVersionToReview ?: return
        if (file.isBinary || file.isReadOnlyLargeFile) return
        dismissDiskVersion()
        viewModelScope.launch {
            editorWrites.withLock {
                updateEditorTabs(file.projectId) { tabs ->
                    tabs.map { tab ->
                        if (tab.relativePath == file.relativePath) {
                            tab.copy(baseRevision = file.revision, conflictExternalRevision = null)
                        } else tab
                    }
                }
                projectTabs(file.projectId).firstOrNull { it.relativePath == file.relativePath && it.isDirty }
                    ?.let { persistEditorDraft(file.projectId, it) }
            }
        }
    }

    fun saveConflictDraftAsCopy() {
        val file = _uiState.value.diskVersionToReview ?: return
        val tab = projectTabs(file.projectId).firstOrNull { it.relativePath == file.relativePath } ?: return
        dismissDiskVersion()
        val dir = file.relativePath.substringBeforeLast('/', "")
        val base = file.relativePath.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        val copyName = if (dot > 0) "${base.substring(0, dot)}.conflict${base.substring(dot)}" else "$base.conflict"
        val copyPath = if (dir.isEmpty()) copyName else "$dir/$copyName"
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(file.projectId, FileAction.CreateFile(copyPath, tab.content))
                refreshGitAndTree(file.projectId)
                if (_uiState.value.activeProject?.id == file.projectId) openFileTab(copyPath)
                postMessage("Saved draft copy as $copyName")
            }.onFailure { postMessage("Save copy failed: ${it.message}") }
        }
    }

    fun reloadTabFromDisk(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                editorWrites.withLock {
                    val snap = backend.readFile(proj.id, relativePath)
                    container.database.clearEditorDraft(proj.id, relativePath)
                    updateEditorTabs(proj.id) { tabs ->
                        tabs.map {
                            if (it.relativePath == relativePath) {
                                it.copy(content = snap.content, baseRevision = snap.revision, isDirty = false,
                                    isReadOnly = snap.isBinary || snap.isReadOnlyLargeFile, conflictExternalRevision = null)
                            } else it
                        }
                    }
                }
            }
        }
    }

    fun createNewWorkspaceFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(
                    proj.id,
                    FileAction.CreateFile(
                        relativePath = relativePath,
                        initialContent = proj.packageName.takeIf(String::isNotBlank)?.let { "package $it\n\n" }.orEmpty()
                    )
                )
                refreshGitAndTree(proj.id)
                if (_uiState.value.activeProject?.id == proj.id) openFileTab(relativePath)
            }.onFailure { postMessage("Create file failed: ${it.message}") }
        }
    }

    fun createNewWorkspaceFolder(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(proj.id, FileAction.CreateDirectory(relativePath))
                refreshGitAndTree(proj.id)
                postMessage("Created folder '$relativePath'.")
            }.onFailure { postMessage("Create folder failed: ${it.message}") }
        }
    }

    fun renameWorkspaceFile(fromPath: String, toPath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(proj.id, FileAction.Rename(fromPath, toPath))
                updateEditorTabs(proj.id) { tabs ->
                    tabs.map { if (it.relativePath == fromPath) it.copy(relativePath = toPath) else it }
                }
                _uiState.update { st ->
                    if (st.activeProject?.id == proj.id && st.activeEditorTabPath == fromPath) {
                        st.copy(activeEditorTabPath = toPath)
                    } else st
                }
                refreshGitAndTree(proj.id)
                postMessage("Renamed to '${toPath.substringAfterLast('/')}'.")
            }.onFailure { postMessage("Rename failed: ${it.message}") }
        }
    }

    fun searchInFiles(query: String, caseSensitive: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        searchJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(searchResults = emptyList(), searchInProgress = false) }
            return
        }
        _uiState.update { it.copy(searchInProgress = true) }
        searchJob = viewModelScope.launch {
            try {
                val matches = backend.searchInFiles(proj.id, query, caseSensitive)
                _uiState.update {
                    if (it.activeProject?.id == proj.id) it.copy(searchResults = matches, searchInProgress = false)
                    else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(searchInProgress = false) }
                postMessage("Search failed: ${e.message}")
            }
        }
    }

    fun deleteWorkspaceFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(proj.id, FileAction.Delete(relativePath))
                if (_uiState.value.activeProject?.id == proj.id) removeActiveTab(relativePath)
                else updateEditorTabs(proj.id) { tabs -> tabs.filterNot { it.relativePath == relativePath } }
                editorWrites.withLock { container.database.clearEditorDraft(proj.id, relativePath) }
                refreshGitAndTree(proj.id)
            }.onFailure { postMessage("Delete failed: ${it.message}") }
        }
    }

    private suspend fun refreshGitAndTree(projectId: String) {
        val flat = backend.listFiles(projectId, "", recursive = true)
        val gs = backend.gitStatus(projectId)
        val gd = backend.gitDiff(projectId)
        val gb = runCatching { backend.gitBranches(projectId) }.getOrNull()
        val gl = runCatching { backend.gitLog(projectId, 25) }.getOrDefault(emptyList())
        val gc = runCatching { backend.gitListCheckpoints(projectId) }.getOrDefault(emptyList())
        val stashes = runCatching { backend.gitListStashes(projectId) }.getOrDefault(emptyList())
        _uiState.update {
            if (it.activeProject?.id != projectId) it
            else it.copy(
                workspaceFilesFlat = flat,
                gitStatus = gs,
                gitDiff = gd,
                gitBranches = gb,
                gitCommits = gl,
                gitCheckpoints = gc,
                gitStashes = stashes
            )
        }
    }

    fun createGitCheckpoint() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val cp = backend.gitCreateCheckpoint(proj.id, "manual")
                refreshGitAndTree(proj.id)
                postMessage(if (cp != null) "Saved Git checkpoint '${cp.label}'." else "Repository has no Git history yet.")
            }.onFailure { postMessage("Checkpoint failed: ${it.message}") }
        }
    }

    fun recoverGitCheckpoint(refName: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val branch = backend.gitCreateRecoveryBranch(proj.id, refName)
                refreshGitAndTree(proj.id)
                postMessage("Recovery branch '$branch' is in the Git branch menu. Save or stash your edits before switching.")
            }.onFailure { postMessage("Could not create recovery branch: ${it.message}") }
        }
    }

    fun acceptGitHunk(patch: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitApplyHunk(proj.id, patch, stageOnly = true, reverse = false)
                refreshGitAndTree(proj.id)
                postMessage("Staged selected hunk.")
            }.onFailure { postMessage("Accept hunk failed: ${it.message}") }
        }
    }

    fun discardGitHunk(patch: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitApplyHunk(proj.id, patch, stageOnly = false, reverse = true)
                refreshGitAndTree(proj.id)
                postMessage("Discarded selected hunk.")
            }.onFailure { postMessage("Discard hunk failed: ${it.message}") }
        }
    }

    fun stashSaveGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitStashSave(proj.id, "Narutama stash")
                refreshGitAndTree(proj.id)
                postMessage("Changes stashed.")
            }.onFailure { postMessage("Git stash failed: ${it.message}") }
        }
    }

    fun stashPopGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitStashPop(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Restored latest stash.")
            }.onFailure { postMessage("Git stash pop failed: ${it.message}") }
        }
    }

    fun unshallowGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitUnshallow(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Fetched full Git history (unshallowed).")
            }.onFailure { postMessage("Unshallow failed: ${it.message}") }
        }
    }

    fun resolveGitConflict(relativePath: String, keepOurs: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitResolveConflict(proj.id, relativePath, keepOurs)
                reloadTabFromDisk(relativePath)
                refreshGitAndTree(proj.id)
                postMessage("Resolved ${relativePath.substringAfterLast('/')} (${if (keepOurs) "ours" else "theirs"}).")
            }.onFailure { postMessage("Conflict resolve failed: ${it.message}") }
        }
    }

    fun ensureEd25519SshKey() {
        viewModelScope.launch {
            runCatching {
                val pubKey = container.standaloneBackend.generateEd25519SshKey()
                _uiState.update { it.copy(sshPublicKey = pubKey) }
                postMessage("Ed25519 SSH key ready. Copy it to GitHub/GitLab SSH keys.")
            }.onFailure { postMessage("SSH key generation failed: ${it.message}") }
        }
    }

    fun refreshGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch { refreshGitAndTree(proj.id) }
    }

    fun stageGitFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val gs = backend.gitStageFile(proj.id, relativePath)
                val gd = backend.gitDiff(proj.id)
                _uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
            }.onFailure { postMessage("Stage failed: ${it.message}") }
        }
    }

    fun unstageGitFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val gs = backend.gitUnstageFile(proj.id, relativePath)
                val gd = backend.gitDiff(proj.id)
                _uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
            }.onFailure { postMessage("Unstage failed: ${it.message}") }
        }
    }

    fun discardGitFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitDiscardFile(proj.id, relativePath)
                reloadTabFromDisk(relativePath)
                refreshGitAndTree(proj.id)
                postMessage("Discarded changes in ${relativePath.substringAfterLast('/')}.")
            }.onFailure { postMessage("Discard failed: ${it.message}") }
        }
    }

    fun checkoutGitBranch(branch: String, create: Boolean) {
        val message = if (create) "Created and switched to '$branch'." else "Switched to branch '$branch'."
        switchGitBranch(message) { projectId -> backend.gitCheckoutBranch(projectId, branch, create) }
    }

    fun checkoutGitRemoteBranch(branch: GitRemoteBranch) {
        switchGitBranch("Switched to '${branch.name}', tracking '${branch.displayName}'.") { projectId ->
            backend.gitCheckoutRemoteBranch(projectId, branch)
        }
    }

    private fun switchGitBranch(message: String, checkout: suspend (String) -> GitStatus) {
        val proj = _uiState.value.activeProject ?: return
        if (branchCheckout?.isActive == true) return
        branchCheckout = viewModelScope.launch {
            try {
                editorWrites.withLock { checkout(proj.id) }
                refreshGitAndTree(proj.id)
                refreshEditorTabsAfterCheckout(proj.id)
                postMessage(message)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                postMessage("Branch switch failed: ${failure.message}")
            }
        }
    }

    private suspend fun refreshEditorTabsAfterCheckout(projectId: String) = editorWrites.withLock {
        val state = _uiState.value
        if (state.activeProject?.id != projectId) return@withLock
        val paths = state.workspaceFilesFlat.asSequence()
            .filterNot { it.isDirectory }.map { it.relativePath }.toSet()
        for (tab in state.openEditorTabs) {
            if (_uiState.value.activeProject?.id != projectId) return@withLock
            val path = tab.relativePath
            if (path !in paths) {
                val current = _uiState.value.openEditorTabs.firstOrNull { it.relativePath == path }
                if (current?.isDirty == false) removeActiveTab(path)
                continue
            }
            val snapshot = try {
                backend.readFile(projectId, path)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                continue
            }
            updateEditorTabs(projectId) { tabs ->
                tabs.map { current ->
                    when {
                        current.relativePath != path -> current
                        current.isDirty -> current.copy(
                            conflictExternalRevision = snapshot.revision.takeIf { it != current.baseRevision }
                        )
                        else -> current.copy(
                            content = snapshot.content,
                            baseRevision = snapshot.revision,
                            isReadOnly = snapshot.isBinary || snapshot.isReadOnlyLargeFile,
                            conflictExternalRevision = null
                        )
                    }
                }
            }
        }
    }

    fun loadGitRemoteBranches() {
        val proj = _uiState.value.activeProject ?: return
        if (_uiState.value.gitRemoteBranchesLoading) return
        val request = ++remoteBranchRequest
        _uiState.update { it.copy(gitRemoteBranchesLoading = true) }
        viewModelScope.launch {
            val result = try {
                backend.gitRemoteBranches(proj.id)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                GitRemoteBranchesInfo(emptyList(), listOf(SecretRedactor.redact(failure.message ?: "Could not load remote branches.")))
            }
            _uiState.update {
                if (remoteBranchRequest == request && it.activeProject?.id == proj.id) {
                    it.copy(gitRemoteBranches = result, gitRemoteBranchesLoading = false)
                } else it
            }
        }
    }

    fun pullGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitPull(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Git pull completed.")
            }.onFailure { postMessage("Git pull failed: ${it.message}") }
        }
    }

    fun pushGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.gitPush(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Git push completed.")
            }.onFailure { postMessage("Git push failed: ${it.message}") }
        }
    }

    fun stageAllGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            try {
                val gs = backend.gitStageAll(proj.id)
                val gd = backend.gitDiff(proj.id)
                _uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
                postMessage("Staged ${gs.changes.count { it.staged }} files.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Stage failed: ${e.message}")
            }
        }
    }

    fun commitGit(message: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            try {
                val gs = backend.gitCommit(proj.id, message)
                _uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs) else it }
                val hash = gs.commitHash?.take(12)
                postMessage(if (hash == null) "Commit completed on ${gs.branch}." else "Committed $hash on ${gs.branch}.")
                runCatching { refreshGitAndTree(proj.id) }.onFailure { if (it is CancellationException) throw it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Commit failed: ${e.message}")
            }
        }
    }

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
            appContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authorization.browserUrl)).apply {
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
            val updated = backend.setProjectTrust(project.id, trustState)
            val projects = backend.listProjects()
            _uiState.update { st ->
                st.copy(
                    projects = projects,
                    activeProject = if (st.activeProject?.id == updated.id) updated else st.activeProject
                )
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
            inactiveProjectEditors.remove(project.id)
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
            if (it.activeProject?.id == project.id) it.copy(buildModel = model, runTarget = model?.let { resolveRunTarget(project.id, it) })
            else it
        }
        return model
    }

    private fun debugTargets(model: ProjectBuildModel): List<RunTarget> = model.modules.flatMap { module ->
        module.variants.filter { it.debuggable }.map { RunTarget(module.path, it.name) }
    }

    private fun resolveRunTarget(projectId: String, model: ProjectBuildModel): RunTarget? {
        val saved = runTargets.getString(projectId, null)
        val targets = debugTargets(model)
        return targets.firstOrNull { "${it.module}/${it.variant}" == saved } ?: targets.singleOrNull()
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
                editorWrites.withLock {
                    for (tab in projectTabs(proj.id).filter { it.isDirty }) {
                        if (!writeEditorTab(proj.id, tab)) {
                            postMessage("Resolve the edit conflict in ${tab.relativePath} before building.")
                            return@launch
                        }
                    }
                    if (projectTabs(proj.id).any { it.isDirty }) {
                        postMessage("Files changed while saving. Run the build again.")
                        return@launch
                    }
                }
                val model = loadBuildModel(proj)
                val target = model?.let { resolveRunTarget(proj.id, it) }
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
    }

    fun cancelBuildJob(jobId: JobId) {
        viewModelScope.launch {
            runCatching {
                container.builds.cancel(jobId)
            }
        }
    }

    fun sendRedactedDiagnosticToAi(job: JobId, session: TerminalId, prompt: String) {
        viewModelScope.launch {
            diagnosticWrites.withLock {
                val state = _uiState.value
                val project = state.activeProject ?: return@withLock
                val approvedSession = state.terminalSessions.any {
                    it.id == session && it.projectId == project.id && it.agentId != AgentId.SHELL
                }
                if (!approvedSession || state.activeTerminalId != session || session.value !in activeConnections.keys ||
                    state.activeJob?.id != job || state.activeJob.projectId != project.id
                ) {
                    postMessage("Open the approved AI session in this workspace and try again.")
                    return@withLock
                }
                if (state.aiFixIterationsUsed >= state.preferences.maxAiAutoFixIterations) {
                    postMessage("Diagnostic limit reached for this workspace.")
                    return@withLock
                }
                try {
                    backend.stageBuildDiagnostic(session, job, prompt)
                    _uiState.update {
                        if (it.activeProject?.id == project.id) it.copy(aiFixIterationsUsed = it.aiFixIterationsUsed + 1) else it
                    }
                    postMessage("Diagnostic inserted. Review it in the AI terminal and press Enter to send.")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    postMessage(e.message ?: "Could not insert the build diagnostic.")
                }
            }
        }
    }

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

    fun startTerminalForAgent(agentId: AgentId) {
        val proj = _uiState.value.activeProject
        if (agentId != AgentId.OPENAI_COMPATIBLE) {
            if (proj != null) launchTerminal(proj, agentId)
            return
        }
        if (proj == null || proj.trustState != TrustState.TRUSTED_EXECUTION) {
            postMessage("Open a trusted project to start the OpenAI-compatible Agent.")
            return
        }
        viewModelScope.launch {
            val config = withContext(Dispatchers.IO) { container.openAiAgentSettings.read() }
            if (_uiState.value.activeProject?.id != proj.id) return@launch
            if (config == null) {
                _uiState.update { it.copy(openAiAgentSetup = OpenAiAgentSetup(launchProjectId = proj.id)) }
            } else {
                launchTerminal(proj, agentId, config)
            }
        }
    }

    fun configureOpenAiAgent() {
        viewModelScope.launch {
            val config = withContext(Dispatchers.IO) { container.openAiAgentSettings.read() }
            _uiState.update {
                it.copy(openAiAgentSetup = OpenAiAgentSetup(
                    baseUrl = config?.baseUrl.orEmpty(), model = config?.model.orEmpty(),
                    hasSavedKey = !config?.apiKey.isNullOrEmpty()
                ))
            }
        }
    }

    fun dismissOpenAiAgentSetup() {
        _uiState.update { it.copy(openAiAgentSetup = null) }
    }

    fun saveOpenAiAgentSetup(baseUrl: String, model: String, apiKey: String) {
        val setup = _uiState.value.openAiAgentSetup?.takeUnless { it.saving } ?: return
        _uiState.update { it.copy(openAiAgentSetup = setup.copy(saving = true, error = null)) }
        viewModelScope.launch {
            val config = try {
                withContext(Dispatchers.IO) { container.openAiAgentSettings.save(baseUrl, model, apiKey) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                _uiState.update { it.copy(openAiAgentSetup = setup.copy(error = invalid.message)) }
                return@launch
            } catch (_: Exception) {
                _uiState.update { it.copy(openAiAgentSetup = setup.copy(error = "Couldn't save the agent settings.")) }
                return@launch
            }
            dismissOpenAiAgentSetup()
            val project = _uiState.value.activeProject
            if (project != null && project.id == setup.launchProjectId) {
                launchTerminal(project, AgentId.OPENAI_COMPATIBLE, config)
            }
        }
    }

    private fun launchTerminal(proj: Project, agentId: AgentId, openAiConfig: OpenAiAgentConfig? = null) {
        viewModelScope.launch {
            runCatching {
                val id = backend.startTerminal(
                    TerminalRequest(projectId = proj.id, agentId = agentId, openAiConfig = openAiConfig)
                )
                val sessions = backend.listTerminalSessions(proj.id)
                _uiState.update {
                    if (it.activeProject?.id == proj.id) it.copy(terminalSessions = sessions) else it
                }
                if (_uiState.value.activeProject?.id == proj.id) selectTerminalSession(id)
            }.onFailure {
                if (it is CancellationException) throw it
                postMessage(it.message ?: "Failed to spawn PTY session.")
            }
        }
    }

    fun selectTerminalSession(id: TerminalId) {
        val project = _uiState.value.activeProject ?: return
        if (_uiState.value.terminalSessions.none { it.id == id && it.projectId == project.id }) return
        val lines = terminalBuffers[id.value]?.snapshotAnnotatedLines().orEmpty()
        _uiState.update {
            it.copy(
                activeTerminalId = id,
                terminalRenderedLines = lines,
                terminalPlainTranscript = lines.joinToString("\n") { line -> line.text }
            )
        }
        viewModelScope.launch {
            try {
                terminalAttaches.withLock {
                    if (activeConnections.containsKey(id.value)) return@withLock
                    val session = _uiState.value.terminalSessions.firstOrNull { it.id == id && it.projectId == project.id }
                    if (session == null || session.state == TerminalSessionState.EXITED) return@withLock
                    val connection = backend.attachTerminal(id)
                    val buffer = VtAnsiTerminalBuffer(session.cols, session.rows, _uiState.value.preferences.terminalScrollbackLines)
                    terminalBuffers[id.value] = buffer
                    activeConnections[id.value] = connection
                    viewModelScope.launch {
                        connection.outputBytes.collect { chunk ->
                            val replies = buffer.feedBytes(chunk)
                            if (replies.isNotEmpty()) connection.sendInput(replies)
                            if (_uiState.value.activeTerminalId == id && _uiState.value.activeProject?.id == project.id) {
                                val snapshot = buffer.snapshotAnnotatedLines()
                                _uiState.update {
                                    it.copy(terminalRenderedLines = snapshot, terminalPlainTranscript = snapshot.joinToString("\n") { line -> line.text })
                                }
                            }
                            if (_uiState.value.activeProject?.id == project.id) {
                                ptyRefreshJob?.cancel()
                                ptyRefreshJob = viewModelScope.launch {
                                    delay(900)
                                    if (_uiState.value.activeProject?.id == project.id) {
                                        runCatching { refreshGitAndTree(project.id) }
                                            .onFailure { if (it is CancellationException) throw it }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not attach to the terminal.")
            }
        }
    }

    fun sendTerminalBytes(bytes: ByteArray) {
        val activeId = _uiState.value.activeTerminalId ?: return
        val conn = activeConnections[activeId.value] ?: return
        val payload = terminalBuffers[activeId.value]?.translateOutboundBytes(bytes) ?: bytes
        viewModelScope.launch {
            conn.sendInput(payload)
        }
    }

    fun resizeActiveTerminal(cols: Int, rows: Int) {
        val activeId = _uiState.value.activeTerminalId ?: return
        val buf = terminalBuffers[activeId.value] ?: return
        if (buf.cols == cols && buf.rows == rows) return
        buf.resize(cols, rows)
        viewModelScope.launch {
            activeConnections[activeId.value]?.resize(cols, rows)
            val proj = _uiState.value.activeProject
            if (proj != null) {
                _uiState.update {
                    it.copy(
                        terminalSessions = backend.listTerminalSessions(proj.id),
                        terminalRenderedLines = buf.snapshotAnnotatedLines()
                    )
                }
            }
        }
    }

    fun stopTerminalSession(id: TerminalId) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            backend.stopTerminal(id)
            activeConnections.remove(id.value)?.close()
            _uiState.update {
                it.copy(terminalSessions = backend.listTerminalSessions(proj.id))
            }
        }
    }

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

    fun refreshOpenTabSymbols() {
        val tabs = _uiState.value.openEditorTabs
        if (tabs.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            val map = tabs.associate { it.relativePath to it.content }
            val symbols = projectSymbolIndex.indexInMemory(map).map { sym ->
                "${sym.kind.badge} ${sym.name}" to BuildLogLocation(sym.relativePath, sym.line, 1)
            }
            _uiState.update { it.copy(projectSymbols = symbols) }
        }
    }

    fun openDeveloperOptions() {
        runCatching {
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            _platformIntents.tryEmit(intent)
        }
    }

    override fun onCleared() {
        super.onCleared()
        localMcpServer.stop()
        thermalListener?.let { telemetryReader.unregisterThermalListener(it) }
        container.wirelessAdbManager.stopDiscovery()
        activeConnections.values.forEach { runCatching { it.close() } }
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

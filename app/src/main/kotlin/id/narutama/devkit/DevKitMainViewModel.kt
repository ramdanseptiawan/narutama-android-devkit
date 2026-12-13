package id.narutama.devkit

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import id.narutama.devkit.core.database.EditorDraftRecord
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.QueuedBuild
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.RunTarget
import id.narutama.devkit.core.model.StandaloneGateCheck
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.preferences.DevKitPreferences
import id.narutama.devkit.core.preferences.DevKitThemeMode
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import id.narutama.devkit.core.runtimetermux.TermuxCompanionLauncher
import id.narutama.devkit.core.security.StandaloneRuntimeEvaluator
import id.narutama.devkit.core.terminal.VtAnsiTerminalBuffer
import id.narutama.devkit.feature.workspace.OpenEditorTab
import kotlinx.coroutines.Job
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
import java.util.concurrent.ConcurrentHashMap

data class DebugApkInstall(val intent: Intent, val packageName: String, val stagedFile: File)

enum class TopLevelDestination(val title: String) {
    HOME("Home"),
    PROJECTS("Projects"),
    WORKSPACE("IDE"),
    AGENTS("AI CLI"),
    ENVIRONMENT("Env"),
    SETTINGS("Settings")
}

data class DevKitUiState(
    val isReady: Boolean = false,
    val showOnboardingOverlay: Boolean = false,
    val onboardingInitialStep: Int = 0,
    val prefillEndpoint: String = "127.0.0.1:49152",
    val prefillCertSha256: String = "",
    val prefillSecret: String = "",
    val currentDestination: TopLevelDestination = TopLevelDestination.HOME,
    val preferences: DevKitPreferences = DevKitPreferences(),
    val telemetry: DeviceTelemetry,
    val termuxInstalled: Boolean = false,
    val runCommandGranted: Boolean = false,
    val pairedEndpoint: String? = null,
    val pairingMessage: String? = null,
    val statusSnackbarMessage: String? = null,
    val cloneInProgress: Boolean = false,
    val cloneError: String? = null,
    val doctorReport: DoctorReport? = null,
    val profiles: List<ToolchainProfile> = emptyList(),
    val buildJdkVersions: List<Int> = emptyList(),
    val components: List<InstalledComponent> = emptyList(),
    val agents: List<AgentAdapterInfo> = emptyList(),
    val openAiAgentSetup: OpenAiAgentSetup? = null,
    val standaloneChecks: List<StandaloneGateCheck> = emptyList(),
    val projects: List<Project> = emptyList(),
    val activeProject: Project? = null,
    val buildModel: ProjectBuildModel? = null,
    val runTarget: RunTarget? = null,
    val workspaceFilesFlat: List<FileEntry> = emptyList(),
    val openEditorTabs: List<OpenEditorTab> = emptyList(),
    val activeEditorTabPath: String? = null,
    val gitStatus: GitStatus? = null,
    val gitDiff: GitDiff? = null,
    val activeJob: JobSnapshot? = null,
    val activeBuildProjectName: String? = null,
    val queuedBuilds: List<QueuedBuild> = emptyList(),
    val jobEvents: List<JobEvent> = emptyList(),
    val artifacts: List<Artifact> = emptyList(),
    val aiFixIterationsUsed: Int = 0,
    val terminalSessions: List<TerminalSession> = emptyList(),
    val activeTerminalId: TerminalId? = null,
    val terminalRenderedLines: List<AnnotatedString> = emptyList(),
    val terminalPlainTranscript: String = ""
)

class DevKitMainViewModel(
    private val appContext: Context,
    private val container: DevKitAppContainer
) : ViewModel() {

    private val backend = container.runtimeBackend
    private val launcher = container.companionLauncher
    private val runTargets = appContext.getSharedPreferences("project_run_targets", Context.MODE_PRIVATE)
    private val editorWrites = Mutex()

    private val _uiState = MutableStateFlow(
        DevKitUiState(
            telemetry = launcher.readDeviceTelemetry(),
            termuxInstalled = launcher.isTermuxInstalled(),
            runCommandGranted = launcher.isRunCommandPermissionGranted(),
            standaloneChecks = StandaloneRuntimeEvaluator.evaluateCurrentHost(appContext)
        )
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
            container.builds.state.collect { build ->
                _uiState.update { current ->
                    current.copy(
                        activeJob = build.snapshot,
                        activeBuildProjectName = build.projectName,
                        queuedBuilds = build.pending,
                        jobEvents = build.events,
                        artifacts = build.artifacts?.takeIf { build.snapshot?.projectId == current.activeProject?.id }
                            ?: current.artifacts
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
        viewModelScope.launch {
            refreshAllState(initialBoot = true)
        }
    }

    suspend fun refreshAllState(initialBoot: Boolean = false) {
        runCatching {
            container.prepareRuntime()
            val projects = backend.listProjects()
            val profiles = backend.listProfiles()
            val jdkVersions = backend.capabilities().buildJdkVersions
            val comps = backend.listComponents()
            val agents = backend.listAgents()
            val doctor = backend.doctor()
            val paired = container.database.getLatestRuntimeConnection()?.endpoint
            val artifacts = backend.listArtifacts()

            val targetProject = _uiState.value.activeProject
                ?.let { curr -> projects.firstOrNull { it.id == curr.id } }
                ?: projects.firstOrNull()

            _uiState.update { st ->
                st.withWorkspace(targetProject).copy(
                    isReady = true,
                    telemetry = launcher.readDeviceTelemetry(),
                    termuxInstalled = launcher.isTermuxInstalled(),
                    runCommandGranted = launcher.isRunCommandPermissionGranted(),
                    pairedEndpoint = paired,
                    projects = projects,
                    profiles = profiles,
                    buildJdkVersions = jdkVersions,
                    components = comps,
                    agents = agents,
                    doctorReport = doctor,
                    artifacts = artifacts
                )
            }
            if (targetProject != null && initialBoot) {
                loadWorkspaceForProject(targetProject, openMainFile = true)
            }
        }.onFailure { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            if (container.usesEmbeddedRuntime) android.util.Log.e("NarutamaRuntime", "Unable to initialize embedded runtime", err)
            postMessage(err.message ?: "Failed to initialize runtime state.")
        }
    }

    fun navigateTo(destination: TopLevelDestination) {
        _uiState.update { it.copy(currentDestination = destination, showOnboardingOverlay = false) }
    }

    fun setShowOnboarding(show: Boolean, initialStep: Int = 0) {
        if (show && container.usesEmbeddedRuntime) {
            navigateTo(TopLevelDestination.ENVIRONMENT)
            return
        }
        _uiState.update { it.copy(showOnboardingOverlay = show, onboardingInitialStep = initialStep) }
    }

    fun applyPairingPrefill(endpoint: String, certSha256: String, secret: String) {
        if (container.usesEmbeddedRuntime) return
        _uiState.update {
            it.copy(
                showOnboardingOverlay = true,
                onboardingInitialStep = 2,
                prefillEndpoint = endpoint.ifBlank { "127.0.0.1:49152" },
                prefillCertSha256 = certSha256,
                prefillSecret = secret
            )
        }
    }

    fun completeOnboarding(mode: RuntimeMode) {
        viewModelScope.launch {
            val effectiveMode = if (_uiState.value.pairedEndpoint != null) {
                RuntimeMode.COMPANION_NATIVE
            } else {
                mode
            }
            container.preferencesRepository.setRuntimeMode(effectiveMode)
            container.preferencesRepository.setOnboardingCompleted(true)
            _uiState.update { it.copy(showOnboardingOverlay = false) }
            refreshAllState()
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(statusSnackbarMessage = null) }
    }

    private fun postMessage(msg: String) {
        _uiState.update { it.copy(statusSnackbarMessage = msg) }
    }

    fun openProjectInIde(project: Project) {
        viewModelScope.launch {
            _uiState.update {
                it.withWorkspace(project).copy(
                    currentDestination = TopLevelDestination.WORKSPACE,
                    aiFixIterationsUsed = 0
                )
            }
            loadWorkspaceForProject(project, openMainFile = true)
        }
    }

    private fun DevKitUiState.withWorkspace(project: Project?): DevKitUiState {
        if (activeProject?.id == project?.id) return copy(activeProject = project)
        openFileJob?.cancel()
        activeProject?.let { inactiveProjectEditors[it.id] = ProjectEditor(openEditorTabs, activeEditorTabPath) }
        val editor = project?.let { inactiveProjectEditors.remove(it.id) }
        return copy(
            activeProject = project,
            buildModel = null,
            runTarget = null,
            workspaceFilesFlat = emptyList(),
            openEditorTabs = editor?.tabs.orEmpty(),
            activeEditorTabPath = editor?.activePath,
            gitStatus = null,
            gitDiff = null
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
        val projArtifacts = backend.listArtifacts(project.id)
        val sessions = backend.listTerminalSessions(project.id)

        _uiState.update {
            if (it.activeProject?.id != project.id) it else it.copy(
                workspaceFilesFlat = flatFiles,
                gitStatus = gitSt,
                gitDiff = gitDf,
                artifacts = projArtifacts,
                terminalSessions = sessions
            )
        }
        if (_uiState.value.activeProject?.id != project.id) return
        loadBuildModel(project)
        if (_uiState.value.activeProject?.id != project.id) return

        if (openMainFile && openFileJob?.isActive != true && _uiState.value.openEditorTabs.isEmpty()) {
            val defaultFile = flatFiles.firstOrNull { !it.isDirectory && (it.name == "MainActivity.kt" || it.name == "MainActivity.java") }
                ?: flatFiles.firstOrNull { !it.isDirectory && it.name == "README.md" }
                ?: flatFiles.firstOrNull { !it.isDirectory }
            if (defaultFile != null) {
                openFileTab(defaultFile.relativePath)
            }
        }

        if (sessions.isEmpty() && project.trustState == TrustState.TRUSTED_EXECUTION) {
            startTerminalForAgent(AgentId.ANTIGRAVITY)
        } else if (sessions.isNotEmpty()) {
            selectTerminalSession(sessions.first().id)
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
                val snap = backend.readFile(proj.id, relativePath)
                val tab = OpenEditorTab(
                    relativePath = snap.relativePath,
                    content = snap.content,
                    baseRevision = snap.revision,
                    isDirty = false,
                    isReadOnly = snap.isReadOnlyLargeFile || snap.isBinary
                )
                _uiState.update {
                    if (it.activeProject?.id != proj.id) it else it.copy(
                        openEditorTabs = it.openEditorTabs + tab,
                        activeEditorTabPath = tab.relativePath
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.activeProject?.id == proj.id) postMessage("Open file error: ${e.message}")
            }
        }
    }

    fun closeFileTab(relativePath: String) {
        _uiState.update { st ->
            val nextTabs = st.openEditorTabs.filterNot { it.relativePath == relativePath }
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
            val tab = _uiState.value.openEditorTabs.firstOrNull { it.relativePath == relativePath } ?: return@launch
            container.database.saveEditorDraft(
                EditorDraftRecord(
                    id = "${proj.id}_$relativePath",
                    projectId = proj.id,
                    relativePath = relativePath,
                    baseRevision = tab.baseRevision,
                    draftContent = newContent,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun saveActiveFile(forceOverwrite: Boolean = false) {
        val proj = _uiState.value.activeProject ?: return
        val activePath = _uiState.value.activeEditorTabPath ?: return
        viewModelScope.launch {
            try {
                val saved = editorWrites.withLock {
                    val tab = projectTabs(proj.id).firstOrNull { it.relativePath == activePath } ?: return@launch
                    writeEditorTab(proj.id, tab, forceOverwrite)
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

    private suspend fun writeEditorTab(projectId: String, tab: OpenEditorTab, force: Boolean = false): Boolean {
        val revision = try {
            backend.writeFile(projectId, tab.relativePath, tab.content, tab.baseRevision, force)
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
        return true
    }

    fun reloadTabFromDisk(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val snap = backend.readFile(proj.id, relativePath)
                updateEditorTabs(proj.id) { tabs ->
                    tabs.map {
                        if (it.relativePath == relativePath) {
                            it.copy(content = snap.content, baseRevision = snap.revision, isDirty = false, conflictExternalRevision = null)
                        } else it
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

    fun deleteWorkspaceFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                backend.performFileAction(proj.id, FileAction.Delete(relativePath))
                if (_uiState.value.activeProject?.id == proj.id) closeFileTab(relativePath)
                else updateEditorTabs(proj.id) { tabs -> tabs.filterNot { it.relativePath == relativePath } }
                refreshGitAndTree(proj.id)
            }.onFailure { postMessage("Delete failed: ${it.message}") }
        }
    }

    private suspend fun refreshGitAndTree(projectId: String) {
        val flat = backend.listFiles(projectId, "", recursive = true)
        val gs = backend.gitStatus(projectId)
        val gd = backend.gitDiff(projectId)
        _uiState.update {
            if (it.activeProject?.id != projectId) it
            else it.copy(workspaceFilesFlat = flat, gitStatus = gs, gitDiff = gd)
        }
    }

    fun refreshGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch { refreshGitAndTree(proj.id) }
    }

    fun stageAllGit() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val gs = backend.gitStageAll(proj.id)
            _uiState.update { it.copy(gitStatus = gs) }
            postMessage("Staged ${gs.changes.size} modified files.")
        }
    }

    fun commitGit(message: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            runCatching {
                val gs = backend.gitCommit(proj.id, message)
                val gd = backend.gitDiff(proj.id)
                _uiState.update { it.copy(gitStatus = gs, gitDiff = gd) }
                postMessage("Committed to branch '${gs.branch}': $message")
            }.onFailure { postMessage("Commit failed: ${it.message}") }
        }
    }

    fun createTemplateProject(name: String, pkg: String, tpl: ProjectTemplate) {
        viewModelScope.launch {
            runCatching {
                val created = backend.createTemplateProject(name, pkg, tpl, "agp87-api35-arm64")
                val projects = backend.listProjects()
                _uiState.update { it.copy(projects = projects) }
                openProjectInIde(created)
                postMessage("Created workspace '${created.displayName}'.")
            }.onFailure { postMessage(it.message ?: "Failed to create template project.") }
        }
    }

    fun cloneHttpsProject(name: String, url: String, branch: String?, accessToken: String?) {
        if (_uiState.value.cloneInProgress) return
        _uiState.update { it.copy(cloneInProgress = true, cloneError = null) }
        viewModelScope.launch {
            try {
                val profile = if (container.usesEmbeddedRuntime) "agp90-api36-arm64" else "agp87-api35-arm64"
                val cloned = backend.cloneHttpsProject(name, url, profile, branch, accessToken)
                val projects = backend.listProjects()
                _uiState.update { it.copy(projects = projects) }
                openProjectInIde(cloned)
                postMessage("Cloned '${cloned.displayName}' in Read-Only Untrusted mode (SEC-01).")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(cloneError = e.message ?: "Clone failed.") }
            } finally {
                _uiState.update { it.copy(cloneInProgress = false) }
            }
        }
    }

    fun resetCloneError() {
        _uiState.update { it.copy(cloneError = null) }
    }

    fun importSafZipUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val stream = appContext.contentResolver.openInputStream(uri)
                    ?: error("Unable to open selected ZIP archive.")
                stream.use { input ->
                    val imported = backend.importZipProject("Imported SAF Archive", input, "agp87-api35-arm64")
                    val projects = backend.listProjects()
                    _uiState.update { it.copy(projects = projects) }
                    openProjectInIde(imported)
                    postMessage("Archive validated (Zip-Slip/Bomb clean) & imported Read-Only.")
                }
            }.onFailure { postMessage("ZIP Import blocked: ${it.message}") }
        }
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
        runTargets.edit().putString(project.id, "${target.module}/${target.variant}").apply()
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

    fun removeQueuedBuild(id: String) = container.builds.remove(id)

    fun recoverBuildIfNeeded() = container.builds.recoverIfNeeded()

    fun selectGradleJdk(major: Int?) {
        viewModelScope.launch { container.preferencesRepository.selectGradleJdk(major) }
    }

    fun setBuildOffline(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setBuildOffline(enabled) }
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
            val directory = File(appContext.cacheDir, "staged_apks").apply { mkdirs() }
            val staged = File.createTempFile("debug-", ".apk", directory)
            try {
                backend.stageArtifactToLocalFile(apk.id, staged)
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

    fun sendRedactedDiagnosticToAi(redactedDiagnosticPrompt: String) {
        val proj = _uiState.value.activeProject ?: return
        if (_uiState.value.aiFixIterationsUsed >= _uiState.value.preferences.maxAiAutoFixIterations) {
            postMessage("Auto-fix iteration cap reached (AI-10 safety policy).")
            return
        }
        viewModelScope.launch {
            if (_uiState.value.activeTerminalId == null) {
                startTerminalForAgent(AgentId.ANTIGRAVITY)
            }
            _uiState.update { it.copy(aiFixIterationsUsed = it.aiFixIterationsUsed + 1) }
            sendTerminalBytes((redactedDiagnosticPrompt + "\r").toByteArray(Charsets.UTF_8))
            refreshGitAndTree(proj.id)
        }
    }

    fun installArtifactApk(artifact: Artifact) {
        viewModelScope.launch {
            runCatching {
                val stagedDir = File(appContext.cacheDir, "staged_apks").apply { mkdirs() }
                val stagedFile = File(stagedDir, artifact.fileName)
                backend.stageArtifactToLocalFile(artifact.id, stagedFile)
                val installIntent = container.exportAndInstaller.buildVerifiedApkInstallIntent(
                    stagedApkFile = stagedFile,
                    artifact = artifact,
                    fileProviderAuthority = "${appContext.packageName}.fileprovider"
                )
                _platformIntents.tryEmit(installIntent)
            }.onFailure { postMessage("APK install handoff failed: ${it.message}") }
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
        if (!container.usesEmbeddedRuntime) return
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
                val termId = backend.startTerminal(
                    TerminalRequest(projectId = proj.id, agentId = agentId, openAiConfig = openAiConfig)
                )
                val buffer = VtAnsiTerminalBuffer(
                    cols = 100,
                    rows = 32,
                    maxScrollbackLines = _uiState.value.preferences.terminalScrollbackLines
                )
                terminalBuffers[termId.value] = buffer
                val conn = backend.attachTerminal(termId)
                activeConnections[termId.value] = conn

                viewModelScope.launch {
                    conn.outputBytes.collect { chunk ->
                        val replies = buffer.feedBytes(chunk)
                        if (replies.isNotEmpty()) conn.sendInput(replies)
                        if (_uiState.value.activeTerminalId == termId) {
                            val lines = buffer.snapshotAnnotatedLines()
                            _uiState.update {
                                it.copy(
                                    terminalRenderedLines = lines,
                                    terminalPlainTranscript = lines.joinToString("\n") { line -> line.text }
                                )
                            }
                        }
                        // Reconcile Git diffs automatically when an AI CLI writes to workspace!
                        refreshGitAndTree(proj.id)
                    }
                }

                val sessions = backend.listTerminalSessions(proj.id)
                val lines = buffer.snapshotAnnotatedLines()
                _uiState.update {
                    it.copy(
                        terminalSessions = sessions,
                        activeTerminalId = termId,
                        terminalRenderedLines = lines,
                        terminalPlainTranscript = lines.joinToString("\n") { line -> line.text }
                    )
                }
            }.onFailure { postMessage(it.message ?: "Failed to spawn PTY session.") }
        }
    }

    fun selectTerminalSession(id: TerminalId) {
        val lines = terminalBuffers[id.value]?.snapshotAnnotatedLines().orEmpty()
        _uiState.update {
            it.copy(
                activeTerminalId = id,
                terminalRenderedLines = lines,
                terminalPlainTranscript = lines.joinToString("\n") { line -> line.text }
            )
        }
    }

    fun sendTerminalBytes(bytes: ByteArray) {
        val activeId = _uiState.value.activeTerminalId ?: return
        val conn = activeConnections[activeId.value] ?: return
        viewModelScope.launch {
            conn.sendInput(bytes)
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

    fun installAgent(agentId: AgentId) {
        viewModelScope.launch {
            backend.installAgent(agentId)
            _uiState.update { it.copy(agents = backend.listAgents()) }
            postMessage("Adapter ${agentId.displayName} installed & verified.")
        }
    }

    fun toggleAgentAuth(agentId: AgentId, authed: Boolean) {
        viewModelScope.launch {
            backend.markAgentAuthenticated(agentId, authed)
            _uiState.update { it.copy(agents = backend.listAgents()) }
        }
    }

    fun runDoctor() {
        viewModelScope.launch {
            runCatching {
                val rep = backend.doctor()
                _uiState.update { it.copy(doctorReport = rep, telemetry = launcher.readDeviceTelemetry()) }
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

    fun pairTlsBridge(endpoint: String, fingerprint: String, secret: String) {
        viewModelScope.launch {
            runCatching {
                val enrolled = backend.pairWithBridge(endpoint, fingerprint, secret)
                container.preferencesRepository.setOnboardingCompleted(true)
                openFileJob?.cancel()
                inactiveProjectEditors.clear()
                _uiState.update {
                    it.copy(
                        showOnboardingOverlay = false,
                        openEditorTabs = emptyList(),
                        activeEditorTabPath = null,
                        activeTerminalId = null,
                        pairedEndpoint = enrolled.endpoint,
                        pairingMessage = "Paired securely with ${enrolled.endpoint} (Protocol v${enrolled.protocolVersion}).",
                        statusSnackbarMessage = "Termux Native Companion ACTIVE (${enrolled.endpoint})"
                    )
                }
                refreshAllState(initialBoot = true)
            }.onFailure { err ->
                _uiState.update { it.copy(pairingMessage = err.message ?: "TLS pairing failed.") }
            }
        }
    }

    fun revokeBridgePairing() {
        if (container.usesEmbeddedRuntime) return
        viewModelScope.launch {
            backend.revokeBridgePairing()
            _uiState.update { it.copy(pairedEndpoint = null, pairingMessage = "Pairing credentials revoked.") }
            postMessage("Keystore bridge pairing revoked.")
        }
    }

    fun switchRuntimeMode(mode: RuntimeMode) {
        if (container.usesEmbeddedRuntime) return
        viewModelScope.launch {
            container.preferencesRepository.setRuntimeMode(mode)
            refreshAllState()
        }
    }

    fun openTermuxForegroundApp() {
        launcher.openTermuxForegroundApp()
            .onFailure { postMessage(it.message ?: "Termux is not installed.") }
    }

    fun startTermuxBridgeService() {
        launcher.startBridgeViaRunCommand("start")
            .onSuccess { postMessage("Sent RUN_COMMAND start intent to Termux.") }
            .onFailure { postMessage("RUN_COMMAND failed: ${it.message}") }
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

    override fun onCleared() {
        super.onCleared()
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

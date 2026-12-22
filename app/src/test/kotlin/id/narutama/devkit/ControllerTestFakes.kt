package id.narutama.devkit

import id.narutama.devkit.core.database.EditorDraftRecord
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.ClientConnectionState
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileRevision
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitCheckpoint
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitStashEntry
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.ProjectSearchMatch
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.RuntimeCapabilities
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TerminalSessionState
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.runtimeapi.PairingEnrollment
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

internal fun testTelemetry(): DeviceTelemetry = DeviceTelemetry(
    hostAbi = "arm64-v8a",
    isArm64Supported = true,
    androidRelease = "Android 15",
    sdkInt = 35,
    deviceModel = "Test Device",
    totalRamMiB = 8192,
    availableRamMiB = 4096,
    freeStorageMiB = 32768,
    thermalStatusLabel = "Nominal",
    isLowMemoryWarning = false,
    isLowStorageWarning = false
)

internal fun testProject(
    id: String = "proj-1",
    name: String = "DemoApp",
    trustState: TrustState = TrustState.TRUSTED_EXECUTION
): Project = Project(
    id = id,
    runtimeId = "standalone",
    displayName = name,
    packageName = "id.narutama.demo",
    relativeRootId = "projects/$id",
    templateId = "kotlin-compose-agp90",
    profileId = "agp90-api36-arm64",
    trustState = trustState,
    createdAtEpochMs = 1L,
    lastOpenedAtEpochMs = 1L
)

internal class FakeEditorDraftStore : EditorDraftStore {
    val drafts = mutableMapOf<Pair<String, String>, EditorDraftRecord>()
    override suspend fun readDraft(projectId: String, relativePath: String) = drafts[projectId to relativePath]
    override suspend fun saveDraft(draft: EditorDraftRecord) {
        drafts[draft.projectId to draft.relativePath] = draft
    }
    override suspend fun clearDraft(projectId: String, relativePath: String) {
        drafts.remove(projectId to relativePath)
    }
}

internal class FakeOpenTabPersistence : OpenTabPersistence {
    val saved = mutableMapOf<String, List<String>>()
    override fun readSavedPaths(projectId: String): List<String> = saved[projectId].orEmpty()
    override fun savePaths(projectId: String, paths: List<String>) {
        saved[projectId] = paths
    }
}

internal class FakeTerminalConnection(override val sessionId: TerminalId) : TerminalConnection {
    val outputFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
    override val outputBytes: Flow<ByteArray> = outputFlow
    override val statusEvents: Flow<String> = emptyFlow()
    val sentInputs = mutableListOf<ByteArray>()
    var lastResize: Pair<Int, Int>? = null
    var closed = false

    override suspend fun sendInput(bytes: ByteArray) {
        sentInputs += bytes
    }

    override suspend fun resize(cols: Int, rows: Int) {
        lastResize = cols to rows
    }

    override fun close() {
        closed = true
    }
}

internal open class FakeRuntimeBackend : RuntimeBackend {
    val files = mutableMapOf<Pair<String, String>, FileSnapshot>()
    val performedActions = mutableListOf<Pair<String, FileAction>>()
    val stagedDiagnostics = mutableListOf<Triple<TerminalId, JobId, String>>()
    val sessions = mutableListOf<TerminalSession>()
    val connections = mutableMapOf<String, FakeTerminalConnection>()
    var failWriteWithConflictRevision: String? = null
    var gitStatusValue = GitStatus(projectId = "proj-1", branch = "main", commitHash = "abc1234567890", changes = emptyList())
    var gitDiffValue = GitDiff(projectId = "proj-1", hunks = emptyList())
    var remoteBranchesError: Exception? = null
    var searchResults: List<ProjectSearchMatch> = emptyList()

    override suspend fun capabilities() = RuntimeCapabilities(runtimeMode = RuntimeMode.STANDALONE_RND, hostAbi = "arm64-v8a")
    override suspend fun pairWithBridge(endpoint: String, expectedFingerprintSha256: String, oneTimeSecret: String): PairingEnrollment =
        error("unused")
    override suspend fun revokeBridgePairing() = Unit
    override suspend fun doctor() = DoctorReport(
        runtimeMode = RuntimeMode.STANDALONE_RND,
        hostAbi = "arm64-v8a",
        androidApiLevel = 35,
        totalRamMiB = 8192,
        freeStorageMiB = 32768,
        termuxInstalled = false,
        runCommandGranted = false,
        bridgeAuthenticated = true,
        checks = emptyList(),
        generatedAtEpochMs = 1L
    )
    override suspend fun listProfiles(): List<ToolchainProfile> = emptyList()
    override suspend fun listComponents(): List<InstalledComponent> = emptyList()
    override suspend fun installOrRepairComponent(componentId: String): InstalledComponent = error("unused")
    override suspend fun listAgents(): List<AgentAdapterInfo> = emptyList()
    override suspend fun installAgent(agentId: AgentId): AgentAdapterInfo = error("unused")
    override suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo = error("unused")
    override suspend fun listProjects(): List<Project> = emptyList()
    override suspend fun createTemplateProject(displayName: String, packageName: String, template: ProjectTemplate, profileId: String) = testProject()
    override suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String?,
        accessToken: String?,
        shallow: Boolean
    ) = testProject()
    override suspend fun setProjectTrust(projectId: String, trustState: TrustState) = testProject(id = projectId, trustState = trustState)
    override suspend fun renameProject(projectId: String, displayName: String) = testProject(id = projectId, name = displayName)
    override suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean) = Unit
    override suspend fun listFiles(projectId: String, relativePath: String, recursive: Boolean): List<FileEntry> =
        files.entries
            .filter { it.key.first == projectId }
            .map { (_, snap) ->
                FileEntry(
                    name = snap.relativePath.substringAfterLast('/'),
                    relativePath = snap.relativePath,
                    isDirectory = false,
                    sizeBytes = snap.content.length.toLong(),
                    lastModifiedEpochMs = 1L
                )
            }

    override suspend fun readFile(projectId: String, relativePath: String): FileSnapshot =
        files[projectId to relativePath] ?: error("File not found: $relativePath")

    override suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean
    ): FileRevision {
        failWriteWithConflictRevision?.let { actual ->
            throw DevKitException.ConflictRevisionException(relativePath, expectedRevision, actual)
        }
        val nextRev = "rev-${content.hashCode()}"
        files[projectId to relativePath] = FileSnapshot(
            projectId = projectId,
            relativePath = relativePath,
            content = content,
            sizeBytes = content.length.toLong(),
            revision = nextRev
        )
        return FileRevision(relativePath, nextRev, content.length.toLong(), 1L)
    }

    override suspend fun performFileAction(projectId: String, action: FileAction) {
        performedActions += projectId to action
        when (action) {
            is FileAction.CreateFile -> files[projectId to action.relativePath] =
                FileSnapshot(projectId, action.relativePath, action.initialContent, action.initialContent.length.toLong(), "rev-new")
            is FileAction.Delete -> files.remove(projectId to action.relativePath)
            is FileAction.Rename -> {
                val old = files.remove(projectId to action.fromRelativePath)
                if (old != null) files[projectId to action.toRelativePath] = old.copy(relativePath = action.toRelativePath)
            }
            is FileAction.CreateDirectory -> Unit
        }
    }

    override suspend fun searchInFiles(projectId: String, query: String, caseSensitive: Boolean): List<ProjectSearchMatch> = searchResults
    override suspend fun projectBuildModel(projectId: String): ProjectBuildModel? = null
    override suspend fun startBuild(request: BuildRequest): JobId = JobId("job-1")
    override suspend fun jobStatus(id: JobId): JobSnapshot = error("unused")
    override fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = emptyFlow()
    override suspend fun cancelJob(id: JobId): JobSnapshot = error("unused")
    override suspend fun listArtifacts(projectId: String?): List<Artifact> = emptyList()
    override suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File = destinationFile
    override suspend fun startTerminal(request: TerminalRequest): TerminalId {
        val id = TerminalId("term-${sessions.size + 1}")
        sessions += TerminalSession(
            id = id,
            projectId = request.projectId,
            agentId = request.agentId,
            title = request.agentId.name,
            state = TerminalSessionState.RUNNING,
            connectionState = ClientConnectionState.CONNECTED,
            cols = 80,
            rows = 24,
            createdAtEpochMs = 1L,
            lastAttachedAtEpochMs = 1L
        )
        return id
    }
    override suspend fun listTerminalSessions(projectId: String?): List<TerminalSession> =
        if (projectId == null) sessions.toList() else sessions.filter { it.projectId == projectId }
    override suspend fun attachTerminal(id: TerminalId): TerminalConnection =
        connections.getOrPut(id.value) { FakeTerminalConnection(id) }
    override suspend fun stopTerminal(id: TerminalId) {
        sessions.removeAll { it.id == id }
    }
    override suspend fun stageBuildDiagnostic(session: TerminalId, job: JobId, prompt: String) {
        stagedDiagnostics += Triple(session, job, prompt)
    }
    override suspend fun gitStatus(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitDiff(projectId: String): GitDiff = gitDiffValue
    override suspend fun gitStageAll(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitStageFile(projectId: String, relativePath: String): GitStatus = gitStatusValue
    override suspend fun gitUnstageFile(projectId: String, relativePath: String): GitStatus = gitStatusValue
    override suspend fun gitDiscardFile(projectId: String, relativePath: String): GitStatus = gitStatusValue
    override suspend fun gitCommit(projectId: String, message: String): GitStatus = gitStatusValue
    override suspend fun gitBranches(projectId: String): GitBranchesInfo = GitBranchesInfo(gitStatusValue.branch, listOf(gitStatusValue.branch))
    override suspend fun gitRemoteBranches(projectId: String): GitRemoteBranchesInfo {
        remoteBranchesError?.let { throw it }
        return GitRemoteBranchesInfo(emptyList())
    }
    override suspend fun gitCheckoutBranch(projectId: String, branch: String, create: Boolean): GitStatus {
        gitStatusValue = gitStatusValue.copy(branch = branch)
        return gitStatusValue
    }
    override suspend fun gitCheckoutRemoteBranch(projectId: String, branch: GitRemoteBranch): GitStatus {
        gitStatusValue = gitStatusValue.copy(branch = branch.name)
        return gitStatusValue
    }
    override suspend fun gitPull(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitPush(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitLog(projectId: String, limit: Int): List<GitCommitSummary> = emptyList()
    override suspend fun gitCreateCheckpoint(projectId: String, label: String): GitCheckpoint? =
        GitCheckpoint("refs/narutama/checkpoints/1", label, "abc123", 1L)
    override suspend fun gitListCheckpoints(projectId: String): List<GitCheckpoint> = emptyList()
    override suspend fun gitCreateRecoveryBranch(projectId: String, refName: String): String = "recovery/test"
    override suspend fun gitApplyHunk(projectId: String, patch: String, stageOnly: Boolean, reverse: Boolean): GitStatus = gitStatusValue
    override suspend fun gitListStashes(projectId: String): List<GitStashEntry> = emptyList()
    override suspend fun gitStashSave(projectId: String, message: String): GitStatus = gitStatusValue
    override suspend fun gitStashPop(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitUnshallow(projectId: String): GitStatus = gitStatusValue
    override suspend fun gitResolveConflict(projectId: String, relativePath: String, keepOurs: Boolean): GitStatus = gitStatusValue
}

package id.narutama.devkit.core.runtimeapi

import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileRevision
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitCheckpoint
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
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
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import kotlinx.coroutines.flow.Flow
import java.io.Closeable
import java.io.File

data class PairingEnrollment(
    val connectionId: String,
    val endpoint: String,
    val certFingerprintSha256: String,
    val protocolVersion: Int
)

/**
 * Duplex PTY connection abstraction. Closing this stream detaches the UI client
 * without terminating the underlying runtime PTY process (architecture.md §5.3 & §11.2).
 */
interface TerminalConnection : Closeable {
    val sessionId: TerminalId
    val outputBytes: Flow<ByteArray>
    val statusEvents: Flow<String>
    suspend fun sendInput(bytes: ByteArray)
    suspend fun resize(cols: Int, rows: Int)
}

/**
 * Core RuntimeBackend contract decoupling UI features from Termux companion vs
 * sandbox or future standalone runtimes (architecture.md §5.3).
 */
interface RuntimeBackend {
    suspend fun capabilities(): RuntimeCapabilities
    suspend fun pairWithBridge(
        endpoint: String,
        expectedFingerprintSha256: String,
        oneTimeSecret: String
    ): PairingEnrollment
    suspend fun revokeBridgePairing()
    suspend fun doctor(): DoctorReport
    suspend fun clearCaches(): Long = 0L

    // Toolchain & Environment
    suspend fun listProfiles(): List<ToolchainProfile>
    suspend fun listComponents(): List<InstalledComponent>
    suspend fun installOrRepairComponent(componentId: String): InstalledComponent

    // Canonical Projects & Filesystem
    suspend fun listProjects(): List<Project>
    suspend fun createTemplateProject(
        displayName: String,
        packageName: String,
        template: ProjectTemplate,
        profileId: String
    ): Project
    suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String? = null,
        accessToken: String? = null,
        shallow: Boolean = true
    ): Project
    suspend fun registerImportedFolder(projectId: String, folderName: String): Project =
        error("Folder import requires the built-in runtime.")
    suspend fun setProjectTrust(projectId: String, trustState: TrustState): Project
    suspend fun renameProject(projectId: String, displayName: String): Project =
        error("Renaming projects requires the built-in runtime.")
    suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean)

    suspend fun searchInFiles(
        projectId: String,
        query: String,
        caseSensitive: Boolean = false
    ): List<ProjectSearchMatch> = emptyList()

    suspend fun listFiles(
        projectId: String,
        relativePath: String = "",
        recursive: Boolean = false
    ): List<FileEntry>
    suspend fun readFile(projectId: String, relativePath: String): FileSnapshot
    suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean = false
    ): FileRevision
    suspend fun performFileAction(projectId: String, action: FileAction)

    // Git Operations
    suspend fun gitStatus(projectId: String): GitStatus
    suspend fun gitDiff(projectId: String): GitDiff
    suspend fun gitStageAll(projectId: String): GitStatus
    suspend fun gitStageFile(projectId: String, relativePath: String): GitStatus = gitStageAll(projectId)
    suspend fun gitUnstageFile(projectId: String, relativePath: String): GitStatus = gitStatus(projectId)
    suspend fun gitDiscardFile(projectId: String, relativePath: String): GitStatus = gitStatus(projectId)
    suspend fun gitCommit(projectId: String, message: String): GitStatus
    suspend fun gitBranches(projectId: String): GitBranchesInfo = GitBranchesInfo("main", listOf("main"))
    suspend fun gitCheckoutBranch(projectId: String, branch: String, create: Boolean = false): GitStatus = gitStatus(projectId)
    suspend fun gitRemoteBranches(projectId: String): GitRemoteBranchesInfo = GitRemoteBranchesInfo(emptyList())
    suspend fun gitCheckoutRemoteBranch(projectId: String, branch: GitRemoteBranch): GitStatus =
        throw UnsupportedOperationException("This runtime cannot check out remote branches.")
    suspend fun gitLog(projectId: String, limit: Int = 25): List<GitCommitSummary> = emptyList()
    suspend fun gitPull(projectId: String): GitStatus = gitStatus(projectId)
    suspend fun gitPush(projectId: String): GitStatus = gitStatus(projectId)
    suspend fun gitCreateCheckpoint(projectId: String, label: String): GitCheckpoint? = null
    suspend fun gitListCheckpoints(projectId: String): List<GitCheckpoint> = emptyList()
    suspend fun gitCreateRecoveryBranch(projectId: String, refName: String): String =
        throw UnsupportedOperationException("Checkpoint recovery is unavailable in this runtime.")
    suspend fun gitApplyHunk(projectId: String, patch: String, stageOnly: Boolean, reverse: Boolean): GitStatus = gitStatus(projectId)
    suspend fun gitListStashes(projectId: String): List<GitStashEntry> = emptyList()
    suspend fun gitStashSave(projectId: String, message: String = ""): GitStatus = gitStatus(projectId)
    suspend fun gitStashPop(projectId: String): GitStatus = gitStatus(projectId)
    suspend fun gitUnshallow(projectId: String): GitStatus = gitStatus(projectId)
    suspend fun gitResolveConflict(projectId: String, relativePath: String, keepOurs: Boolean): GitStatus = gitStatus(projectId)

    // Managed Gradle Build & Artifacts
    suspend fun projectBuildModel(projectId: String): ProjectBuildModel? = null
    suspend fun startBuild(request: BuildRequest): JobId
    suspend fun jobStatus(id: JobId): JobSnapshot
    fun observeJob(id: JobId, afterSequence: Long = 0L): Flow<JobEvent>
    suspend fun cancelJob(id: JobId): JobSnapshot
    suspend fun listArtifacts(projectId: String? = null): List<Artifact>
    suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File

    // AI Agents & Embedded PTY Terminals
    suspend fun listAgents(): List<AgentAdapterInfo>
    suspend fun installAgent(agentId: AgentId): AgentAdapterInfo
    suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo
    suspend fun listTerminalSessions(projectId: String? = null): List<TerminalSession>
    suspend fun startTerminal(request: TerminalRequest): TerminalId
    suspend fun stageBuildDiagnostic(session: TerminalId, job: JobId, prompt: String) {
        error("Build diagnostics require a connected AI session in a live runtime.")
    }
    suspend fun attachTerminal(id: TerminalId): TerminalConnection
    suspend fun stopTerminal(id: TerminalId)
}

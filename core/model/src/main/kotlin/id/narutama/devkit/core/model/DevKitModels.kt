package id.narutama.devkit.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class RuntimeMode(val label: String) {
    COMPANION_NATIVE("Termux Native Companion"),
    COMPANION_PROOT("Termux + PRoot Compatibility"),
    SANDBOX_SIMULATION("Interactive Local Sandbox"),
    STANDALONE_RND("Standalone Runtime")
}

@Serializable
enum class CompatibilityStatus(val badge: String) {
    VERIFIED("Verified"),
    CANDIDATE("Candidate"),
    EXPERIMENTAL("Experimental"),
    UNAVAILABLE("Unavailable"),
    BROKEN("Broken"),
    UNTESTED("Untested")
}

@Serializable
data class RuntimeCapabilities(
    val bridgeProtocolVersion: Int = 1,
    val runtimeMode: RuntimeMode = RuntimeMode.COMPANION_NATIVE,
    val hostAbi: String = "arm64-v8a",
    val fileAccess: Boolean = true,
    val pty: Boolean = true,
    val resize: Boolean = true,
    val cancelJob: Boolean = true,
    val agentSandbox: Boolean = false,
    val sdkProfiles: List<String> = listOf("agp87-api35-arm64", "agp87-jdk21-arm64"),
    val buildJdkVersions: List<Int> = emptyList(),
    val artifactExport: Boolean = true,
    val verifiedAgents: List<String> = listOf("shell")
)

@Serializable
enum class InstallerState(val label: String) {
    NOT_INSTALLED("Not Installed"),
    DOWNLOADING("Downloading"),
    VERIFYING("Verifying Checksum"),
    INSTALLING("Installing"),
    VALIDATING("Validating Probe"),
    READY("Ready"),
    FAILED("Failed"),
    INTERRUPTED("Interrupted"),
    REPAIR_REQUIRED("Repair Required"),
    UPDATE_AVAILABLE("Update Available")
}

@Serializable
enum class HealthStatus {
    HEALTHY,
    WARNING,
    FAILED,
    UNTESTED
}

@Serializable
data class DoctorCheckItem(
    val id: String,
    val componentName: String,
    val commandProbed: String,
    val status: HealthStatus,
    val detectedVersion: String?,
    val sanitizedMessage: String,
    val remediation: String? = null,
    val checkedAtEpochMs: Long
)

@Serializable
data class DoctorReport(
    val runtimeMode: RuntimeMode,
    val hostAbi: String,
    val androidApiLevel: Int,
    val totalRamMiB: Long,
    val freeStorageMiB: Long,
    val termuxInstalled: Boolean,
    val runCommandGranted: Boolean,
    val bridgeAuthenticated: Boolean,
    val checks: List<DoctorCheckItem>,
    val generatedAtEpochMs: Long
) {
    val overallHealthy: Boolean
        get() = checks.none { it.status == HealthStatus.FAILED } && checks.isNotEmpty()
}

@Serializable
data class ToolchainProfile(
    val id: String,
    val displayName: String,
    val manifestVersion: Int,
    val jdkVersion: String,
    val gradleVersion: String,
    val agpVersion: String,
    val compileSdk: Int,
    val buildToolsVersion: String,
    val aapt2Arm64Version: String,
    val verificationState: CompatibilityStatus,
    val isRecommendedDefault: Boolean = false,
    val notes: String = ""
)

@Serializable
data class InstalledComponent(
    val id: String,
    val name: String,
    val category: String,
    val version: String,
    val sourceProvenance: String,
    val sha256Digest: String,
    val estimatedSizeMiB: Int,
    val state: InstallerState,
    val lastDoctorAtEpochMs: Long? = null
)

@Serializable
enum class TrustState(val label: String) {
    UNTRUSTED_READ_ONLY("Read-Only (Untrusted)"),
    TRUSTED_EXECUTION("Trusted Workspace"),
    REVOKED("Trust Revoked")
}

@Serializable
enum class ProjectTemplate(
    val id: String,
    val title: String,
    val subtitle: String,
    val language: String
) {
    KOTLIN_COMPOSE(
        id = "kotlin-compose-agp87",
        title = "Kotlin + Jetpack Compose",
        subtitle = "Material 3, Edge-to-Edge, AGP 9.0.1, Gradle 9.1, SDK 36",
        language = "Kotlin"
    ),
    JAVA_XML(
        id = "java-xml-agp87",
        title = "Java + Android Views (XML)",
        subtitle = "Android Views, AGP 9.0.1, Gradle 9.1, SDK 36",
        language = "Java"
    )
}

@Serializable
data class Project(
    val id: String,
    val runtimeId: String,
    val displayName: String,
    val packageName: String,
    val relativeRootId: String,
    val templateId: String,
    val profileId: String,
    val trustState: TrustState,
    val gitBranch: String = "main",
    val remoteUrl: String? = null,
    val createdAtEpochMs: Long,
    val lastOpenedAtEpochMs: Long
)

@Serializable
data class FileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val lastModifiedEpochMs: Long = 0L
)

@Serializable
data class FileSnapshot(
    val projectId: String,
    val relativePath: String,
    val content: String,
    val sizeBytes: Long,
    val revision: String,
    val isReadOnlyLargeFile: Boolean = false,
    val isBinary: Boolean = false
)

@Serializable
data class FileRevision(
    val relativePath: String,
    val revision: String,
    val sizeBytes: Long,
    val updatedAtEpochMs: Long
)

@Serializable
sealed interface FileAction {
    @Serializable
    data class CreateFile(val relativePath: String, val initialContent: String = "") : FileAction

    @Serializable
    data class CreateDirectory(val relativePath: String) : FileAction

    @Serializable
    data class Rename(val fromRelativePath: String, val toRelativePath: String) : FileAction

    @Serializable
    data class Delete(val relativePath: String) : FileAction
}

@Serializable
enum class BuildTask(val gradleTask: String, val displayTitle: String, val isReleaseTask: Boolean = false) {
    SYNC_PROJECT("help", "Sync Gradle Project"),
    ASSEMBLE_DEBUG("assembleDebug", "Assemble Debug APK"),
    CLEAN("clean", "Clean Build Outputs"),
    TEST_DEBUG_UNIT_TEST("testDebugUnitTest", "Run JVM Unit Tests"),
    BUNDLE_RELEASE("bundleRelease", "Bundle Release AAB", isReleaseTask = true),
    GENERATE_UNSIGNED_APK("assembleRelease", "APK", isReleaseTask = true),
    GENERATE_UNSIGNED_AAB("bundleRelease", "AAB", isReleaseTask = true),
    GENERATE_SIGNED_APK("assembleRelease", "Signed APK", isReleaseTask = true),
    GENERATE_SIGNED_AAB("bundleRelease", "Signed AAB", isReleaseTask = true),
    CUSTOM("custom", "Custom Gradle Task");

    val isGenerateTask: Boolean
        get() = this in setOf(GENERATE_UNSIGNED_APK, GENERATE_UNSIGNED_AAB, GENERATE_SIGNED_APK, GENERATE_SIGNED_AAB)

    val isSignedGenerateTask: Boolean
        get() = this == GENERATE_SIGNED_APK || this == GENERATE_SIGNED_AAB
}

@Serializable
data class BuildOptions(
    val maxHeapMiB: Int = 2048,
    val workers: Int = 2,
    val offline: Boolean = false,
    val offlineFirst: Boolean = true,
    val lowResourceProfile: Boolean = false,
    val parallelProjects: Boolean = false,
    val jdkMajor: Int? = null,
    val useGradleDaemon: Boolean = false
)

@Serializable
class BuildSigning(
    val keyStoreBase64: String,
    val alias: String,
    val storePassword: String,
    val keyPassword: String
)

@Serializable
data class BuildRequest(
    val projectId: String,
    val profileId: String,
    val task: BuildTask,
    val module: String = ":app",
    val options: BuildOptions = BuildOptions(),
    val idempotencyKey: String,
    val signing: BuildSigning? = null,
    val variant: String? = null,
    val customTask: String? = null
)

@Serializable
data class ProjectBuildModel(
    val modules: List<BuildModule> = emptyList(),
    val issues: List<String> = emptyList(),
    val gradleVersion: String? = null,
    val requiredJdk: Int? = null,
    val synced: Boolean = false,
    val stale: Boolean = false
)

@Serializable
data class BuildModule(
    val path: String,
    val compileSdk: String? = null,
    val variants: List<BuildVariant> = emptyList()
)

@Serializable
data class BuildVariant(val name: String, val debuggable: Boolean)

@Serializable
data class RunTarget(val module: String, val variant: String)

data class QueuedBuild(val id: String, val title: String, val projectName: String)

@JvmInline
@Serializable
value class JobId(val value: String)

@Serializable
enum class JobStatus(val isTerminal: Boolean) {
    QUEUED(false),
    RUNNING(false),
    CANCELLING(false),
    SUCCEEDED(true),
    FAILED(true),
    CANCELLED(true),
    INTERRUPTED(true);

    fun canTransitionTo(next: JobStatus): Boolean = when (this) {
        QUEUED -> next in setOf(RUNNING, CANCELLED, INTERRUPTED)
        RUNNING -> next in setOf(SUCCEEDED, FAILED, CANCELLING, INTERRUPTED)
        CANCELLING -> next in setOf(CANCELLED, INTERRUPTED, SUCCEEDED, FAILED)
        SUCCEEDED, FAILED, CANCELLED, INTERRUPTED -> false
    }
}

@Serializable
enum class BuildErrorCategory(val title: String) {
    AAPT2_ABI("AAPT2 Native ABI Mismatch"),
    AAPT2_LINK("Android Resource Linking Error"),
    JDK_MISMATCH("JDK / JVM Target Version Mismatch"),
    SDK_MISSING("Android SDK Platform or Build-Tools Missing"),
    GRADLE_NATIVE("Gradle Native Platform Service Failure"),
    DEPENDENCY_NETWORK("Dependency Resolution / Network Failure"),
    OUT_OF_MEMORY("JVM / Daemon Out Of Memory"),
    STORAGE_FULL("Insufficient Device Disk Space"),
    KOTLIN_COMPILE("Kotlin / Java Compilation Error"),
    MANIFEST_MERGE("AndroidManifest Merge Conflict"),
    SIGNING("APK / Keystore Signing Error"),
    UNKNOWN("Unclassified Build Failure")
}

@Serializable
data class BuildDiagnostic(
    val category: BuildErrorCategory,
    val summary: String,
    val lineReference: Int?,
    val matchedExcerpt: String,
    val confidence: Float,
    val actionableGuidance: String
)

@Serializable
data class JobSnapshot(
    val id: JobId,
    val projectId: String,
    val profileId: String,
    val task: BuildTask,
    val commandArgv: List<String>,
    val status: JobStatus,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long? = null,
    val exitCode: Int? = null,
    val lastSeq: Long = 0L,
    val diagnostics: List<BuildDiagnostic> = emptyList(),
    val artifactIds: List<String> = emptyList(),
    val variant: String? = null
)

@Serializable
enum class JobEventType {
    STATE,
    LOG,
    DIAGNOSTIC,
    ARTIFACT
}

@Serializable
data class JobEvent(
    val seq: Long,
    val jobId: String,
    val type: JobEventType,
    val stream: String = "stdout",
    val message: String,
    val timestampEpochMs: Long,
    val status: JobStatus? = null,
    val diagnostic: BuildDiagnostic? = null,
    val artifact: Artifact? = null
)

@Serializable
data class Artifact(
    val id: String,
    val jobId: String,
    val projectId: String,
    val variant: String,
    val type: String, // "APK" or "AAB"
    val fileName: String,
    val relativeRef: String,
    val sizeBytes: Long,
    val sha256: String,
    val signatureVerified: Boolean,
    val reusedFromUpToDate: Boolean,
    val createdAtEpochMs: Long
) {
    val isDirectlyInstallable: Boolean
        get() = type.equals("APK", ignoreCase = true)
}

@Serializable
enum class AgentId(
    val id: String,
    val displayName: String,
    val cliBinary: String,
    val providerName: String
) {
    CODEX("codex", "OpenAI Codex CLI", "codex", "OpenAI (BYOA / API Key)"),
    CLAUDE_CODE("claude-code", "Anthropic Claude Code", "claude", "Anthropic (BYOA / API Key)"),
    ANTIGRAVITY("antigravity", "Google Antigravity CLI", "agy", "Google Account (Provider-Native)"),
    OPENAI_COMPATIBLE("openai-compatible", "OpenAI-compatible Agent", "api-agent", "Custom API endpoint"),
    OPENCODE("opencode", "OpenCode Multi-Provider", "opencode", "User-Selected Provider (BYOK)"),
    SHELL("shell", "Termux POSIX Shell", "bash", "Local Runtime (No Cloud Account)")
}

@Serializable
enum class AuthState(val badge: String) {
    UNKNOWN("Auth Unknown"),
    NEEDS_LOGIN("Needs Provider Login"),
    READY("Authenticated"),
    EXPIRED("Session Expired"),
    UNSUPPORTED("Unsupported on Host"),
    NOT_REQUIRED("No Login Needed")
}

@Serializable
data class AgentAdapterInfo(
    val agentId: AgentId,
    val adapterId: String,
    val pinnedVersion: String,
    val runtimeStrategy: String,
    val installSource: String,
    val compatibility: CompatibilityStatus,
    val installerState: InstallerState,
    val authState: AuthState,
    val requiresPty: Boolean = true,
    val sandboxVerified: Boolean = false,
    val resumeVerified: Boolean = false,
    val authInstructions: String,
    val transparencyNotice: String
)

/**
 * Metadata for an optional on-device built AI CLI companion APK pack.
 * Displayed in the Agents download dialog before downloading directly from upstream.
 */
@Serializable
data class AgentPackCatalogEntry(
    val agentId: AgentId,
    val packageName: String,
    val displayName: String,
    val version: String,
    val approxDownloadSize: String,
    val approxInstalledSize: String,
    val upstreamLabel: String,
    val upstreamUrl: String,
    val licenseNote: String,
    val hardwareNote: String? = null
)

/**
 * Live progress state for downloading, packaging, and signing an on-device agent pack.
 */
data class AgentPackInstallState(
    val agentId: AgentId,
    val phaseLabel: String,
    val progress: Float? = null,
    val detail: String? = null,
    val error: String? = null,
    val isWorking: Boolean = true
)

@JvmInline
@Serializable
value class TerminalId(val value: String)

@Serializable
data class OpenAiAgentConfig(val baseUrl: String, val model: String, val apiKey: String) {
    override fun toString(): String = "OpenAiAgentConfig([redacted])"
}

@Serializable
data class TerminalRequest(
    val projectId: String,
    val agentId: AgentId,
    val initialCols: Int = 100,
    val initialRows: Int = 32,
    val openAiConfig: OpenAiAgentConfig? = null
)

@Serializable
enum class TerminalSessionState(val label: String) {
    STARTING("Starting"),
    RUNNING("Running"),
    DETACHED("Detached (Alive)"),
    EXITED("Exited"),
    INTERRUPTED("Interrupted")
}

@Serializable
enum class ClientConnectionState(val label: String) {
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting"),
    DISCONNECTED("Disconnected")
}

@Serializable
data class TerminalSession(
    val id: TerminalId,
    val projectId: String,
    val agentId: AgentId,
    val title: String,
    val state: TerminalSessionState,
    val connectionState: ClientConnectionState,
    val cols: Int,
    val rows: Int,
    val exitCode: Int? = null,
    val createdAtEpochMs: Long,
    val lastAttachedAtEpochMs: Long
)

@Serializable
enum class GitChangeType(val code: String) {
    MODIFIED("M"),
    ADDED("A"),
    DELETED("D"),
    UNTRACKED("?"),
    CONFLICTED("U")
}

@Serializable
data class GitFileChange(
    val relativePath: String,
    val changeType: GitChangeType,
    val staged: Boolean,
    val touchesBuildScripts: Boolean = false
)

@Serializable
data class GitStatus(
    val projectId: String,
    val branch: String,
    val aheadCount: Int = 0,
    val behindCount: Int = 0,
    val changes: List<GitFileChange> = emptyList(),
    val requiresTrustRevalidation: Boolean = false,
    val commitHash: String? = null,
    val hasConflicts: Boolean = false,
    val isShallow: Boolean = false
)

@Serializable
data class GitCheckpoint(
    val refName: String,
    val commitHash: String,
    val label: String,
    val createdAtEpochMs: Long
)

@Serializable
data class GitStashEntry(
    val index: Int,
    val ref: String,
    val message: String
)

@Serializable
data class WirelessAdbSummary(
    val statusLabel: String = "Disconnected",
    val isConnected: Boolean = false,
    val isPaired: Boolean = false,
    val discoveredPairingPort: Int? = null,
    val discoveredConnectPort: Int? = null,
    val connectedEndpoint: String? = null,
    val lastMessage: String? = null
)

@Serializable
enum class BuildPhaseStage(val label: String) {
    CONFIGURE("Configure"),
    SYNC_KSP("Sync/KSP"),
    KOTLIN("Kotlin"),
    RESOURCES("Resources"),
    DEX("DEX"),
    PACKAGE_SIGN("Package/Sign")
}

@Serializable
data class BuildPhaseProgress(
    val activeStage: BuildPhaseStage? = null,
    val completedStages: Set<BuildPhaseStage> = emptySet(),
    val stageDurationsMs: Map<BuildPhaseStage, Long> = emptyMap(),
    val totalElapsedMs: Long = 0L,
    val previousTotalDurationMs: Long? = null,
    val cacheHitCount: Int = 0,
    val isOfflineRun: Boolean = false
)

@Serializable
data class GitDiffHunk(
    val relativePath: String,
    val changeType: GitChangeType,
    val additions: Int,
    val deletions: Int,
    val unifiedPatch: String
)

@Serializable
data class GitDiff(
    val projectId: String,
    val hunks: List<GitDiffHunk>,
    val truncated: Boolean = false
)

@Serializable
data class GitCommitSummary(
    val hash: String,
    val shortHash: String,
    val author: String,
    val dateIso: String,
    val subject: String
)

@Serializable
data class GitBranchesInfo(
    val current: String,
    val branches: List<String> = emptyList(),
    val hasRemotes: Boolean = false
)

data class GitRemoteBranch(val remote: String, val name: String) {
    val displayName: String get() = "$remote/$name"
}

data class GitRemoteBranchesInfo(
    val branches: List<GitRemoteBranch>,
    val errors: List<String> = emptyList()
)

@Serializable
data class ProjectSearchMatch(
    val relativePath: String,
    val line: Int,
    val column: Int,
    val preview: String
)

@Serializable
data class SavedKeystoreProfile(
    val id: String,
    val displayName: String,
    val alias: String,
    val fileName: String
)

@Serializable
data class DeviceTelemetry(
    val hostAbi: String,
    val isArm64Supported: Boolean,
    val androidRelease: String,
    val sdkInt: Int,
    val deviceModel: String,
    val totalRamMiB: Long,
    val availableRamMiB: Long,
    val freeStorageMiB: Long,
    val thermalStatusLabel: String,
    val isLowMemoryWarning: Boolean,
    val isLowStorageWarning: Boolean
)

@Serializable
data class StandaloneGateCheck(
    val id: String,
    val title: String,
    val passed: Boolean,
    val statusBadge: String,
    val technicalFinding: String
)

sealed class DevKitException(
    val errorCode: String,
    override val message: String,
    val recoverable: Boolean = true
) : Exception(message) {
    class ConflictRevisionException(
        val path: String,
        val expectedRevision: String,
        val actualRevision: String
    ) : DevKitException(
        errorCode = "STALE_REVISION_412",
        message = "External modification detected on '$path' (expected $expectedRevision, found $actualRevision).",
        recoverable = true
    )

    class UntrustedProjectException(val projectId: String) : DevKitException(
        errorCode = "UNTRUSTED_PROJECT_403",
        message = "Project '$projectId' is in Read-Only mode. Review build scripts and grant execution trust first.",
        recoverable = true
    )

    class BusyBuildLockException(val activeJobId: String) : DevKitException(
        errorCode = "BUSY_BUILD_LOCK_409",
        message = "Another managed build ($activeJobId) is currently running. Global concurrency cap is 1.",
        recoverable = true
    )

    class SecurityViolationException(reason: String) : DevKitException(
        errorCode = "SECURITY_VIOLATION_403",
        message = reason,
        recoverable = false
    )

    class GitAuthenticationRequiredException(reason: String) : DevKitException(
        errorCode = "GIT_AUTHENTICATION_REQUIRED",
        message = reason
    )
}

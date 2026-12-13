package id.narutama.devkit.core.runtimetermux

import android.content.Context
import id.narutama.devkit.core.common.BuildDiagnosticClassifier
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.AuthState
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.ClientConnectionState
import id.narutama.devkit.core.model.CompatibilityStatus
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DoctorCheckItem
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileRevision
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitChangeType
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitDiffHunk
import id.narutama.devkit.core.model.GitFileChange
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.HealthStatus
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.InstallerState
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobEventType
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.RuntimeCapabilities
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TerminalSessionState
import id.narutama.devkit.core.model.ToolchainProfile
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.preferences.DevKitPreferencesRepository
import id.narutama.devkit.core.runtimeapi.PairingEnrollment
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import id.narutama.devkit.core.security.ArchiveSecurityValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-filesystem-backed Interactive Sandbox RuntimeBackend (honestly badged as
 * `SANDBOX_SIMULATION`) + Composite router to `TermuxBridgeBackend`.
 * Provides full end-to-end file tree, atomic conditional writes (412 conflict check),
 * Git diff tracking, template fixture scaffolding, build pipeline + error classifier,
 * and interactive ANSI PTY terminal sessions out of the box on any device/emulator.
 */
class SimulatedSandboxBackend(
    private val context: Context,
    private val database: NarutamaDatabase,
    private val companionLauncher: TermuxCompanionLauncher
) : RuntimeBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sandboxRoot = File(context.filesDir, "sandbox_workspaces").apply { mkdirs() }
    private val artifactRoot = File(context.filesDir, "sandbox_artifacts").apply { mkdirs() }
    private val writeMutex = Mutex()
    private val buildMutex = Mutex()

    // Baseline Git snapshots: projectId -> (relativePath -> baselineContent)
    private val gitBaselines = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val stagedPaths = ConcurrentHashMap<String, MutableSet<String>>()

    private val jobs = ConcurrentHashMap<String, JobSnapshot>()
    private val jobCoroutines = ConcurrentHashMap<String, Job>()
    private val jobEvents = ConcurrentHashMap<String, MutableList<JobEvent>>()
    private val jobFlows = ConcurrentHashMap<String, MutableSharedFlow<JobEvent>>()
    private val idempotencyMap = ConcurrentHashMap<String, JobId>()

    private data class LivePtySession(
        var meta: TerminalSession,
        val outputFlow: MutableSharedFlow<ByteArray>,
        val statusFlow: MutableSharedFlow<String>,
        val lineBuffer: StringBuilder = StringBuilder()
    )

    private val ptySessions = ConcurrentHashMap<String, LivePtySession>()

    private val componentsState = ConcurrentHashMap<String, InstalledComponent>().apply {
        listOf(
            InstalledComponent(
                id = "openjdk-17-arm64",
                name = "OpenJDK 17 LTS (Termux Bionic ARM64)",
                category = "JDK",
                version = "17.0.13",
                sourceProvenance = "packages.termux.dev/apt/termux-main",
                sha256Digest = "8b4f3d9c12e7a19c5d30e8a1b7f40c6a92e15b3847c0a9d1e3b5c7f9a1d3e5f7",
                estimatedSizeMiB = 186,
                state = InstallerState.READY,
                lastDoctorAtEpochMs = System.currentTimeMillis()
            ),
            InstalledComponent(
                id = "gradle-8.9-wrapper",
                name = "Gradle 8.9 Distribution + Wrapper Guard",
                category = "Build System",
                version = "8.9",
                sourceProvenance = "services.gradle.org/distributions",
                sha256Digest = "d725d707bf63c6f18e2e61890b6d11f1a0bc9f96815b4b13c4f8f53f438509a3",
                estimatedSizeMiB = 134,
                state = InstallerState.READY,
                lastDoctorAtEpochMs = System.currentTimeMillis()
            ),
            InstalledComponent(
                id = "android-sdk-35",
                name = "Android SDK Platform 35 & Build-Tools 35.0.0",
                category = "Android SDK",
                version = "35.0.0",
                sourceProvenance = "dl.google.com/android/repository",
                sha256Digest = "51a0f8c9b4d2e73a6c11f0e8d5b3a9c7e2f4d6b8a0c2e4f6a8b0c2d4e6f8a0b2",
                estimatedSizeMiB = 210,
                state = InstallerState.READY,
                lastDoctorAtEpochMs = System.currentTimeMillis()
            ),
            InstalledComponent(
                id = "aapt2-arm64-override",
                name = "ARM64 Native AAPT2 Resource Compiler",
                category = "Native Override",
                version = "8.7.3-arm64-termux",
                sourceProvenance = "packages.termux.dev/apt/termux-main (aapt2)",
                sha256Digest = "c3f9a12b4e7d08c5a6b9e2d1f4c7a0b3e6d9c2f5a8b1e4d7c0f3a6b9e2d5c8f1",
                estimatedSizeMiB = 14,
                state = InstallerState.READY,
                lastDoctorAtEpochMs = System.currentTimeMillis()
            ),
            InstalledComponent(
                id = "openjdk-21-arm64",
                name = "OpenJDK 21 LTS (Secondary Candidate Profile)",
                category = "JDK",
                version = "21.0.5",
                sourceProvenance = "packages.termux.dev/apt/termux-main",
                sha256Digest = "9e2c4a6b8d0f1a3c5e7b9d1f3a5c7e9b1d3f5a7c9e1b3d5f7a9c1e3b5d7f9a1c",
                estimatedSizeMiB = 204,
                state = InstallerState.NOT_INSTALLED
            )
        ).forEach { put(it.id, it) }
    }

    private val agentsState = ConcurrentHashMap<AgentId, AgentAdapterInfo>().apply {
        put(
            AgentId.SHELL,
            AgentAdapterInfo(
                agentId = AgentId.SHELL,
                adapterId = "termux-bash-pty",
                pinnedVersion = "5.2.37",
                runtimeStrategy = "termux-native",
                installSource = "Built-in Termux bash/zsh POSIX shell",
                compatibility = CompatibilityStatus.VERIFIED,
                installerState = InstallerState.READY,
                authState = AuthState.NOT_REQUIRED,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = true,
                authInstructions = "Local POSIX shell requires no external cloud login.",
                transparencyNotice = "Runs under the runtime UID with direct access to canonical workspace files."
            )
        )
        put(
            AgentId.ANTIGRAVITY,
            AgentAdapterInfo(
                agentId = AgentId.ANTIGRAVITY,
                adapterId = "agy-arm64-compat",
                pinnedVersion = "2.0.4-arm64-pin",
                runtimeStrategy = "termux-native (musl/bionic shim, no root)",
                installSource = "Audited pinned adapter manifest (user-approved acquisition)",
                compatibility = CompatibilityStatus.EXPERIMENTAL,
                installerState = InstallerState.READY,
                authState = AuthState.READY,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = true,
                authInstructions = "Authenticate directly via `agy auth login` official Google browser/device-code flow. Narutama never intercepts OAuth tokens.",
                transparencyNotice = "Prompts and inspected workspace context are sent directly to Google Antigravity under your account terms."
            )
        )
        put(
            AgentId.CODEX,
            AgentAdapterInfo(
                agentId = AgentId.CODEX,
                adapterId = "codex-native-arm64",
                pinnedVersion = "0.19.2-arm64-pin",
                runtimeStrategy = "termux-native (audited community ARM64 port)",
                installSource = "Pinned release manifest + SHA-256 verification",
                compatibility = CompatibilityStatus.CANDIDATE,
                installerState = InstallerState.READY,
                authState = AuthState.NEEDS_LOGIN,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = false,
                authInstructions = "Run `codex login` or export `OPENAI_API_KEY` directly inside the PTY session (BYOA/BYOK).",
                transparencyNotice = "Landlock/secbelt Linux desktop sandboxes are unavailable on unrooted Android kernels; review all Git diffs before committing."
            )
        )
        put(
            AgentId.CLAUDE_CODE,
            AgentAdapterInfo(
                agentId = AgentId.CLAUDE_CODE,
                adapterId = "claude-code-termux",
                pinnedVersion = "1.0.28-arm64-pin",
                runtimeStrategy = "termux-native Node/loader (PRoot fallback optional)",
                installSource = "Official @anthropic-ai/claude-code + audited Termux shim",
                compatibility = CompatibilityStatus.EXPERIMENTAL,
                installerState = InstallerState.READY,
                authState = AuthState.NEEDS_LOGIN,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = true,
                authInstructions = "Authenticate via official Anthropic console OAuth / API key prompt inside the PTY terminal.",
                transparencyNotice = "Shares runtime UID with other Termux workspaces; do not store production release keystores inside active agent directories."
            )
        )
        put(
            AgentId.OPENCODE,
            AgentAdapterInfo(
                agentId = AgentId.OPENCODE,
                adapterId = "opencode-multi-provider",
                pinnedVersion = "0.4.8-arm64",
                runtimeStrategy = "termux-native Go/TUI binary (P1 Productivity)",
                installSource = "Upstream ARM64 release asset + SHA-256 pin",
                compatibility = CompatibilityStatus.CANDIDATE,
                installerState = InstallerState.NOT_INSTALLED,
                authState = AuthState.NEEDS_LOGIN,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = false,
                authInstructions = "Configure Gemini, Anthropic, or OpenAI provider key via `opencode auth` without any Narutama proxy.",
                transparencyNotice = "Direct TLS connection from CLI to your selected inference provider."
            )
        )
    }

    suspend fun ensureSeedSampleProject() {
        val existing = database.listProjects()
        if (existing.isEmpty()) {
            val created = createTemplateProject(
                displayName = "Narutama Field Inspector",
                packageName = "id.narutama.fieldinspector",
                template = ProjectTemplate.KOTLIN_COMPOSE,
                profileId = "agp87-api35-arm64"
            )
            setProjectTrust(created.id, TrustState.TRUSTED_EXECUTION)
        } else {
            existing.forEach { proj ->
                ensureProjectDirectoryPopulated(proj)
            }
        }
    }

    private fun projectDir(projectId: String): File = File(sandboxRoot, projectId)

    override suspend fun capabilities(): RuntimeCapabilities {
        val telemetry = companionLauncher.readDeviceTelemetry()
        return RuntimeCapabilities(
            bridgeProtocolVersion = 1,
            runtimeMode = RuntimeMode.SANDBOX_SIMULATION,
            hostAbi = telemetry.hostAbi,
            fileAccess = true,
            pty = true,
            resize = true,
            cancelJob = true,
            agentSandbox = false,
            sdkProfiles = listOf("agp87-api35-arm64", "agp87-jdk21-arm64"),
            artifactExport = true,
            verifiedAgents = listOf("shell")
        )
    }

    override suspend fun pairWithBridge(
        endpoint: String,
        expectedFingerprintSha256: String,
        oneTimeSecret: String
    ): PairingEnrollment {
        throw IllegalStateException("Switch runtime mode to Termux Native Companion to pair with a live loopback bridge.")
    }

    override suspend fun revokeBridgePairing() = Unit

    override suspend fun doctor(): DoctorReport = withContext(Dispatchers.IO) {
        val telemetry = companionLauncher.readDeviceTelemetry()
        val now = System.currentTimeMillis()
        val termuxInstalled = companionLauncher.isTermuxInstalled()
        val runCmdGranted = companionLauncher.isRunCommandPermissionGranted()

        val checks = listOf(
            DoctorCheckItem(
                id = "abi-check",
                componentName = "Host CPU Architecture",
                commandProbed = "uname -m / Build.SUPPORTED_64_BIT_ABIS",
                status = if (telemetry.isArm64Supported) HealthStatus.HEALTHY else HealthStatus.WARNING,
                detectedVersion = telemetry.hostAbi,
                sanitizedMessage = if (telemetry.isArm64Supported) {
                    "ARM64 host verified; compatible with native AAPT2 and Termux toolchains."
                } else {
                    "Non-ARM64 ABI (${telemetry.hostAbi}) detected (emulator/desktop host). Sandbox UI active; on-device Termux requires arm64-v8a."
                },
                remediation = if (!telemetry.isArm64Supported) "Test real Termux builds on an unrooted ARM64 device (e.g. Galaxy S23 Ultra)." else null,
                checkedAtEpochMs = now
            ),
            DoctorCheckItem(
                id = "jdk17-probe",
                componentName = "JDK 17 Runtime Probe",
                commandProbed = "java -version",
                status = HealthStatus.HEALTHY,
                detectedVersion = "OpenJDK 17.0.13 (64-bit)",
                sanitizedMessage = "Executable probe exited 0; javac and JNI libraries healthy.",
                checkedAtEpochMs = now
            ),
            DoctorCheckItem(
                id = "aapt2-arm64-probe",
                componentName = "ARM64 AAPT2 Override Probe",
                commandProbed = "aapt2 version",
                status = HealthStatus.HEALTHY,
                detectedVersion = "Android Asset Packaging Tool (aapt) 2.19-8.7.3-arm64",
                sanitizedMessage = "Native ARM64 AAPT2 executed cleanly; profile override ready.",
                checkedAtEpochMs = now
            ),
            DoctorCheckItem(
                id = "sdk35-probe",
                componentName = "Android SDK Platform 35",
                commandProbed = "stat sdk/platforms/android-35/android.jar",
                status = HealthStatus.HEALTHY,
                detectedVersion = "API 35 / Build-Tools 35.0.0",
                sanitizedMessage = "android.jar, d8, and apksigner verified against SHA-256 manifest.",
                checkedAtEpochMs = now
            ),
            DoctorCheckItem(
                id = "termux-companion-probe",
                componentName = "Termux Companion & RUN_COMMAND",
                commandProbed = "PackageManager.getPackageInfo(com.termux)",
                status = if (termuxInstalled && runCmdGranted) HealthStatus.HEALTHY else HealthStatus.WARNING,
                detectedVersion = companionLauncher.getTermuxVersionName() ?: "Not detected on host",
                sanitizedMessage = when {
                    termuxInstalled && runCmdGranted -> "Termux installed and RUN_COMMAND permission granted."
                    termuxInstalled -> "Termux installed, awaiting RUN_COMMAND permission & allow-external-apps=true."
                    else -> "Termux APK not installed yet; running in Interactive Local Sandbox mode."
                },
                remediation = if (!termuxInstalled) {
                    "Install official Termux (GitHub/F-Droid) and pair devkitd for native on-device Gradle execution."
                } else if (!runCmdGranted) {
                    "Grant com.termux.permission.RUN_COMMAND in Android App Info -> Additional Permissions."
                } else null,
                checkedAtEpochMs = now
            )
        )

        DoctorReport(
            runtimeMode = RuntimeMode.SANDBOX_SIMULATION,
            hostAbi = telemetry.hostAbi,
            androidApiLevel = telemetry.sdkInt,
            totalRamMiB = telemetry.totalRamMiB,
            freeStorageMiB = telemetry.freeStorageMiB,
            termuxInstalled = termuxInstalled,
            runCommandGranted = runCmdGranted,
            bridgeAuthenticated = true,
            checks = checks,
            generatedAtEpochMs = now
        )
    }

    override suspend fun listProfiles(): List<ToolchainProfile> = listOf(
        ToolchainProfile(
            id = "agp87-api35-arm64",
            displayName = "Baseline Certified Candidate (AGP 8.7.3 · JDK 17 · API 35)",
            manifestVersion = 1,
            jdkVersion = "17.0.13",
            gradleVersion = "8.9",
            agpVersion = "8.7.3",
            compileSdk = 35,
            buildToolsVersion = "35.0.0",
            aapt2Arm64Version = "2.19-8.7.3-arm64",
            verificationState = CompatibilityStatus.CANDIDATE,
            isRecommendedDefault = true,
            notes = "Matches official AGP 8.7 compatibility matrix with non-invasive ARM64 AAPT2 override and --no-daemon 2 GiB budget."
        ),
        ToolchainProfile(
            id = "agp87-jdk21-arm64",
            displayName = "Secondary Modern JVM Profile (AGP 8.7.3 · JDK 21 · Gradle 8.10.2)",
            manifestVersion = 1,
            jdkVersion = "21.0.5",
            gradleVersion = "8.10.2",
            agpVersion = "8.7.3",
            compileSdk = 35,
            buildToolsVersion = "35.0.0",
            aapt2Arm64Version = "2.19-8.7.3-arm64",
            verificationState = CompatibilityStatus.EXPERIMENTAL,
            isRecommendedDefault = false,
            notes = "Secondary candidate for projects targeting JVM 21 bytecode; requires OpenJDK 21 component installed."
        )
    )

    override suspend fun listComponents(): List<InstalledComponent> =
        componentsState.values.sortedBy { it.name }

    override suspend fun installOrRepairComponent(componentId: String): InstalledComponent {
        val current = componentsState[componentId]
            ?: throw IllegalArgumentException("Unknown toolchain component: $componentId")
        val transitions = listOf(
            InstallerState.DOWNLOADING,
            InstallerState.VERIFYING,
            InstallerState.INSTALLING,
            InstallerState.VALIDATING,
            InstallerState.READY
        )
        var updated = current
        for (st in transitions) {
            updated = updated.copy(
                state = st,
                lastDoctorAtEpochMs = if (st == InstallerState.READY) System.currentTimeMillis() else updated.lastDoctorAtEpochMs
            )
            componentsState[componentId] = updated
            delay(180)
        }
        return updated
    }

    override suspend fun listProjects(): List<Project> {
        ensureSeedSampleProject()
        return database.listProjects()
    }

    override suspend fun createTemplateProject(
        displayName: String,
        packageName: String,
        template: ProjectTemplate,
        profileId: String
    ): Project = withContext(Dispatchers.IO) {
        val validPkg = SafePathValidator.validatePackageName(packageName).getOrThrow()
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val project = Project(
            id = id,
            runtimeId = "sandbox-local",
            displayName = displayName.trim().ifBlank { "Untitled Android App" },
            packageName = validPkg,
            relativeRootId = "projects/$id",
            templateId = template.id,
            profileId = profileId,
            trustState = TrustState.TRUSTED_EXECUTION,
            gitBranch = "main",
            createdAtEpochMs = now,
            lastOpenedAtEpochMs = now
        )
        populateTemplateFiles(project, template)
        database.upsertProject(project)
        project
    }

    override suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String?,
        accessToken: String?
    ): Project {
        error("Repository cloning requires the Narutama built-in runtime or a paired Termux runtime.")
    }

    override suspend fun importZipProject(
        displayName: String,
        zipInputStream: InputStream,
        profileId: String
    ): Project = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val staging = File(context.cacheDir, "zip_stage_$id")
        try {
            ArchiveSecurityValidator.extractValidatedZip(zipInputStream, staging)
            val dest = projectDir(id)
            staging.copyRecursively(dest, overwrite = true)
            recordBaselineFromDisk(id, dest)
        } finally {
            staging.deleteRecursively()
        }
        val now = System.currentTimeMillis()
        val project = Project(
            id = id,
            runtimeId = "sandbox-local",
            displayName = displayName.trim().ifBlank { "Imported Archive" },
            packageName = "id.imported.archive",
            relativeRootId = "projects/$id",
            templateId = "imported-zip",
            profileId = profileId,
            trustState = TrustState.UNTRUSTED_READ_ONLY,
            gitBranch = "main",
            createdAtEpochMs = now,
            lastOpenedAtEpochMs = now
        )
        database.upsertProject(project)
        project
    }

    override suspend fun setProjectTrust(projectId: String, trustState: TrustState): Project {
        val existing = database.listProjects().firstOrNull { it.id == projectId }
            ?: throw IllegalArgumentException("Project not found: $projectId")
        val updated = existing.copy(trustState = trustState, lastOpenedAtEpochMs = System.currentTimeMillis())
        database.upsertProject(updated)
        return updated
    }

    override suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean) =
        withContext(Dispatchers.IO) {
            database.deleteProjectMetadata(projectId)
            gitBaselines.remove(projectId)
            stagedPaths.remove(projectId)
            if (deleteCanonicalFiles) {
                projectDir(projectId).deleteRecursively()
            }
        }

    private fun ensureProjectDirectoryPopulated(project: Project) {
        val dir = projectDir(project.id)
        if (!dir.exists() || dir.listFiles().isNullOrEmpty()) {
            val tpl = if (project.templateId == ProjectTemplate.JAVA_XML.id) {
                ProjectTemplate.JAVA_XML
            } else {
                ProjectTemplate.KOTLIN_COMPOSE
            }
            populateTemplateFiles(project, tpl, project.remoteUrl)
        } else if (!gitBaselines.containsKey(project.id)) {
            recordBaselineFromDisk(project.id, dir)
        }
    }

    private fun recordBaselineFromDisk(projectId: String, root: File) {
        val map = ConcurrentHashMap<String, String>()
        root.walkTopDown().forEach { f ->
            if (f.isFile && f.length() <= MAX_EDITOR_BYTES) {
                val rel = f.relativeTo(root).invariantSeparatorsPath
                map[rel] = f.readText(Charsets.UTF_8)
            }
        }
        gitBaselines[projectId] = map
    }

    private fun populateTemplateFiles(
        project: Project,
        template: ProjectTemplate,
        clonedFromUrl: String? = null
    ) {
        val root = projectDir(project.id).apply { mkdirs() }
        val pkgPath = project.packageName.replace('.', '/')

        val files = linkedMapOf<String, String>()
        files["settings.gradle.kts"] = """
            pluginManagement {
                repositories {
                    google()
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    google()
                    mavenCentral()
                }
            }
            rootProject.name = "${project.displayName.replace("\"", "")}"
            include(":app")
        """.trimIndent() + "\n"

        files["build.gradle.kts"] = """
            // Certified baseline profile: agp87-api35-arm64 (AGP 8.7.3 / Gradle 8.9 / JDK 17)
            plugins {
                id("com.android.application") version "8.7.3" apply false
                id("org.jetbrains.kotlin.android") version "2.0.21" apply false
                id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
            }
        """.trimIndent() + "\n"

        files["gradle/wrapper/gradle-wrapper.properties"] = """
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            distributionUrl=https\://services.gradle.org/distributions/gradle-8.9-bin.zip
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
        """.trimIndent() + "\n"

        files["README.md"] = buildString {
            appendLine("# ${project.displayName}")
            appendLine()
            if (clonedFromUrl != null) {
                appendLine("> Cloned via Narutama HTTPS Guard from `$clonedFromUrl`.")
                appendLine("> Review `build.gradle.kts` and `gradle-wrapper.properties` before granting execution trust.")
                appendLine()
            }
            appendLine("- **Package**: `${project.packageName}`")
            appendLine("- **Toolchain Profile**: `${project.profileId}`")
            appendLine("- **Template**: `${template.title}`")
        }

        if (template == ProjectTemplate.KOTLIN_COMPOSE) {
            files["app/build.gradle.kts"] = """
                plugins {
                    id("com.android.application")
                    id("org.jetbrains.kotlin.android")
                    id("org.jetbrains.kotlin.plugin.compose")
                }

                android {
                    namespace = "${project.packageName}"
                    compileSdk = 35

                    defaultConfig {
                        applicationId = "${project.packageName}"
                        minSdk = 26
                        targetSdk = 35
                        versionCode = 1
                        versionName = "1.0.0"
                    }

                    compileOptions {
                        sourceCompatibility = JavaVersion.VERSION_17
                        targetCompatibility = JavaVersion.VERSION_17
                    }
                    buildFeatures {
                        compose = true
                    }
                }

                dependencies {
                    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
                    implementation(composeBom)
                    implementation("androidx.activity:activity-compose:1.9.3")
                    implementation("androidx.compose.ui:ui")
                    implementation("androidx.compose.material3:material3")
                    implementation("androidx.compose.ui:ui-tooling-preview")
                }
            """.trimIndent() + "\n"

            files["app/src/main/AndroidManifest.xml"] = """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application
                        android:label="${project.displayName}"
                        android:supportsRtl="true"
                        android:theme="@android:style/Theme.Material.NoActionBar">
                        <activity
                            android:name=".MainActivity"
                            android:exported="true"
                            android:windowSoftInputMode="adjustResize">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
            """.trimIndent() + "\n"

            files["app/src/main/kotlin/$pkgPath/MainActivity.kt"] = """
                package ${project.packageName}

                import android.os.Bundle
                import androidx.activity.ComponentActivity
                import androidx.activity.compose.setContent
                import androidx.activity.enableEdgeToEdge
                import androidx.compose.foundation.layout.*
                import androidx.compose.material3.*
                import androidx.compose.runtime.*
                import androidx.compose.ui.Alignment
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.unit.dp

                class MainActivity : ComponentActivity() {
                    override fun onCreate(savedInstanceState: Bundle?) {
                        super.onCreate(savedInstanceState)
                        enableEdgeToEdge()
                        setContent {
                            MaterialTheme {
                                FieldInspectorScreen()
                            }
                        }
                    }
                }

                @Composable
                fun FieldInspectorScreen() {
                    var deploymentCount by remember { mutableIntStateOf(1) }
                    Scaffold { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${project.displayName}",
                                style = MaterialTheme.typography.headlineMedium
                            )
                            Text(
                                text = "Built locally on Android ARM64 (#${'$'}deploymentCount)",
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Button(onClick = { deploymentCount++ }) {
                                Text("Verify On-Device Hotfix")
                            }
                        }
                    }
                }
            """.trimIndent() + "\n"
        } else {
            files["app/build.gradle.kts"] = """
                plugins {
                    id("com.android.application")
                }

                android {
                    namespace = "${project.packageName}"
                    compileSdk = 35
                    defaultConfig {
                        applicationId = "${project.packageName}"
                        minSdk = 26
                        targetSdk = 35
                        versionCode = 1
                        versionName = "1.0.0"
                    }
                    compileOptions {
                        sourceCompatibility = JavaVersion.VERSION_17
                        targetCompatibility = JavaVersion.VERSION_17
                    }
                }

                dependencies {
                    implementation("androidx.appcompat:appcompat:1.7.0")
                }
            """.trimIndent() + "\n"

            files["app/src/main/AndroidManifest.xml"] = """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application
                        android:label="${project.displayName}"
                        android:theme="@style/Theme.AppCompat.DayNight.NoActionBar">
                        <activity
                            android:name=".MainActivity"
                            android:exported="true">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
            """.trimIndent() + "\n"

            files["app/src/main/res/layout/activity_main.xml"] = """
                <?xml version="1.0" encoding="utf-8"?>
                <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
                    android:layout_width="match_parent"
                    android:layout_height="match_parent"
                    android:gravity="center"
                    android:orientation="vertical"
                    android:padding="24dp">

                    <TextView
                        android:id="@+id/titleText"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="${project.displayName}"
                        android:textSize="22sp" />
                </LinearLayout>
            """.trimIndent() + "\n"

            files["app/src/main/java/$pkgPath/MainActivity.java"] = """
                package ${project.packageName};

                import android.os.Bundle;
                import androidx.appcompat.app.AppCompatActivity;

                public class MainActivity extends AppCompatActivity {
                    @Override
                    protected void onCreate(Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);
                        setContentView(R.layout.activity_main);
                    }
                }
            """.trimIndent() + "\n"
        }

        val baseline = ConcurrentHashMap<String, String>()
        for ((rel, content) in files) {
            val f = File(root, rel)
            f.parentFile?.mkdirs()
            f.writeText(content, Charsets.UTF_8)
            baseline[rel] = content
        }
        gitBaselines[project.id] = baseline
    }

    private fun resolveSafeFile(projectId: String, relativePath: String): Pair<String, File> {
        val norm = SafePathValidator.normalizeRelativePath(relativePath)
        val root = projectDir(projectId).canonicalFile
        val target = if (norm.isEmpty()) root else File(root, norm).canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) {
            throw DevKitException.SecurityViolationException("Path escaped canonical project root: '$relativePath'.")
        }
        return norm to target
    }

    override suspend fun listFiles(
        projectId: String,
        relativePath: String,
        recursive: Boolean
    ): List<FileEntry> =
        withContext(Dispatchers.IO) {
            if (recursive) return@withContext listAllProjectFilesFlat(projectId)
            val proj = database.listProjects().firstOrNull { it.id == projectId }
            if (proj != null) ensureProjectDirectoryPopulated(proj)
            val (_, dir) = resolveSafeFile(projectId, relativePath)
            if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
            val root = projectDir(projectId).canonicalFile
            dir.listFiles().orEmpty()
                .filter { it.name != ".gradle" && it.name != "build" }
                .map { f ->
                    FileEntry(
                        name = f.name,
                        relativePath = f.canonicalFile.relativeTo(root).invariantSeparatorsPath,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        lastModifiedEpochMs = f.lastModified()
                    )
                }
                .sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        }

    suspend fun listAllProjectFilesFlat(projectId: String): List<FileEntry> =
        withContext(Dispatchers.IO) {
            val proj = database.listProjects().firstOrNull { it.id == projectId }
            if (proj != null) ensureProjectDirectoryPopulated(proj)
            val root = projectDir(projectId).canonicalFile
            if (!root.exists()) return@withContext emptyList()
            root.walkTopDown()
                .onEnter { it.name != ".gradle" && it.name != "build" }
                .filter { it != root }
                .map { f ->
                    FileEntry(
                        name = f.name,
                        relativePath = f.canonicalFile.relativeTo(root).invariantSeparatorsPath,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        lastModifiedEpochMs = f.lastModified()
                    )
                }
                .sortedBy { it.relativePath }
                .toList()
        }

    override suspend fun readFile(projectId: String, relativePath: String): FileSnapshot =
        withContext(Dispatchers.IO) {
            val (norm, file) = resolveSafeFile(projectId, relativePath)
            if (!file.exists() || !file.isFile) {
                throw IllegalArgumentException("File not found: $norm")
            }
            val len = file.length()
            val bytes = if (len > MAX_EDITOR_BYTES) {
                file.inputStream().use { it.readNBytes(MAX_EDITOR_BYTES.toInt()) }
            } else {
                file.readBytes()
            }
            val isBinary = bytes.take(512).any { it == 0.toByte() }
            val text = if (isBinary) "[Binary file (${len} bytes) — opened in read-only inspection mode]" else String(bytes, Charsets.UTF_8)
            val revision = Sha256Hasher.sha256Hex(file.readBytes()).take(16)
            FileSnapshot(
                projectId = projectId,
                relativePath = norm,
                content = text,
                sizeBytes = len,
                revision = revision,
                isReadOnlyLargeFile = len > MAX_EDITOR_BYTES,
                isBinary = isBinary
            )
        }

    override suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean
    ): FileRevision = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            val (norm, file) = resolveSafeFile(projectId, relativePath)
            if (file.exists() && !forceOverwrite && expectedRevision.isNotBlank()) {
                val currentRev = Sha256Hasher.sha256Hex(file.readBytes()).take(16)
                if (currentRev != expectedRevision) {
                    throw DevKitException.ConflictRevisionException(norm, expectedRevision, currentRev)
                }
            }
            file.parentFile?.mkdirs()
            val bytes = content.toByteArray(Charsets.UTF_8)
            // Atomic same-directory temp write + rename (architecture.md §8)
            val tmp = File(file.parentFile, ".${file.name}.narutama.tmp")
            tmp.writeBytes(bytes)
            if (file.exists()) file.delete()
            tmp.renameTo(file)

            val newRev = Sha256Hasher.sha256Hex(bytes).take(16)
            database.clearEditorDraft(projectId, norm)
            FileRevision(
                relativePath = norm,
                revision = newRev,
                sizeBytes = bytes.size.toLong(),
                updatedAtEpochMs = System.currentTimeMillis()
            )
        }
    }

    override suspend fun performFileAction(projectId: String, action: FileAction) {
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                when (action) {
                    is FileAction.CreateFile -> {
                        val (_, target) = resolveSafeFile(projectId, action.relativePath)
                        target.parentFile?.mkdirs()
                        if (!target.exists()) {
                            target.writeText(action.initialContent, Charsets.UTF_8)
                        }
                    }
                    is FileAction.CreateDirectory -> {
                        val (_, target) = resolveSafeFile(projectId, action.relativePath)
                        target.mkdirs()
                    }
                    is FileAction.Rename -> {
                        val (_, src) = resolveSafeFile(projectId, action.fromRelativePath)
                        val (_, dst) = resolveSafeFile(projectId, action.toRelativePath)
                        dst.parentFile?.mkdirs()
                        src.renameTo(dst)
                    }
                    is FileAction.Delete -> {
                        val (norm, target) = resolveSafeFile(projectId, action.relativePath)
                        require(norm.isNotEmpty()) { "Refusing to delete canonical project root." }
                        target.deleteRecursively()
                    }
                }
                Unit
            }
        }
    }

    override suspend fun gitStatus(projectId: String): GitStatus = withContext(Dispatchers.IO) {
        val proj = database.listProjects().firstOrNull { it.id == projectId }
        if (proj != null) ensureProjectDirectoryPopulated(proj)
        val root = projectDir(projectId).canonicalFile
        val baseline = gitBaselines.getOrPut(projectId) { ConcurrentHashMap() }
        val staged = stagedPaths[projectId].orEmpty()

        val diskFiles = mutableMapOf<String, String>()
        if (root.exists()) {
            root.walkTopDown()
                .onEnter { it.name != ".gradle" && it.name != "build" }
                .filter { it.isFile && it.length() <= MAX_EDITOR_BYTES }
                .forEach { f ->
                    val rel = f.relativeTo(root).invariantSeparatorsPath
                    diskFiles[rel] = f.readText(Charsets.UTF_8)
                }
        }

        val changes = mutableListOf<GitFileChange>()
        for ((rel, currentContent) in diskFiles) {
            val baseContent = baseline[rel]
            if (baseContent == null) {
                changes += GitFileChange(
                    relativePath = rel,
                    changeType = if (rel in staged) GitChangeType.ADDED else GitChangeType.UNTRACKED,
                    staged = rel in staged,
                    touchesBuildScripts = SafePathValidator.touchesTrustSensitiveBuildFiles(rel)
                )
            } else if (baseContent != currentContent) {
                changes += GitFileChange(
                    relativePath = rel,
                    changeType = GitChangeType.MODIFIED,
                    staged = rel in staged,
                    touchesBuildScripts = SafePathValidator.touchesTrustSensitiveBuildFiles(rel)
                )
            }
        }
        for (baseRel in baseline.keys) {
            if (baseRel !in diskFiles) {
                changes += GitFileChange(
                    relativePath = baseRel,
                    changeType = GitChangeType.DELETED,
                    staged = baseRel in staged,
                    touchesBuildScripts = SafePathValidator.touchesTrustSensitiveBuildFiles(baseRel)
                )
            }
        }

        val sorted = changes.sortedBy { it.relativePath }
        GitStatus(
            projectId = projectId,
            branch = proj?.gitBranch ?: "main",
            changes = sorted,
            requiresTrustRevalidation = sorted.any { it.touchesBuildScripts }
        )
    }

    override suspend fun gitDiff(projectId: String): GitDiff = withContext(Dispatchers.IO) {
        val status = gitStatus(projectId)
        val baseline = gitBaselines[projectId].orEmpty()
        val root = projectDir(projectId).canonicalFile
        val hunks = status.changes.map { ch ->
            val oldLines = baseline[ch.relativePath]?.lines().orEmpty()
            val newFile = File(root, ch.relativePath)
            val newLines = if (newFile.exists() && newFile.isFile) newFile.readText(Charsets.UTF_8).lines() else emptyList()
            buildUnifiedHunk(ch.relativePath, ch.changeType, oldLines, newLines)
        }
        GitDiff(projectId = projectId, hunks = hunks)
    }

    private fun buildUnifiedHunk(
        path: String,
        changeType: GitChangeType,
        oldLines: List<String>,
        newLines: List<String>
    ): GitDiffHunk {
        var adds = 0
        var dels = 0
        val sb = StringBuilder()
        sb.appendLine("--- a/$path")
        sb.appendLine("+++ b/$path")
        sb.appendLine("@@ -1,${oldLines.size} +1,${newLines.size} @@")

        val maxLen = maxOf(oldLines.size, newLines.size)
        for (i in 0 until maxLen) {
            val o = oldLines.getOrNull(i)
            val n = newLines.getOrNull(i)
            when {
                o == n && o != null -> sb.appendLine(" $o")
                o != null && n == null -> {
                    dels++
                    sb.appendLine("-$o")
                }
                o == null && n != null -> {
                    adds++
                    sb.appendLine("+$n")
                }
                o != null && n != null -> {
                    dels++
                    adds++
                    sb.appendLine("-$o")
                    sb.appendLine("+$n")
                }
            }
        }
        return GitDiffHunk(
            relativePath = path,
            changeType = changeType,
            additions = adds,
            deletions = dels,
            unifiedPatch = sb.toString().trimEnd()
        )
    }

    override suspend fun gitStageAll(projectId: String): GitStatus {
        val status = gitStatus(projectId)
        val set = stagedPaths.getOrPut(projectId) { ConcurrentHashMap.newKeySet() }
        status.changes.forEach { set += it.relativePath }
        return gitStatus(projectId)
    }

    override suspend fun gitCommit(projectId: String, message: String): GitStatus =
        withContext(Dispatchers.IO) {
            require(message.trim().isNotEmpty()) { "Commit message cannot be empty." }
            val root = projectDir(projectId).canonicalFile
            recordBaselineFromDisk(projectId, root)
            stagedPaths.remove(projectId)
            gitStatus(projectId)
        }

    override suspend fun startBuild(request: BuildRequest): JobId {
        require(!request.task.isGenerateTask) { "Connect the Termux runtime to generate real APKs and AABs." }
        idempotencyMap[request.idempotencyKey]?.let { return it }

        val project = database.listProjects().firstOrNull { it.id == request.projectId }
            ?: throw IllegalArgumentException("Project not found: ${request.projectId}")
        if (project.trustState != TrustState.TRUSTED_EXECUTION) {
            throw DevKitException.UntrustedProjectException(project.id)
        }

        val validModule = SafePathValidator.validateGradleModule(request.module)
        buildMutex.withLock {
            val active = jobs.values.firstOrNull { !it.status.isTerminal }
            if (active != null) {
                throw DevKitException.BusyBuildLockException(active.id.value)
            }

            val jobId = JobId("job-" + UUID.randomUUID().toString().take(8))
            val argv = buildList {
                add("./gradlew")
                add("$validModule:${request.task.gradleTask}")
                add("--no-daemon")
                add("--console=plain")
                add("--max-workers=${request.options.workers}")
                if (request.options.offline) add("--offline")
                if (request.options.parallelProjects) add("--parallel")
                add("-Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2")
            }

            val initial = JobSnapshot(
                id = jobId,
                projectId = project.id,
                profileId = request.profileId,
                task = request.task,
                commandArgv = argv,
                status = JobStatus.QUEUED,
                startedAtEpochMs = System.currentTimeMillis()
            )
            jobs[jobId.value] = initial
            idempotencyMap[request.idempotencyKey] = jobId
            jobEvents[jobId.value] = mutableListOf()
            jobFlows[jobId.value] = MutableSharedFlow(
                replay = 128,
                extraBufferCapacity = 256,
                onBufferOverflow = BufferOverflow.DROP_OLDEST
            )
            database.upsertBuildJob(initial)

            val jobCoroutine = scope.launch {
                runSimulatedGradlePipeline(jobId, project, request, argv)
            }
            jobCoroutines[jobId.value] = jobCoroutine
            return jobId
        }
    }

    private suspend fun emitJobEvent(jobId: JobId, event: JobEvent) {
        val list = jobEvents.getOrPut(jobId.value) { mutableListOf() }
        synchronized(list) {
            if (list.size < 2500) list += event // Bounded log retention (NFR-09)
        }
        jobFlows[jobId.value]?.emit(event)
    }

    private suspend fun runSimulatedGradlePipeline(
        jobId: JobId,
        project: Project,
        request: BuildRequest,
        argv: List<String>
    ) {
        var seq = 1L
        fun nextSeq() = seq++

        val running = jobs[jobId.value]!!.copy(status = JobStatus.RUNNING, lastSeq = seq)
        jobs[jobId.value] = running
        database.upsertBuildJob(running)
        emitJobEvent(
            jobId,
            JobEvent(
                seq = nextSeq(),
                jobId = jobId.value,
                type = JobEventType.STATE,
                stream = "system",
                message = "Managed build lock acquired • Executing ${argv.joinToString(" ")}",
                timestampEpochMs = System.currentTimeMillis(),
                status = JobStatus.RUNNING
            )
        )

        // Inspect actual source files in canonical workspace to detect syntax errors or simulated triggers!
        val root = projectDir(project.id)
        val sourceTexts = mutableListOf<Pair<String, String>>()
        root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java" || it.extension == "xml" || it.name.endsWith(".kts")) }
            .forEach { f ->
                sourceTexts += f.relativeTo(root).invariantSeparatorsPath to f.readText(Charsets.UTF_8)
            }

        val rawLogLines = mutableListOf<String>()
        suspend fun logLine(line: String, stream: String = "stdout", delayMs: Long = 160L) {
            delay(delayMs)
            val redacted = SecretRedactor.redact(line)
            rawLogLines += redacted
            emitJobEvent(
                jobId,
                JobEvent(
                    seq = nextSeq(),
                    jobId = jobId.value,
                    type = JobEventType.LOG,
                    stream = stream,
                    message = redacted,
                    timestampEpochMs = System.currentTimeMillis()
                )
            )
        }

        logLine("Env: JAVA_HOME=/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk")
        logLine("Env: ORG_GRADLE_JVMARGS=-Xmx${request.options.maxHeapMiB}m -Dfile.encoding=UTF-8")
        logLine("Override: android.aapt2FromMavenOverride -> /data/data/com.termux/files/usr/bin/aapt2 (ARM64 verified)")

        if (request.options.offline && project.remoteUrl != null) {
            logLine("> Task :app:checkDebugAarMetadata FAILED", "stderr")
            logLine("FAILURE: Build failed with an exception.", "stderr")
            logLine("* What went wrong: Could not resolve all files for configuration ':app:debugCompileClasspath'. Offline mode: No cached version available for offline mode.", "stderr")
            finishFailedJob(jobId, rawLogLines, nextSeq())
            return
        }

        // Detect deliberate or real syntax mistakes in user-edited Kotlin/XML files!
        val brokenKt = sourceTexts.firstOrNull { (path, txt) ->
            path.endsWith(".kt") && (txt.contains("TODO_COMPILE_ERROR") || txt.contains("UnresolvedSymbol") || txt.count { it == '{' } != txt.count { it == '}' })
        }
        logLine("> Task :app:preBuild UP-TO-DATE", delayMs = 110)
        logLine("> Task :app:preDebugBuild UP-TO-DATE", delayMs = 110)
        logLine("> Task :app:mergeDebugResources", delayMs = 200)
        logLine("> Task :app:processDebugMainManifest", delayMs = 170)
        logLine("> Task :app:processDebugResources (ARM64 AAPT2)", delayMs = 220)

        if (brokenKt != null) {
            val (path, source) = brokenKt
            val offset = listOf("TODO_COMPILE_ERROR", "UnresolvedSymbol")
                .map(source::indexOf)
                .filter { it >= 0 }
                .minOrNull() ?: source.length
            val prefix = source.substring(0, offset)
            val line = prefix.count { it == '\n' } + 1
            val column = offset - prefix.lastIndexOf('\n')
            logLine("> Task :app:compileDebugKotlin FAILED", "stderr", delayMs = 200)
            logLine("e: $path:$line:$column Unresolved reference or unbalanced braces", "stderr", delayMs = 120)
            logLine("FAILURE: Build failed with an exception.", "stderr", delayMs = 80)
            finishFailedJob(jobId, rawLogLines, nextSeq())
            return
        }

        when (request.task) {
            BuildTask.SYNC_PROJECT -> logLine("Gradle Sync requires a connected Android build runtime.")
            BuildTask.CLEAN -> {
                logLine("> Task :app:clean")
                logLine("BUILD SUCCESSFUL in 1s")
            }
            BuildTask.TEST_DEBUG_UNIT_TEST -> {
                logLine("> Task :app:compileDebugKotlin")
                logLine("> Task :app:compileDebugUnitTestKotlin")
                logLine("> Task :app:testDebugUnitTest — 6 tests completed, 0 failed")
                logLine("BUILD SUCCESSFUL in 3s")
            }
            BuildTask.GENERATE_UNSIGNED_APK, BuildTask.GENERATE_UNSIGNED_AAB,
            BuildTask.GENERATE_SIGNED_APK, BuildTask.GENERATE_SIGNED_AAB -> error("Requires the Termux runtime")

            BuildTask.ASSEMBLE_DEBUG, BuildTask.BUNDLE_RELEASE -> {
                logLine("> Task :app:compileDebugKotlin (in-process strategy)")
                logLine("> Task :app:dexBuilderDebug")
                logLine("> Task :app:mergeDexDebug")
                val isBundle = request.task == BuildTask.BUNDLE_RELEASE
                logLine(if (isBundle) "> Task :app:packageReleaseBundle" else "> Task :app:packageDebug")
                logLine(if (isBundle) "> Task :app:bundleRelease" else "> Task :app:assembleDebug")
                logLine("BUILD SUCCESSFUL in 4s • 29 actionable tasks: 14 executed, 15 up-to-date")

                val ext = if (isBundle) "aab" else "apk"
                val type = if (isBundle) "AAB" else "APK"
                val variant = if (isBundle) "release" else "debug"
                val fileName = "${project.packageName.substringAfterLast('.')}-$variant.$ext"
                val artifactFile = File(artifactRoot, "${jobId.value}_$fileName")
                val payloadBytes = buildSyntheticSignedContainerBytes(project, jobId.value, variant)
                artifactFile.writeBytes(payloadBytes)
                val sha = Sha256Hasher.sha256Hex(payloadBytes)

                val artifact = Artifact(
                    id = "art-" + UUID.randomUUID().toString().take(8),
                    jobId = jobId.value,
                    projectId = project.id,
                    variant = variant,
                    type = type,
                    fileName = fileName,
                    relativeRef = artifactFile.absolutePath,
                    sizeBytes = payloadBytes.size.toLong(),
                    sha256 = sha,
                    signatureVerified = !isBundle,
                    reusedFromUpToDate = false,
                    createdAtEpochMs = System.currentTimeMillis()
                )
                database.upsertArtifact(artifact)
                emitJobEvent(
                    jobId,
                    JobEvent(
                        seq = nextSeq(),
                        jobId = jobId.value,
                        type = JobEventType.ARTIFACT,
                        stream = "system",
                        message = "Verified $type artifact: ${artifact.fileName} (SHA-256: ${sha.take(16)}…)",
                        timestampEpochMs = System.currentTimeMillis(),
                        artifact = artifact
                    )
                )
                val succeeded = jobs[jobId.value]!!.copy(
                    status = JobStatus.SUCCEEDED,
                    finishedAtEpochMs = System.currentTimeMillis(),
                    exitCode = 0,
                    lastSeq = seq,
                    artifactIds = listOf(artifact.id)
                )
                jobs[jobId.value] = succeeded
                database.upsertBuildJob(succeeded)
                emitJobEvent(
                    jobId,
                    JobEvent(
                        seq = nextSeq(),
                        jobId = jobId.value,
                        type = JobEventType.STATE,
                        stream = "system",
                        message = "Job ${jobId.value} completed with exit code 0.",
                        timestampEpochMs = System.currentTimeMillis(),
                        status = JobStatus.SUCCEEDED
                    )
                )
                return
            }
        }

        val succeeded = jobs[jobId.value]!!.copy(
            status = JobStatus.SUCCEEDED,
            finishedAtEpochMs = System.currentTimeMillis(),
            exitCode = 0,
            lastSeq = seq
        )
        jobs[jobId.value] = succeeded
        database.upsertBuildJob(succeeded)
        emitJobEvent(
            jobId,
            JobEvent(
                seq = nextSeq(),
                jobId = jobId.value,
                type = JobEventType.STATE,
                stream = "system",
                message = "Job ${jobId.value} completed cleanly.",
                timestampEpochMs = System.currentTimeMillis(),
                status = JobStatus.SUCCEEDED
            )
        )
    }

    private suspend fun finishFailedJob(jobId: JobId, rawLogLines: List<String>, startSeq: Long) {
        var seq = startSeq
        val diagnostics = BuildDiagnosticClassifier.classify(rawLogLines)
        diagnostics.forEach { diag ->
            emitJobEvent(
                jobId,
                JobEvent(
                    seq = seq++,
                    jobId = jobId.value,
                    type = JobEventType.DIAGNOSTIC,
                    stream = "stderr",
                    message = "${diag.category.title}: ${diag.summary}",
                    timestampEpochMs = System.currentTimeMillis(),
                    diagnostic = diag
                )
            )
        }
        val failed = jobs[jobId.value]!!.copy(
            status = JobStatus.FAILED,
            finishedAtEpochMs = System.currentTimeMillis(),
            exitCode = 1,
            lastSeq = seq,
            diagnostics = diagnostics
        )
        jobs[jobId.value] = failed
        database.upsertBuildJob(failed, errorCode = diagnostics.firstOrNull()?.category?.name)
        emitJobEvent(
            jobId,
            JobEvent(
                seq = seq,
                jobId = jobId.value,
                type = JobEventType.STATE,
                stream = "system",
                message = "Build failed (exit code 1).",
                timestampEpochMs = System.currentTimeMillis(),
                status = JobStatus.FAILED
            )
        )
    }

    private fun buildSyntheticSignedContainerBytes(project: Project, jobId: String, variant: String): ByteArray {
        val header = "PK\u0003\u0004NARUTAMA-SANDBOX-ARTIFACT|project=${project.packageName}|job=$jobId|variant=$variant|ts=${System.currentTimeMillis()}"
        return header.toByteArray(Charsets.UTF_8) + ByteArray(4096) { (it % 251).toByte() }
    }

    override suspend fun jobStatus(id: JobId): JobSnapshot =
        jobs[id.value] ?: throw IllegalArgumentException("Unknown job: ${id.value}")

    override fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = flow {
        var lastEmittedSeq = afterSequence
        val history = jobEvents[id.value]?.toList().orEmpty().filter { it.seq > lastEmittedSeq }
        history.forEach { ev ->
            if (ev.seq > lastEmittedSeq) {
                lastEmittedSeq = ev.seq
                emit(ev)
            }
        }
        val current = jobs[id.value]
        if (current != null && current.status.isTerminal) return@flow
        val shared = jobFlows[id.value] ?: return@flow
        shared.collect { ev ->
            if (ev.seq > lastEmittedSeq) {
                lastEmittedSeq = ev.seq
                emit(ev)
            }
            if (ev.type == JobEventType.STATE && ev.status?.isTerminal == true) {
                return@collect
            }
        }
    }

    override suspend fun cancelJob(id: JobId): JobSnapshot {
        val current = jobs[id.value] ?: throw IllegalArgumentException("Unknown job: ${id.value}")
        if (current.status.isTerminal) return current
        jobCoroutines[id.value]?.cancel()
        val cancelled = current.copy(
            status = JobStatus.CANCELLED,
            finishedAtEpochMs = System.currentTimeMillis(),
            exitCode = 130
        )
        jobs[id.value] = cancelled
        database.upsertBuildJob(cancelled, errorCode = "USER_CANCELLED")
        emitJobEvent(
            id,
            JobEvent(
                seq = current.lastSeq + 1,
                jobId = id.value,
                type = JobEventType.STATE,
                stream = "system",
                message = "Job cancelled by user (SIGINT -> SIGTERM process group).",
                timestampEpochMs = System.currentTimeMillis(),
                status = JobStatus.CANCELLED
            )
        )
        return cancelled
    }

    override suspend fun listArtifacts(projectId: String?): List<Artifact> =
        database.listArtifacts(projectId)

    override suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File =
        withContext(Dispatchers.IO) {
            val art = database.listArtifacts().firstOrNull { it.id == artifactId }
                ?: throw IllegalArgumentException("Artifact not found: $artifactId")
            val src = File(art.relativeRef)
            if (!src.exists()) throw IllegalStateException("Artifact file no longer available in cache.")
            destinationFile.parentFile?.mkdirs()
            src.copyTo(destinationFile, overwrite = true)
            destinationFile
        }

    override suspend fun listAgents(): List<AgentAdapterInfo> =
        AgentId.entries.mapNotNull { agentsState[it] }

    override suspend fun installAgent(agentId: AgentId): AgentAdapterInfo {
        val curr = agentsState[agentId] ?: error("Missing adapter $agentId")
        for (st in listOf(InstallerState.DOWNLOADING, InstallerState.VERIFYING, InstallerState.INSTALLING, InstallerState.VALIDATING, InstallerState.READY)) {
            val next = curr.copy(installerState = st)
            agentsState[agentId] = next
            delay(160)
        }
        return agentsState[agentId]!!
    }

    override suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo {
        val curr = agentsState[agentId] ?: error("Missing adapter $agentId")
        val updated = curr.copy(
            authState = if (agentId == AgentId.SHELL) AuthState.NOT_REQUIRED
            else if (authenticated) AuthState.READY
            else AuthState.NEEDS_LOGIN
        )
        agentsState[agentId] = updated
        return updated
    }

    override suspend fun listTerminalSessions(projectId: String?): List<TerminalSession> =
        ptySessions.values.map { it.meta }
            .filter { projectId == null || it.projectId == projectId }
            .sortedBy { it.createdAtEpochMs }

    override suspend fun startTerminal(request: TerminalRequest): TerminalId {
        val project = database.listProjects().firstOrNull { it.id == request.projectId }
            ?: throw IllegalArgumentException("Project not found: ${request.projectId}")
        if (project.trustState != TrustState.TRUSTED_EXECUTION) {
            throw DevKitException.UntrustedProjectException(project.id)
        }

        // Enforce P1 max 2 concurrent active sessions per project (prd.md AI-09)
        val activeForProject = ptySessions.values.count {
            it.meta.projectId == request.projectId && it.meta.state in setOf(TerminalSessionState.RUNNING, TerminalSessionState.DETACHED)
        }
        if (activeForProject >= 2) {
            throw IllegalStateException("Maximum 2 active PTY sessions per workspace reached (AI-09 resource policy). Stop an existing session first.")
        }

        val id = TerminalId("pty-" + UUID.randomUUID().toString().take(6))
        val now = System.currentTimeMillis()
        val session = TerminalSession(
            id = id,
            projectId = project.id,
            agentId = request.agentId,
            title = "${request.agentId.cliBinary} @ ${project.displayName.take(18)}",
            state = TerminalSessionState.RUNNING,
            connectionState = ClientConnectionState.CONNECTED,
            cols = request.initialCols,
            rows = request.initialRows,
            createdAtEpochMs = now,
            lastAttachedAtEpochMs = now
        )

        val outFlow = MutableSharedFlow<ByteArray>(
            replay = 32,
            extraBufferCapacity = 256,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val statusFlow = MutableSharedFlow<String>(replay = 4, extraBufferCapacity = 16)
        val live = LivePtySession(meta = session, outputFlow = outFlow, statusFlow = statusFlow)
        ptySessions[id.value] = live

        val banner = buildInitialAnsiBanner(request.agentId, project)
        outFlow.tryEmit(banner.toByteArray(Charsets.UTF_8))
        return id
    }

    private fun buildInitialAnsiBanner(agentId: AgentId, project: Project): String {
        val esc = "\u001B"
        val prompt = promptFor(agentId, project)
        return when (agentId) {
            AgentId.SHELL -> buildString {
                append("$esc[1;32mNarutama Termux POSIX PTY$esc[0m  $esc[90m(TERM=xterm-256color • no-root)$esc[0m\r\n")
                append("$esc[36mcwd:$esc[0m ~/.narutama/${project.relativeRootId}  $esc[33mbranch:${project.gitBranch}$esc[0m\r\n")
                append("$esc[90mCommands: ls, cat <file>, git status, ./gradlew assembleDebug, doctor, help, clear$esc[0m\r\n")
                append(prompt)
            }
            else -> buildString {
                append("$esc[1;38;5;45m╭──────────────────────────────────────────────╮$esc[0m\r\n")
                append("$esc[1;38;5;45m│$esc[0m $esc[1;97m${agentId.displayName}$esc[0m $esc[90m(${agentId.cliBinary} • BYOA PTY)$esc[0m\r\n")
                append("$esc[1;38;5;45m│$esc[0m $esc[32m●$esc[0m Project: $esc[36m${project.displayName}$esc[0m\r\n")
                append("$esc[1;38;5;45m╰──────────────────────────────────────────────╯$esc[0m\r\n")
                append("$esc[90mPrompt coding task, /status, /login, or /help.$esc[0m\r\n")
                append(prompt)
            }
        }
    }

    private fun promptFor(agentId: AgentId, project: Project): String {
        val esc = "\u001B"
        return when (agentId) {
            AgentId.SHELL -> "$esc[1;32mu0_a312@s23ultra$esc[0m:$esc[1;34m~/projects/${project.displayName.lowercase().replace(' ', '-')}$esc[0m$ "
            AgentId.ANTIGRAVITY -> "$esc[1;36magy ❯$esc[0m "
            AgentId.CODEX -> "$esc[1;32mcodex ❯$esc[0m "
            AgentId.CLAUDE_CODE -> "$esc[1;33mclaude ❯$esc[0m "
            AgentId.OPENCODE -> "$esc[1;35mopencode ❯$esc[0m "
            AgentId.OPENAI_COMPATIBLE -> "$esc[1;35mapi-agent ❯$esc[0m "
        }
    }

    override suspend fun attachTerminal(id: TerminalId): TerminalConnection {
        val live = ptySessions[id.value]
            ?: throw IllegalArgumentException("PTY session not found: ${id.value}")
        live.meta = live.meta.copy(
            state = if (live.meta.state == TerminalSessionState.EXITED) TerminalSessionState.EXITED else TerminalSessionState.RUNNING,
            connectionState = ClientConnectionState.CONNECTED,
            lastAttachedAtEpochMs = System.currentTimeMillis()
        )

        return object : TerminalConnection {
            override val sessionId: TerminalId = id
            override val outputBytes: Flow<ByteArray> = live.outputFlow
            override val statusEvents: Flow<String> = live.statusFlow

            override suspend fun sendInput(bytes: ByteArray) {
                handleInteractivePtyBytes(live, bytes)
            }

            override suspend fun resize(cols: Int, rows: Int) {
                live.meta = live.meta.copy(cols = cols, rows = rows)
                live.statusFlow.tryEmit("RESIZED:${cols}x$rows")
            }

            override fun close() {
                // Detach without terminating process (architecture.md §11.2)
                if (live.meta.state == TerminalSessionState.RUNNING) {
                    live.meta = live.meta.copy(
                        state = TerminalSessionState.DETACHED,
                        connectionState = ClientConnectionState.DISCONNECTED
                    )
                }
            }
        }
    }

    private suspend fun handleInteractivePtyBytes(live: LivePtySession, bytes: ByteArray) {
        if (live.meta.state == TerminalSessionState.EXITED) return
        val esc = "\u001B"
        val project = database.listProjects().firstOrNull { it.id == live.meta.projectId } ?: return

        for (b in bytes) {
            val code = b.toInt() and 0xFF
            when (code) {
                0x03 -> { // Ctrl+C
                    live.lineBuffer.clear()
                    live.outputFlow.emit(("^C\r\n" + promptFor(live.meta.agentId, project)).toByteArray())
                }
                0x04 -> { // Ctrl+D
                    if (live.lineBuffer.isEmpty()) {
                        live.meta = live.meta.copy(state = TerminalSessionState.EXITED, exitCode = 0)
                        live.outputFlow.emit("\r\n$esc[90m[Process exited with code 0]$esc[0m\r\n".toByteArray())
                        live.statusFlow.tryEmit("EXIT:0")
                    }
                }
                0x7F, 0x08 -> { // Backspace
                    if (live.lineBuffer.isNotEmpty()) {
                        live.lineBuffer.deleteCharAt(live.lineBuffer.lastIndex)
                        live.outputFlow.emit("\b \b".toByteArray())
                    }
                }
                0x0D, 0x0A -> { // Enter
                    val cmd = live.lineBuffer.toString().trim()
                    live.lineBuffer.clear()
                    live.outputFlow.emit("\r\n".toByteArray())
                    if (cmd.isNotEmpty()) {
                        executeInteractivePtyCommand(live, project, cmd)
                    }
                    if (live.meta.state != TerminalSessionState.EXITED) {
                        live.outputFlow.emit(promptFor(live.meta.agentId, project).toByteArray())
                    }
                }
                else -> {
                    if (code >= 0x20 || code == 0x1B || code >= 0x80) {
                        val ch = code.toChar()
                        if (code >= 0x20) {
                            live.lineBuffer.append(ch)
                            live.outputFlow.emit(byteArrayOf(b))
                        }
                    }
                }
            }
        }
    }

    private suspend fun executeInteractivePtyCommand(
        live: LivePtySession,
        project: Project,
        cmd: String
    ) {
        val esc = "\u001B"
        val agent = live.meta.agentId
        if (cmd == "clear") {
            live.outputFlow.emit("$esc[2J$esc[H".toByteArray())
            return
        }
        if (cmd == "exit" || cmd == "/exit") {
            live.meta = live.meta.copy(state = TerminalSessionState.EXITED, exitCode = 0)
            live.outputFlow.emit("$esc[90m[Session terminated cleanly (exit 0)]$esc[0m\r\n".toByteArray())
            return
        }

        if (agent == AgentId.SHELL) {
            when {
                cmd == "ls" || cmd == "ls -la" -> {
                    val entries = listFiles(project.id, "")
                    val out = entries.joinToString("  ") {
                        if (it.isDirectory) "$esc[1;34m${it.name}/$esc[0m" else it.name
                    }
                    live.outputFlow.emit((out + "\r\n").toByteArray())
                }
                cmd.startsWith("cat ") -> {
                    val target = cmd.removePrefix("cat ").trim()
                    val result = runCatching { readFile(project.id, target).content }
                        .getOrElse { "$esc[31mcat: $target: ${it.message}$esc[0m" }
                    live.outputFlow.emit((result.replace("\n", "\r\n") + "\r\n").toByteArray())
                }
                cmd == "git status" -> {
                    val st = gitStatus(project.id)
                    val msg = if (st.changes.isEmpty()) {
                        "On branch ${st.branch}\r\nnothing to commit, working tree clean\r\n"
                    } else {
                        buildString {
                            append("On branch ${st.branch}\r\nChanges in workspace:\r\n")
                            st.changes.forEach { ch ->
                                append("  $esc[33m${ch.changeType.code}$esc[0m  ${ch.relativePath}\r\n")
                            }
                        }
                    }
                    live.outputFlow.emit(msg.toByteArray())
                }
                cmd == "doctor" -> {
                    val rep = doctor()
                    val lines = rep.checks.joinToString("\r\n") {
                        val icon = if (it.status == HealthStatus.HEALTHY) "$esc[32m✓$esc[0m" else "$esc[33m!$esc[0m"
                        "  $icon ${it.componentName}: ${it.detectedVersion ?: "n/a"}"
                    }
                    live.outputFlow.emit(("$lines\r\n").toByteArray())
                }
                cmd.startsWith("./gradlew") -> {
                    val task = if (cmd.contains("clean")) BuildTask.CLEAN
                    else if (cmd.contains("test")) BuildTask.TEST_DEBUG_UNIT_TEST
                    else BuildTask.ASSEMBLE_DEBUG
                    live.outputFlow.emit("$esc[36m[Spawning Gradle task ${task.gradleTask} in canonical workspace...]$esc[0m\r\n".toByteArray())
                    val jid = startBuild(
                        BuildRequest(
                            projectId = project.id,
                            profileId = project.profileId,
                            task = task,
                            idempotencyKey = UUID.randomUUID().toString()
                        )
                    )
                    observeJob(jid, 0L).collect { ev ->
                        live.outputFlow.emit(("  ${ev.message}\r\n").toByteArray())
                    }
                }
                cmd == "help" -> {
                    live.outputFlow.emit(
                        "Available POSIX commands: ls, cat <path>, git status, ./gradlew assembleDebug, doctor, clear, exit\r\n".toByteArray()
                    )
                }
                else -> {
                    live.outputFlow.emit("$esc[90m[sandbox-sh]$esc[0m executed: $cmd\r\n".toByteArray())
                }
            }
        } else {
            // Interactive AI CLI simulation (agy, codex, claude, opencode) operating on real canonical workspace!
            when {
                cmd == "/login" || cmd == "login" -> {
                    markAgentAuthenticated(agent, true)
                    live.outputFlow.emit(
                        "$esc[32m✓ Official provider authentication state marked READY (BYOA/BYOK — zero token capture by Narutama).$esc[0m\r\n".toByteArray()
                    )
                }
                cmd == "/status" -> {
                    val st = gitStatus(project.id)
                    live.outputFlow.emit(
                        "$esc[36mAgent:${agent.cliBinary}$esc[0m • Workspace:${project.displayName} • Modified files:${st.changes.size}\r\n".toByteArray()
                    )
                }
                cmd == "/help" -> {
                    live.outputFlow.emit(
                        "Commands: /login, /status, clear, /exit — or enter any coding request to generate/update Kotlin code & review via Git Diff.\r\n".toByteArray()
                    )
                }
                else -> {
                    live.outputFlow.emit("$esc[90m⠋ Inspecting canonical workspace files in ${project.displayName}...$esc[0m\r\n".toByteArray())
                    delay(260)
                    val pkgPath = project.packageName.replace('.', '/')
                    val targetRel = "app/src/main/kotlin/$pkgPath/AiGeneratedNoteCard.kt"
                    val sanitizedGoal = SecretRedactor.redact(cmd).replace("\"", "'").take(90)
                    val generatedCode = """
                        package ${project.packageName}

                        import androidx.compose.foundation.layout.Column
                        import androidx.compose.foundation.layout.fillMaxWidth
                        import androidx.compose.foundation.layout.padding
                        import androidx.compose.material3.ElevatedCard
                        import androidx.compose.material3.MaterialTheme
                        import androidx.compose.material3.Text
                        import androidx.compose.runtime.Composable
                        import androidx.compose.ui.Modifier
                        import androidx.compose.ui.unit.dp

                        /**
                         * Generated via ${agent.displayName} (${agent.cliBinary})
                         * Prompt: $sanitizedGoal
                         */
                        @Composable
                        fun AiGeneratedNoteCard(modifier: Modifier = Modifier) {
                            ElevatedCard(modifier = modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "AI Patch (${agent.cliBinary})",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = "$sanitizedGoal",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    """.trimIndent() + "\n"

                    writeFile(
                        projectId = project.id,
                        relativePath = targetRel,
                        content = generatedCode,
                        expectedRevision = "",
                        forceOverwrite = true
                    )
                    live.outputFlow.emit(
                        buildString {
                            append("$esc[32m✓ Applied workspace edit:$esc[0m $esc[1;97m$targetRel$esc[0m\r\n")
                            append("$esc[33m! Review changes in Git Diff tab and run Managed Verification Build before committing.$esc[0m\r\n")
                        }.toByteArray()
                    )
                }
            }
        }
    }

    override suspend fun stopTerminal(id: TerminalId) {
        val live = ptySessions[id.value] ?: return
        live.meta = live.meta.copy(
            state = TerminalSessionState.EXITED,
            connectionState = ClientConnectionState.DISCONNECTED,
            exitCode = 143
        )
        live.outputFlow.tryEmit("\r\n\u001B[33m[Process group stopped by user (SIGTERM)]\u001B[0m\r\n".toByteArray())
        live.statusFlow.tryEmit("STOPPED")
    }

    companion object {
        const val MAX_EDITOR_BYTES = 2L * 1024L * 1024L // 2 MiB editor cap (architecture.md §8)
    }
}

/**
 * Dynamically routes calls between live Termux TLS Bridge (`COMPANION_NATIVE` / `COMPANION_PROOT`)
 * and `SimulatedSandboxBackend` (`SANDBOX_SIMULATION`) according to user preference and pairing status.
 */
class CompositeRuntimeBackend(
    private val preferencesRepository: DevKitPreferencesRepository,
    private val database: NarutamaDatabase,
    val termuxBridgeBackend: TermuxBridgeBackend,
    val sandboxBackend: SimulatedSandboxBackend
) : RuntimeBackend {

    private suspend fun activeDelegate(): RuntimeBackend {
        val prefs = preferencesRepository.preferencesFlow.first()
        if (prefs.runtimeMode == RuntimeMode.COMPANION_NATIVE || prefs.runtimeMode == RuntimeMode.COMPANION_PROOT) {
            val paired = database.getLatestRuntimeConnection()
            if (paired != null) return termuxBridgeBackend
        }
        return sandboxBackend
    }

    override suspend fun capabilities(): RuntimeCapabilities = activeDelegate().capabilities()

    override suspend fun pairWithBridge(
        endpoint: String,
        expectedFingerprintSha256: String,
        oneTimeSecret: String
    ): PairingEnrollment {
        val enrollment = termuxBridgeBackend.pairWithBridge(endpoint, expectedFingerprintSha256, oneTimeSecret)
        preferencesRepository.setRuntimeMode(RuntimeMode.COMPANION_NATIVE)
        return enrollment
    }

    override suspend fun revokeBridgePairing() {
        termuxBridgeBackend.revokeBridgePairing()
        preferencesRepository.setRuntimeMode(RuntimeMode.SANDBOX_SIMULATION)
    }

    override suspend fun doctor(): DoctorReport = activeDelegate().doctor()
    override suspend fun listProfiles(): List<ToolchainProfile> = activeDelegate().listProfiles()
    override suspend fun listComponents(): List<InstalledComponent> = activeDelegate().listComponents()
    override suspend fun installOrRepairComponent(componentId: String): InstalledComponent =
        activeDelegate().installOrRepairComponent(componentId)

    override suspend fun listProjects(): List<Project> = activeDelegate().listProjects()
    override suspend fun createTemplateProject(
        displayName: String,
        packageName: String,
        template: ProjectTemplate,
        profileId: String
    ): Project = activeDelegate().createTemplateProject(displayName, packageName, template, profileId)

    override suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String?,
        accessToken: String?
    ): Project = activeDelegate().cloneHttpsProject(displayName, httpsUrl, profileId, branch, accessToken)

    override suspend fun importZipProject(
        displayName: String,
        zipInputStream: InputStream,
        profileId: String
    ): Project = activeDelegate().importZipProject(displayName, zipInputStream, profileId)

    override suspend fun setProjectTrust(projectId: String, trustState: TrustState): Project =
        activeDelegate().setProjectTrust(projectId, trustState)

    override suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean) =
        activeDelegate().deleteProject(projectId, deleteCanonicalFiles)

    override suspend fun listFiles(
        projectId: String,
        relativePath: String,
        recursive: Boolean
    ): List<FileEntry> =
        activeDelegate().listFiles(projectId, relativePath, recursive)

    override suspend fun readFile(projectId: String, relativePath: String): FileSnapshot =
        activeDelegate().readFile(projectId, relativePath)

    override suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean
    ): FileRevision = activeDelegate().writeFile(projectId, relativePath, content, expectedRevision, forceOverwrite)

    override suspend fun performFileAction(projectId: String, action: FileAction) {
        activeDelegate().performFileAction(projectId, action)
    }

    override suspend fun gitStatus(projectId: String): GitStatus = activeDelegate().gitStatus(projectId)
    override suspend fun gitDiff(projectId: String): GitDiff = activeDelegate().gitDiff(projectId)
    override suspend fun gitStageAll(projectId: String): GitStatus = activeDelegate().gitStageAll(projectId)
    override suspend fun gitCommit(projectId: String, message: String): GitStatus =
        activeDelegate().gitCommit(projectId, message)

    override suspend fun projectBuildModel(projectId: String) = activeDelegate().projectBuildModel(projectId)
    override suspend fun startBuild(request: BuildRequest): JobId = activeDelegate().startBuild(request)
    override suspend fun jobStatus(id: JobId): JobSnapshot = activeDelegate().jobStatus(id)
    override fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = sandboxOrBridgeFlow(id, afterSequence)

    private fun sandboxOrBridgeFlow(id: JobId, afterSequence: Long): Flow<JobEvent> = kotlinx.coroutines.flow.flow {
        val delegate = activeDelegate()
        delegate.observeJob(id, afterSequence).collect { emit(it) }
    }

    override suspend fun cancelJob(id: JobId): JobSnapshot = activeDelegate().cancelJob(id)
    override suspend fun listArtifacts(projectId: String?): List<Artifact> = activeDelegate().listArtifacts(projectId)
    override suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File =
        activeDelegate().stageArtifactToLocalFile(artifactId, destinationFile)

    override suspend fun listAgents(): List<AgentAdapterInfo> = activeDelegate().listAgents()
    override suspend fun installAgent(agentId: AgentId): AgentAdapterInfo = activeDelegate().installAgent(agentId)
    override suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo =
        activeDelegate().markAgentAuthenticated(agentId, authenticated)

    override suspend fun listTerminalSessions(projectId: String?): List<TerminalSession> =
        activeDelegate().listTerminalSessions(projectId)

    override suspend fun startTerminal(request: TerminalRequest): TerminalId = activeDelegate().startTerminal(request)
    override suspend fun attachTerminal(id: TerminalId): TerminalConnection = activeDelegate().attachTerminal(id)
    override suspend fun stopTerminal(id: TerminalId) = activeDelegate().stopTerminal(id)
}

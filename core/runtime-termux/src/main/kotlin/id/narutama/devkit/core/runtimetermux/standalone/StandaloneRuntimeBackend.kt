package id.narutama.devkit.core.runtimetermux.standalone

import android.os.Build
import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.model.AgentAdapterInfo
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.AuthState
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.ClientConnectionState
import id.narutama.devkit.core.model.CompatibilityStatus
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.FileRevision
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitChangeType
import id.narutama.devkit.core.model.GitCheckpoint
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitDiffHunk
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitFileChange
import id.narutama.devkit.core.model.GitStashEntry
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.security.GitCredentialVault
import id.narutama.devkit.core.model.InstalledComponent
import id.narutama.devkit.core.model.InstallerState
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure Kotlin In-Process Standalone RuntimeBackend.
 * Eliminates Python 3.14 runtime, loopback TLS HTTP/WebSocket overhead, and bridge cold-start latency.
 * Uses JNI POSIX PTY (libnarutama_pty.so) for interactive shells/CLIs and OkHttp in-process for OpenAI agent.
 */
class StandaloneRuntimeBackend(
    private val database: NarutamaDatabase,
    private val gitCredentialVault: GitCredentialVault? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : RuntimeBackend {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Volatile
    private var runtimeConfig: StandaloneRuntimeConfig? = null

    private val buildWrites = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            for (write in buildWrites) runCatching { write() }
        }
    }
    private val projects = ConcurrentHashMap<String, Project>()
    private val ptySessions = ConcurrentHashMap<String, PtySessionHost>()
    private val openAiSessions = ConcurrentHashMap<String, OpenAiTerminalSession>()
    private val sessionMeta = ConcurrentHashMap<String, TerminalSession>()
    private val buildEngine = StandaloneBuildEngine(
        configProvider = { requireConfig() },
        onJobUpdated = { job -> buildWrites.trySend { database.upsertBuildJob(job) } },
        onArtifactCollected = { artifact -> buildWrites.trySend { database.upsertArtifact(artifact) } }
    )

    private val embeddedProfileId = "agp90-api36-arm64"
    private val maxEditorBytes = 2 * 1024 * 1024L

    fun initialize(config: StandaloneRuntimeConfig) {
        if (runtimeConfig == null) {
            config.stateDir.listFiles { _, name -> name.startsWith("narutama-ks-") && name.endsWith(".jks") }
                .orEmpty().forEach { if (it.isFile) it.delete() }
        }
        runtimeConfig = config
        config.projectsDir.mkdirs()
        config.gradleHomeDir.mkdirs()
        config.localMavenCacheDir.mkdirs()
        loadProjects(config)
    }

    fun isInitialized(): Boolean = runtimeConfig != null

    fun stopIdleGradleDaemons() {
        val cfg = runtimeConfig ?: return
        val javaBin = File(cfg.javaHomeDir, "bin/java")
        if (!javaBin.isFile || !cfg.gradleLauncherJar.isFile) return
        runCatching {
            val argv = listOf(
                javaBin.absolutePath,
                "-Xmx128m",
                "-cp", cfg.gradleLauncherJar.absolutePath,
                "org.gradle.launcher.GradleMain",
                cfg.daemonRegistryArg,
                "--stop"
            )
            StandaloneUtils.runCommand(argv, cfg.homeDir, cfg.env, timeoutSec = 10)
        }
    }

    private fun requireConfig(): StandaloneRuntimeConfig =
        runtimeConfig ?: error("Standalone runtime is still initializing.")

    private fun projectsIndexFile(cfg: StandaloneRuntimeConfig): File =
        File(cfg.stateDir, "projects_index.json")

    private fun loadProjects(cfg: StandaloneRuntimeConfig) {
        val indexFile = projectsIndexFile(cfg)
        if (!indexFile.isFile) return
        runCatching {
            val map = json.decodeFromString<Map<String, Project>>(indexFile.readText())
            projects.clear()
            projects.putAll(map)
        }
    }

    private fun saveProjects() {
        val cfg = requireConfig()
        val target = projectsIndexFile(cfg)
        val tmp = File(cfg.stateDir, "projects_index.json.tmp")
        tmp.writeText(json.encodeToString(projects.toMap()))
        runCatching {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun resolveSafePath(projectId: String, relativePath: String): File {
        val cfg = requireConfig()
        val project = projects[projectId] ?: error("Project $projectId not found.")
        val root = File(cfg.homeDir, project.relativeRootId).canonicalFile
        if (relativePath.isBlank()) return root
        val normalized = SafePathValidator.normalizeRelativePath(relativePath)
        val target = File(root, normalized).canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) {
            throw DevKitException.SecurityViolationException("Path escapes canonical project root: $relativePath")
        }
        return target
    }

    // ── Capabilities, Pairing (No-Op In-Process), Doctor & Cache ──

    override suspend fun capabilities(): RuntimeCapabilities = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val bundledAgents = loadBundledAgents(cfg)
        val verified = buildList {
            add("shell")
            add("openai-compatible")
            bundledAgents.keys.forEach { add(it) }
        }.distinct()
        RuntimeCapabilities(
            bridgeProtocolVersion = 2,
            runtimeMode = RuntimeMode.STANDALONE_RND,
            hostAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
            fileAccess = true,
            pty = true,
            resize = true,
            cancelJob = true,
            agentSandbox = false,
            sdkProfiles = listOf(embeddedProfileId),
            buildJdkVersions = StandaloneUtils.bundledBuildJdks(cfg).keys.sorted(),
            artifactExport = true,
            verifiedAgents = verified
        )
    }

    override suspend fun pairWithBridge(
        endpoint: String,
        expectedFingerprintSha256: String,
        oneTimeSecret: String
    ): PairingEnrollment = PairingEnrollment(
        connectionId = "in-process-standalone",
        endpoint = "in-process://standalone",
        certFingerprintSha256 = "in-process",
        protocolVersion = 2
    )

    override suspend fun revokeBridgePairing() = Unit

    override suspend fun doctor(): DoctorReport = withContext(ioDispatcher) {
        buildEngine.doctor()
    }

    override suspend fun clearCaches(): Long = withContext(ioDispatcher) {
        buildEngine.clearCaches()
    }

    // ── Toolchain & Environment ──

    override suspend fun listProfiles(): List<ToolchainProfile> = listOf(
        ToolchainProfile(
            id = embeddedProfileId,
            displayName = "Bundled Android SDK 36 (ARM64 · Offline-First)",
            manifestVersion = 1,
            jdkVersion = "17",
            gradleVersion = "9.1.0",
            agpVersion = "9.0.1",
            compileSdk = 36,
            buildToolsVersion = "36.0.0",
            aapt2Arm64Version = "Bundled ARM64",
            verificationState = CompatibilityStatus.VERIFIED,
            isRecommendedDefault = true,
            notes = "In-process Kotlin runtime with Offline-First Gradle cache warming."
        )
    )

    override suspend fun listComponents(): List<InstalledComponent> = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val specs = listOf(
            Triple("jdk", "Bundled OpenJDK 17", File(cfg.javaHomeDir, "bin/java")),
            Triple("gradle", "Bundled Gradle 9.1.0", cfg.gradleLauncherJar),
            Triple("android-sdk", "Android SDK Platform 36", File(cfg.sdkDir, "platforms/android-36/android.jar")),
            Triple("aapt2", "Bundled ARM64 AAPT2", cfg.aapt2Binary)
        )
        specs.map { (id, name, file) ->
            val ok = file.exists()
            InstalledComponent(
                id = id,
                name = name,
                category = "Toolchain",
                version = if (id == "gradle") "9.1.0" else if (id == "android-sdk") "36" else "ARM64",
                sourceProvenance = "Bundled Standalone APK",
                sha256Digest = if (ok && file.isFile) Sha256Hasher.sha256Hex(file) else "",
                estimatedSizeMiB = if (ok && file.isFile) (file.length() / (1024 * 1024)).toInt() else 0,
                state = if (ok) InstallerState.READY else InstallerState.REPAIR_REQUIRED,
                lastDoctorAtEpochMs = System.currentTimeMillis()
            )
        }
    }

    override suspend fun installOrRepairComponent(componentId: String): InstalledComponent =
        listComponents().firstOrNull { it.id == componentId } ?: error("Component $componentId not found.")

    // ── Projects & Filesystem ──

    override suspend fun listProjects(): List<Project> = withContext(ioDispatcher) {
        projects.values.sortedByDescending { it.lastOpenedAtEpochMs }.also { list ->
            list.forEach { database.upsertProject(it) }
        }
    }

    override suspend fun createTemplateProject(
        displayName: String,
        packageName: String,
        template: ProjectTemplate,
        profileId: String
    ): Project = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val pid = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val root = File(cfg.projectsDir, pid).apply { mkdirs() }
        val pkgPath = packageName.replace('.', '/')
        val isJava = template == ProjectTemplate.JAVA_XML
        val repoPrefix =
            """System.getenv("NARUTAMA_MAVEN_REPO")?.let { path -> maven { url = uri(path); metadataSources { gradleMetadata(); mavenPom(); artifact() } } }; """

        val files = linkedMapOf(
            "settings.gradle.kts" to """
                pluginManagement {
                    repositories { ${repoPrefix}google(); mavenCentral(); gradlePluginPortal() }
                }
                dependencyResolutionManagement {
                    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                    repositories { ${repoPrefix}google(); mavenCentral() }
                }
                rootProject.name = ${json.encodeToString(displayName)}
                include(":app")
            """.trimIndent() + "\n",
            "build.gradle.kts" to buildString {
                appendLine("plugins {")
                appendLine("    id(\"com.android.application\") version \"9.0.1\" apply false")
                if (!isJava) appendLine("    id(\"org.jetbrains.kotlin.plugin.compose\") version \"2.3.20\" apply false")
                appendLine("}")
            },
            "gradle.properties" to buildString {
                appendLine("android.useAndroidX=true")
                appendLine("kotlin.compiler.execution.strategy=in-process")
                if (isJava) appendLine("android.builtInKotlin=false")
            },
            "README.md" to "# $displayName\n\nBuild offline-first in Narutama with the bundled ARM64 Gradle runtime.\n",
            "app/src/main/AndroidManifest.xml" to """
                <?xml version="1.0" encoding="utf-8"?>
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:label="${displayName.replace("\"", "&quot;")}">
                        <activity android:name=".MainActivity" android:exported="true">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
            """.trimIndent() + "\n"
        )

        if (isJava) {
            files["app/build.gradle.kts"] = """
                plugins { id("com.android.application") }
                android {
                    namespace = "$packageName"
                    compileSdk = 36
                    buildToolsVersion = "36.0.0"
                    defaultConfig {
                        applicationId = "$packageName"
                        minSdk = 26
                        targetSdk = 36
                        versionCode = 1
                        versionName = "1.0"
                    }
                }
            """.trimIndent() + "\n"
            files["app/src/main/res/layout/activity_main.xml"] = """
                <?xml version="1.0" encoding="utf-8"?>
                <TextView xmlns:android="http://schemas.android.com/apk/res/android"
                    android:id="@+id/message"
                    android:layout_width="match_parent"
                    android:layout_height="match_parent"
                    android:gravity="center" />
            """.trimIndent() + "\n"
            files["app/src/main/java/$pkgPath/MainActivity.java"] = """
                package $packageName;

                import android.app.Activity;
                import android.os.Bundle;
                import android.widget.TextView;

                public final class MainActivity extends Activity {
                    @Override public void onCreate(Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);
                        setContentView(R.layout.activity_main);
                        TextView message = findViewById(R.id.message);
                        message.setText(${json.encodeToString(displayName)});
                    }
                }
            """.trimIndent() + "\n"
        } else {
            files["app/build.gradle.kts"] = """
                plugins {
                    id("com.android.application")
                    id("org.jetbrains.kotlin.plugin.compose")
                }

                android {
                    namespace = "$packageName"
                    compileSdk = 36
                    defaultConfig {
                        applicationId = "$packageName"
                        minSdk = 26
                        targetSdk = 36
                        versionCode = 1
                        versionName = "1.0.0"
                    }
                    compileOptions {
                        sourceCompatibility = JavaVersion.VERSION_17
                        targetCompatibility = JavaVersion.VERSION_17
                    }
                    buildFeatures { compose = true }
                }

                dependencies {
                    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
                    implementation("androidx.activity:activity-compose:1.10.1")
                    implementation("androidx.compose.material3:material3")
                }
            """.trimIndent() + "\n"
            files["app/src/main/kotlin/$pkgPath/MainActivity.kt"] = """
                package $packageName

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
                                MainScreen()
                            }
                        }
                    }
                }

                @Composable
                fun MainScreen() {
                    var count by remember { mutableIntStateOf(1) }
                    Scaffold { pad ->
                        Column(
                            modifier = Modifier.fillMaxSize().padding(pad).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(${json.encodeToString(displayName)}, style = MaterialTheme.typography.headlineMedium)
                            Button(onClick = { count++ }) { Text("Build #${'$'}count") }
                        }
                    }
                }
            """.trimIndent() + "\n"
        }

        files.forEach { (rel, content) ->
            File(root, rel).apply {
                parentFile?.mkdirs()
                writeText(content)
            }
        }

        if (cfg.gitBinary.exists()) {
            StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "init", "-b", "main"), root, cfg.env, 15)
            StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "config", "user.email", "devkit@local.narutama"), root, cfg.env, 15)
            StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "config", "user.name", "Narutama DevKit"), root, cfg.env, 15)
            StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "add", "-A"), root, cfg.env, 15)
            StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "commit", "-m", "Initial ARM64 fixture"), root, cfg.env, 15)
        }

        val proj = Project(
            id = pid,
            runtimeId = "embedded-native",
            displayName = displayName,
            packageName = packageName,
            relativeRootId = "projects/$pid",
            templateId = template.id,
            profileId = embeddedProfileId,
            trustState = TrustState.TRUSTED_EXECUTION,
            gitBranch = "main",
            remoteUrl = null,
            createdAtEpochMs = now,
            lastOpenedAtEpochMs = now
        )
        projects[pid] = proj
        saveProjects()
        database.upsertProject(proj)
        proj
    }

    override suspend fun cloneHttpsProject(
        displayName: String,
        httpsUrl: String,
        profileId: String,
        branch: String?,
        accessToken: String?,
        shallow: Boolean
    ): Project = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val validatedUrl = SafePathValidator.validateGitCloneUrl(httpsUrl).getOrThrow()
        val validatedBranch = branch?.trim()?.takeIf { it.isNotEmpty() }?.let {
            SafePathValidator.validateGitBranchName(it).getOrThrow()
        }
        val isHttps = validatedUrl.startsWith("https://", ignoreCase = true)
        if (isHttps && !accessToken.isNullOrBlank()) {
            gitCredentialVault?.storePatForUrl(validatedUrl, accessToken.trim())
        }
        val pid = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val root = File(cfg.projectsDir, pid)
        val argv = mutableListOf(cfg.gitBinary.path, "clone", "--quiet")
        if (shallow) argv += listOf("--depth", "1")
        if (validatedBranch != null) argv += listOf("--branch", validatedBranch)
        argv += listOf("--", validatedUrl, root.absolutePath)

        val sshBin = File(cfg.toolchainRoot, "bin/ssh").takeIf { it.isFile }?.absolutePath
        val authEnv = gitCredentialVault?.buildGitAuthEnv(
            remoteUrl = validatedUrl,
            explicitToken = accessToken,
            sshBinaryPath = sshBin
        ).orEmpty()
        val cloneEnv = cfg.env + authEnv + ("LC_ALL" to "C")

        val (rc, _, stderr) = StandaloneUtils.runCommand(argv, cfg.projectsDir, cloneEnv, 120)
        if (rc != 0) {
            root.deleteRecursively()
            val token = accessToken?.trim()
            val cleanErr = SecretRedactor.redact(
                if (token.isNullOrEmpty()) stderr else stderr.replace(token, "[redacted]")
            )
            val details = cleanErr.lineSequence()
                .map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("Cloning into ") }
                .toList()
                .takeLast(4)
                .joinToString("\n")
            val message = "Git clone failed: ${details.ifEmpty { "exit $rc" }}"
            if (isHttps && StandaloneUtils.gitAuthenticationRequired(cleanErr)) {
                throw DevKitException.GitAuthenticationRequiredException(message)
            }
            error(message)
        }
        val (_, branchOut, _) = StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "rev-parse", "--abbrev-ref", "HEAD"), root, cfg.env, 15)
        val (detectedName, detectedPackage) = StandaloneUtils.detectWorkspaceIdentity(root)
        val slug = validatedUrl.substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
        val proj = Project(
            id = pid,
            runtimeId = "embedded-native",
            displayName = displayName.trim().ifBlank { detectedName ?: slug },
            packageName = detectedPackage,
            relativeRootId = "projects/$pid",
            templateId = "git-clone",
            profileId = embeddedProfileId,
            trustState = TrustState.UNTRUSTED_READ_ONLY,
            gitBranch = branchOut.trim().ifBlank { validatedBranch ?: "main" },
            remoteUrl = validatedUrl,
            createdAtEpochMs = now,
            lastOpenedAtEpochMs = now
        )
        projects[pid] = proj
        saveProjects()
        database.upsertProject(proj)
        proj
    }

    suspend fun generateEd25519SshKey(comment: String = "narutama-android-devkit"): String = withContext(ioDispatcher) {
        val vault = gitCredentialVault ?: error("Git credential vault unavailable.")
        val cfg = requireConfig()
        val keygen = File(cfg.toolchainRoot, "bin/ssh-keygen")
        require(keygen.isFile) { "Bundled ssh-keygen binary is not available." }
        vault.sshDir.mkdirs()
        if (!vault.sshPrivateKeyFile.isFile) {
            val (rc, _, stderr) = StandaloneUtils.runCommand(
                listOf(keygen.absolutePath, "-t", "ed25519", "-N", "", "-C", comment, "-f", vault.sshPrivateKeyFile.absolutePath),
                vault.sshDir,
                cfg.env,
                timeoutSec = 30
            )
            if (rc != 0) error("ssh-keygen failed: ${stderr.trim().ifBlank { "exit $rc" }}")
            vault.sshPrivateKeyFile.setReadable(false, false)
            vault.sshPrivateKeyFile.setReadable(true, true)
        }
        vault.readSshPublicKey() ?: error("Public key was not generated.")
    }

    override suspend fun registerImportedFolder(projectId: String, folderName: String): Project = withContext(ioDispatcher) {
        val normalizedId = runCatching { UUID.fromString(projectId).toString() }.getOrNull()
        require(normalizedId == projectId) { "Folder import requires a valid workspace UUID." }
        projects[projectId]?.let { return@withContext it }

        val cfg = requireConfig()
        val staged = File(cfg.importsDir, projectId)
        val root = File(cfg.projectsDir, projectId)
        require(staged.isDirectory && !Files.isSymbolicLink(staged.toPath()) && !root.exists()) {
            "The selected project folder was not staged."
        }
        val (detectedName, detectedPackage) = StandaloneUtils.detectWorkspaceIdentity(staged)
        runCatching {
            Files.move(staged.toPath(), root.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            staged.copyRecursively(root, overwrite = false)
            staged.deleteRecursively()
        }
        val now = System.currentTimeMillis()
        val proj = Project(
            id = projectId,
            runtimeId = "embedded-native",
            displayName = detectedName ?: folderName.trim().ifBlank { "Android project" },
            packageName = detectedPackage,
            relativeRootId = "projects/$projectId",
            templateId = "folder-import",
            profileId = embeddedProfileId,
            trustState = TrustState.UNTRUSTED_READ_ONLY,
            gitBranch = if (File(root, ".git").exists()) "main" else "",
            remoteUrl = null,
            createdAtEpochMs = now,
            lastOpenedAtEpochMs = now
        )
        projects[projectId] = proj
        try {
            saveProjects()
        } catch (e: Exception) {
            projects.remove(projectId)
            runCatching { Files.move(root.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            throw e
        }
        database.upsertProject(proj)
        proj
    }

    override suspend fun setProjectTrust(projectId: String, trustState: TrustState): Project = withContext(ioDispatcher) {
        val existing = projects[projectId] ?: error("Project $projectId not found.")
        val updated = existing.copy(trustState = trustState)
        projects[projectId] = updated
        saveProjects()
        database.upsertProject(updated)
        updated
    }

    override suspend fun renameProject(projectId: String, displayName: String): Project = withContext(ioDispatcher) {
        val existing = projects[projectId] ?: error("Project $projectId not found.")
        val updated = existing.copy(displayName = displayName.trim())
        projects[projectId] = updated
        saveProjects()
        database.upsertProject(updated)
        updated
    }

    override suspend fun deleteProject(projectId: String, deleteCanonicalFiles: Boolean) = withContext(ioDispatcher) {
        val existing = projects.remove(projectId)
        saveProjects()
        database.deleteProjectMetadata(projectId)
        if (deleteCanonicalFiles && existing != null) {
            File(requireConfig().homeDir, existing.relativeRootId).deleteRecursively()
        }
        Unit
    }

    override suspend fun searchInFiles(projectId: String, query: String, caseSensitive: Boolean): List<ProjectSearchMatch> =
        withContext(ioDispatcher) {
            if (query.isBlank()) return@withContext emptyList()
            val root = resolveSafePath(projectId, "")
            val matches = mutableListOf<ProjectSearchMatch>()
            val ignoredDirs = setOf(".git", ".gradle", "build", ".idea", "node_modules")
            root.walkTopDown()
                .onEnter { it == root || it.name !in ignoredDirs }
                .filter { it.isFile && it.length() <= 512 * 1024 }
                .forEach { file ->
                    if (matches.size >= 200) return@forEach
                    val rel = file.relativeTo(root).invariantSeparatorsPath
                    runCatching {
                        file.useLines { seq ->
                            seq.forEachIndexed { idx, line ->
                                if (matches.size >= 200) return@forEachIndexed
                                val col = line.indexOf(query, ignoreCase = !caseSensitive)
                                if (col >= 0) {
                                    matches += ProjectSearchMatch(rel, idx + 1, col + 1, line.trim().take(160))
                                }
                            }
                        }
                    }
                }
            matches
        }

    override suspend fun listFiles(projectId: String, relativePath: String, recursive: Boolean): List<FileEntry> =
        withContext(ioDispatcher) {
            val root = resolveSafePath(projectId, "")
            val dir = resolveSafePath(projectId, relativePath)
            if (!dir.isDirectory) {
                return@withContext emptyList()
            }
            val skip = setOf(".git", ".gradle", "build")
            val entries = mutableListOf<FileEntry>()
            if (recursive) {
                dir.walkTopDown()
                    .onEnter { it == dir || it.name !in skip }
                    .filter { it != dir }
                    .forEach { f ->
                        entries += FileEntry(
                            name = f.name,
                            relativePath = f.relativeTo(root).invariantSeparatorsPath,
                            isDirectory = f.isDirectory,
                            sizeBytes = if (f.isFile) f.length() else 0L,
                            lastModifiedEpochMs = f.lastModified()
                        )
                    }
            } else {
                dir.listFiles().orEmpty()
                    .filter { it.name !in skip }
                    .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                    .forEach { f ->
                        entries += FileEntry(
                            name = f.name,
                            relativePath = f.relativeTo(root).invariantSeparatorsPath,
                            isDirectory = f.isDirectory,
                            sizeBytes = if (f.isFile) f.length() else 0L,
                            lastModifiedEpochMs = f.lastModified()
                        )
                    }
            }
            entries
        }

    override suspend fun readFile(projectId: String, relativePath: String): FileSnapshot = withContext(ioDispatcher) {
        val file = resolveSafePath(projectId, relativePath).also {
            require(it.isFile) { "File not found: $relativePath" }
        }
        val size = file.length()
        if (size > maxEditorBytes) {
            return@withContext FileSnapshot(projectId, relativePath, "", size, "large", isReadOnlyLargeFile = true)
        }
        val bytes = file.readBytes()
        val isBinary = bytes.take(4096).any { it == 0.toByte() }
        val rev = StandaloneUtils.revHex(bytes)
        FileSnapshot(
            projectId = projectId,
            relativePath = relativePath,
            content = if (isBinary) "" else bytes.toString(Charsets.UTF_8),
            sizeBytes = size,
            revision = rev,
            isBinary = isBinary
        )
    }

    override suspend fun writeFile(
        projectId: String,
        relativePath: String,
        content: String,
        expectedRevision: String,
        forceOverwrite: Boolean
    ): FileRevision = withContext(ioDispatcher) {
        val file = resolveSafePath(projectId, relativePath)
        if (file.isFile && !forceOverwrite && expectedRevision.isNotBlank()) {
            val currentRev = StandaloneUtils.revHex(file.readBytes())
            if (currentRev != expectedRevision) {
                throw DevKitException.ConflictRevisionException(relativePath, expectedRevision, currentRev)
            }
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        FileRevision(
            relativePath = relativePath,
            revision = StandaloneUtils.revHex(bytes),
            sizeBytes = bytes.size.toLong(),
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    override suspend fun performFileAction(projectId: String, action: FileAction): Unit = withContext(ioDispatcher) {
        when (action) {
            is FileAction.CreateFile -> {
                val f = resolveSafePath(projectId, action.relativePath)
                f.parentFile?.mkdirs()
                f.writeText(action.initialContent)
            }
            is FileAction.CreateDirectory -> {
                resolveSafePath(projectId, action.relativePath).mkdirs()
            }
            is FileAction.Rename -> {
                val src = resolveSafePath(projectId, action.fromRelativePath)
                val dst = resolveSafePath(projectId, action.toRelativePath)
                dst.parentFile?.mkdirs()
                check(src.renameTo(dst)) { "Could not rename ${action.fromRelativePath}" }
            }
            is FileAction.Delete -> {
                resolveSafePath(projectId, action.relativePath).deleteRecursively()
            }
        }
        Unit
    }

    // ── Git Operations ──

    private fun runGit(
        projectId: String,
        vararg args: String,
        timeoutSec: Long = 60,
        withAuth: Boolean = false,
        authRemoteUrl: String? = null
    ): Triple<Int, String, String> {
        val cfg = requireConfig()
        val root = resolveSafePath(projectId, "")
        val env = if (withAuth && gitCredentialVault != null) {
            val remote = authRemoteUrl ?: projects[projectId]?.remoteUrl
            val sshBin = File(cfg.toolchainRoot, "bin/ssh").takeIf { it.isFile }?.absolutePath
            cfg.env + gitCredentialVault.buildGitAuthEnv(
                remoteUrl = remote,
                explicitToken = null,
                sshBinaryPath = sshBin,
                forPush = args.firstOrNull() == "push"
            )
        } else cfg.env
        val result = StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, *args), root, env, timeoutSec)
        return if (withAuth) result.copy(third = SecretRedactor.redact(result.third)) else result
    }

    override suspend fun gitStatus(projectId: String): GitStatus = withContext(ioDispatcher) {
        val root = resolveSafePath(projectId, "")
        if (!File(root, ".git").exists()) {
            return@withContext GitStatus(projectId = projectId, branch = "no-git")
        }
        val (_, branchOut, _) = runGit(projectId, "rev-parse", "--abbrev-ref", "HEAD")
        val (_, hashOut, _) = runGit(projectId, "rev-parse", "--short", "HEAD")
        val (_, statusOut, _) = runGit(projectId, "status", "--porcelain=v1")
        val changes = mutableListOf<GitFileChange>()
        var hasConflicts = false
        for (line in statusOut.lines()) {
            if (line.length < 4) continue
            val x = line[0]
            val y = line[1]
            val rel = line.substring(3).trim().removeSurrounding("\"")
            val touchesBuild = rel.endsWith("build.gradle") || rel.endsWith("build.gradle.kts") ||
                rel.endsWith("settings.gradle.kts") || rel.endsWith("gradlew") || rel.startsWith("gradle/wrapper/")
            val isConflict = x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')
            if (isConflict) {
                hasConflicts = true
                changes += GitFileChange(rel, GitChangeType.CONFLICTED, staged = false, touchesBuildScripts = touchesBuild)
            } else if (x == '?' && y == '?') {
                changes += GitFileChange(rel, GitChangeType.UNTRACKED, staged = false, touchesBuildScripts = touchesBuild)
            } else {
                if (x != ' ') {
                    val ct = when (x) { 'A' -> GitChangeType.ADDED; 'D' -> GitChangeType.DELETED; else -> GitChangeType.MODIFIED }
                    changes += GitFileChange(rel, ct, staged = true, touchesBuildScripts = touchesBuild)
                }
                if (y != ' ') {
                    val ct = when (y) { 'D' -> GitChangeType.DELETED; else -> GitChangeType.MODIFIED }
                    changes += GitFileChange(rel, ct, staged = false, touchesBuildScripts = touchesBuild)
                }
            }
        }
        GitStatus(
            projectId = projectId,
            branch = branchOut.trim().ifBlank { "main" },
            changes = changes,
            requiresTrustRevalidation = changes.any { it.touchesBuildScripts },
            commitHash = hashOut.trim().ifBlank { null },
            hasConflicts = hasConflicts,
            isShallow = File(root, ".git/shallow").isFile
        )
    }

    override suspend fun gitDiff(projectId: String): GitDiff = withContext(ioDispatcher) {
        val (_, diffOut, _) = runGit(projectId, "diff", "HEAD")
        val hunks = mutableListOf<GitDiffHunk>()
        val sections = diffOut.split(Regex("(?=^diff --git )", RegexOption.MULTILINE)).filter { it.isNotBlank() }
        for (sec in sections.take(40)) {
            val firstLine = sec.lineSequence().firstOrNull().orEmpty()
            val rel = Regex(" b/(.+)$").find(firstLine)?.groupValues?.getOrNull(1) ?: "unknown"
            val adds = sec.lineSequence().count { it.startsWith("+") && !it.startsWith("+++") }
            val dels = sec.lineSequence().count { it.startsWith("-") && !it.startsWith("---") }
            hunks += GitDiffHunk(rel, GitChangeType.MODIFIED, adds, dels, sec.take(16 * 1024))
        }
        GitDiff(projectId, hunks, truncated = sections.size > 40)
    }

    override suspend fun gitStageAll(projectId: String): GitStatus = withContext(ioDispatcher) {
        runGit(projectId, "add", "-A")
        gitStatus(projectId)
    }

    override suspend fun gitStageFile(projectId: String, relativePath: String): GitStatus = withContext(ioDispatcher) {
        runGit(projectId, "add", "--", SafePathValidator.normalizeRelativePath(relativePath))
        gitStatus(projectId)
    }

    override suspend fun gitUnstageFile(projectId: String, relativePath: String): GitStatus = withContext(ioDispatcher) {
        runGit(projectId, "reset", "HEAD", "--", SafePathValidator.normalizeRelativePath(relativePath))
        gitStatus(projectId)
    }

    override suspend fun gitDiscardFile(projectId: String, relativePath: String): GitStatus = withContext(ioDispatcher) {
        val rel = SafePathValidator.normalizeRelativePath(relativePath)
        val (rc, _, _) = runGit(projectId, "checkout", "--", rel)
        if (rc != 0) resolveSafePath(projectId, rel).delete()
        gitStatus(projectId)
    }

    override suspend fun gitCommit(projectId: String, message: String): GitStatus = withContext(ioDispatcher) {
        val (rc, _, stderr) = runGit(projectId, "commit", "-m", message.trim())
        if (rc != 0) error(stderr.trim().ifBlank { "Nothing staged to commit." })
        gitStatus(projectId)
    }

    override suspend fun gitBranches(projectId: String): GitBranchesInfo = withContext(ioDispatcher) {
        val (_, out, _) = runGit(projectId, "branch", "--format=%(refname:short)")
        val (_, cur, _) = runGit(projectId, "rev-parse", "--abbrev-ref", "HEAD")
        val (_, remotes, _) = runGit(projectId, "remote")
        GitBranchesInfo(cur.trim().ifBlank { "main" }, out.lineSequence().filter(String::isNotBlank).toList(), remotes.isNotBlank())
    }

    override suspend fun gitRemoteBranches(projectId: String): GitRemoteBranchesInfo = withContext(ioDispatcher) {
        val (remoteRc, remoteNames, remoteError) = runGit(projectId, "remote")
        if (remoteRc != 0) error(remoteError.trim().ifBlank { "Could not list Git remotes." })
        val branches = mutableListOf<GitRemoteBranch>()
        val errors = mutableListOf<String>()
        for (remote in remoteNames.lineSequence().filter(String::isNotBlank)) {
            ensureActive()
            try {
                val url = gitRemoteUrl(projectId, remote)
                val (rc, out, stderr) = runGit(
                    projectId, "ls-remote", "--heads", "--", remote, timeoutSec = 30,
                    withAuth = true, authRemoteUrl = url
                )
                if (rc != 0) error(stderr.trim().ifBlank { "Could not list branches." })
                branches += out.lineSequence().mapNotNull { line ->
                    val ref = line.substringAfter('\t', "")
                    ref.takeIf { it.startsWith("refs/heads/") }
                        ?.removePrefix("refs/heads/")?.takeIf(String::isNotBlank)
                        ?.let { GitRemoteBranch(remote, it) }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                errors += "$remote · ${SecretRedactor.redact(failure.message.orEmpty()).take(400)}"
            }
        }
        GitRemoteBranchesInfo(branches, errors)
    }

    override suspend fun gitCheckoutRemoteBranch(projectId: String, branch: GitRemoteBranch): GitStatus = withContext(ioDispatcher) {
        val name = SafePathValidator.validateGitBranchName(branch.name).getOrThrow()
        val remote = SafePathValidator.validateGitBranchName(branch.remote).getOrThrow()
        require(name != "HEAD") { "HEAD cannot be used as a local branch name." }
        val url = gitRemoteUrl(projectId, remote)
        val remoteRef = "refs/heads/$name"
        val trackingRef = "refs/remotes/$remote/$name"
        val (localExists, _, _) = runGit(projectId, "show-ref", "--verify", "--quiet", "refs/heads/$name")
        val switchArgs = if (localExists == 0) {
            val (_, upstream, _) = runGit(
                projectId, "for-each-ref", "--format=%(upstream:remotename)%09%(upstream:remoteref)", "refs/heads/$name"
            )
            require(upstream.trim() == "$remote\t$remoteRef") {
                "Local branch '$name' already exists and does not track '${branch.displayName}'."
            }
            listOf("switch", "--no-recurse-submodules", "--", name)
        } else {
            val (symbolic, _, _) = runGit(projectId, "symbolic-ref", "--quiet", trackingRef)
            require(symbolic != 0) { "Cannot replace a symbolic remote ref." }
            val (fetched, _, fetchError) = runGit(
                projectId, "fetch", "--no-tags", "--no-recurse-submodules", "--", remote, "+$remoteRef:$trackingRef",
                timeoutSec = 120, withAuth = true, authRemoteUrl = url
            )
            if (fetched != 0) error(fetchError.trim().ifBlank { "Could not fetch '${branch.displayName}'." })
            val (_, refspecs, _) = runGit(projectId, "config", "--get-all", "remote.$remote.fetch")
            val configured = refspecs.lineSequence().map { it.removePrefix("+") }.any {
                it == "$remoteRef:$trackingRef" || it == "refs/heads/*:refs/remotes/$remote/*"
            }
            if (!configured) {
                val (mapped, _, mapError) = runGit(projectId, "remote", "set-branches", "--add", "--", remote, name)
                if (mapped != 0) error(mapError.trim().ifBlank { "Could not track '${branch.displayName}'." })
            }
            listOf("switch", "--no-recurse-submodules", "--track", "-c", name, trackingRef)
        }
        val (rc, _, stderr) = runGit(projectId, *switchArgs.toTypedArray())
        if (rc != 0) error(stderr.trim().ifBlank { "Remote branch checkout failed." })
        gitStatus(projectId)
    }

    private fun gitRemoteUrl(projectId: String, remote: String): String {
        val (rc, out, stderr) = runGit(projectId, "remote", "get-url", "--", remote)
        if (rc != 0) error(SecretRedactor.redact(stderr.trim()).ifBlank { "Could not read remote '$remote'." })
        return SafePathValidator.validateGitCloneUrl(out.trim()).getOrThrow()
    }

    override suspend fun gitCheckoutBranch(projectId: String, branch: String, create: Boolean): GitStatus = withContext(ioDispatcher) {
        val validBranch = SafePathValidator.validateGitBranchName(branch).getOrThrow()
        val args = if (create) arrayOf("checkout", "-b", validBranch) else arrayOf("checkout", validBranch)
        val (rc, _, stderr) = runGit(projectId, *args)
        if (rc != 0) error(stderr.trim().ifBlank { "Checkout failed." })
        gitStatus(projectId)
    }

    override suspend fun gitLog(projectId: String, limit: Int): List<GitCommitSummary> = withContext(ioDispatcher) {
        val (_, out, _) = runGit(projectId, "log", "-n", limit.coerceIn(1, 100).toString(), "--pretty=format:%H%x1f%h%x1f%an%x1f%aI%x1f%s")
        out.lines().mapNotNull { line ->
            val parts = line.split('\u001f')
            if (parts.size < 5) null else GitCommitSummary(parts[0], parts[1], parts[2], parts[3], parts[4])
        }
    }

    override suspend fun gitPull(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (rc, _, stderr) = runGit(
            projectId, "pull", "--ff-only", timeoutSec = 90, withAuth = true, authRemoteUrl = currentBranchRemoteUrl(projectId)
        )
        if (rc != 0) error(stderr.trim().ifBlank { "Git pull failed." })
        gitStatus(projectId)
    }

    override suspend fun gitPush(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (rc, _, stderr) = runGit(
            projectId, "push", timeoutSec = 90, withAuth = true, authRemoteUrl = currentBranchRemoteUrl(projectId, forPush = true)
        )
        if (rc != 0) error(stderr.trim().ifBlank { "Git push failed." })
        gitStatus(projectId)
    }

    private fun currentBranchRemoteUrl(projectId: String, forPush: Boolean = false): String? {
        val (headRc, head, _) = runGit(projectId, "symbolic-ref", "--quiet", "--short", "HEAD")
        val branch = head.trim()
        if (headRc != 0 || branch.isEmpty()) return null
        val keys = if (forPush) {
            listOf("branch.$branch.pushRemote", "remote.pushDefault", "branch.$branch.remote")
        } else listOf("branch.$branch.remote")
        val remote = keys.firstNotNullOfOrNull { key ->
            val (rc, value, _) = runGit(projectId, "config", "--get", key)
            value.trim().takeIf { rc == 0 && it.isNotEmpty() }
        } ?: return null
        val args = if (forPush) listOf("remote", "get-url", "--push", "--", remote)
        else listOf("remote", "get-url", "--", remote)
        val (rc, url, _) = runGit(projectId, *args.toTypedArray())
        return url.trim().takeIf { rc == 0 && it.isNotEmpty() }
    }

    override suspend fun gitCreateCheckpoint(projectId: String, label: String): GitCheckpoint? = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val root = resolveSafePath(projectId, "")
        if (!File(root, ".git").exists()) return@withContext null
        val now = System.currentTimeMillis()
        val slug = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "checkpoint" }.take(24)
        val refName = "refs/narutama/checkpoints/$now-$slug"
        val tmpIndex = File(cfg.stateDir, "tmp-index-$now.idx")
        try {
            val origIndex = File(root, ".git/index")
            if (origIndex.isFile) origIndex.copyTo(tmpIndex, overwrite = true)
            val envWithIdx = cfg.env + ("GIT_INDEX_FILE" to tmpIndex.absolutePath)
            val (addRc, _, addError) = StandaloneUtils.runCommand(
                listOf(cfg.gitBinary.path, "add", "-A"), root, envWithIdx, 20
            )
            check(addRc == 0) { addError.trim().ifBlank { "Could not stage the checkpoint snapshot." } }
            val (treeRc, treeOut, _) = StandaloneUtils.runCommand(listOf(cfg.gitBinary.path, "write-tree"), root, envWithIdx, 20)
            if (treeRc != 0) return@withContext null
            val treeHash = treeOut.trim()
            val (headRc, headOut, _) = runGit(projectId, "rev-parse", "HEAD")
            val commitArgs = buildList {
                add(cfg.gitBinary.path); add("commit-tree"); add(treeHash)
                if (headRc == 0 && headOut.trim().isNotBlank()) {
                    add("-p"); add(headOut.trim())
                }
                add("-m"); add("Narutama Checkpoint: $label")
            }
            val (commitRc, commitOut, _) = StandaloneUtils.runCommand(commitArgs, root, cfg.env, 20)
            if (commitRc != 0) return@withContext null
            val commitHash = commitOut.trim()
            val (refRc, _, refError) = runGit(projectId, "update-ref", refName, commitHash, "")
            check(refRc == 0) { refError.trim().ifBlank { "Could not save the checkpoint ref." } }
            GitCheckpoint(refName = refName, commitHash = commitHash, label = label, createdAtEpochMs = now)
        } finally {
            tmpIndex.delete()
        }
    }

    override suspend fun gitListCheckpoints(projectId: String): List<GitCheckpoint> = withContext(ioDispatcher) {
        val root = resolveSafePath(projectId, "")
        if (!File(root, ".git").exists()) {
            return@withContext emptyList()
        }
        val (rc, out, _) = runGit(
            projectId,
            "for-each-ref",
            "--sort=-committerdate",
            "--format=%(refname)%09%(objectname)%09%(contents:subject)",
            "refs/narutama/checkpoints/"
        )
        if (rc != 0) return@withContext emptyList()
        out.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val ref = parts[0].trim()
            val hash = parts[1].trim()
            val subject = parts[2].trim().removePrefix("Narutama Checkpoint: ")
            val epoch = ref.substringAfterLast('/').substringBefore('-').toLongOrNull() ?: 0L
            GitCheckpoint(refName = ref, commitHash = hash, label = subject.ifBlank { ref.substringAfterLast('/') }, createdAtEpochMs = epoch)
        }
    }

    override suspend fun gitCreateRecoveryBranch(projectId: String, refName: String): String = withContext(ioDispatcher) {
        GitCheckpointRecovery.createBranch(refName) { args -> runGit(projectId, *args.toTypedArray()) }
    }

    override suspend fun gitApplyHunk(
        projectId: String,
        patch: String,
        stageOnly: Boolean,
        reverse: Boolean
    ): GitStatus = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val root = resolveSafePath(projectId, "")
        val argv = buildList {
            add(cfg.gitBinary.path)
            add("apply")
            add("--unidiff-zero")
            if (stageOnly) add("--cached")
            if (reverse) add("--reverse")
            add("-")
        }
        val (rc, _, stderr) = StandaloneUtils.runCommand(
            argv = argv,
            cwd = root,
            env = cfg.env,
            timeoutSec = 20,
            stdinBytes = patch.toByteArray(Charsets.UTF_8)
        )
        if (rc == 124) {
            error("git apply timed out.")
        }
        if (rc != 0) {
            error(stderr.trim().ifBlank { "Failed to apply hunk (exit $rc)." })
        }
        gitStatus(projectId)
    }

    override suspend fun gitListStashes(projectId: String): List<GitStashEntry> = withContext(ioDispatcher) {
        val (rc, out, _) = runGit(projectId, "stash", "list", "--format=%gd%x1f%gs")
        if (rc != 0) return@withContext emptyList()
        out.lines().mapIndexedNotNull { idx, line ->
            val parts = line.split('\u001f')
            if (parts.size < 2) null else GitStashEntry(idx, parts[0].trim(), parts[1].trim())
        }
    }

    override suspend fun gitStashSave(projectId: String, message: String): GitStatus = withContext(ioDispatcher) {
        val args = if (message.isNotBlank()) arrayOf("stash", "push", "-u", "-m", message.trim())
        else arrayOf("stash", "push", "-u")
        val (rc, _, stderr) = runGit(projectId, *args)
        if (rc != 0) error(stderr.trim().ifBlank { "Git stash failed." })
        gitStatus(projectId)
    }

    override suspend fun gitStashPop(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (rc, _, stderr) = runGit(projectId, "stash", "pop")
        if (rc != 0) error(stderr.trim().ifBlank { "Git stash pop failed." })
        gitStatus(projectId)
    }

    override suspend fun gitUnshallow(projectId: String): GitStatus = withContext(ioDispatcher) {
        val (rc, _, stderr) = runGit(projectId, "fetch", "--unshallow", timeoutSec = 120, withAuth = true)
        if (rc != 0) error(stderr.trim().ifBlank { "Git unshallow failed." })
        gitStatus(projectId)
    }

    override suspend fun gitResolveConflict(projectId: String, relativePath: String, keepOurs: Boolean): GitStatus = withContext(ioDispatcher) {
        val rel = SafePathValidator.normalizeRelativePath(relativePath)
        val side = if (keepOurs) "--ours" else "--theirs"
        val (rc, _, stderr) = runGit(projectId, "checkout", side, "--", rel)
        if (rc != 0) error(stderr.trim().ifBlank { "Conflict resolution failed." })
        runGit(projectId, "add", "--", rel)
        gitStatus(projectId)
    }

    // ── Managed Builds & Artifacts ──

    override suspend fun projectBuildModel(projectId: String): ProjectBuildModel = withContext(ioDispatcher) {
        buildEngine.projectBuildModel(projectId, resolveSafePath(projectId, ""))
    }

    private fun requireExecutionTrust(projectId: String) {
        val project = projects[projectId] ?: error("Project $projectId not found.")
        if (project.trustState != TrustState.TRUSTED_EXECUTION) {
            throw DevKitException.UntrustedProjectException(projectId)
        }
    }

    override suspend fun startBuild(request: BuildRequest): JobId = withContext(ioDispatcher) {
        requireExecutionTrust(request.projectId)
        buildEngine.startBuild(request, resolveSafePath(request.projectId, ""))
    }

    override suspend fun jobStatus(id: JobId): JobSnapshot = buildEngine.getJob(id)

    override fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = buildEngine.observeJob(id, afterSequence)

    override suspend fun cancelJob(id: JobId): JobSnapshot = buildEngine.cancelJob(id)

    override suspend fun listArtifacts(projectId: String?): List<Artifact> = buildEngine.listArtifacts(projectId)

    override suspend fun stageArtifactToLocalFile(artifactId: String, destinationFile: File): File =
        withContext(ioDispatcher) { buildEngine.stageArtifact(artifactId, destinationFile) }

    // ── AI Agents & Embedded PTY Terminals ──

    private fun loadBundledAgents(cfg: StandaloneRuntimeConfig): Map<String, String> {
        val invFile = File(cfg.toolchainRoot, "agents/inventory.json")
        if (!invFile.isFile) return emptyMap()
        return runCatching {
            val obj = json.parseToJsonElement(invFile.readText()).jsonObject
            obj.entries.associate { (k, v) -> k to (v.jsonObject["version"]?.jsonPrimitive?.contentOrNull ?: "bundled") }
        }.getOrDefault(emptyMap())
    }

    override suspend fun listAgents(): List<AgentAdapterInfo> = withContext(ioDispatcher) {
        val cfg = requireConfig()
        val bundled = loadBundledAgents(cfg)
        val companionMeta = CompanionAgentLinker.readLinkedMeta(cfg.toolchainRoot)
        AgentId.entries.map { agent ->
            val isShell = agent == AgentId.SHELL
            val isOpenAi = agent == AgentId.OPENAI_COMPATIBLE
            val binaryFile = File(cfg.toolchainRoot, "bin/${agent.cliBinary}")
            val companion = companionMeta[agent.id]
            val catalogEntry = AgentPackCatalog.UI_ENTRIES[agent]
            val installed = isShell || isOpenAi || binaryFile.exists() || (agent.id in bundled && binaryFile.exists())
            val sourceLabel = when {
                isOpenAi -> "In-Process Kotlin OkHttp"
                isShell -> "Narutama Standalone APK"
                companion != null && installed -> "On-Device Companion Pack (${companion.packageName})"
                installed -> "Narutama Standalone APK"
                catalogEntry != null -> "Optional Companion Pack (${catalogEntry.upstreamLabel})"
                else -> "Not bundled in this build"
            }
            val versionLabel = when {
                isOpenAi -> "in-process-kotlin"
                companion != null && installed -> companion.version
                bundled[agent.id] != null -> bundled.getValue(agent.id)
                bundled[agent.name] != null -> bundled.getValue(agent.name)
                catalogEntry != null -> catalogEntry.version
                else -> "bundled"
            }
            AgentAdapterInfo(
                agentId = agent,
                adapterId = "${agent.id}-standalone",
                pinnedVersion = versionLabel,
                runtimeStrategy = if (isOpenAi) "In-Process Kotlin OkHttp" else "Native JNI PTY",
                installSource = sourceLabel,
                compatibility = when {
                    installed -> CompatibilityStatus.VERIFIED
                    catalogEntry != null -> CompatibilityStatus.CANDIDATE
                    else -> CompatibilityStatus.UNAVAILABLE
                },
                installerState = if (installed) InstallerState.READY else InstallerState.NOT_INSTALLED,
                authState = if (isShell) AuthState.NOT_REQUIRED else AuthState.UNKNOWN,
                requiresPty = true,
                sandboxVerified = false,
                resumeVerified = false,
                authInstructions = when (agent) {
                    AgentId.ANTIGRAVITY -> "Run `agy login --no-browser` and tap the login link banner."
                    AgentId.CODEX -> "Run `codex login --device-auth`, copy the code, and tap Open."
                    AgentId.CLAUDE_CODE -> "Launch `claude` and follow the sign-in link."
                    AgentId.OPENAI_COMPATIBLE -> "Configure Base URL, Model ID, and API Key in AI CLI settings."
                    AgentId.OPENCODE -> "Launch `opencode` and configure your provider key."
                    AgentId.SHELL -> "Local POSIX bash shell — no login needed."
                },
                transparencyNotice = "Runs under Narutama's app sandbox UID."
            )
        }
    }

    override suspend fun installAgent(agentId: AgentId): AgentAdapterInfo =
        listAgents().first { it.agentId == agentId }

    override suspend fun markAgentAuthenticated(agentId: AgentId, authenticated: Boolean): AgentAdapterInfo =
        listAgents().first { it.agentId == agentId }.copy(authState = if (authenticated) AuthState.READY else AuthState.NEEDS_LOGIN)

    override suspend fun listTerminalSessions(projectId: String?): List<TerminalSession> =
        sessionMeta.values
            .filter { projectId == null || it.projectId == projectId }
            .sortedBy { it.createdAtEpochMs }

    override suspend fun startTerminal(request: TerminalRequest): TerminalId = withContext(ioDispatcher) {
        requireExecutionTrust(request.projectId)
        val cfg = requireConfig()
        val root = resolveSafePath(request.projectId, "")
        val tid = TerminalId("pty-${UUID.randomUUID().toString().replace("-", "").take(8)}")
        val now = System.currentTimeMillis()
        val title = "${request.agentId.cliBinary} · ${projects[request.projectId]?.displayName ?: "workspace"}"

        if (request.agentId != AgentId.SHELL) {
            runCatching { gitCreateCheckpoint(request.projectId, "pre-${request.agentId.cliBinary}") }
        }

        if (request.agentId == AgentId.OPENAI_COMPATIBLE) {
            val openAiCfg = request.openAiConfig ?: error("Configure the OpenAI-compatible agent first.")
            val session = OpenAiTerminalSession(
                id = tid,
                projectId = request.projectId,
                title = title,
                projectRoot = root,
                config = openAiCfg,
                onExited = { rc ->
                    sessionMeta[tid.value] = sessionMeta[tid.value]?.copy(
                        state = TerminalSessionState.EXITED,
                        connectionState = ClientConnectionState.DISCONNECTED,
                        exitCode = rc
                    ) ?: return@OpenAiTerminalSession
                },
                runtimeConfigProvider = { runtimeConfig }
            )
            openAiSessions[tid.value] = session
            sessionMeta[tid.value] = TerminalSession(
                id = tid, projectId = request.projectId, agentId = request.agentId, title = title,
                state = TerminalSessionState.RUNNING, connectionState = ClientConnectionState.CONNECTED,
                cols = request.initialCols, rows = request.initialRows, createdAtEpochMs = now, lastAttachedAtEpochMs = now
            )
            return@withContext tid
        }

        val env = cfg.env.toMutableMap().apply {
            put("TERM", "xterm-256color")
            put("COLORTERM", "truecolor")
            put("PWD", root.absolutePath)
        }
        val (executable, argv) = when (request.agentId) {
            AgentId.SHELL -> cfg.bashBinary.absolutePath to listOf("bash", "-i")
            else -> {
                val cli = File(cfg.toolchainRoot, "bin/${request.agentId.cliBinary}")
                if (cli.exists()) {
                    cli.absolutePath to listOf(request.agentId.cliBinary)
                } else {
                    cfg.bashBinary.absolutePath to listOf("bash", "-i", "-c", "echo '${request.agentId.cliBinary} is not bundled in this APK.'; exec bash -i")
                }
            }
        }
        val host = PtySessionHost.spawn(
            id = tid,
            projectId = request.projectId,
            agentId = request.agentId,
            title = title,
            executable = executable,
            argv = argv,
            env = env,
            cwd = root,
            cols = request.initialCols,
            rows = request.initialRows,
            onExited = { rc ->
                sessionMeta[tid.value] = sessionMeta[tid.value]?.copy(
                    state = TerminalSessionState.EXITED,
                    connectionState = ClientConnectionState.DISCONNECTED,
                    exitCode = rc
                ) ?: return@spawn
            }
        )
        ptySessions[tid.value] = host
        sessionMeta[tid.value] = TerminalSession(
            id = tid, projectId = request.projectId, agentId = request.agentId, title = title,
            state = TerminalSessionState.RUNNING, connectionState = ClientConnectionState.CONNECTED,
            cols = request.initialCols, rows = request.initialRows, createdAtEpochMs = now, lastAttachedAtEpochMs = now
        )
        tid
    }

    override suspend fun stageBuildDiagnostic(session: TerminalId, job: JobId, prompt: String) {
        val conn = attachTerminal(session)
        conn.sendInput((prompt.trim() + "\r").toByteArray(Charsets.UTF_8))
    }

    override suspend fun attachTerminal(id: TerminalId): TerminalConnection {
        openAiSessions[id.value]?.let { return it.attach() }
        ptySessions[id.value]?.let { return it.attach() }
        error("Terminal session ${id.value} not found.")
    }

    override suspend fun stopTerminal(id: TerminalId) {
        openAiSessions.remove(id.value)?.stop()
        ptySessions.remove(id.value)?.stop()
        sessionMeta[id.value]?.let {
            sessionMeta[id.value] = it.copy(state = TerminalSessionState.EXITED, connectionState = ClientConnectionState.DISCONNECTED)
        }
    }
}

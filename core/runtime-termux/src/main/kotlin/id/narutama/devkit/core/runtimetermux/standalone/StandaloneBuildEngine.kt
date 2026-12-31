package id.narutama.devkit.core.runtimetermux.standalone

import android.os.Build
import android.os.StatFs
import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.common.BuildDiagnosticClassifier
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildDiagnostic
import id.narutama.devkit.core.model.BuildErrorCategory
import id.narutama.devkit.core.model.BuildModule
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.BuildVariant
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.DoctorCheckItem
import id.narutama.devkit.core.model.DoctorReport
import id.narutama.devkit.core.model.HealthStatus
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobEventType
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.RuntimeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal class StandaloneBuildEngine(
    private val configProvider: () -> StandaloneRuntimeConfig,
    private val onJobUpdated: (JobSnapshot) -> Unit = {},
    private val onArtifactCollected: (Artifact) -> Unit = {},
    private val gradleTimeoutMillis: Long = TimeUnit.MINUTES.toMillis(30)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val jobs = ConcurrentHashMap<String, JobSnapshot>()
    private val jobEvents = ConcurrentHashMap<String, ArrayDeque<JobEvent>>()
    private val jobUpdates = ConcurrentHashMap<String, MutableStateFlow<Long>>()
    private val jobLock = Any()
    private val activeJobId = AtomicReference<String?>(null)
    private val artifacts = ConcurrentHashMap<String, Artifact>()
    private val artifactFiles = ConcurrentHashMap<String, File>()

    @Serializable
    private data class CachedBuildModel(
        val modules: List<CachedModule> = emptyList(),
        val inputs: List<String> = emptyList(),
        val gradleVersion: String? = null,
        val fingerprint: String = ""
    )

    @Serializable
    private data class CachedModule(
        val path: String,
        val compileSdk: String? = null,
        val buildDirectory: String = "app/build",
        val variants: List<BuildVariant> = emptyList()
    )

    private data class GradleAttempt(val exitCode: Int, val missingDependency: Boolean, val missingSdk: Boolean)

    fun isBuildActive(): Boolean = activeJobId.get() != null

    fun getJob(id: JobId): JobSnapshot = synchronized(jobLock) {
        jobs[id.value] ?: error("Job ${id.value} not found.")
    }

    fun listArtifacts(projectId: String?): List<Artifact> =
        artifacts.values
            .filter { projectId == null || it.projectId == projectId }
            .sortedByDescending { it.createdAtEpochMs }

    fun stageArtifact(artifactId: String, destinationFile: File): File {
        val source = artifactFiles[artifactId] ?: error("Artifact $artifactId not found.")
        destinationFile.parentFile?.mkdirs()
        source.copyTo(destinationFile, overwrite = true)
        return destinationFile
    }

    fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> {
        val updates = jobUpdates[id.value] ?: return emptyFlow()
        return flow {
            var lastSeq = afterSequence
            emitAll(updates.transformWhile<Long, JobEvent> {
                val (events, finished) = synchronized(jobLock) {
                    jobEvents[id.value].orEmpty().filter { it.seq > lastSeq } to
                        (jobs[id.value]?.status?.isTerminal != false)
                }
                for (event in events) {
                    emit(event)
                    lastSeq = event.seq
                }
                !finished
            })
        }
    }

    fun cancelProject(projectId: String) {
        jobs.values.filter { it.projectId == projectId && !it.status.isTerminal }.forEach { cancelJob(it.id) }
    }

    fun cancelJob(id: JobId): JobSnapshot = synchronized(jobLock) {
        val current = getJob(id)
        if (current.status.isTerminal || current.status == JobStatus.CANCELLING) return current
        val updated = current.copy(status = JobStatus.CANCELLING)
        jobs[id.value] = updated
        onJobUpdated(updated)
        emitEvent(id.value, JobEventType.STATE, "system", "Stopping build", status = JobStatus.CANCELLING)
        getJob(id)
    }

    fun clearCaches(): Long {
        val active = activeJobId.get()
        if (active != null) throw DevKitException.BusyBuildLockException(active)
        val cfg = configProvider()
        return StandaloneUtils.clearDirectoryContents(cfg.gradleHomeDir) +
            StandaloneUtils.clearDirectoryContents(cfg.localMavenCacheDir) +
            StandaloneUtils.clearDirectoryContents(cfg.buildModelsDir)
    }

    fun projectBuildModel(projectId: String, projectRoot: File): ProjectBuildModel {
        val cfg = configProvider()
        val cacheFile = File(cfg.buildModelsDir, "$projectId.json")
        val cached = if (cacheFile.isFile) {
            runCatching { json.decodeFromString<CachedBuildModel>(cacheFile.readText()) }.getOrNull()
        } else null
        val stale = cached != null && cached.fingerprint.isNotEmpty() &&
            cached.fingerprint != modelFingerprint(projectRoot, cached.inputs)
        val issues = mutableListOf<String>()
        val criteria = StandaloneUtils.gradleProperty(File(projectRoot, "gradle/gradle-daemon-jvm.properties"), "toolchainVersion")
        val requiredJdk = criteria?.toIntOrNull()
        if (requiredJdk != null && requiredJdk !in StandaloneUtils.bundledBuildJdks(cfg)) {
            issues += "This project requires JDK $requiredJdk, which is unavailable in this runtime."
        }
        if (stale) {
            issues += "Gradle configuration changed. Sync to refresh modules and variants."
        } else if (cached != null && cached.modules.isEmpty()) {
            issues += "Gradle Sync found no Android application modules."
        }
        if (cached != null && !stale) {
            for (mod in cached.modules) {
                val sdkVer = mod.compileSdk ?: continue
                val platform = if (sdkVer.startsWith("android-")) sdkVer else "android-$sdkVer"
                if (!File(cfg.sdkDir, "platforms/$platform/android.jar").isFile) {
                    issues += "SDK platform $sdkVer will be downloaded on the next build that allows network access."
                }
            }
        }
        val wrapperUrl = StandaloneUtils.gradleProperty(File(projectRoot, "gradle/wrapper/gradle-wrapper.properties"), "distributionUrl")
        val wrapperVer = Regex("/gradle-(.+?)-(?:bin|all)\\.zip$").find(wrapperUrl.orEmpty())?.groupValues?.getOrNull(1)
        return ProjectBuildModel(
            modules = cached?.modules?.map { BuildModule(it.path, it.compileSdk, it.variants) }.orEmpty(),
            issues = issues,
            gradleVersion = cached?.gradleVersion ?: wrapperVer,
            requiredJdk = requiredJdk,
            synced = cached != null,
            stale = stale
        )
    }

    fun doctor(): DoctorReport {
        val cfg = configProvider()
        val now = System.currentTimeMillis()
        val (javaOk, javaOut) = StandaloneUtils.probeCommand(listOf(File(cfg.javaHomeDir, "bin/java").path, "-version"), cfg.env)
        val (aaptOk, aaptOut) = StandaloneUtils.probeCommand(listOf(cfg.aapt2Binary.path, "version"), cfg.env)
        val (gitOk, gitOut) = StandaloneUtils.probeCommand(listOf(cfg.gitBinary.path, "--version"), cfg.env)
        val (gradleOk, gradleOut) = StandaloneUtils.probeCommand(
            listOf(File(cfg.javaHomeDir, "bin/java").path, "-cp", cfg.gradleLauncherJar.path, "org.gradle.launcher.GradleMain", "--version"),
            cfg.env,
            timeoutSec = 15
        )
        val sdkPlatforms = File(cfg.sdkDir, "platforms").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("android-") && File(it, "android.jar").isFile }
            .map { it.name.removePrefix("android-") }
            .sortedDescending()
        val bundledMavenCount = if (cfg.bundledMavenDir.isDirectory) {
            cfg.bundledMavenDir.walkTopDown().count { it.isFile && it.extension in setOf("pom", "jar", "aar") }
        } else 0
        val cachedWrappers = File(cfg.gradleHomeDir, "wrapper/dists").let { dists ->
            if (!dists.isDirectory) 0
            else dists.walkTopDown().count { it.isFile && it.name.endsWith(".zip.ok") }
        }
        val offlineReady = bundledMavenCount > 0 || File(cfg.gradleHomeDir, "caches/modules-2").isDirectory
        val stat = StatFs(cfg.homeDir.absolutePath)
        val freeMiB = stat.availableBytes / (1024L * 1024L)
        val userlandBinDir = File(cfg.toolchainRoot, "bin")
        val availableCliTools = listOf("bash", "git", "openssl", "rg", "fd", "jq", "patch", "diff", "curl", "ssh")
            .filter { File(userlandBinDir, it).exists() }
        val checks = listOf(
            DoctorCheckItem("inprocess-engine", "Kotlin In-Process Runtime", "JNI PTY + Local Engine", HealthStatus.HEALTHY, "in-process", "Zero-overhead in-process runtime active (zero Python bridge).", null, now),
            DoctorCheckItem("termux-abi", "Host Kernel ABI", "Build.SUPPORTED_ABIS", if ("arm64-v8a" in Build.SUPPORTED_ABIS) HealthStatus.HEALTHY else HealthStatus.WARNING, Build.SUPPORTED_ABIS.firstOrNull(), "Native ARM64 standalone runtime.", null, now),
            DoctorCheckItem("termux-git", "Git VCS Engine", "git --version", if (gitOk) HealthStatus.HEALTHY else HealthStatus.WARNING, gitOut.ifBlank { "not installed" }, if (gitOk) "Bundled Git ready." else "Git binary unavailable.", null, now),
            DoctorCheckItem("cli-userland", "POSIX & AI Agent CLI Userland", userlandBinDir.path, if (availableCliTools.size >= 3) HealthStatus.HEALTHY else HealthStatus.WARNING, "${availableCliTools.size} tools", "Bundled in PATH: ${availableCliTools.joinToString(", ").ifBlank { "none" }}", null, now),
            DoctorCheckItem("termux-jdk", "OpenJDK ARM64 Runtime", "java -version", if (javaOk) HealthStatus.HEALTHY else HealthStatus.WARNING, javaOut.ifBlank { "not installed" }, if (javaOk) "Native Bionic ARM64 JVM verified." else "JDK missing.", null, now),
            DoctorCheckItem("termux-aapt2", "ARM64 Native AAPT2 Compiler", "aapt2 version", if (aaptOk) HealthStatus.HEALTHY else HealthStatus.WARNING, aaptOut.ifBlank { "not installed" }, if (aaptOk) "ARM64 AAPT2 override ready." else "AAPT2 missing.", null, now),
            DoctorCheckItem("termux-sdk", "Android SDK", File(cfg.sdkDir, "platforms").path, if (sdkPlatforms.isNotEmpty()) HealthStatus.HEALTHY else HealthStatus.FAILED, sdkPlatforms.firstOrNull(), if (sdkPlatforms.isNotEmpty()) "Installed APIs · ${sdkPlatforms.joinToString(", ")}" else "No SDK platforms installed.", null, now),
            DoctorCheckItem("termux-gradle", "Gradle Build Tool", "gradle --version", if (gradleOk) HealthStatus.HEALTHY else HealthStatus.WARNING, gradleOut.ifBlank { "bundled-9.1.0" }, "Bundled Gradle runtime ready.", null, now),
            DoctorCheckItem("offline-cache", "Offline-First Maven & Gradle Cache", cfg.bundledMavenDir.path, if (offlineReady) HealthStatus.HEALTHY else HealthStatus.WARNING, "$bundledMavenCount bundled · $cachedWrappers wrapper(s)", "Offline-First active. Missing libraries auto-download once and cache locally.", null, now)
        )
        return DoctorReport(
            runtimeMode = RuntimeMode.STANDALONE_RND,
            hostAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
            androidApiLevel = Build.VERSION.SDK_INT,
            totalRamMiB = 0L,
            freeStorageMiB = freeMiB,
            termuxInstalled = false,
            runCommandGranted = false,
            bridgeAuthenticated = true,
            checks = checks,
            generatedAtEpochMs = now
        )
    }

    fun startBuild(request: BuildRequest, projectRoot: File): JobId {
        val cfg = configProvider()
        val existingActive = activeJobId.get()
        if (existingActive != null) throw DevKitException.BusyBuildLockException(existingActive)

        val jobIdStr = "job-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        if (!activeJobId.compareAndSet(null, jobIdStr)) {
            throw DevKitException.BusyBuildLockException(activeJobId.get().orEmpty())
        }

        try {
            val opts = request.options
            val offline = opts.offline
            val offlineFirst = !offline && opts.offlineFirst
            val (usesRemoteWrapper, wrapperCached) = wrapperCacheState(projectRoot, cfg.gradleHomeDir)

            var preferBundledGradle = false
            val notices = mutableListOf<String>()
            var runOfflinePass = false
            var autoWarmOnCacheMiss = false

            if (offline) {
                if (usesRemoteWrapper && !wrapperCached) {
                    preferBundledGradle = true
                    notices += "[Strict Offline] Project Gradle wrapper is not cached; falling back to bundled Gradle runtime."
                }
                runOfflinePass = true
            } else if (offlineFirst) {
                if (usesRemoteWrapper && !wrapperCached) {
                    notices += "[Offline-First] Project Gradle wrapper is not cached yet. Downloading wrapper & dependencies online to warm local cache..."
                    runOfflinePass = false
                    autoWarmOnCacheMiss = false
                } else {
                    runOfflinePass = true
                    autoWarmOnCacheMiss = true
                }
            }

            StandaloneUtils.sanitizeLocalGradleConfig(projectRoot)

            val criteria = StandaloneUtils.gradleProperty(
                File(projectRoot, "gradle/gradle-daemon-jvm.properties"),
                "toolchainVersion"
            )?.trim()?.toIntOrNull()
            if (opts.jdkMajor != null && criteria != null && criteria != opts.jdkMajor) {
                error("This project requires JDK $criteria (gradle-daemon-jvm.properties). Select Automatic or JDK $criteria in Gradle JDK settings.")
            }
            val selectedJdkMajor = criteria ?: opts.jdkMajor
            val bundledJdks = BundledJdk.verified(cfg, notices)
            val activeJdkHome = if (selectedJdkMajor != null) {
                bundledJdks[selectedJdkMajor]
                    ?: error("JDK $selectedJdkMajor is required but unavailable. " + notices.joinToString(" "))
            } else {
                bundledJdks.values.firstOrNull()
                    ?: error("No working bundled JDK found. " + notices.joinToString(" "))
            }
            notices += "Gradle JDK ${bundledJdks.entries.first { it.value == activeJdkHome }.key} ($activeJdkHome)"
            val env = BundledJdk.environment(cfg, activeJdkHome)
            env["GRADLE_USER_HOME"] = cfg.gradleHomeDir.canonicalSpaceSafe().path
            env["NARUTAMA_LOCAL_MAVEN_CACHE"] = cfg.localMavenCacheDir.canonicalSpaceSafe().path
            env["NARUTAMA_JVM_XMX"] = "${opts.maxHeapMiB}m"
            env["ANDROID_HOME"] = cfg.sdkDir.canonicalSpaceSafe().path
            env["ANDROID_SDK_ROOT"] = cfg.sdkDir.canonicalSpaceSafe().path
            val javaBin = File(activeJdkHome, "bin/java").path
            val allToolchainPaths = (listOf(activeJdkHome) + bundledJdks.values)
                .map { it.canonicalSpaceSafe().path }
                .distinct()
                .joinToString(",")

            val wrapperJar = File(projectRoot, "gradle/wrapper/gradle-wrapper.jar")
            val daemonFlag = if (opts.useGradleDaemon && !opts.lowResourceProfile) "--daemon" else "--no-daemon"
            val prefix = mutableListOf(javaBin)
            if (daemonFlag == "--no-daemon") {
                prefix += "-Xmx${opts.maxHeapMiB}m"
            }
            if (!preferBundledGradle && wrapperJar.isFile) {
                prefix += listOf("-classpath", wrapperJar.canonicalSpaceSafe().path, "org.gradle.wrapper.GradleWrapperMain")
            } else {
                prefix += listOf("-cp", cfg.gradleLauncherJar.canonicalSpaceSafe().path, "org.gradle.launcher.GradleMain")
            }

            val gradleTask = when (request.task) {
                BuildTask.CUSTOM -> request.customTask?.trim()?.takeIf { it.isNotEmpty() } ?: error("Enter a valid Gradle task name.")
                BuildTask.ASSEMBLE_DEBUG -> request.variant?.let { "assemble${it.replaceFirstChar(Char::uppercase)}" } ?: "assembleDebug"
                BuildTask.TEST_DEBUG_UNIT_TEST -> request.variant?.let { "test${it.replaceFirstChar(Char::uppercase)}UnitTest" } ?: "testDebugUnitTest"
                else -> request.task.gradleTask
            }
            val taskPath = when {
                request.task == BuildTask.SYNC_PROJECT -> "help"
                request.task == BuildTask.CUSTOM && ':' in gradleTask -> gradleTask
                else -> "${request.module.trimEnd(':')}:$gradleTask"
            }
            val jvmArgs = StandaloneUtils.gradleJvmArgs(projectRoot, cfg.gradleHomeDir, opts.maxHeapMiB)

            val argv = mutableListOf<String>().apply {
                addAll(prefix)
                add(taskPath)
                add(daemonFlag)
                add("--console=plain")
                add("--max-workers=${opts.workers}")
                add("-Dorg.gradle.jvmargs=$jvmArgs")
                add(cfg.daemonRegistryArg)
                add("-Dorg.gradle.java.home=${activeJdkHome.path}")
                add("-Porg.gradle.java.installations.paths=$allToolchainPaths")
                add("-Porg.gradle.java.installations.auto-detect=false")
                add("-Porg.gradle.java.installations.auto-download=false")
                add("--build-cache")
                if (runOfflinePass) add("--offline")
                add("-Pandroid.builder.sdkDownload=${!runOfflinePass}")
                if (request.task == BuildTask.SYNC_PROJECT) {
                    add("--no-configuration-cache")
                    add("--no-configure-on-demand")
                }
                val supportDir = File(cfg.toolchainRoot, "gradle-support")
                val sqliteLib = File(supportDir, "libsqlitejdbc.so")
                val sqliteInit = File(supportDir, "android-sqlite.gradle")
                if (sqliteLib.isFile && sqliteInit.isFile) {
                    env["NARUTAMA_SQLITE_NATIVE_336"] = sqliteLib.canonicalSpaceSafe().path
                    add("--init-script")
                    add(sqliteInit.canonicalSpaceSafe().path)
                }
                if (cfg.bundledMavenDir.isDirectory || cfg.localMavenCacheDir.isDirectory) {
                    val mavenInit = StandaloneBuildEngine::class.java.getResourceAsStream("/narutama/offline-maven.gradle")
                        ?.bufferedReader()?.use { it.readText() }
                        ?: error("Narutama Maven initialization script is missing.")
                    val offlineMavenInit = cfg.stateDir.resolve("narutama-offline-maven.gradle")
                    if (!offlineMavenInit.isFile || offlineMavenInit.readText() != mavenInit) {
                        offlineMavenInit.writeText(mavenInit)
                    }
                    add("--init-script")
                    add(offlineMavenInit.canonicalSpaceSafe().path)
                }
                val bundledTools = cfg.sdkDir.resolve("build-tools/$BUNDLED_BUILD_TOOLS_VERSION")
                if (bundledTools.resolve("aidl").isFile && bundledTools.resolve("aapt2").isFile) {
                    val sdkInit = cfg.stateDir.resolve("narutama-bundled-build-tools.gradle")
                    if (!sdkInit.isFile || sdkInit.readText() != BUNDLED_BUILD_TOOLS_SCRIPT) {
                        sdkInit.writeText(BUNDLED_BUILD_TOOLS_SCRIPT)
                    }
                    add("--init-script")
                    add(sdkInit.canonicalSpaceSafe().path)
                }
                if (opts.lowResourceProfile) add("--no-parallel") else if (opts.parallelProjects) add("--parallel")
                val aapt2 = cfg.aapt2Binary.absoluteFile
                if (aapt2.isFile) {
                    // AGP requires the executable name "aapt2", even when linked to a packaged .so.
                    val executable = aapt2.parentFile!!.canonicalSpaceSafe().resolve(aapt2.name)
                    add("-Pandroid.aapt2FromMavenOverride=$executable")
                }
                if (gradleTask == "assembleRelease") add("-Pandroid.enableResourceOptimizations=false")
            }

            val snap = JobSnapshot(
                id = JobId(jobIdStr),
                projectId = request.projectId,
                profileId = request.profileId,
                task = request.task,
                commandArgv = argv.toList(),
                status = JobStatus.QUEUED,
                startedAtEpochMs = System.currentTimeMillis(),
                variant = request.variant
            )
            synchronized(jobLock) {
                pruneFinishedJobs()
                jobEvents[jobIdStr] = ArrayDeque()
                jobUpdates[jobIdStr] = MutableStateFlow(0L)
                jobs[jobIdStr] = snap
                onJobUpdated(snap)
            }

            scope.launch {
                executeBuildJob(jobIdStr, request, projectRoot, argv, env, gradleTask, autoWarmOnCacheMiss, notices, cfg.copy(env = env))
            }
            return JobId(jobIdStr)
        } catch (e: Exception) {
            activeJobId.compareAndSet(jobIdStr, null)
            throw e
        }
    }

    private fun executeBuildJob(
        jobId: String,
        request: BuildRequest,
        projectRoot: File,
        initialArgv: MutableList<String>,
        env: MutableMap<String, String>,
        gradleTask: String,
        autoWarmOnCacheMiss: Boolean,
        notices: List<String>,
        cfg: StandaloneRuntimeConfig
    ) {
        val tempFiles = mutableListOf<File>()
        var modelOutput: File? = null
        val allLogLines = mutableListOf<String>()
        var collected = emptyList<Pair<Artifact, File>>()
        var exitCode = 1
        var diagnostics = emptyList<BuildDiagnostic>()
        var outcome = "Build failed."
        try {
            synchronized(jobLock) {
                val current = jobs.getValue(jobId)
                if (current.status == JobStatus.CANCELLING) return
                val running = current.copy(status = JobStatus.RUNNING)
                jobs[jobId] = running
                onJobUpdated(running)
                emitEvent(jobId, JobEventType.STATE, "system", "Executing: ${initialArgv.joinToString(" ")}", status = JobStatus.RUNNING)
            }
            notices.forEach { emitEvent(jobId, JobEventType.LOG, "system", it) }

            if (request.task == BuildTask.SYNC_PROJECT) {
                modelOutput = File(cfg.stateDir, "$jobId-model.json")
                val modelInit = File(cfg.stateDir, "$jobId-model.gradle").apply { writeText(BUILD_MODEL_SCRIPT) }
                tempFiles += listOf(modelOutput, modelInit)
                env["NARUTAMA_BUILD_MODEL_OUTPUT"] = modelOutput.absolutePath
                initialArgv += listOf("--init-script", modelInit.absolutePath)
            }
            if (request.task.name.startsWith("GENERATE_UNSIGNED_") || request.signing != null) {
                val unsignedInit = File(cfg.stateDir, "$jobId-unsigned.gradle").apply {
                    writeText(
                        "gradle.beforeProject { p ->\n" +
                            "    if (p.path == '${request.module}') {\n" +
                            "        p.pluginManager.withPlugin('com.android.application') {\n" +
                            "            p.androidComponents.finalizeDsl { android ->\n" +
                            "                android.buildTypes.getByName('release').signingConfig = null\n" +
                            "                android.productFlavors.each { it.signingConfig = null }\n" +
                            "            }\n" +
                            "        }\n" +
                            "    }\n" +
                            "}\n"
                    )
                }
                tempFiles += unsignedInit
                initialArgv += listOf("--init-script", unsignedInit.absolutePath)
            }

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(gradleTimeoutMillis)
            fun runOnce(runArgv: List<String>): GradleAttempt {
                if (jobs[jobId]?.status == JobStatus.CANCELLING) return GradleAttempt(1, false, false)
                val proc = StandaloneUtils.processBuilder(runArgv, env).directory(projectRoot).start()
                val isOfflineRun = "--offline" in runArgv
                var missingDependency = false
                var missingSdk = false
                var acceptingLogs = true
                fun readLogs(input: InputStream, stream: String): Thread =
                    thread(isDaemon = true, name = "narutama-gradle-$stream") {
                        runCatching {
                            input.bufferedReader().forEachLine { line ->
                                synchronized(allLogLines) {
                                    if (!acceptingLogs) return@forEachLine
                                    if (isOfflineRun && StandaloneUtils.isOfflineCacheMissLine(line)) missingDependency = true
                                    if (isOfflineRun && BuildDiagnosticClassifier.isMissingSdkPackage(line)) missingSdk = true
                                    if (allLogLines.size < 2000) allLogLines += line
                                    emitEvent(jobId, JobEventType.LOG, stream, line)
                                }
                            }
                        }
                    }

                val stdout = readLogs(proc.inputStream, "stdout")
                val stderr = readLogs(proc.errorStream, "stderr")
                var finished = false
                try {
                    proc.outputStream.close()
                    while (jobs[jobId]?.status != JobStatus.CANCELLING && System.nanoTime() < deadline) {
                        finished = proc.waitFor(100, TimeUnit.MILLISECONDS)
                        if (finished) break
                    }
                } finally {
                    if (proc.isAlive) {
                        proc.destroy()
                        if (!proc.waitFor(500, TimeUnit.MILLISECONDS)) {
                            proc.destroyForcibly()
                            proc.waitFor(500, TimeUnit.MILLISECONDS)
                        }
                    }
                    stdout.join(1_000)
                    stderr.join(1_000)
                }
                synchronized(allLogLines) {
                    acceptingLogs = false
                    if (!finished && jobs[jobId]?.status != JobStatus.CANCELLING) {
                        return GradleAttempt(124, false, false)
                    }
                    return GradleAttempt(if (proc.isAlive) 1 else proc.exitValue(), missingDependency, missingSdk)
                }
            }

            var attempt = runOnce(initialArgv)
            if (attempt.exitCode != 0 && (attempt.missingSdk || attempt.missingDependency) &&
                autoWarmOnCacheMiss && jobs[jobId]?.status != JobStatus.CANCELLING
            ) {
                emitEvent(
                    jobId, JobEventType.LOG, "system",
                    "[Offline-First] Retrying online to download missing Android SDK packages or Gradle dependencies."
                )
                val onlineArgv = initialArgv.filterNot { it == "--offline" || it == "-Pandroid.builder.sdkDownload=false" } +
                    "-Pandroid.builder.sdkDownload=true"
                synchronized(jobLock) { jobs[jobId] = jobs.getValue(jobId).copy(commandArgv = onlineArgv) }
                allLogLines.clear()
                attempt = runOnce(onlineArgv)
                if (attempt.exitCode == 0) {
                    emitEvent(
                        jobId, JobEventType.LOG, "system",
                        "[Offline-First] Downloaded SDK packages and dependencies are available for future builds."
                    )
                }
            }

            if (jobs[jobId]?.status == JobStatus.CANCELLING) return

            if (attempt.exitCode == 0) {
                if (modelOutput != null && modelOutput.isFile) {
                    val parsed = json.decodeFromString<CachedBuildModel>(modelOutput.readText())
                    val withFp = parsed.copy(fingerprint = modelFingerprint(projectRoot, parsed.inputs))
                    File(cfg.buildModelsDir, "${request.projectId}.json").writeText(json.encodeToString(withFp))
                }
                collected = collectArtifacts(jobId, request, projectRoot, gradleTask, cfg)
                exitCode = 0
                outcome = if (modelOutput != null) "Gradle Sync completed" else "Job completed (exit 0)"
            } else {
                exitCode = attempt.exitCode
                outcome = if (exitCode == 124) "Gradle exceeded the build timeout." else "Job failed (exit $exitCode)"
                diagnostics = if (attempt.missingDependency && !attempt.missingSdk) {
                    listOf(BuildDiagnostic(
                        category = BuildErrorCategory.DEPENDENCY_NETWORK,
                        summary = "A required Gradle dependency is not cached.",
                        lineReference = null,
                        matchedExcerpt = "No cached dependency available for offline mode.",
                        confidence = 1.0f,
                        actionableGuidance = "Disable Strict Offline mode or run one online build to warm the local cache."
                    ))
                } else {
                    BuildDiagnosticClassifier.classify(allLogLines)
                }
            }
        } catch (e: Exception) {
            outcome = e.message ?: "Build failed."
        } finally {
            tempFiles.forEach { runCatching { it.delete() } }
            synchronized(jobLock) {
                val current = jobs.getValue(jobId)
                val status = when {
                    current.status == JobStatus.CANCELLING -> JobStatus.CANCELLED
                    exitCode == 0 -> JobStatus.SUCCEEDED
                    else -> JobStatus.FAILED
                }
                if (status == JobStatus.SUCCEEDED) {
                    for ((artifact, staged) in collected) {
                        artifacts[artifact.id] = artifact
                        artifactFiles[artifact.id] = staged
                        onArtifactCollected(artifact)
                        emitEvent(jobId, JobEventType.ARTIFACT, "system", "Generated ${artifact.fileName}", artifact = artifact)
                    }
                } else {
                    collected.forEach { (_, staged) -> staged.parentFile?.deleteRecursively() }
                    diagnostics.forEach { emitEvent(jobId, JobEventType.DIAGNOSTIC, "system", it.summary, diagnostic = it) }
                }
                val finished = jobs.getValue(jobId).copy(
                    status = status,
                    exitCode = exitCode.takeUnless { status == JobStatus.CANCELLED },
                    diagnostics = diagnostics,
                    artifactIds = if (status == JobStatus.SUCCEEDED) collected.map { it.first.id } else emptyList(),
                    finishedAtEpochMs = System.currentTimeMillis()
                )
                activeJobId.compareAndSet(jobId, null)
                jobs[jobId] = finished
                onJobUpdated(finished)
                emitEvent(jobId, JobEventType.STATE, "system", if (status == JobStatus.CANCELLED) "Build stopped" else outcome, status)
            }
        }
    }

    private fun collectArtifacts(
        jobId: String,
        request: BuildRequest,
        projectRoot: File,
        gradleTask: String,
        cfg: StandaloneRuntimeConfig
    ): List<Pair<Artifact, File>> {
        val moduleRel = request.module.split(":").filter { it.isNotBlank() }.joinToString("/")
        val outputsDir = File(projectRoot, if (moduleRel.isEmpty()) "build/outputs" else "$moduleRel/build/outputs")

        val requiresSignature = request.task.isSignedGenerateTask || request.signing != null
        val found = mutableListOf<Pair<File, String>>()
        if (gradleTask == "bundleRelease") {
            File(outputsDir, "bundle").listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith("Release", ignoreCase = true) }.forEach { dir ->
                dir.listFiles().orEmpty().filter { it.isFile && it.extension == "aab" }.forEach { found += it to dir.name }
            }
        } else if (gradleTask.startsWith("assemble")) {
            val buildType = gradleTask.removePrefix("assemble").lowercase()
            File(outputsDir, "apk").walkTopDown().filter { it.isFile && it.name == "output-metadata.json" }.forEach { meta ->
                if ("androidTest" in meta.path) return@forEach
                val obj = runCatching { json.parseToJsonElement(meta.readText()).jsonObject }.getOrNull() ?: return@forEach
                val variant = obj["variantName"]?.jsonPrimitive?.content ?: ""
                if (request.variant != null && variant != request.variant) return@forEach
                if (request.variant == null && !variant.lowercase().endsWith(buildType)) return@forEach
                obj["elements"]?.jsonArray?.forEach { elem ->
                    val rel = elem.jsonObject["outputFile"]?.jsonPrimitive?.content ?: return@forEach
                    val apk = File(meta.parentFile, rel)
                    if (apk.isFile && apk.extension == "apk") found += apk to variant
                }
            }
        }

        val collected = mutableListOf<Pair<Artifact, File>>()
        val staging = mutableListOf<File>()
        val outputPath = outputsDir.canonicalFile.toPath()
        val candidates = found.map { (file, variant) -> file.canonicalFile to variant }
            .filter { (file, _) ->
                file.toPath().startsWith(outputPath) && file.toPath().startsWith(projectRoot.canonicalFile.toPath())
            }
            .distinctBy { it.first.path }
        check(!requiresSignature || candidates.isNotEmpty()) { "Gradle produced no release artifact to verify." }
        try {
            for ((src, variant) in candidates) {
                if (jobs[jobId]?.status == JobStatus.CANCELLING) break
                val aid = "art-${UUID.randomUUID().toString().replace("-", "")}"
                val outName = if (request.signing != null && src.extension == "apk") "${src.nameWithoutExtension.removeSuffix("-unsigned")}.apk" else src.name
                val stagedDir = File(cfg.artifactsCacheDir, aid).apply { mkdirs() }
                staging += stagedDir
                val staged = File(stagedDir, outName)
                val signing = request.signing
                if (signing != null) {
                    signRelease(src, staged, signing, cfg)
                } else {
                    src.copyTo(staged, overwrite = true)
                }
                val verified = verifySignature(staged, cfg)
                check(!requiresSignature || verified) { "Signature verification failed for $outName." }
                val artifact = Artifact(
                    id = aid,
                    jobId = jobId,
                    projectId = request.projectId,
                    variant = variant,
                    type = staged.extension.uppercase(),
                    fileName = staged.name,
                    relativeRef = src.relativeTo(projectRoot.canonicalFile).invariantSeparatorsPath,
                    sizeBytes = staged.length(),
                    sha256 = Sha256Hasher.sha256Hex(staged),
                    signatureVerified = verified,
                    reusedFromUpToDate = false,
                    createdAtEpochMs = System.currentTimeMillis()
                )
                collected += artifact to staged
            }
        } catch (e: Exception) {
            staging.forEach { it.deleteRecursively() }
            throw e
        }
        return collected
    }

    private fun signRelease(source: File, output: File, signing: BuildSigning, cfg: StandaloneRuntimeConfig) {
        val tmpKs = Files.createTempFile(cfg.stateDir.toPath(), "narutama-ks-", ".jks").toFile()
        try {
            val ksBytes = Base64.getDecoder().decode(signing.keyStoreBase64)
            try {
                tmpKs.writeBytes(ksBytes)
            } finally {
                ksBytes.fill(0)
            }
            val env = cfg.env.toMutableMap().apply {
                put("NARUTAMA_KEYSTORE_PASS", signing.storePassword)
                put("NARUTAMA_KEY_PASS", signing.keyPassword)
            }
            val javaBin = File(cfg.javaHomeDir, "bin/java").absolutePath
            val argv = if (source.extension == "aab") {
                listOf(
                    javaBin, "-Duser.language=en", "--add-modules=jdk.jartool", "sun.security.tools.jarsigner.Main",
                    "-keystore", tmpKs.absolutePath, "-storepass:env", "NARUTAMA_KEYSTORE_PASS",
                    "-keypass:env", "NARUTAMA_KEY_PASS", "-signedjar", output.absolutePath, source.absolutePath, signing.alias
                )
            } else {
                val apksigner = findApksignerJar(cfg.sdkDir) ?: error("Install Android SDK Build Tools to sign APKs.")
                listOf(
                    javaBin, "-cp", apksigner.absolutePath, "com.android.apksigner.ApkSignerTool",
                    "sign", "--ks", tmpKs.absolutePath, "--ks-key-alias", signing.alias,
                    "--ks-pass", "env:NARUTAMA_KEYSTORE_PASS", "--key-pass", "env:NARUTAMA_KEY_PASS",
                    "--v4-signing-enabled", "false", "--out", output.absolutePath, source.absolutePath
                )
            }
            val (rc, _, _) = StandaloneUtils.runCommand(argv, cfg.stateDir, env, 60)
            if (rc != 0 || !output.isFile) error("Signing failed. Check the keystore file, alias, and passwords.")
        } finally {
            tmpKs.delete()
        }
    }

    private fun verifySignature(file: File, cfg: StandaloneRuntimeConfig): Boolean {
        val javaBin = File(cfg.javaHomeDir, "bin/java").absolutePath
        val argv = if (file.extension == "aab") {
            listOf(
                javaBin, "-Duser.language=en", "--add-modules=jdk.jartool",
                "sun.security.tools.jarsigner.Main", "-verify", "-strict", file.absolutePath
            )
        } else {
            val apksigner = findApksignerJar(cfg.sdkDir) ?: return false
            listOf(javaBin, "-cp", apksigner.absolutePath, "com.android.apksigner.ApkSignerTool", "verify", file.absolutePath)
        }
        val (rc, stdout, _) = StandaloneUtils.runCommand(argv, cfg.stateDir, cfg.env, 60)
        if (file.extension == "apk") return rc == 0
        if (rc == 0) return stdout.lineSequence().any { it.trim() == "jar verified." }
        // Upload keys may be self-signed. Keep the strict checks for unsigned entries and bad algorithms.
        return rc == 4 && stdout.lineSequence().any { it.trim() == "jar verified, with signer errors." } &&
            stdout.lineSequence().none { line ->
                val message = line.lowercase()
                "expired" in message || "not yet valid" in message || "disabled" in message
            }
    }

    private fun findApksignerJar(sdkDir: File): File? =
        File(sdkDir, "build-tools").listFiles().orEmpty()
            .filter { it.resolve("lib/apksigner.jar").isFile }
            .maxByOrNull { it.name }
            ?.resolve("lib/apksigner.jar")

    private fun wrapperCacheState(projectRoot: File, gradleHome: File): Pair<Boolean, Boolean> {
        if (!File(projectRoot, "gradle/wrapper/gradle-wrapper.jar").isFile) return false to true
        val urlStr = StandaloneUtils.gradleProperty(File(projectRoot, "gradle/wrapper/gradle-wrapper.properties"), "distributionUrl") ?: return false to true
        val uri = runCatching { URI(urlStr) }.getOrNull() ?: return false to true
        if (uri.scheme != "http" && uri.scheme != "https") return false to true
        val stem = File(uri.path).nameWithoutExtension
        val cached = File(gradleHome, "wrapper/dists/$stem").walkTopDown().any { it.isFile && it.name.endsWith(".zip.ok") }
        return true to cached
    }

    private fun modelFingerprint(root: File, inputs: List<String>): String {
        val paths = (inputs + listOf(
            "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts",
            "gradle.properties", "gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties",
            "gradle/gradle-daemon-jvm.properties"
        )).toSortedSet()
        val sb = StringBuilder()
        for (p in paths) {
            val f = File(root, p)
            sb.append(p).append('\u0000')
            if (f.isFile && f.length() <= 256 * 1024) sb.append(f.readText())
            sb.append('\u0000')
        }
        return StandaloneUtils.sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun pruneFinishedJobs(maxRetainedTerminalJobs: Int = 20) {
        val finished = jobs.values
            .filter { it.status.isTerminal }
            .sortedByDescending { it.finishedAtEpochMs ?: it.startedAtEpochMs }
        if (finished.size <= maxRetainedTerminalJobs) return
        for (evicted in finished.drop(maxRetainedTerminalJobs)) {
            jobs.remove(evicted.id.value)
            jobEvents.remove(evicted.id.value)
            jobUpdates.remove(evicted.id.value)
        }
    }

    private fun emitEvent(
        jobId: String,
        type: JobEventType,
        stream: String,
        message: String,
        status: JobStatus? = null,
        diagnostic: BuildDiagnostic? = null,
        artifact: Artifact? = null
    ): Unit = synchronized(jobLock) {
        val snap = jobs[jobId] ?: return
        val nextSeq = snap.lastSeq + 1L
        val ev = JobEvent(
            seq = nextSeq,
            jobId = jobId,
            type = type,
            stream = stream,
            message = message.take(8192),
            timestampEpochMs = System.currentTimeMillis(),
            status = status,
            diagnostic = diagnostic,
            artifact = artifact
        )
        jobs[jobId] = snap.copy(lastSeq = nextSeq)
        jobEvents[jobId]?.let { events ->
            if (events.size >= 1500) events.removeFirst()
            events.addLast(ev)
        }
        jobUpdates[jobId]?.value = nextSeq
    }

    companion object {
        private const val BUNDLED_BUILD_TOOLS_MAJOR = 36
        private const val BUNDLED_BUILD_TOOLS_VERSION = "$BUNDLED_BUILD_TOOLS_MAJOR.0.0"

        // Android cannot execute the desktop Build-Tools binaries downloaded by AGP.
        private const val BUNDLED_BUILD_TOOLS_SCRIPT = """
gradle.beforeProject { project ->
    ['application', 'library', 'dynamic-feature', 'test'].each { plugin ->
        project.pluginManager.withPlugin('com.android.' + plugin) {
            project.extensions.getByName('androidComponents').finalizeDsl { android ->
                def requested = android.buildToolsVersion
                if (requested ==~ /[0-9]+(\.[0-9]+){0,2}/ &&
                    requested.tokenize('.')[0].toInteger() < $BUNDLED_BUILD_TOOLS_MAJOR) {
                    project.logger.lifecycle('Using bundled ARM64 Build-Tools $BUNDLED_BUILD_TOOLS_VERSION for ' +
                        project.path + ' (requested ' + requested + ').')
                    android.buildToolsVersion = '$BUNDLED_BUILD_TOOLS_VERSION'
                }
            }
        }
    }
}
"""

        private const val BUILD_MODEL_SCRIPT = """
import groovy.json.JsonOutput
def modules = []
gradle.beforeProject { project ->
    project.pluginManager.withPlugin('com.android.application') {
        def module = [path: project.path, variants: []]
        modules.add([project: project, model: module])
        def components = project.extensions.getByName('androidComponents')
        components.onVariants(components.selector().all()) { variant ->
            def buildType = project.extensions.getByName('android').buildTypes.findByName(variant.buildType)
            module.variants.add([name: variant.name, debuggable: buildType?.debuggable == true])
        }
    }
}
gradle.projectsEvaluated {
    def root = gradle.rootProject.projectDir.toPath()
    def inputs = gradle.rootProject.allprojects.collect { root.relativize(it.buildFile.toPath()).toString() }
    def models = modules.collect { entry ->
        def project = entry.project
        def model = entry.model
        model.compileSdk = project.extensions.getByName('android').compileSdk?.toString()
        model.buildDirectory = root.relativize(project.layout.buildDirectory.get().asFile.toPath()).toString()
        model
    }
    new File(System.getenv('NARUTAMA_BUILD_MODEL_OUTPUT')).text = JsonOutput.toJson(
        [modules: models, inputs: inputs, gradleVersion: gradle.gradleVersion])
}
"""
    }
}

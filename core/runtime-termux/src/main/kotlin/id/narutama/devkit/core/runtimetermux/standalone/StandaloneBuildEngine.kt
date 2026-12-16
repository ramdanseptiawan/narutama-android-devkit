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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class StandaloneBuildEngine(
    private val configProvider: () -> StandaloneRuntimeConfig,
    private val onJobUpdated: (JobSnapshot) -> Unit = {},
    private val onArtifactCollected: (Artifact) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val jobs = ConcurrentHashMap<String, JobSnapshot>()
    private val jobEvents = ConcurrentHashMap<String, ArrayDeque<JobEvent>>()
    private val jobStreams = ConcurrentHashMap<String, MutableSharedFlow<JobEvent>>()
    private val activeJobId = AtomicReference<String?>(null)
    private val activeProcess = AtomicReference<Process?>(null)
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

    fun getJob(id: JobId): JobSnapshot =
        jobs[id.value] ?: error("Job ${id.value} not found.")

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

    fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent> = flow {
        val history = jobEvents[id.value]?.let { dq -> synchronized(dq) { dq.filter { it.seq > afterSequence } } }.orEmpty()
        var lastSeq = afterSequence
        for (ev in history) {
            emit(ev)
            lastSeq = maxOf(lastSeq, ev.seq)
        }
        val stream = jobStreams[id.value] ?: return@flow
        if (jobs[id.value]?.status?.isTerminal == true) return@flow
        stream.collect { ev ->
            if (ev.seq > lastSeq) {
                emit(ev)
                lastSeq = ev.seq
            }
            if (ev.type == JobEventType.STATE && ev.status?.isTerminal == true) {
                throw kotlinx.coroutines.CancellationException("Job finished")
            }
        }
    }

    fun cancelJob(id: JobId): JobSnapshot {
        val current = jobs[id.value] ?: error("Job ${id.value} not found.")
        if (!current.status.isTerminal && current.status != JobStatus.CANCELLING) {
            val updated = current.copy(status = JobStatus.CANCELLING)
            jobs[id.value] = updated
            onJobUpdated(updated)
            emitEvent(id.value, JobEventType.STATE, "system", "Stopping Gradle", status = JobStatus.CANCELLING)
            activeProcess.get()?.let { proc ->
                runCatching { proc.destroy() }
                scope.launch {
                    kotlinx.coroutines.delay(500)
                    if (proc.isAlive) runCatching { proc.destroyForcibly() }
                }
            }
            return updated
        }
        return current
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
                val offlineMavenInit = File(supportDir, "offline-maven.gradle")
                if (offlineMavenInit.isFile) {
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
                if (opts.parallelProjects) add("--parallel")
                val aapt2 = cfg.aapt2Binary.absoluteFile
                if (aapt2.isFile) {
                    // AGP requires the executable name "aapt2", even when linked to a packaged .so.
                    val executable = aapt2.parentFile!!.canonicalSpaceSafe().resolve(aapt2.name)
                    add("-Pandroid.aapt2FromMavenOverride=$executable")
                }
                if (gradleTask == "assembleRelease") add("-Pandroid.enableResourceOptimizations=false")
            }

            pruneFinishedJobs()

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
            jobs[jobIdStr] = snap
            onJobUpdated(snap)
            jobEvents[jobIdStr] = ArrayDeque()
            jobStreams[jobIdStr] = MutableSharedFlow(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)

            scope.launch {
                executeBuildJob(jobIdStr, request, projectRoot, argv, env, gradleTask, autoWarmOnCacheMiss, notices, cfg.copy(env = env))
            }
            return JobId(jobIdStr)
        } catch (e: Exception) {
            activeJobId.compareAndSet(jobIdStr, null)
            throw e
        }
    }

    private suspend fun executeBuildJob(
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
        try {
            if (jobs[jobId]?.status == JobStatus.CANCELLING) return
            val runningSnap = jobs[jobId]!!.copy(status = JobStatus.RUNNING)
            jobs[jobId] = runningSnap
            onJobUpdated(runningSnap)
            emitEvent(jobId, JobEventType.STATE, "system", "Executing: ${initialArgv.joinToString(" ")}", status = JobStatus.RUNNING)
            notices.forEach { emitEvent(jobId, JobEventType.LOG, "system", it) }

            val hasOfflineMaven = initialArgv.any { it.contains("offline-maven.gradle") }
            if (!hasOfflineMaven && (cfg.bundledMavenDir.isDirectory || cfg.localMavenCacheDir.isDirectory)) {
                val initFile = File(cfg.stateDir, "$jobId-offline-maven.gradle").apply { writeText(OFFLINE_MAVEN_INIT_SCRIPT) }
                tempFiles += initFile
                initialArgv += listOf("--init-script", initFile.absolutePath)
            }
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

            suspend fun runOnce(runArgv: List<String>): GradleAttempt = withContext(Dispatchers.IO) {
                val pb = ProcessBuilder(runArgv).directory(projectRoot)
                pb.environment().putAll(env)
                val proc = pb.start()
                activeProcess.set(proc)
                val isOfflineRun = "--offline" in runArgv
                val missingDependency = AtomicBoolean(false)
                val missingSdk = AtomicBoolean(false)
                fun readLogs(input: InputStream, stream: String) {
                    input.bufferedReader().forEachLine { line ->
                        if (isOfflineRun && StandaloneUtils.isOfflineCacheMissLine(line)) missingDependency.set(true)
                        if (isOfflineRun && BuildDiagnosticClassifier.isMissingSdkPackage(line)) missingSdk.set(true)
                        synchronized(allLogLines) { if (allLogLines.size < 2000) allLogLines += line }
                        emitEvent(jobId, JobEventType.LOG, stream, line)
                    }
                }
                awaitAll(async { readLogs(proc.inputStream, "stdout") }, async { readLogs(proc.errorStream, "stderr") })
                val rc = proc.waitFor()
                activeProcess.compareAndSet(proc, null)
                GradleAttempt(rc, missingDependency.get(), missingSdk.get())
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
                jobs[jobId] = jobs[jobId]!!.copy(commandArgv = onlineArgv)
                allLogLines.clear()
                attempt = runOnce(onlineArgv)
                if (attempt.exitCode == 0) {
                    emitEvent(
                        jobId, JobEventType.LOG, "system",
                        "[Offline-First] Downloaded SDK packages and dependencies are available for future builds."
                    )
                }
            }

            if (jobs[jobId]?.status == JobStatus.CANCELLING) {
                val cancelledSnap = jobs[jobId]!!.copy(status = JobStatus.CANCELLED, finishedAtEpochMs = System.currentTimeMillis())
                jobs[jobId] = cancelledSnap
                onJobUpdated(cancelledSnap)
                emitEvent(jobId, JobEventType.STATE, "system", "Gradle stopped", status = JobStatus.CANCELLED)
                return
            }

            val rc = attempt.exitCode
            if (rc == 0) {
                if (modelOutput != null && modelOutput.isFile) {
                    val parsed = json.decodeFromString<CachedBuildModel>(modelOutput.readText())
                    val withFp = parsed.copy(fingerprint = modelFingerprint(projectRoot, parsed.inputs))
                    File(cfg.buildModelsDir, "${request.projectId}.json").writeText(json.encodeToString(withFp))
                }
                val collected = collectArtifacts(jobId, request, projectRoot, gradleTask, cfg)
                val ids = collected.map { it.id }
                val succeededSnap = jobs[jobId]!!.copy(
                    status = JobStatus.SUCCEEDED,
                    exitCode = 0,
                    artifactIds = ids,
                    finishedAtEpochMs = System.currentTimeMillis()
                )
                jobs[jobId] = succeededSnap
                onJobUpdated(succeededSnap)
                collected.forEach(onArtifactCollected)
                emitEvent(
                    jobId, JobEventType.STATE, "system",
                    if (modelOutput != null) "Gradle Sync completed" else "Job completed (exit 0)",
                    status = JobStatus.SUCCEEDED
                )
            } else {
                val diags = mutableListOf<BuildDiagnostic>()
                if (attempt.missingDependency && !attempt.missingSdk) {
                    diags += BuildDiagnostic(
                        category = BuildErrorCategory.DEPENDENCY_NETWORK,
                        summary = "A required Gradle dependency is not cached.",
                        lineReference = null,
                        matchedExcerpt = "No cached dependency available for offline mode.",
                        confidence = 1.0f,
                        actionableGuidance = "Disable Strict Offline mode or run one online build to warm the local cache."
                    )
                } else {
                    diags += BuildDiagnosticClassifier.classify(allLogLines)
                }
                diags.forEach { d -> emitEvent(jobId, JobEventType.DIAGNOSTIC, "system", d.summary, diagnostic = d) }
                val failedSnap = jobs[jobId]!!.copy(
                    status = JobStatus.FAILED,
                    exitCode = rc,
                    diagnostics = diags,
                    finishedAtEpochMs = System.currentTimeMillis()
                )
                jobs[jobId] = failedSnap
                onJobUpdated(failedSnap)
                emitEvent(jobId, JobEventType.STATE, "system", "Job failed (exit $rc)", status = JobStatus.FAILED)
            }
        } catch (e: Exception) {
            if (jobs[jobId]?.status != JobStatus.CANCELLING) {
                val errSnap = jobs[jobId]!!.copy(status = JobStatus.FAILED, exitCode = 1, finishedAtEpochMs = System.currentTimeMillis())
                jobs[jobId] = errSnap
                onJobUpdated(errSnap)
                emitEvent(jobId, JobEventType.STATE, "stderr", e.message ?: "Build failed.", status = JobStatus.FAILED)
            }
        } finally {
            activeProcess.getAndSet(null)?.let { if (it.isAlive) runCatching { it.destroyForcibly() } }
            activeJobId.compareAndSet(jobId, null)
            tempFiles.forEach { runCatching { it.delete() } }
        }
    }

    private fun collectArtifacts(
        jobId: String,
        request: BuildRequest,
        projectRoot: File,
        gradleTask: String,
        cfg: StandaloneRuntimeConfig
    ): List<Artifact> {
        val moduleRel = request.module.split(":").filter { it.isNotBlank() }.joinToString("/")
        val outputsDir = File(projectRoot, if (moduleRel.isEmpty()) "build/outputs" else "$moduleRel/build/outputs")
        if (!outputsDir.isDirectory) return emptyList()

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

        val collected = mutableListOf<Artifact>()
        for ((src, variant) in found.distinctBy { it.first.canonicalPath }) {
            val aid = "art-${UUID.randomUUID().toString().replace("-", "")}"
            val outName = if (request.signing != null && src.extension == "apk") "${src.nameWithoutExtension.removeSuffix("-unsigned")}.apk" else src.name
            val stagedDir = File(cfg.artifactsCacheDir, aid).apply { mkdirs() }
            val staged = File(stagedDir, outName)
            if (request.signing != null) {
                signRelease(src, staged, request.signing!!, cfg)
            } else {
                src.copyTo(staged, overwrite = true)
            }
            val verified = verifySignature(staged, cfg)
            val artifact = Artifact(
                id = aid,
                jobId = jobId,
                projectId = request.projectId,
                variant = variant,
                type = staged.extension.uppercase(),
                fileName = staged.name,
                relativeRef = src.relativeTo(projectRoot).invariantSeparatorsPath,
                sizeBytes = staged.length(),
                sha256 = Sha256Hasher.sha256Hex(staged),
                signatureVerified = verified,
                reusedFromUpToDate = false,
                createdAtEpochMs = System.currentTimeMillis()
            )
            artifacts[aid] = artifact
            artifactFiles[aid] = staged
            emitEvent(jobId, JobEventType.ARTIFACT, "system", "Generated ${artifact.fileName}", artifact = artifact)
            collected += artifact
        }
        return collected
    }

    private fun signRelease(source: File, output: File, signing: BuildSigning, cfg: StandaloneRuntimeConfig) {
        val ksBytes = Base64.getDecoder().decode(signing.keyStoreBase64)
        val tmpKs = File.createTempFile("narutama-ks-", ".jks", cfg.stateDir)
        try {
            tmpKs.writeBytes(ksBytes)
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
            listOf(javaBin, "-Duser.language=en", "--add-modules=jdk.jartool", "sun.security.tools.jarsigner.Main", "-verify", file.absolutePath)
        } else {
            val apksigner = findApksignerJar(cfg.sdkDir) ?: return false
            listOf(javaBin, "-cp", apksigner.absolutePath, "com.android.apksigner.ApkSignerTool", "verify", file.absolutePath)
        }
        val (rc, stdout, _) = StandaloneUtils.runCommand(argv, cfg.stateDir, cfg.env, 60)
        return rc == 0 && (file.extension == "apk" || "jar verified." in stdout)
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
            jobStreams.remove(evicted.id.value)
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
    ) {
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
        jobEvents[jobId]?.let { dq ->
            synchronized(dq) {
                if (dq.size >= 1500) dq.removeFirst()
                dq.addLast(ev)
            }
        }
        jobStreams[jobId]?.tryEmit(ev)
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

        private const val OFFLINE_MAVEN_INIT_SCRIPT = """
def localDirs = [
    System.getenv('NARUTAMA_LOCAL_MAVEN_CACHE'),
    System.getenv('NARUTAMA_MAVEN_REPO'),
].findAll { it != null && !it.trim().isEmpty() }
 .collect { new File(it) }
 .findAll { it.isDirectory() }

if (!localDirs.isEmpty()) {
    def prependLocalRepos = { repos ->
        localDirs.reverseEach { dir ->
            def repo = repos.maven {
                url = dir.toURI()
                metadataSources { gradleMetadata(); mavenPom(); artifact() }
            }
            repos.remove(repo)
            repos.addFirst(repo)
        }
    }
    gradle.settingsEvaluated { settings ->
        try { prependLocalRepos(settings.pluginManagement.repositories) } catch (Exception ignored) {}
        try { prependLocalRepos(settings.dependencyResolutionManagement.repositories) } catch (Exception ignored) {}
    }
    gradle.beforeProject { project ->
        try { prependLocalRepos(project.buildscript.repositories) } catch (Exception ignored) {}
    }
    gradle.projectsEvaluated {
        gradle.rootProject.allprojects { project ->
            try { if (!project.repositories.isEmpty()) prependLocalRepos(project.repositories) } catch (Exception ignored) {}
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

package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.BuildErrorCategory
import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StandaloneJavaHomeAndBuildEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun createFakeJdk(root: File, major: Int): File {
        val binDir = File(root, "bin").apply { mkdirs() }
        val serverDir = File(root, "lib/server").apply { mkdirs() }
        File(root, "release").writeText("JAVA_VERSION=\"$major.0.1\"\n")
        File(serverDir, "libjvm.so").writeText("fake-jvm-$major")
        File(binDir, "java").apply {
            writeText("#!/bin/sh\necho 'openjdk version \"$major.0.1\"' >&2\n")
            setExecutable(true)
        }
        return root
    }

    private fun startAutomatic(
        cfg: StandaloneRuntimeConfig, project: File, major: Int? = null, offline: Boolean = true
    ): JobSnapshot {
        val engine = StandaloneBuildEngine(configProvider = { cfg })
        val job = engine.startBuild(
            BuildRequest(
                projectId = "probe", profileId = "agp90-api36-arm64", task = BuildTask.ASSEMBLE_DEBUG,
                options = BuildOptions(offline = offline, jdkMajor = major), idempotencyKey = "probe"
            ),
            project
        )
        val deadline = System.currentTimeMillis() + 5000
        while (!engine.getJob(job).status.isTerminal && System.currentTimeMillis() < deadline) Thread.sleep(25)
        return engine.getJob(job)
    }

    @Test
    fun explicitEnvironmentDoesNotInheritHostPath() {
        val builder = StandaloneUtils.processBuilder(listOf("/bin/sh"), mapOf("HOME" to "/runtime"))
        assertFalse(builder.environment().containsKey("PATH"))
        assertEquals("/runtime", builder.environment()["HOME"])
    }

    @Test
    fun cancellationWhileQueuedPublishesTerminalEventAndReleasesBuildLock() = runBlocking {
        val payload = temp.newFolder("cancel-payload")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("cancel-home"), payload, temp.newFolder("cancel-native"), emptyMap())
        createFakeJdk(payload.resolve("jdk"), 17)
        val project = temp.newFolder("cancel-project")
        lateinit var engine: StandaloneBuildEngine
        engine = StandaloneBuildEngine({ cfg }, onJobUpdated = { job ->
            if (job.status == JobStatus.QUEUED) engine.cancelJob(job.id)
        })

        repeat(2) { attempt ->
            val id = engine.startBuild(
                BuildRequest("cancel", "agp90-api36-arm64", BuildTask.ASSEMBLE_DEBUG, idempotencyKey = "$attempt"),
                project
            )
            val events = withTimeout(5_000) { engine.observeJob(id, 0).toList() }
            assertEquals(listOf(JobStatus.CANCELLING, JobStatus.CANCELLED), events.map { it.status })
            assertEquals(JobStatus.CANCELLED, engine.getJob(id).status)
        }
    }

    @Test
    fun cancellationDuringGradleReapsClientAndAllowsNextBuild() = runBlocking {
        val payload = temp.newFolder("running-payload")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("running-home"), payload, temp.newFolder("running-native"), emptyMap())
        val java = createFakeJdk(payload.resolve("jdk"), 17).resolve("bin/java")
        val versionProbe = java.readText()
        java.writeText(
            """
            #!/bin/sh
            if [ "$1" = '-version' ]; then
                echo 'openjdk version "17.0.1"' >&2
                exit 0
            fi
            echo $$ > client.pid
            echo 'Gradle started'
            exec /bin/sleep 60
            """.trimIndent() + "\n"
        )
        val engine = StandaloneBuildEngine({ cfg })
        val project = temp.newFolder("running-project")
        val request = BuildRequest("running", "agp90-api36-arm64", BuildTask.ASSEMBLE_DEBUG, idempotencyKey = "running")
        val id = engine.startBuild(request, project)
        withTimeout(5_000) { engine.observeJob(id, 0).first { it.message == "Gradle started" } }
        val process = ProcessHandle.of(project.resolve("client.pid").readText().trim().toLong()).orElseThrow()

        engine.cancelJob(id)

        val events = withTimeout(5_000) { engine.observeJob(id, 0).toList() }
        assertEquals(JobStatus.CANCELLED, events.last().status)
        assertFalse(process.isAlive)
        java.writeText(versionProbe)
        val next = engine.startBuild(request.copy(idempotencyKey = "retry"), project)
        val retry = withTimeout(5_000) { engine.observeJob(next, 0).toList() }
        assertEquals(JobStatus.SUCCEEDED, retry.last().status)
    }

    @Test
    fun stalledGradleTimesOutAndReportsOrderedEvents() = runBlocking {
        val payload = temp.newFolder("timeout-payload")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("timeout-home"), payload, temp.newFolder("timeout-native"), emptyMap())
        val jdk = createFakeJdk(payload.resolve("jdk"), 17)
        jdk.resolve("bin/java").writeText(
            """
            #!/bin/sh
            if [ "$1" = '-version' ]; then
                echo 'openjdk version "17.0.1"' >&2
                exit 0
            fi
            echo stdout
            echo stderr >&2
            exec /bin/sleep 60
            """.trimIndent() + "\n"
        )
        val engine = StandaloneBuildEngine({ cfg }, gradleTimeoutMillis = 500)
        val id = engine.startBuild(
            BuildRequest("timeout", "agp90-api36-arm64", BuildTask.ASSEMBLE_DEBUG, idempotencyKey = "timeout"),
            temp.newFolder("timeout-project")
        )
        val events = withTimeout(5_000) { engine.observeJob(id, 0).toList() }
        assertEquals(events.indices.map { it + 1L }, events.map { it.seq })
        assertTrue(events.any { it.message == "stdout" })
        assertTrue(events.any { it.message == "stderr" })
        assertEquals(JobStatus.FAILED, events.last().status)
        assertEquals(124, engine.getJob(id).exitCode)
        assertFalse(engine.isBuildActive())
    }

    @Test
    fun signedBuildFailsWhenGradleProducesNoArtifact() = runBlocking {
        val payload = temp.newFolder("unsigned-payload")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("unsigned-home"), payload, temp.newFolder("unsigned-native"), emptyMap())
        createFakeJdk(payload.resolve("jdk"), 17)
        val engine = StandaloneBuildEngine({ cfg })
        val id = engine.startBuild(
            BuildRequest("unsigned", "agp90-api36-arm64", BuildTask.GENERATE_SIGNED_APK, idempotencyKey = "unsigned"),
            temp.newFolder("unsigned-project")
        )
        val events = withTimeout(5_000) { engine.observeJob(id, 0).toList() }
        assertTrue(events.last().message.contains("no release artifact"))
        assertEquals(JobStatus.FAILED, engine.getJob(id).status)
        assertTrue(engine.listArtifacts(null).isEmpty())
    }

    @Test
    fun missingSdkPackagesTriggerOnlineRetryOnlyWhenNetworkIsAllowed() {
        val payload = temp.newFolder("sdk-toolchain")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("sdk-home"), payload, temp.newFolder("sdk-native"), emptyMap())
        val jdk = createFakeJdk(payload.resolve("jdk"), 17)
        val project = temp.newFolder("sdk-project")

        for (error in listOf("Failed to find target with hash string 'android-35'", "Failed to find Build Tools revision 35.0.0")) {
            jdk.resolve("bin/java").writeText(
                """
                #!/bin/sh
                if [ "${'$'}1" = '-version' ]; then
                    echo 'openjdk version "17.0.1"' >&2
                    exit 0
                fi
                case " ${'$'}* " in
                    *' --offline '*) echo "$error" >&2; exit 1 ;;
                    *' -Pandroid.builder.sdkDownload=true '*) exit 0 ;;
                    *) exit 2 ;;
                esac
                """.trimIndent() + "\n"
            )

            val offline = startAutomatic(cfg, project)
            assertEquals(JobStatus.FAILED, offline.status)
            assertEquals(listOf(BuildErrorCategory.SDK_MISSING), offline.diagnostics.map { it.category })
            assertTrue("--offline" in offline.commandArgv)

            val automatic = startAutomatic(cfg, project, offline = false)
            assertEquals(JobStatus.SUCCEEDED, automatic.status)
            assertFalse("--offline" in automatic.commandArgv)
            assertTrue("-Pandroid.builder.sdkDownload=true" in automatic.commandArgv)
        }
    }

    @Test
    fun skipsFailedAndMismatchedJvmsButNeverSilentlyChangesPinnedVersions() {
        val root = temp.newFolder("payload")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("home"), root, temp.newFolder("native"), emptyMap())
        val jdk = createFakeJdk(root.resolve("jdk"), 17)
        val other = createFakeJdk(root.resolve("jdks/21"), 21)
        val project = temp.newFolder("project")
        jdk.resolve("bin/java").writeText("#!/bin/sh\nexit 5\n")
        val snapshot = startAutomatic(cfg, project)
        assertEquals(other.canonicalFile.resolve("bin/java").path, snapshot.commandArgv.first())
        assertTrue(snapshot.commandArgv.contains("-Porg.gradle.java.installations.paths=${other.canonicalPath}"))
        assertThrows(IllegalStateException::class.java) { startAutomatic(cfg, project, 17) }
        jdk.resolve("bin/java").writeText("#!/bin/sh\necho 'openjdk version \"21.0.1\"'\n")
        project.resolve("gradle").mkdir()
        project.resolve("gradle/gradle-daemon-jvm.properties").writeText("toolchainVersion=17")
        assertThrows(IllegalStateException::class.java) { startAutomatic(cfg, project) }
    }

    @Test
    fun repairsBrokenLauncherAndMissingCompilerBeforeBuild() {
        val root = temp.newFolder("payload")
        val native = temp.newFolder("native")
        val cfg = StandaloneRuntimeConfig(temp.newFolder("home"), root, native, emptyMap())
        val jdk = createFakeJdk(root.resolve("jdk"), 17)
        val java = jdk.resolve("bin/java")
        val launcher = native.resolve("libnarutama_jvm_launcher.so")
        Files.move(java.toPath(), launcher.toPath())
        Files.createSymbolicLink(java.toPath(), native.resolve("removed.so").toPath())
        val snapshot = startAutomatic(cfg, temp.newFolder("project"))
        assertEquals(JobStatus.SUCCEEDED, snapshot.status)
        assertEquals(launcher.canonicalFile, java.canonicalFile)
        assertEquals(launcher.canonicalFile, jdk.resolve("bin/javac").canonicalFile)
    }

    @Test
    fun canonicalizesSymlinkedJavaHomeAndAlwaysOverridesGradleJavaHome() {
        val realDataDir = temp.newFolder("data-data-pkg")
        val userZeroParent = temp.newFolder("data-user-0")
        val symlinkedPkgDir = File(userZeroParent, "pkg")
        Files.createSymbolicLink(symlinkedPkgDir.toPath(), realDataDir.toPath())

        val toolchainViaSymlink = File(symlinkedPkgDir, "toolchain").apply { mkdirs() }
        val jdk17ViaSymlink = createFakeJdk(File(toolchainViaSymlink, "jdk"), 17)
        val jdk21ViaSymlink = createFakeJdk(File(toolchainViaSymlink, "jdks/21"), 21)
        val launcherJar = File(toolchainViaSymlink, "gradle/lib/gradle-gradle-cli-main-9.1.0.jar").apply {
            parentFile?.mkdirs()
            writeText("stub")
        }
        val sdkDir = File(toolchainViaSymlink, "sdk").apply { mkdirs() }
        val aapt2 = sdkDir.resolve("build-tools/36.0.0/aapt2")
        aapt2.parentFile.mkdirs()
        sdkDir.resolve("build-tools/36.0.0/aidl").writeText("stub")
        val nativeAapt2 = realDataDir.resolve("libnarutama_aapt2.so").apply { writeText("stub") }
        Files.createSymbolicLink(aapt2.toPath(), nativeAapt2.toPath())
        val homeViaSymlink = File(symlinkedPkgDir, "home").apply { mkdirs() }
        val nativeViaSymlink = File(symlinkedPkgDir, "native").apply { mkdirs() }

        val cfg = StandaloneRuntimeConfig(
            homeDir = homeViaSymlink,
            toolchainRoot = toolchainViaSymlink,
            nativeDir = nativeViaSymlink,
            env = mapOf(
                "JAVA_HOME" to jdk17ViaSymlink.path,
                "ANDROID_HOME" to sdkDir.path,
                "NARUTAMA_GRADLE_LAUNCHER" to launcherJar.path,
                "PATH" to "/usr/bin:/bin"
            )
        )

        val canonicalJdk17 = jdk17ViaSymlink.canonicalFile
        val canonicalJdk21 = jdk21ViaSymlink.canonicalFile
        assertEquals(canonicalJdk17, cfg.javaHomeDir)
        assertEquals(mapOf(17 to canonicalJdk17, 21 to canonicalJdk21), StandaloneUtils.bundledBuildJdks(cfg))

        val projectRoot = temp.newFolder("imported-project")
        File(projectRoot, "gradle.properties").writeText(
            "org.gradle.java.home=/Applications/Android Studio.app/Contents/jbr/Contents/Home\n" +
                "org.gradle.jvmargs=-Xmx4096m -server -Dorg.gradle.java.home=/invalid/jdk -XX:+UseParallelGC\n"
        )
        File(projectRoot, ".gradle").mkdirs()
        val localConfig = File(projectRoot, ".gradle/config.properties").apply {
            writeText("java.home=/Applications/Android Studio.app/Contents/jbr/Contents/Home\n")
        }

        val engine = StandaloneBuildEngine(configProvider = { cfg })
        val jobId = engine.startBuild(
            request = BuildRequest(
                projectId = "proj-1",
                profileId = "agp90-api36-arm64",
                task = BuildTask.ASSEMBLE_DEBUG,
                options = BuildOptions(maxHeapMiB = 1536, workers = 2, offline = true, jdkMajor = null),
                idempotencyKey = "idem-1"
            ),
            projectRoot = projectRoot
        )

        val deadline = System.currentTimeMillis() + 5_000L
        while (!engine.getJob(jobId).status.isTerminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
        val snapshot = engine.getJob(jobId)
        assertEquals(JobStatus.SUCCEEDED, snapshot.status)
        assertFalse("Invalid desktop .gradle/config.properties java.home must be removed", localConfig.exists())

        val argv = snapshot.commandArgv
        val override = aapt2.parentFile.canonicalFile.resolve("aapt2")
        assertTrue(argv.contains("-Pandroid.aapt2FromMavenOverride=$override"))
        val sdkInit = cfg.stateDir.canonicalFile.resolve("narutama-bundled-build-tools.gradle")
        assertTrue(sdkInit.isFile)
        assertTrue(argv.zipWithNext().contains("--init-script" to sdkInit.path))
        val mavenInit = cfg.stateDir.canonicalFile.resolve("narutama-offline-maven.gradle")
        assertTrue(mavenInit.isFile)
        assertTrue(argv.zipWithNext().contains("--init-script" to mavenInit.path))
        val registry = cfg.gradleHomeDir.canonicalFile.resolve("daemon/${toolchainViaSymlink.name}")
        assertTrue(argv.contains("-Dorg.gradle.daemon.registry.base=$registry"))
        assertTrue(argv.contains("-Dorg.gradle.java.home=${canonicalJdk17.path}"))
        assertTrue(
            argv.contains("-Porg.gradle.java.installations.paths=${canonicalJdk17.path},${canonicalJdk21.path}")
        )
        assertTrue(argv.contains("-Porg.gradle.java.installations.auto-detect=false"))
        assertTrue(argv.contains("-Porg.gradle.java.installations.auto-download=false"))
        assertTrue(
            argv.contains("-Dorg.gradle.jvmargs=-Xmx1536m -XX:+UseParallelGC -Dfile.encoding=UTF-8")
        )
    }

    @Test
    fun rejectsConflictingDaemonJvmCriteriaAndSelectsJdk21Automatically() {
        val root = temp.newFolder("toolchain")
        createFakeJdk(File(root, "jdk"), 17)
        val jdk21 = createFakeJdk(File(root, "jdks/21"), 21).canonicalFile
        val launcherJar = File(root, "gradle/lib/gradle-gradle-cli-main-9.1.0.jar").apply {
            parentFile?.mkdirs()
            writeText("stub")
        }
        val cfg = StandaloneRuntimeConfig(
            homeDir = temp.newFolder("home"),
            toolchainRoot = root,
            nativeDir = temp.newFolder("native"),
            env = mapOf(
                "JAVA_HOME" to File(root, "jdk").path,
                "NARUTAMA_GRADLE_LAUNCHER" to launcherJar.path
            )
        )
        val projectRoot = temp.newFolder("jdk21-project")
        File(projectRoot, "gradle").mkdirs()
        File(projectRoot, "gradle/gradle-daemon-jvm.properties").writeText("toolchainVersion=21\n")

        val engine = StandaloneBuildEngine(configProvider = { cfg })
        assertThrows(IllegalStateException::class.java) {
            engine.startBuild(
                request = BuildRequest(
                    projectId = "proj-21",
                    profileId = "agp90-api36-arm64",
                    task = BuildTask.SYNC_PROJECT,
                    options = BuildOptions(jdkMajor = 17, offline = true),
                    idempotencyKey = "idem-2"
                ),
                projectRoot = projectRoot
            )
        }

        val jobId = engine.startBuild(
            request = BuildRequest(
                projectId = "proj-21",
                profileId = "agp90-api36-arm64",
                task = BuildTask.SYNC_PROJECT,
                options = BuildOptions(jdkMajor = null, offline = true),
                idempotencyKey = "idem-3"
            ),
            projectRoot = projectRoot
        )
        val deadline = System.currentTimeMillis() + 5_000L
        while (!engine.getJob(jobId).status.isTerminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
        val argv = engine.getJob(jobId).commandArgv
        assertEquals(File(jdk21, "bin/java").path, argv.first())
        val registry = cfg.gradleHomeDir.canonicalFile.resolve("daemon/${root.name}")
        assertTrue(argv.contains("-Dorg.gradle.daemon.registry.base=$registry"))
        assertTrue(argv.contains("-Dorg.gradle.java.home=${jdk21.path}"))
    }

    @Test
    fun detectsWorkspaceIdentityFromSettingsAndAppModule() {
        val projectRoot = temp.newFolder("sample-workspace")
        File(projectRoot, "settings.gradle.kts").writeText("rootProject.name = \"Narutama Sample\"\ninclude(\":app\")\n")
        File(projectRoot, "app").mkdirs()
        File(projectRoot, "app/build.gradle.kts").writeText(
            """
            plugins { id("com.android.application") }
            android {
                namespace = "id.narutama.sample"
                defaultConfig {
                    applicationId = "id.narutama.sample.app"
                }
            }
            """.trimIndent()
        )
        val (name, appId) = StandaloneUtils.detectWorkspaceIdentity(projectRoot)
        assertEquals("Narutama Sample", name)
        assertEquals("id.narutama.sample.app", appId)

        val plainDir = temp.newFolder("empty-dir")
        val (emptyName, emptyAppId) = StandaloneUtils.detectWorkspaceIdentity(plainDir)
        assertNull(emptyName)
        assertEquals("", emptyAppId)
    }

    @Test
    fun runCommandDrainsLargeDualStreamsAndEnforcesWallClockTimeout() {
        val cwd = temp.newFolder("cmd-cwd")
        val (rc, stdout, stderr) = StandaloneUtils.runCommand(
            argv = listOf(
                "/bin/sh",
                "-c",
                "yes stdout_payload_line | head -n 8000 & yes stderr_payload_line | head -n 8000 >&2; wait"
            ),
            cwd = cwd,
            env = emptyMap(),
            timeoutSec = 10
        )
        assertEquals(0, rc)
        assertTrue(stdout.length > 100_000)
        assertTrue(stderr.length > 100_000)

        val (timeoutRc, _, timeoutErr) = StandaloneUtils.runCommand(
            argv = listOf("/bin/sh", "-c", "sleep 10"),
            cwd = cwd,
            env = emptyMap(),
            timeoutSec = 1
        )
        assertEquals(124, timeoutRc)
        assertTrue(timeoutErr.contains("timed out"))
    }
}

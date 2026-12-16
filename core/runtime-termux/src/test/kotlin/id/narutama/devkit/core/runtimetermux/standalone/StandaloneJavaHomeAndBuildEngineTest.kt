package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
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

    private fun startAutomatic(cfg: StandaloneRuntimeConfig, project: File, major: Int? = null): JobSnapshot {
        val engine = StandaloneBuildEngine(configProvider = { cfg })
        val job = engine.startBuild(
            BuildRequest(
                projectId = "probe", profileId = "agp90-api36-arm64", task = BuildTask.ASSEMBLE_DEBUG,
                options = BuildOptions(offline = true, jdkMajor = major), idempotencyKey = "probe"
            ),
            project
        )
        val deadline = System.currentTimeMillis() + 5000
        while (!engine.getJob(job).status.isTerminal && System.currentTimeMillis() < deadline) Thread.sleep(25)
        return engine.getJob(job)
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

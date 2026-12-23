package id.narutama.devkit

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.runtimetermux.standalone.StandaloneRuntimeBackend
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class EmbeddedJdkBuildTest {
    @Test
    fun buildsBothTemplatesOfflineAndExportsVerifiedApk() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val coldFixture = InstrumentationRegistry.getArguments().getString("coldFixture")
        require(coldFixture == null || coldFixture in setOf("java", "compose"))
        val repeatCount = InstrumentationRegistry.getArguments().getString("warmRuns", "2").toInt()
        require(repeatCount in 1..50)
        val output = context.cacheDir.resolve("arm64-smoke").apply { mkdirs() }
        val report = output.resolve("timings.csv").apply {
            writeText("fixture,scenario,elapsed_ms,status\n")
        }
        val cfg = EmbeddedRuntime(context).prepareRuntimeConfig()
        val home = Files.createTempDirectory(context.cacheDir.toPath(), "jdk-test").toFile()
        val dbContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File = home.resolve(name)
        }
        try {
            NarutamaDatabase(dbContext).use { db ->
                val runtime = StandaloneRuntimeBackend(db)
                runtime.initialize(cfg.copy(homeDir = home, env = cfg.env + ("HOME" to home.path)))
                val javaProject = runtime.createTemplateProject(
                    "Smoke", "dev.narutama.smoke.javafixture", ProjectTemplate.JAVA_XML, "agp90-api36-arm64"
                )
                val composeProject = runtime.createTemplateProject(
                    "Smoke", "dev.narutama.smoke.composefixture", ProjectTemplate.KOTLIN_COMPOSE, "agp90-api36-arm64"
                )
                for ((label, project) in listOf("java" to javaProject, "compose" to composeProject)) {
                    if (coldFixture != null && label != coldFixture) continue
                    if (label == "java") {
                        val terminal = runtime.startTerminal(TerminalRequest(project.id, AgentId.SHELL))
                        try {
                            runtime.attachTerminal(terminal).use { connection ->
                                connection.sendInput("printf '%s%s\\n' narutama- pty-ok\r".toByteArray())
                                val outputText = StringBuilder()
                                withTimeout(15_000) {
                                    connection.outputBytes.first { bytes ->
                                        outputText.append(bytes.toString(Charsets.UTF_8))
                                        val matched = "narutama-pty-ok" in outputText
                                        if (outputText.length > 4096) outputText.delete(0, outputText.length - 4096)
                                        matched
                                    }
                                }
                            }
                        } finally {
                            runtime.stopTerminal(terminal)
                        }
                    }
                    val source = home.resolve(project.relativeRootId).resolve("app/src/main")
                        .walkTopDown().first { it.name == "MainActivity.java" || it.name == "MainActivity.kt" }
                    val stages = if (coldFixture != null) listOf("cold") else listOf(if (label == "java") "cold" else "new_project") +
                        List(repeatCount) { "warm" } + "incremental"
                    for ((index, stage) in stages.withIndex()) {
                        if (stage == "incremental") source.appendText("\n// Device smoke incremental build\n")
                        val result = runBuild(
                            runtime, report, label, stage,
                            BuildRequest(
                                project.id, project.profileId, BuildTask.ASSEMBLE_DEBUG,
                                options = BuildOptions(offline = true), idempotencyKey = "$label-$index"
                            )
                        )
                        val apk = runtime.listArtifacts(project.id)
                            .first { it.id in result.artifactIds && it.type == "APK" }
                        assertTrue(apk.signatureVerified)
                        if (coldFixture != null || stage == "incremental") {
                            runtime.stageArtifactToLocalFile(apk.id, File(output, "$label.apk"))
                        }
                    }
                }
                if (coldFixture != null) return@runBlocking Unit
                cancelRunningBuild(runtime, javaProject, home, report)
                runBuild(
                    runtime, report, "java", "rebuild_after_cancel",
                    BuildRequest(
                        javaProject.id, javaProject.profileId, BuildTask.ASSEMBLE_DEBUG,
                        options = BuildOptions(offline = true), idempotencyKey = "rebuild-after-cancel"
                    )
                )
                if (InstrumentationRegistry.getArguments().getString("verifyRelease") == "true") {
                    val fixture = output.resolve("fixture.p12")
                    val keyBytes = fixture.readBytes()
                    val signing = try {
                        BuildSigning(Base64.getEncoder().encodeToString(keyBytes), "fixture", "narutama-fixture", "narutama-fixture")
                    } finally {
                        keyBytes.fill(0)
                        fixture.delete()
                    }
                    for ((task, extension) in listOf(BuildTask.GENERATE_SIGNED_APK to "apk", BuildTask.GENERATE_SIGNED_AAB to "aab")) {
                        val result = runBuild(
                            runtime, report, "java", "signed_$extension",
                            BuildRequest(
                                javaProject.id, javaProject.profileId, task, options = BuildOptions(offline = true),
                                idempotencyKey = "release-$extension", signing = signing
                            )
                        )
                        val artifact = runtime.listArtifacts(javaProject.id).single { it.id in result.artifactIds }
                        assertTrue(artifact.signatureVerified)
                        runtime.stageArtifactToLocalFile(artifact.id, output.resolve("release.$extension"))
                    }
                }
            }
        } finally {
            home.deleteRecursively()
        }
    }

    private suspend fun cancelRunningBuild(
        runtime: StandaloneRuntimeBackend,
        project: Project,
        home: File,
        report: File
    ) {
        val marker = "gradle-cancellation-fixture-pid="
        val buildFile = home.resolve(project.relativeRootId).resolve("app/build.gradle.kts")
        val original = buildFile.readText()
        try {
            buildFile.appendText(
                """

                tasks.register("holdForCancellation") {
                    doLast {
                        logger.lifecycle("$marker" + ProcessHandle.current().pid())
                        Thread.sleep(90_000)
                    }
                }
                """.trimIndent() + "\n"
            )
            val started = SystemClock.elapsedRealtime()
            val job = runtime.startBuild(
                BuildRequest(
                    project.id, project.profileId, BuildTask.CUSTOM, customTask = "holdForCancellation",
                    options = BuildOptions(offline = true), idempotencyKey = "cancel-active"
                )
            )
            val pid = withTimeout(180_000) {
                runtime.observeJob(job, 0).first { it.message.startsWith(marker) }.message.removePrefix(marker).toInt()
            }
            assertEquals(JobStatus.CANCELLING, runtime.cancelJob(job).status)
            val events = withTimeout(15_000) { runtime.observeJob(job, 0).toList() }
            assertEquals(JobStatus.CANCELLED, events.last().status)
            withTimeout(20_000) {
                while (processExists(pid)) delay(250)
            }
            report.appendText("java,cancel_active,${SystemClock.elapsedRealtime() - started},CANCELLED\n")
        } finally {
            buildFile.writeText(original)
        }
    }

    private fun processExists(pid: Int): Boolean = try {
        Os.kill(pid, 0)
        true
    } catch (failure: ErrnoException) {
        if (failure.errno != OsConstants.ESRCH) throw failure
        false
    }

    private suspend fun runBuild(
        runtime: StandaloneRuntimeBackend,
        report: File,
        fixture: String,
        scenario: String,
        request: BuildRequest
    ): JobSnapshot {
        val started = SystemClock.elapsedRealtime()
        val job = runtime.startBuild(request)
        val events = withTimeout(300_000) { runtime.observeJob(job, 0).toList() }
        val result = runtime.jobStatus(job)
        report.appendText("$fixture,$scenario,${SystemClock.elapsedRealtime() - started},${result.status}\n")
        val log = events.takeLast(35).joinToString("\n") { it.message }
        assertEquals(log, JobStatus.SUCCEEDED, result.status)
        return result
    }
}

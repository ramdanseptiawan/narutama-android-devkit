package id.narutama.devkit

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.ProjectTemplate
import id.narutama.devkit.core.runtimetermux.standalone.StandaloneRuntimeBackend
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EmbeddedJdkBuildTest {
    @Test
    fun buildsJavaTemplateOfflineWithAutomaticJdk() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
                val project = runtime.createTemplateProject(
                    "Smoke", "dev.example.smoke", ProjectTemplate.JAVA_XML, "agp90-api36-arm64"
                )
                val job = runtime.startBuild(
                    BuildRequest(
                        project.id, project.profileId, BuildTask.ASSEMBLE_DEBUG,
                        options = BuildOptions(offline = true), idempotencyKey = "smoke"
                    )
                )
                withTimeout(300_000) {
                    while (!runtime.jobStatus(job).status.isTerminal) delay(250)
                }
                val result = runtime.jobStatus(job)
                val log = runtime.observeJob(job, 0).toList().takeLast(35).joinToString("\n") { it.message }
                assertEquals(log, JobStatus.SUCCEEDED, result.status)
                assertTrue(log, result.artifactIds.isNotEmpty())
            }
        } finally {
            home.deleteRecursively()
        }
    }
}

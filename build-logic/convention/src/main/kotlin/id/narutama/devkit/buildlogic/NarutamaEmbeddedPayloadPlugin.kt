package id.narutama.devkit.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile

abstract class VerifyEmbeddedRuntimePayloadTask : DefaultTask() {
    @get:Input
    abstract val payloadDirectoryPath: Property<String>

    @TaskAction
    fun execute() {
        val payload = File(payloadDirectoryPath.get())
        check(payload.isDirectory) {
            "Local ARM64 payload required. Set -PnarutamaEmbeddedPayload=/absolute/path/to/payload. " +
                "See README.md for packaging instructions. No runtime is downloaded."
        }
        val assets = payload.resolve("assets/narutama-embedded")
        val native = payload.resolve("jniLibs/arm64-v8a")
        val archive = assets.resolve("payload.zip")
        val mappings = assets.resolve("native.tsv")
        val missing = listOf(
            archive,
            mappings,
            assets.resolve("version"),
            native.resolve("libnarutama_jvm_runner.so"),
            native.resolve("libnarutama_aapt2.so")
        ).filterNot { it.isFile && it.length() > 0 }
        check(missing.isEmpty()) {
            "ARM64 runtime is incomplete: ${missing.joinToString { it.relativeTo(payload).invariantSeparatorsPath }}."
        }
        val unmapped = mappings.readLines().mapNotNull { line ->
            line.split('\t').getOrNull(2)?.takeUnless { native.resolve(it).isFile }
        }.distinct()
        check(unmapped.isEmpty()) { "ARM64 runtime is missing native files: ${unmapped.joinToString()}." }
        ZipFile(archive).use { zip ->
            val required = listOf("jdk/release", "sdk/platforms/android-36/android.jar")
            val absent = required.filter { zip.getEntry(it)?.isDirectory != false }
            check(absent.isEmpty()) { "ARM64 runtime archive is missing: ${absent.joinToString()}." }
        }
    }
}

class NarutamaEmbeddedPayloadPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val localProps = Properties().apply {
            val file = rootProject.file("local.properties")
            if (file.isFile) file.inputStream().use(::load)
        }
        val configuredPath = providers.gradleProperty("narutamaEmbeddedPayload").orNull
            ?: localProps.getProperty("narutamaEmbeddedPayload")
        val embeddedPayload = configuredPath?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
            ?: rootProject.file(".gradle/narutama-local-payload")

        extensions.extraProperties.set("narutamaEmbeddedPayloadDir", embeddedPayload)

        val verifyTask = tasks.register<VerifyEmbeddedRuntimePayloadTask>("verifyEmbeddedRuntimePayload") {
            description = "Checks the pure-Kotlin ARM64 runtime payload used by the installable Narutama APK."
            payloadDirectoryPath.set(embeddedPayload.absolutePath)
        }

        val dependentTasks = setOf(
            "mergeDebugAssets", "mergeReleaseAssets",
            "mergeDebugJniLibFolders", "mergeReleaseJniLibFolders",
            "packageDebug", "packageRelease", "packageDebugBundle", "packageReleaseBundle",
            "assembleDebug", "assembleRelease", "bundleDebug", "bundleRelease"
        )
        tasks.matching { it.name in dependentTasks }.configureEach {
            dependsOn(verifyTask)
        }
    }
}

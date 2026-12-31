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

    @get:Input
    abstract val metadataPath: Property<String>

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
        check(assets.resolve("version").readText().trim().matches(Regex("[a-fA-F0-9]{64}"))) {
            "Invalid embedded runtime version."
        }
        val seen = mutableSetOf(".ready")
        fun validatePath(name: String) {
            check('\\' !in name && name.split('/').none { it.isBlank() || it == "." || it == ".." } && seen.add(name)) {
                "Invalid or duplicate runtime path: $name"
            }
        }
        var unpacked = 0L
        mappings.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val fields = line.split('\t')
            check(fields.size == 3 && fields[0] in setOf("file", "exec")) { "Invalid native mapping: $line" }
            val (kind, destination, library) = fields
            validatePath(destination)
            check(library.matches(Regex("lib[A-Za-z0-9_.+-]+[.]so")) && native.resolve(library).isFile) {
                "Missing or invalid native library: $library"
            }
            if (kind == "file") unpacked += native.resolve(library).length()
        }
        ZipFile(archive).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                validatePath(entry.name.removeSuffix("/"))
                check(entry.size >= 0)
                unpacked = Math.addExact(unpacked, entry.size)
            }
            val required = listOf("jdk/release", "sdk/platforms/android-36/android.jar")
            val absent = required.filter { zip.getEntry(it)?.isDirectory != false }
            check(absent.isEmpty()) { "ARM64 runtime archive is missing: ${absent.joinToString()}." }
        }
        val metadata = File(metadataPath.get())
        metadata.parentFile.mkdirs()
        metadata.writeText(unpacked.toString())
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
            metadataPath.set(layout.buildDirectory.file("generated/runtime-assets/runtime-bytes").map { it.asFile.path })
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

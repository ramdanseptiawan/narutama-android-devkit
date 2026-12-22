package id.narutama.devkit.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

abstract class PrepareEmbeddedRuntimePayloadTask : DefaultTask() {
    @get:Input
    abstract val payloadDirectoryPath: Property<String>

    @get:Input
    abstract val payloadUrl: Property<String>

    @get:Input
    abstract val payloadSha256: Property<String>

    @TaskAction
    fun execute() {
        val embeddedPayload = File(payloadDirectoryPath.get())
        val assets = embeddedPayload.resolve("assets/narutama-embedded")
        val archive = assets.resolve("payload.zip")
        if (archive.isFile && archive.length() > 0L) return

        val downloadUrl = payloadUrl.get()
        val expectedSha256 = payloadSha256.get()
        logger.lifecycle("ARM64 runtime payload not found at ${embeddedPayload.absolutePath}.")
        logger.lifecycle("Downloading pinned payload from $downloadUrl ...")
        embeddedPayload.mkdirs()
        val tempZip = File.createTempFile("narutama-payload-", ".zip.part", embeddedPayload.parentFile)
        try {
            var currentUrl = downloadUrl
            var redirects = 0
            var conn: HttpURLConnection
            while (true) {
                conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 30_000
                    readTimeout = 120_000
                    setRequestProperty("User-Agent", "Narutama-Gradle-Payload-Fetcher/1.0")
                }
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect without Location header")
                    conn.disconnect()
                    require(++redirects <= 10) { "Too many HTTP redirects downloading runtime payload." }
                    currentUrl = URI(currentUrl).resolve(loc).toString()
                } else if (code == 200) {
                    break
                } else {
                    conn.disconnect()
                    error(
                        "Failed to download ARM64 runtime payload (HTTP $code) from $downloadUrl. " +
                            "Ensure the GitHub Release asset is uploaded, or set -PnarutamaEmbeddedPayload=/path/to/payload."
                    )
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var nextLog = 100L * 1024L * 1024L
            conn.inputStream.use { raw ->
                DigestInputStream(raw, digest).use { input ->
                    FileOutputStream(tempZip).use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            if (downloaded >= nextLog) {
                                logger.lifecycle("  Downloaded ${downloaded / (1024 * 1024)} MiB...")
                                nextLog += 100L * 1024L * 1024L
                            }
                        }
                    }
                }
            }
            conn.disconnect()
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            check(actualSha.equals(expectedSha256, ignoreCase = true)) {
                "Downloaded ARM64 payload SHA-256 mismatch: expected $expectedSha256, got $actualSha."
            }
            logger.lifecycle("Verified SHA-256 ($actualSha). Extracting payload...")
            val canonicalRoot = embeddedPayload.canonicalFile
            ZipInputStream(tempZip.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(canonicalRoot, entry.name).canonicalFile
                    check(outFile.path.startsWith(canonicalRoot.path + File.separator)) {
                        "Blocked unsafe ZIP entry path: ${entry.name}"
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> zis.copyTo(out) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } finally {
            tempZip.delete()
        }
    }
}

abstract class VerifyEmbeddedRuntimePayloadTask : DefaultTask() {
    @get:Input
    abstract val payloadDirectoryPath: Property<String>

    @TaskAction
    fun execute() {
        val payload = File(payloadDirectoryPath.get())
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
        val defaultPayloadUrl = providers.gradleProperty("narutamaEmbeddedPayloadUrl").orNull
            ?: "https://github.com/ramdanseptiawan/narutama-android-devkit/releases/download/runtime-payload-v1/narutama-arm64-payload-v1.zip"
        val defaultPayloadSha256 = providers.gradleProperty("narutamaEmbeddedPayloadSha256").orNull
            ?: "b0a117484a51a2e4401528fe158149eaa9f3451a0d7f0a40b72f8a0e2b576f1e"
        val cachedPayloadDir = rootProject.file(".gradle/narutama-arm64-payload-v1")

        val embeddedPayload: File = (
            providers.gradleProperty("narutamaEmbeddedPayload").orNull
                ?: localProps.getProperty("narutamaEmbeddedPayload")
                ?: rootProject.file("../narutama-arm64-payload").takeIf { it.isDirectory }?.absolutePath
            )?.let { file(it) } ?: cachedPayloadDir

        extensions.extraProperties.set("narutamaEmbeddedPayloadDir", embeddedPayload)

        val prepareTask = tasks.register<PrepareEmbeddedRuntimePayloadTask>("prepareEmbeddedRuntimePayload") {
            description = "Auto-downloads the pinned ARM64 runtime payload from GitHub Releases if absent."
            payloadDirectoryPath.set(embeddedPayload.absolutePath)
            payloadUrl.set(defaultPayloadUrl)
            payloadSha256.set(defaultPayloadSha256)
        }

        val verifyTask = tasks.register<VerifyEmbeddedRuntimePayloadTask>("verifyEmbeddedRuntimePayload") {
            dependsOn(prepareTask)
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

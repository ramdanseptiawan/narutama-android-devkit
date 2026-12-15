package id.narutama.devkit

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.util.AtomicFile
import id.narutama.devkit.core.runtimetermux.standalone.StandaloneRuntimeConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

data class RuntimeStartupProgress(
    val phaseTitle: String,
    val detail: String,
    val progressFraction: Float? = null,
    val extractedMiB: Long = 0L,
    val estimatedTotalMiB: Long = 0L
)

internal class EmbeddedRuntime(private val context: Context) {
    private val startLock = Mutex()
    private val home = File(context.filesDir, "embedded-devkit")
    @Volatile
    private var preparedConfig: StandaloneRuntimeConfig? = null
    private var dnsCallbackRegistered = false

    fun bundledAdbBinary(): File? = preparedConfig?.toolchainRoot?.resolve("bin/adb")

    suspend fun prepareRuntimeConfig(
        onProgress: (RuntimeStartupProgress) -> Unit = {}
    ): StandaloneRuntimeConfig = withContext(Dispatchers.IO) {
        startLock.withLock {
            preparedConfig?.let { return@withLock it }
            onProgress(RuntimeStartupProgress("Checking ARM64 Host", "Verifying arm64-v8a ABI and native library directory", 0.05f))
            require("arm64-v8a" in Build.SUPPORTED_ABIS) { "The bundled runtime requires ARM64." }
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            val root = preparePayload(nativeDir, onProgress)
            onProgress(RuntimeStartupProgress("Configuring Toolchain", "Restoring cached SDK packages and resolver config", 0.94f))
            restoreCachedSdkPackages(root)
            val state = File(home, "state").apply { mkdirs() }
            val cache = File(context.cacheDir, "embedded-builds").apply { mkdirs() }
            val resolverConfig = state.resolve("resolv.conf")
            if (root.resolve("agents/inventory.json").isFile) trackDnsServers(resolverConfig)
            val javaHome = root.resolve("jdk")
            val env = linkedMapOf(
                "HOME" to home.path,
                "TMPDIR" to cache.path,
                "JAVA_HOME" to javaHome.path,
                "ANDROID_HOME" to root.resolve("sdk").path,
                "PATH" to listOf(root.resolve("bin").path, javaHome.resolve("bin").path, "/system/bin").joinToString(":"),
                "SHELL" to root.resolve("bin/bash").path,
                "LD_LIBRARY_PATH" to listOf(
                    root.resolve("lib"), javaHome.resolve("lib"),
                    javaHome.resolve("lib/server"), nativeDir
                ).joinToString(":"),
                "NARUTAMA_GRADLE_LAUNCHER" to root.resolve("gradle/lib/gradle-gradle-cli-main-9.1.0.jar").path,
                "NARUTAMA_MAVEN_REPO" to root.resolve("maven").path,
                "NARUTAMA_LOCAL_MAVEN_CACHE" to home.resolve("cache/maven").apply { mkdirs() }.path,
                "NARUTAMA_AAPT2" to root.resolve("sdk/build-tools/36.0.0/aapt2").path,
                "NARUTAMA_BUNDLED_TOOLS" to root.resolve("bin").path,
                "NARUTAMA_RESOLV_CONF" to resolverConfig.path,
                "SSL_CERT_FILE" to root.resolve("ca-certificates.crt").path,
                "NODE_EXTRA_CA_CERTS" to root.resolve("ca-certificates.crt").path,
                "OPENSSL_CONF" to "/dev/null",
                "GIT_SSL_CAINFO" to root.resolve("ca-certificates.crt").path,
                "GIT_EXEC_PATH" to root.resolve("git/libexec").path,
                "GIT_CONFIG_NOSYSTEM" to "1",
                "GIT_ATTR_NOSYSTEM" to "1",
                "GIT_TEMPLATE_DIR" to home.resolve("git-template").apply { mkdirs() }.path
            )
            StandaloneRuntimeConfig(home, root, nativeDir, env).also {
                preparedConfig = it
                onProgress(RuntimeStartupProgress("Runtime Ready", "ARM64 toolchain verified", 1.0f))
            }
        }
    }

    suspend fun clearAppSideCaches(): Long = withContext(Dispatchers.IO) {
        var cleared = 0L
        fun deleteChildren(dir: File) {
            if (!dir.isDirectory) return
            dir.listFiles().orEmpty().forEach { child ->
                cleared += sizeOf(child)
                child.deleteRecursively()
            }
        }
        val buildTmp = File(context.cacheDir, "embedded-builds")
        deleteChildren(buildTmp)
        buildTmp.mkdirs()

        val activeVersion = runCatching {
            context.assets.open("narutama-embedded/version").bufferedReader().use { it.readText().trim() }
        }.getOrNull()
        val toolchainRoot = File(context.filesDir, "embedded-toolchain")
        if (toolchainRoot.isDirectory && activeVersion != null) {
            toolchainRoot.listFiles().orEmpty().forEach { entry ->
                if (entry.isDirectory && entry.name != activeVersion && entry.name.matches(Regex("[0-9a-f]{64}"))) {
                    cleared += sizeOf(entry)
                    entry.deleteRecursively()
                }
            }
        }
        cleared
    }

    private fun sizeOf(file: File): Long {
        if (Files.isSymbolicLink(file.toPath())) return 0L
        if (file.isFile) return file.length()
        return file.listFiles().orEmpty().sumOf(::sizeOf)
    }

    private fun restoreCachedSdkPackages(root: File) {
        val versions = root.parentFile ?: return
        val versionsPath = versions.canonicalFile.toPath()
        val earlier = versions.listFiles().orEmpty().filter {
            it != root && it.name.matches(Regex("[0-9a-f]{64}")) && it.resolve(".ready").isFile
        }.sortedByDescending { it.resolve(".ready").lastModified() }
        for (group in listOf("build-tools", "platforms", "ndk", "cmake", "cmdline-tools")) {
            val targetGroup = root.resolve("sdk/$group")
            for (version in earlier) {
                for (cached in version.resolve("sdk/$group").listFiles().orEmpty()) {
                    if (!cached.resolve("source.properties").isFile) continue
                    val existing = cached.canonicalFile.toPath()
                    val target = targetGroup.resolve(cached.name).toPath()
                    if (!existing.startsWith(versionsPath) || Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
                    Files.createDirectories(target.parent)
                    Files.createSymbolicLink(target, existing)
                }
            }
        }
    }

    private fun trackDnsServers(resolverConfig: File) {
        if (dnsCallbackRegistered) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val config = AtomicFile(resolverConfig)
        fun writeDns(properties: LinkProperties?) {
            val entries = properties?.dnsServers.orEmpty().mapNotNull { it.hostAddress }
            val output = config.startWrite()
            try {
                entries.forEach { output.write("nameserver $it\n".toByteArray(Charsets.US_ASCII)) }
                config.finishWrite(output)
            } catch (failure: Exception) {
                config.failWrite(output)
                throw failure
            }
        }

        writeDns(connectivity.activeNetwork?.let(connectivity::getLinkProperties))
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                runCatching { writeDns(linkProperties) }
                    .onFailure { android.util.Log.w("NarutamaRuntime", "Could not update agent DNS configuration", it) }
            }
        })
        dnsCallbackRegistered = true
    }

    private fun preparePayload(
        nativeDir: File,
        onProgress: (RuntimeStartupProgress) -> Unit
    ): File {
        val assets = context.assets
        val version = assets.open("narutama-embedded/version").bufferedReader().use { it.readText().trim() }
        require(version.matches(Regex("[0-9a-f]{64}")))
        val root = File(context.filesDir, "embedded-toolchain/$version")
        val ready = root.resolve(".ready")
        if (!ready.isFile) {
            val payloadBytes = runCatching { assets.openFd("narutama-embedded/payload.zip").use { it.length } }.getOrDefault(0L)
            val estimatedUnpackedBytes = if (payloadBytes > 0L) (payloadBytes * 19L) / 10L else 600L * 1024L * 1024L
            val estimatedTotalMiB = (estimatedUnpackedBytes / (1024L * 1024L)).coerceAtLeast(1L)
            val availableBytes = StatFs(context.filesDir.absolutePath).availableBytes
            val minRequiredBytes = estimatedUnpackedBytes + 256L * 1024L * 1024L
            if (availableBytes < minRequiredBytes) {
                val freeMiB = availableBytes / (1024L * 1024L)
                val needMiB = minRequiredBytes / (1024L * 1024L)
                error("Insufficient storage to unpack Android build runtime ($freeMiB MiB free; ~$needMiB MiB required). Free up space and retry.")
            }

            onProgress(
                RuntimeStartupProgress(
                    phaseTitle = "Unpacking ARM64 Toolchain",
                    detail = "First-run one-time extraction (~$estimatedTotalMiB MiB)",
                    progressFraction = 0.08f,
                    extractedMiB = 0L,
                    estimatedTotalMiB = estimatedTotalMiB
                )
            )
            root.mkdirs()
            var extractedBytes = 0L
            var lastReportedBytes = 0L
            val buf = ByteArray(128 * 1024)
            ZipInputStream(assets.open("narutama-embedded/payload.zip").buffered(128 * 1024)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val destination = resolve(root, entry.name)
                    if (entry.isDirectory) destination.mkdirs()
                    else {
                        destination.parentFile?.mkdirs()
                        try {
                            destination.outputStream().use { out ->
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    extractedBytes += n
                                }
                            }
                        } catch (failure: java.io.IOException) {
                            throw java.io.IOException("Could not extract bundled runtime entry ${entry.name}", failure)
                        }
                    }
                    zip.closeEntry()
                    if (extractedBytes - lastReportedBytes >= 8L * 1024L * 1024L) {
                        lastReportedBytes = extractedBytes
                        val extractedMiB = extractedBytes / (1024L * 1024L)
                        val phaseLabel = when {
                            entry.name.startsWith("jdk/") || entry.name.startsWith("jdks/") -> "Extracting OpenJDK 17"
                            entry.name.startsWith("gradle/") -> "Extracting Gradle 9.1"
                            entry.name.startsWith("sdk/") -> "Extracting Android SDK 36"
                            entry.name.startsWith("maven/") -> "Seeding Offline Maven Cache"
                            else -> "Unpacking ARM64 Runtime"
                        }
                        val frac = (0.08f + 0.78f * (extractedBytes.toFloat() / estimatedUnpackedBytes.toFloat())).coerceIn(0.08f, 0.86f)
                        onProgress(
                            RuntimeStartupProgress(
                                phaseTitle = phaseLabel,
                                detail = entry.name.substringBefore('/') + " · $extractedMiB / ~$estimatedTotalMiB MiB",
                                progressFraction = frac,
                                extractedMiB = extractedMiB,
                                estimatedTotalMiB = estimatedTotalMiB
                            )
                        )
                    }
                }
            }
        }
        onProgress(RuntimeStartupProgress("Linking 16 KB Native Tools", "Mapping verified ARM64 executables from nativeLibraryDir", 0.90f))
        assets.open("narutama-embedded/native.tsv").bufferedReader().useLines { lines ->
            lines.filter(String::isNotBlank).forEach { line ->
                val (kind, destination, packagedFile) = line.split('\t', limit = 3)
                require(packagedFile.matches(Regex("lib[A-Za-z0-9_.+-]+\\.so")))
                val source = nativeDir.resolve(packagedFile)
                check(source.isFile) { "Missing bundled library $packagedFile" }
                val output = resolve(root, destination)
                output.parentFile?.mkdirs()
                when (kind) {
                    "file" -> if (!ready.isFile) {
                        Files.deleteIfExists(output.toPath())
                        output.outputStream().use { stream ->
                            check(output.setReadOnly())
                            source.inputStream().use { input -> input.copyTo(stream) }
                        }
                    }
                    "exec" -> {
                        Files.deleteIfExists(output.toPath())
                        Os.symlink(source.path, output.path)
                    }
                    else -> error("Unknown bundled runtime entry $kind")
                }
            }
        }
        ready.writeText(version)
        return root
    }

    private fun resolve(root: File, path: String): File {
        require(!path.startsWith('/') && '\\' !in path) { "Invalid bundled runtime path" }
        val normalized = root.toPath().resolve(path).normalize()
        require(normalized.startsWith(root.toPath()) && normalized != root.toPath())
        return normalized.toFile()
    }
}

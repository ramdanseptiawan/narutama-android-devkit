package id.narutama.devkit

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.system.Os
import android.util.AtomicFile
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

internal class EmbeddedRuntime(private val context: Context) {
    private val startLock = Mutex()
    private val home = File(context.filesDir, "embedded-devkit")
    private var process: Process? = null
    private var dnsCallbackRegistered = false

    suspend fun ensureStarted(backend: RuntimeBackend) = withContext(Dispatchers.IO) {
        startLock.withLock {
            if (process?.isAlive == true || existingBridgeIsReady(backend)) return@withLock
            require("arm64-v8a" in Build.SUPPORTED_ABIS) { "The bundled runtime requires ARM64." }
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            val root = preparePayload(nativeDir)
            restoreCachedSdkPackages(root)
            val state = File(home, "state").apply { mkdirs() }
            val pairing = File(state, "pairing/current_pair.json")
            Files.deleteIfExists(pairing.toPath())
            val cache = File(context.cacheDir, "embedded-builds").apply { mkdirs() }
            val resolverConfig = state.resolve("resolv.conf")
            if (root.resolve("agents/inventory.json").isFile) trackDnsServers(resolverConfig)
            val javaHome = root.resolve("jdk")
            val pythonHome = root.resolve("python")
            val python = nativeDir.resolve("libnarutama_python.so")
            val daemon = ProcessBuilder(
                python.path, "-B", root.resolve("devkitd.py").path,
                "--home", home.path, "--port", "0", "--embedded"
            ).directory(home).redirectErrorStream(true).redirectOutput(state.resolve("bridge.log"))
            daemon.environment().apply {
                put("HOME", home.path)
                put("TMPDIR", cache.path)
                put("PYTHONHOME", pythonHome.path)
                put("JAVA_HOME", javaHome.path)
                put("ANDROID_HOME", root.resolve("sdk").path)
                put("PATH", listOf(root.resolve("bin").path, javaHome.resolve("bin").path, "/system/bin").joinToString(":"))
                put("SHELL", root.resolve("bin/bash").path)
                put("LD_LIBRARY_PATH", listOf(root.resolve("lib"), pythonHome.resolve("lib"), javaHome.resolve("lib"),
                    javaHome.resolve("lib/server"), nativeDir).joinToString(":"))
                put("NARUTAMA_GRADLE_LAUNCHER", root.resolve("gradle/lib/gradle-gradle-cli-main-9.1.0.jar").path)
                put("NARUTAMA_MAVEN_REPO", root.resolve("maven").path)
                put("NARUTAMA_AAPT2", root.resolve("sdk/build-tools/36.0.0/aapt2").path)
                put("NARUTAMA_BUNDLED_TOOLS", root.resolve("bin").path)
                put("NARUTAMA_RESOLV_CONF", resolverConfig.path)
                put("SSL_CERT_FILE", root.resolve("ca-certificates.crt").path)
                put("NODE_EXTRA_CA_CERTS", root.resolve("ca-certificates.crt").path)
                put("OPENSSL_CONF", "/dev/null")
                put("GIT_SSL_CAINFO", root.resolve("ca-certificates.crt").path)
                put("GIT_EXEC_PATH", root.resolve("git/libexec").path)
                put("GIT_CONFIG_NOSYSTEM", "1")
                put("GIT_ATTR_NOSYSTEM", "1")
                put("GIT_TEMPLATE_DIR", home.resolve("git-template").apply { mkdirs() }.path)
            }
            val child = daemon.start()
            try {
                val info = withTimeout(15_000) {
                    while (!pairing.isFile) {
                        check(child.isAlive) { "The bundled runtime stopped during startup." }
                        delay(100)
                    }
                    JSONObject(pairing.readText())
                }
                backend.pairWithBridge(
                    info.getString("endpoint"), info.getString("certSha256"), info.getString("oneTimeSecret")
                )
                process = child
            } catch (failure: Exception) {
                child.destroyForcibly()
                throw failure
            }
        }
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

    private suspend fun existingBridgeIsReady(backend: RuntimeBackend): Boolean = try {
        backend.capabilities().runtimeMode == RuntimeMode.STANDALONE_RND
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        false
    }

    private fun preparePayload(nativeDir: File): File {
        val assets = context.assets
        val version = assets.open("narutama-embedded/version").bufferedReader().use { it.readText().trim() }
        require(version.matches(Regex("[0-9a-f]{64}")))
        val root = File(context.filesDir, "embedded-toolchain/$version")
        val ready = root.resolve(".ready")
        if (!ready.isFile) {
            root.mkdirs()
            ZipInputStream(assets.open("narutama-embedded/payload.zip").buffered(128 * 1024)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val destination = resolve(root, entry.name)
                    if (entry.isDirectory) destination.mkdirs()
                    else {
                        destination.parentFile?.mkdirs()
                        try {
                            destination.outputStream().use { zip.copyTo(it, 128 * 1024) }
                        } catch (failure: java.io.IOException) {
                            throw java.io.IOException("Could not extract bundled runtime entry ${entry.name}", failure)
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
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

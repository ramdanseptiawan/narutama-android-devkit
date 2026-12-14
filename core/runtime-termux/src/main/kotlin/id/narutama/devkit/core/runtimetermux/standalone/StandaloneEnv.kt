package id.narutama.devkit.core.runtimetermux.standalone

import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit

data class StandaloneRuntimeConfig(
    val homeDir: File,
    val toolchainRoot: File,
    val nativeDir: File,
    val env: Map<String, String>
) {
    val projectsDir: File get() = File(homeDir, "projects").apply { mkdirs() }
    val stateDir: File get() = File(homeDir, "state").apply { mkdirs() }
    val gradleHomeDir: File get() = File(homeDir, "cache/gradle").apply { mkdirs() }
    val localMavenCacheDir: File get() = File(homeDir, "cache/maven").apply { mkdirs() }
    val buildModelsDir: File get() = File(stateDir, "build-models").apply { mkdirs() }
    val artifactsCacheDir: File get() = File(stateDir, "artifacts").apply { mkdirs() }
    val sdkDir: File get() = File(env["ANDROID_HOME"] ?: File(toolchainRoot, "sdk").path)
    val javaHomeDir: File get() = File(env["JAVA_HOME"] ?: File(toolchainRoot, "jdk").path)
    val bundledMavenDir: File get() = File(env["NARUTAMA_MAVEN_REPO"] ?: File(toolchainRoot, "maven").path)
    val gradleLauncherJar: File get() = File(env["NARUTAMA_GRADLE_LAUNCHER"] ?: File(toolchainRoot, "gradle/lib/gradle-gradle-cli-main-9.1.0.jar").path)
    val aapt2Binary: File get() = File(env["NARUTAMA_AAPT2"] ?: File(sdkDir, "build-tools/36.0.0/aapt2").path)
    val bashBinary: File get() = File(env["SHELL"] ?: File(toolchainRoot, "bin/bash").path)
    val gitBinary: File get() = File(toolchainRoot, "bin/git")
}

internal object StandaloneUtils {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun revHex(bytes: ByteArray): String = sha256Hex(bytes).take(16)

    fun gradleProperty(file: File, key: String): String? {
        if (!file.isFile) return null
        val props = Properties()
        return runCatching {
            file.inputStream().use { props.load(it) }
            props.getProperty(key)
        }.getOrNull()
    }

    fun bundledBuildJdks(config: StandaloneRuntimeConfig): Map<Int, File> {
        val result = linkedMapOf<Int, File>()
        val candidates = buildList {
            add(config.javaHomeDir)
            File(config.toolchainRoot, "jdks").listFiles()?.sortedBy { it.name }?.let(::addAll)
        }
        for (home in candidates) {
            if (!File(home, "bin/java").exists() || !File(home, "lib/server/libjvm.so").exists()) continue
            val version = gradleProperty(File(home, "release"), "JAVA_VERSION")
            val match = Regex("^\"?(\\d+)").find(version ?: if (home == config.javaHomeDir) "17" else "")
            val major = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (major != null && major !in result) {
                result[major] = home
            }
        }
        return result
    }

    fun probeCommand(argv: List<String>, env: Map<String, String>, timeoutSec: Long = 6): Pair<Boolean, String> {
        return runCatching {
            val pb = ProcessBuilder(argv).redirectErrorStream(true)
            pb.environment().putAll(env)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return false to "timeout"
            }
            val firstLine = out.trim().lineSequence().firstOrNull()?.take(96).orEmpty()
            (proc.exitValue() == 0) to (firstLine.ifBlank { "ok" })
        }.getOrElse { false to (it.message?.take(80) ?: "error") }
    }

    fun runCommand(
        argv: List<String>,
        cwd: File,
        env: Map<String, String>,
        timeoutSec: Long = 120
    ): Triple<Int, String, String> {
        val pb = ProcessBuilder(argv).directory(cwd)
        pb.environment().putAll(env)
        val proc = pb.start()
        val stdout = proc.inputStream.bufferedReader().readText()
        val stderr = proc.errorStream.bufferedReader().readText()
        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return Triple(124, stdout, "$stderr\nCommand timed out.")
        }
        return Triple(proc.exitValue(), stdout, stderr)
    }

    fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
                total += f.length()
            }
        }
        return total
    }

    fun clearDirectoryContents(dir: File): Long {
        if (!dir.isDirectory) {
            dir.mkdirs()
            return 0L
        }
        val bytes = dirSizeBytes(dir)
        dir.listFiles().orEmpty().forEach { child ->
            runCatching {
                if (java.nio.file.Files.isSymbolicLink(child.toPath())) {
                    child.delete()
                } else {
                    child.deleteRecursively()
                }
            }
        }
        return bytes
    }

    fun isOfflineCacheMissLine(line: String): Boolean {
        val low = line.lowercase()
        return ("available for offline mode" in low && "cached" in low) ||
            ("no cached version" in low && "offline" in low) ||
            ("no cached resource" in low && "offline" in low) ||
            ("cannot download" in low && "offline" in low) ||
            "could not resolve all files for configuration" in low ||
            "could not resolve all dependencies for configuration" in low ||
            "could not resolve all artifacts for configuration" in low ||
            "was not found in any of the following sources" in low ||
            ("plugin [" in low && "was not found" in low)
    }
}

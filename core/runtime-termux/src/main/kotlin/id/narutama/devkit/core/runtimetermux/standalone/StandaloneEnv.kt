package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.common.Sha256Hasher
import java.io.File
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

data class StandaloneRuntimeConfig(
    val homeDir: File,
    val toolchainRoot: File,
    val nativeDir: File,
    val env: Map<String, String>
) {
    val projectsDir: File get() = File(homeDir, "projects").apply { mkdirs() }
    val importsDir: File get() = File(homeDir, "imports").apply { mkdirs() }
    val stateDir: File get() = File(homeDir, "state").apply { mkdirs() }
    val gradleHomeDir: File get() = File(homeDir, "cache/gradle").apply { mkdirs() }
    // Gradle checks old daemon Java homes before starting a new daemon.
    // Isolate each payload's registry while keeping dependency caches shared.
    internal val daemonRegistryArg: String
        get() = "-Dorg.gradle.daemon.registry.base=${gradleHomeDir.canonicalSpaceSafe().resolve("daemon/${toolchainRoot.name}")}"
    val localMavenCacheDir: File get() = File(homeDir, "cache/maven").apply { mkdirs() }
    val buildModelsDir: File get() = File(stateDir, "build-models").apply { mkdirs() }
    val artifactsCacheDir: File get() = File(stateDir, "artifacts").apply { mkdirs() }
    val sdkDir: File get() = File(env["ANDROID_HOME"] ?: File(toolchainRoot, "sdk").path)
    val javaHomeDir: File get() = File(env["JAVA_HOME"] ?: File(toolchainRoot, "jdk").path).canonicalSpaceSafe()
    val bundledMavenDir: File get() = File(env["NARUTAMA_MAVEN_REPO"] ?: File(toolchainRoot, "maven").path)
    val gradleLauncherJar: File
        get() = File(
            env["NARUTAMA_GRADLE_LAUNCHER"]
                ?: File(toolchainRoot, "gradle/lib/gradle-gradle-cli-main-9.1.0.jar").path
        )
    val aapt2Binary: File get() = File(env["NARUTAMA_AAPT2"] ?: File(sdkDir, "build-tools/36.0.0/aapt2").path)
    val bashBinary: File get() = File(env["SHELL"] ?: File(toolchainRoot, "bin/bash").path)
    val gitBinary: File get() = File(toolchainRoot, "bin/git")
}

internal fun File.canonicalSpaceSafe(): File = runCatching { canonicalFile }.getOrDefault(absoluteFile)

internal object StandaloneUtils {
    fun gitAuthenticationRequired(stderr: String): Boolean = stderr.lineSequence().any { line ->
        line.startsWith("fatal: could not read Username for ") ||
            line.startsWith("fatal: Authentication failed for ") ||
            line.startsWith("remote: HTTP Basic: Access denied")
    }

    private val JVM_ARGS_TOKEN_REGEX = Regex("""(?:[^\s"']|"[^"]*"|'[^']*')+""")
    private val JAVA_MAJOR_REGEX = Regex("^\"?(\\d+)")

    fun sha256Hex(bytes: ByteArray): String = Sha256Hasher.sha256Hex(bytes)

    fun revHex(file: File): String = Sha256Hasher.sha256Hex(file).take(16)

    fun revHex(bytes: ByteArray): String = sha256Hex(bytes).take(16)

    fun gradleProperty(file: File, key: String): String? {
        if (!file.isFile) return null
        val props = Properties()
        return runCatching {
            file.inputStream().use { props.load(it) }
            props.getProperty(key)
        }.getOrNull()
    }

    fun isValidJavaHome(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        return File(dir, "bin/java").isFile && File(dir, "lib/server/libjvm.so").isFile
    }

    fun bundledBuildJdks(config: StandaloneRuntimeConfig): Map<Int, File> {
        val result = linkedMapOf<Int, File>()
        val primaryCanonical = config.javaHomeDir.canonicalSpaceSafe()
        for (candidate in BundledJdk.homes(config.toolchainRoot)) {
            val home = candidate.canonicalSpaceSafe()
            if (Files.isSymbolicLink(home.resolve("bin").toPath())) continue
            if (!isValidJavaHome(home)) continue
            val version = gradleProperty(File(home, "release"), "JAVA_VERSION")
            val match = JAVA_MAJOR_REGEX.find(version ?: if (home == primaryCanonical) "17" else "")
            val major = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (major != null && major !in result) {
                result[major] = home
            }
        }
        return result
    }

    /**
     * Merges user/project `org.gradle.jvmargs` safely while enforcing Narutama's memory budget
     * and stripping host-specific flags (`-Xmx`, `-server`, `-client`, stale `-Dorg.gradle.java.home`).
     */
    fun gradleJvmArgs(projectRoot: File, gradleHomeDir: File, maxHeapMiB: Int): String {
        val configured = gradleProperty(File(gradleHomeDir, "gradle.properties"), "org.gradle.jvmargs")
            ?: gradleProperty(File(projectRoot, "gradle.properties"), "org.gradle.jvmargs")
            .orEmpty()
        val retained = JVM_ARGS_TOKEN_REGEX.findAll(configured)
            .map { it.value }
            .filterNot { token ->
                val clean = token.trim('"', '\'')
                clean.startsWith("-Xmx") ||
                    clean == "-server" ||
                    clean == "-client" ||
                    clean.startsWith("-Dorg.gradle.java.home=")
            }
            .toMutableList()
        if (retained.none { it.trim('"', '\'').startsWith("-Dfile.encoding=") }) {
            retained += "-Dfile.encoding=UTF-8"
        }
        return buildList {
            add("-Xmx${maxHeapMiB}m")
            addAll(retained)
        }.joinToString(" ")
    }

    /**
     * Removes invalid desktop/host `java.home` entries from `<project>/.gradle/config.properties`
     * (e.g. Android Studio `#GRADLE_LOCAL_JAVA_HOME` paths committed to Git) so Gradle never fails
     * with `The supplied javaHome seems to be invalid` on device.
     */
    fun sanitizeLocalGradleConfig(projectRoot: File) {
        val localConfig = File(projectRoot, ".gradle/config.properties")
        if (!localConfig.isFile) return
        runCatching {
            val props = Properties()
            localConfig.inputStream().use(props::load)
            val configuredHome = props.getProperty("java.home")?.trim() ?: return
            if (configuredHome.isEmpty() || !isValidJavaHome(File(configuredHome))) {
                props.remove("java.home")
                if (props.isEmpty) {
                    localConfig.delete()
                } else {
                    localConfig.outputStream().use { props.store(it, null) }
                }
            }
        }
    }

    private val androidProcessVariables = setOf(
        "ANDROID_ROOT", "ANDROID_DATA", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT",
        "ANDROID_RUNTIME_ROOT", "ANDROID_TZDATA_ROOT", "BOOTCLASSPATH",
        "DEX2OATBOOTCLASSPATH", "SYSTEMSERVERCLASSPATH"
    )

    fun processBuilder(argv: List<String>, env: Map<String, String>): ProcessBuilder =
        ProcessBuilder(argv).apply {
            environment().keys.retainAll(androidProcessVariables)
            environment().putAll(env)
        }

    fun probeCommand(argv: List<String>, env: Map<String, String>, timeoutSec: Long = 6): Pair<Boolean, String> {
        return runCatching {
            val pb = processBuilder(argv, env).redirectErrorStream(true)
            val proc = pb.start()
            proc.outputStream.close()
            val outputRef = AtomicReference("")
            val reader = thread(start = true, isDaemon = true, name = "narutama-probe-out") {
                runCatching { proc.inputStream.bufferedReader().use { it.readText() } }
                    .onSuccess(outputRef::set)
            }
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                reader.join(500)
                return false to "timeout"
            }
            reader.join(1_000)
            val firstLine = outputRef.get().trim().lineSequence().firstOrNull()?.take(96).orEmpty()
            (proc.exitValue() == 0) to firstLine.ifBlank { "ok" }
        }.getOrElse { false to (it.message?.take(80) ?: "error") }
    }

    fun runCommand(
        argv: List<String>,
        cwd: File,
        env: Map<String, String>,
        timeoutSec: Long = 120,
        stdinBytes: ByteArray? = null
    ): Triple<Int, String, String> {
        val pb = processBuilder(argv, env).directory(cwd)
        val proc = pb.start()
        val stdoutRef = AtomicReference("")
        val stderrRef = AtomicReference("")
        val outThread = thread(start = true, isDaemon = true, name = "narutama-cmd-stdout") {
            runCatching { proc.inputStream.bufferedReader().use { it.readText() } }
                .onSuccess(stdoutRef::set)
        }
        val errThread = thread(start = true, isDaemon = true, name = "narutama-cmd-stderr") {
            runCatching { proc.errorStream.bufferedReader().use { it.readText() } }
                .onSuccess(stderrRef::set)
        }
        runCatching {
            proc.outputStream.use { out ->
                if (stdinBytes != null && stdinBytes.isNotEmpty()) {
                    out.write(stdinBytes)
                    out.flush()
                }
            }
        }
        val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            outThread.join(500)
            errThread.join(500)
            val err = stderrRef.get()
            return Triple(124, stdoutRef.get(), if (err.isBlank()) "Command timed out." else "$err\nCommand timed out.")
        }
        outThread.join(2_000)
        errThread.join(2_000)
        return Triple(proc.exitValue(), stdoutRef.get(), stderrRef.get())
    }

    fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile && !Files.isSymbolicLink(f.toPath())) {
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
                if (Files.isSymbolicLink(child.toPath())) {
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

    private val APP_ID_VALIDATE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val APP_NAME_XML_REGEX = Regex("""<string\s+name\s*=\s*["']app_name["'][^>]*>([^<]+)</string>""")

    fun detectWorkspaceIdentity(root: File): Pair<String?, String> {
        val canonicalRoot = root.canonicalSpaceSafe()
        fun readSafe(file: File): String {
            val resolved = file.canonicalSpaceSafe()
            if (!resolved.isFile || resolved.length() > 2 * 1024 * 1024L) return ""
            if (resolved != canonicalRoot && !resolved.path.startsWith(canonicalRoot.path + File.separator)) return ""
            return runCatching { resolved.readText(Charsets.UTF_8) }.getOrDefault("")
        }
        fun extractLiteral(text: String, key: String): String? {
            val pattern = Regex("""(?m)(?:^|[;{}])[ \t]*${Regex.escape(key)}[ \t]*(?:=[ \t]*)?(['"])([^\r\n]*?)\1""")
            val value = pattern.find(text)?.groupValues?.getOrNull(2)?.trim() ?: return null
            return value.takeIf { it.isNotEmpty() && '$' !in it }
        }

        val settings = readSafe(File(canonicalRoot, "settings.gradle.kts"))
            .ifEmpty { readSafe(File(canonicalRoot, "settings.gradle")) }
        var detectedName = extractLiteral(settings, "rootProject.name")

        val moduleDirs = buildList {
            add(File(canonicalRoot, "app"))
            add(canonicalRoot)
            canonicalRoot.listFiles()
                ?.filter { it.isDirectory && it.name != "app" && !it.name.startsWith(".") }
                ?.sortedBy { it.name }
                ?.let(::addAll)
        }
        for (module in moduleDirs) {
            val buildText = readSafe(File(module, "build.gradle.kts"))
                .ifEmpty { readSafe(File(module, "build.gradle")) }
            if (buildText.isEmpty()) continue
            var appId = extractLiteral(buildText, "applicationId")
            if (appId == null && "com.android.application" !in buildText) continue
            appId = (appId ?: extractLiteral(buildText, "namespace")).orEmpty()
            if (!APP_ID_VALIDATE_REGEX.matches(appId)) {
                appId = ""
            }
            if (detectedName.isNullOrBlank()) {
                val stringsXml = readSafe(File(module, "src/main/res/values/strings.xml"))
                detectedName = APP_NAME_XML_REGEX.find(stringsXml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            }
            return detectedName to appId
        }
        return detectedName to ""
    }
}

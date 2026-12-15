package id.narutama.devkit.core.runtimetermux.lsp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

enum class LspLifecycleState(val label: String) {
    DISABLED("Disabled"),
    INELIGIBLE_LOW_RAM("Tier 1 Only (<8 GB RAM)"),
    STOPPED("Stopped"),
    STARTING("Starting"),
    RUNNING("Running (-Xmx512m)"),
    SUSPENDED_FOR_BUILD("Paused (Gradle Build Active)")
}

data class LspLocationResult(
    val uri: String,
    val line: Int,
    val character: Int
)

/**
 * Tier 2 Out-of-Process Memory-Capped LSP Client & Lifecycle Governor (prd.md IDE-08; architecture.md §8.2).
 *
 * - Strictly gated to devices with >= 8 GB RAM ([MIN_RAM_MIB_FOR_LSP] = 7680 MiB).
 * - Enforces `-Xmx512m` cap on the child JVM/LSP process.
 * - Automatically suspends/stops when [suspendForBuild] or [onTrimMemoryCritical] is invoked
 *   so Gradle builds never compete with LSP for foreground RAM or trigger Android's LMK.
 */
class LightweightLspManager(
    private val totalRamMiB: Long,
    private val maxHeapMiB: Int = DEFAULT_LSP_HEAP_MIB,
    private val processStarter: (command: List<String>, workDir: File) -> Process = { cmd, dir ->
        ProcessBuilder(cmd).directory(dir).start()
    }
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val requestIdGen = AtomicInteger(1)

    @Volatile
    var state: LspLifecycleState = if (isDeviceEligible) LspLifecycleState.STOPPED else LspLifecycleState.INELIGIBLE_LOW_RAM
        private set

    private var process: Process? = null
    private var lastCommand: List<String>? = null
    private var lastWorkspaceRoot: File? = null
    private var pausedByBuild: Boolean = false

    val isDeviceEligible: Boolean
        get() = totalRamMiB >= MIN_RAM_MIB_FOR_LSP

    fun buildLaunchCommand(javaBinary: File, lspJar: File): List<String> = listOf(
        javaBinary.absolutePath,
        "-Xmx${maxHeapMiB.coerceAtMost(MAX_ALLOWED_HEAP_MIB)}m",
        "-XX:+UseSerialGC",
        "-jar",
        lspJar.absolutePath
    )

    @Synchronized
    fun start(command: List<String>, workspaceRoot: File): Boolean {
        if (!isDeviceEligible) {
            state = LspLifecycleState.INELIGIBLE_LOW_RAM
            return false
        }
        if (state == LspLifecycleState.SUSPENDED_FOR_BUILD) {
            lastCommand = command
            lastWorkspaceRoot = workspaceRoot
            return false
        }
        stopInternal()
        lastCommand = command
        lastWorkspaceRoot = workspaceRoot
        state = LspLifecycleState.STARTING
        return runCatching {
            val proc = processStarter(command, workspaceRoot)
            process = proc
            sendJsonRpcMessage(
                proc.outputStream,
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestIdGen.getAndIncrement())
                    put("method", "initialize")
                    put("params", buildJsonObject {
                        put("rootUri", workspaceRoot.toURI().toString())
                        put("capabilities", buildJsonObject {})
                    })
                }.toString()
            )
            state = LspLifecycleState.RUNNING
            true
        }.getOrElse {
            stopInternal()
            state = LspLifecycleState.STOPPED
            false
        }
    }

    /**
     * Called by `StandaloneBuildEngine` whenever a Gradle build starts so the LSP process
     * immediately releases heap before Gradle allocates workers.
     */
    @Synchronized
    fun suspendForBuild() {
        if (state == LspLifecycleState.RUNNING || state == LspLifecycleState.STARTING) {
            pausedByBuild = true
            stopInternal()
            state = LspLifecycleState.SUSPENDED_FOR_BUILD
        }
    }

    /**
     * Called when the Gradle build finishes to restore LSP if it was paused for the build.
     */
    @Synchronized
    fun resumeAfterBuild() {
        if (!pausedByBuild) return
        pausedByBuild = false
        val cmd = lastCommand
        val root = lastWorkspaceRoot
        state = LspLifecycleState.STOPPED
        if (cmd != null && root != null && isDeviceEligible) {
            start(cmd, root)
        }
    }

    /**
     * Called on `ComponentCallbacks2.onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)`.
     */
    @Synchronized
    fun onTrimMemoryCritical() {
        pausedByBuild = false
        stopInternal()
        state = LspLifecycleState.STOPPED
    }

    @Synchronized
    fun stop() {
        pausedByBuild = false
        stopInternal()
        state = if (isDeviceEligible) LspLifecycleState.STOPPED else LspLifecycleState.INELIGIBLE_LOW_RAM
    }

    private fun stopInternal() {
        val proc = process ?: return
        process = null
        runCatching {
            sendJsonRpcMessage(
                proc.outputStream,
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestIdGen.getAndIncrement())
                    put("method", "shutdown")
                }.toString()
            )
        }
        runCatching { proc.destroy() }
    }

    fun parseDefinitionResponse(rawJson: String): List<LspLocationResult> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val result = root["result"] ?: return emptyList()
        val items: List<JsonObject> = when {
            result is JsonObject -> listOf(result)
            else -> runCatching { result.jsonArray.mapNotNull { it as? JsonObject } }.getOrDefault(emptyList())
        }
        return items.mapNotNull { loc ->
            val uri = loc["uri"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val range = loc["range"] as? JsonObject ?: return@mapNotNull null
            val start = range["start"] as? JsonObject ?: return@mapNotNull null
            val line = start["line"]?.jsonPrimitive?.intOrNull ?: 0
            val char = start["character"]?.jsonPrimitive?.intOrNull ?: 0
            LspLocationResult(uri = uri, line = line + 1, character = char + 1)
        }
    }

    companion object {
        const val MIN_RAM_MIB_FOR_LSP = 7680L
        const val DEFAULT_LSP_HEAP_MIB = 512
        const val MAX_ALLOWED_HEAP_MIB = 512

        fun frameLspMessage(jsonPayload: String): ByteArray {
            val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
            val header = "Content-Length: ${bytes.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
            return header + bytes
        }

        fun sendJsonRpcMessage(output: OutputStream, jsonPayload: String) {
            output.write(frameLspMessage(jsonPayload))
            output.flush()
        }

        fun readJsonRpcMessage(input: BufferedInputStream): String? {
            var contentLength = -1
            while (true) {
                val line = readAsciiLine(input) ?: return null
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: -1
                }
            }
            if (contentLength <= 0) return null
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val n = input.read(buf, offset, contentLength - offset)
                if (n <= 0) break
                offset += n
            }
            return String(buf, 0, offset, Charsets.UTF_8)
        }

        private fun readAsciiLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.US_ASCII.name())
                if (b == '\n'.code) {
                    val s = out.toString(Charsets.US_ASCII.name())
                    return s.removeSuffix("\r")
                }
                out.write(b)
            }
        }
    }
}

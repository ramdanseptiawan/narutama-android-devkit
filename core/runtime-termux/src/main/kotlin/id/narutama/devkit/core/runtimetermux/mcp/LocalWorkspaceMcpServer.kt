package id.narutama.devkit.core.runtimetermux.mcp

import id.narutama.devkit.core.common.SecretRedactor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class McpProjectModelSnapshot(
    val displayName: String,
    val packageName: String,
    val profileId: String,
    val modules: List<String> = listOf(":app"),
    val variants: List<String> = listOf("debug", "release"),
    val compileSdk: Int = 36,
    val gradleVersion: String = "9.1.0"
)

data class McpBuildDiagnosticItem(
    val file: String?,
    val line: Int?,
    val column: Int?,
    val category: String,
    val summary: String,
    val excerpt: String
)

data class McpGitStatusSnapshot(
    val branch: String,
    val modifiedPaths: List<String>,
    val stagedPaths: List<String>,
    val untrackedPaths: List<String>
)

interface LocalWorkspaceMcpContextProvider {
    fun getProjectModel(): McpProjectModelSnapshot?
    fun getBuildDiagnostics(): List<McpBuildDiagnosticItem>
    fun getLogcatErrors(limit: Int = 40): List<String>
    fun getGitStatus(): McpGitStatusSnapshot?
    fun createCheckpoint(label: String?): String
}

data class LocalMcpEndpointInfo(
    val url: String,
    val bearerToken: String,
    val active: Boolean,
    val exposedTools: List<String>
)

/**
 * Opt-in local MCP / ACP JSON-RPC 2.0 Workspace Broker (prd.md IDE-07; architecture.md §10.3).
 *
 * Security invariants:
 * - Binds strictly to loopback (`127.0.0.1`) on an ephemeral OS-assigned port.
 * - Requires a per-session 256-bit Bearer token verified in constant time.
 * - Redacts all outgoing diagnostic, logcat, and status strings via [SecretRedactor].
 */
class LocalWorkspaceMcpServer(
    private val provider: LocalWorkspaceMcpContextProvider
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    @Volatile
    var bearerToken: String = generateEphemeralToken()
        private set

    val isRunning: Boolean get() = running.get()

    val port: Int get() = serverSocket?.localPort ?: -1

    val endpointInfo: LocalMcpEndpointInfo
        get() = LocalMcpEndpointInfo(
            url = if (isRunning && port > 0) "http://127.0.0.1:$port/mcp" else "",
            bearerToken = if (isRunning) bearerToken else "",
            active = isRunning,
            exposedTools = EXPOSED_TOOLS
        )

    @Synchronized
    fun start(): LocalMcpEndpointInfo {
        if (running.get()) return endpointInfo
        bearerToken = generateEphemeralToken()
        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        workerPool = Executors.newFixedThreadPool(4) { runnable ->
            Thread(runnable, "narutama-mcp-worker").apply { isDaemon = true }
        }
        running.set(true)
        acceptThread = Thread({
            while (running.get() && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    workerPool?.execute { handleClient(client) }
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    // Keep accepting loopback MCP requests
                }
            }
        }, "narutama-mcp-accept").apply {
            isDaemon = true
            start()
        }
        return endpointInfo
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread = null
    }

    fun childEnvironmentVariables(): Map<String, String> {
        val info = endpointInfo
        if (!info.active) return emptyMap()
        return mapOf(
            "NARUTAMA_MCP_URL" to info.url,
            "NARUTAMA_MCP_TOKEN" to info.bearerToken,
            "NARUTAMA_ACP_ENABLED" to "1"
        )
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 5_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeHttp(output, 400, "Bad Request", """{"error":"malformed request"}""")
                return
            }
            val method = parts[0]

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            if (method == "GET") {
                writeHttp(output, 200, "OK", """{"status":"ok","protocol":"mcp","version":"2024-11-05"}""")
                return
            }
            if (method != "POST") {
                writeHttp(output, 405, "Method Not Allowed", """{"error":"method not allowed"}""")
                return
            }

            val authHeader = headers["authorization"].orEmpty()
            val expectedAuth = "Bearer $bearerToken"
            if (!MessageDigest.isEqual(authHeader.toByteArray(Charsets.UTF_8), expectedAuth.toByteArray(Charsets.UTF_8))) {
                writeHttp(output, 401, "Unauthorized", """{"error":"invalid or missing bearer token"}""")
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bodyBytes, offset, contentLength - offset)
                if (read <= 0) break
                offset += read
            }
            val rawBody = String(bodyBytes, 0, offset, Charsets.UTF_8)
            val responseJson = handleJsonRpc(rawBody)
            writeHttp(output, 200, "OK", responseJson)
        }
    }

    fun handleJsonRpc(rawJson: String): String {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return jsonRpcError(null, -32700, "Parse error")
        val id = root["id"]
        val method = root["method"]?.jsonPrimitive?.content.orEmpty()
        val params = root["params"] as? JsonObject

        return when (method) {
            "initialize" -> jsonRpcResult(
                id,
                buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", buildJsonObject {
                        put("tools", buildJsonObject { put("listChanged", false) })
                    })
                    put("serverInfo", buildJsonObject {
                        put("name", "narutama-workspace-mcp")
                        put("version", "1.3.0")
                    })
                }
            )
            "tools/list" -> jsonRpcResult(
                id,
                buildJsonObject {
                    put("tools", buildToolsCatalog())
                }
            )
            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.content.orEmpty()
                val toolArgs = params?.get("arguments") as? JsonObject
                val textPayload = executeTool(toolName, toolArgs)
                    ?: return jsonRpcError(id, -32601, "Unknown MCP tool: $toolName")
                val redacted = SecretRedactor.redact(textPayload)
                jsonRpcResult(
                    id,
                    buildJsonObject {
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", redacted)
                            })
                        })
                        put("isError", false)
                    }
                )
            }
            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
    }

    private fun executeTool(name: String, args: JsonObject?): String? = when (name) {
        TOOL_PROJECT_MODEL -> {
            val model = provider.getProjectModel()
            if (model == null) {
                """{"activeProject":null}"""
            } else {
                buildJsonObject {
                    put("displayName", model.displayName)
                    put("packageName", model.packageName)
                    put("profileId", model.profileId)
                    put("compileSdk", model.compileSdk)
                    put("gradleVersion", model.gradleVersion)
                    put("modules", JsonArray(model.modules.map { JsonPrimitive(it) }))
                    put("variants", JsonArray(model.variants.map { JsonPrimitive(it) }))
                }.toString()
            }
        }
        TOOL_BUILD_DIAGNOSTICS -> {
            val diags = provider.getBuildDiagnostics()
            buildJsonObject {
                put("count", diags.size)
                put("diagnostics", buildJsonArray {
                    diags.forEach { d ->
                        add(buildJsonObject {
                            d.file?.let { put("file", it) }
                            d.line?.let { put("line", it) }
                            d.column?.let { put("column", it) }
                            put("category", d.category)
                            put("summary", d.summary)
                            put("excerpt", d.excerpt)
                        })
                    }
                })
            }.toString()
        }
        TOOL_LOGCAT_ERRORS -> {
            val limit = args?.get("limit")?.jsonPrimitive?.content?.toIntOrNull()?.coerceIn(1, 200) ?: 40
            val lines = provider.getLogcatErrors(limit)
            buildJsonObject {
                put("count", lines.size)
                put("lines", JsonArray(lines.map { JsonPrimitive(it) }))
            }.toString()
        }
        TOOL_GIT_STATUS -> {
            val status = provider.getGitStatus()
            if (status == null) {
                """{"gitStatus":null}"""
            } else {
                buildJsonObject {
                    put("branch", status.branch)
                    put("modified", JsonArray(status.modifiedPaths.map { JsonPrimitive(it) }))
                    put("staged", JsonArray(status.stagedPaths.map { JsonPrimitive(it) }))
                    put("untracked", JsonArray(status.untrackedPaths.map { JsonPrimitive(it) }))
                }.toString()
            }
        }
        TOOL_CREATE_CHECKPOINT -> {
            val label = args?.get("label")?.jsonPrimitive?.content
            val ref = provider.createCheckpoint(label)
            buildJsonObject {
                put("checkpointRef", ref)
                put("status", "created")
            }.toString()
        }
        else -> null
    }

    private fun buildToolsCatalog(): JsonArray = buildJsonArray {
        add(toolSchema(TOOL_PROJECT_MODEL, "Returns active Android project modules, variants, compileSdk, and Gradle versions."))
        add(toolSchema(TOOL_BUILD_DIAGNOSTICS, "Returns secret-redacted compiler and Gradle build diagnostics with file/line locations."))
        add(toolSchema(TOOL_LOGCAT_ERRORS, "Returns secret-redacted recent E/ and FATAL EXCEPTION target app logcat lines."))
        add(toolSchema(TOOL_GIT_STATUS, "Returns current Git branch and modified/staged/untracked file lists."))
        add(toolSchema(TOOL_CREATE_CHECKPOINT, "Creates a non-intrusive pre-agent Git checkpoint ref (refs/narutama/checkpoints/*)."))
    }

    private fun toolSchema(name: String, description: String): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        })
    }

    private fun jsonRpcResult(id: JsonElement?, result: JsonElement): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }.toString()

    private fun jsonRpcError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }.toString()

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val str = baos.toString(Charsets.ISO_8859_1.name())
                return if (prev == '\r'.code && str.endsWith("\r")) str.dropLast(1) else str
            }
            baos.write(b)
            prev = b
        }
    }

    private fun writeHttp(out: java.io.OutputStream, status: Int, reason: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(bodyBytes)
        out.flush()
    }

    companion object {
        const val TOOL_PROJECT_MODEL = "narutama.get_project_model"
        const val TOOL_BUILD_DIAGNOSTICS = "narutama.get_build_diagnostics"
        const val TOOL_LOGCAT_ERRORS = "narutama.get_logcat_errors"
        const val TOOL_GIT_STATUS = "narutama.get_git_status"
        const val TOOL_CREATE_CHECKPOINT = "narutama.create_checkpoint"

        val EXPOSED_TOOLS = listOf(
            TOOL_PROJECT_MODEL,
            TOOL_BUILD_DIAGNOSTICS,
            TOOL_LOGCAT_ERRORS,
            TOOL_GIT_STATUS,
            TOOL_CREATE_CHECKPOINT
        )

        private const val MAX_BODY_BYTES = 256 * 1024

        private fun generateEphemeralToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}

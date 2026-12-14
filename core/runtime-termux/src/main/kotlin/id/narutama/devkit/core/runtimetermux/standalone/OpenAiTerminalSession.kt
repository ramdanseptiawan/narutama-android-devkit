package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

internal class OpenAiTerminalSession(
    val id: TerminalId,
    val projectId: String,
    val title: String,
    private val projectRoot: File,
    private val config: OpenAiAgentConfig,
    private val onExited: (Int) -> Unit
) {
    val agentId: AgentId = AgentId.OPENAI_COMPATIBLE
    @Volatile var cols: Int = 80
    @Volatile var rows: Int = 24
    @Volatile var isRunning: Boolean = true
    @Volatile var exitCode: Int? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    private val replayLock = Any()
    private val replayChunks = ArrayDeque<ByteArray>()
    private var replayBytes = 0
    private val liveOutput = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val statusFlow = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit("CONNECTED") }

    private val lineBuffer = StringBuilder()
    private val history = mutableListOf<Pair<String, String>>()
    private val attachedFiles = linkedMapOf<String, String>()
    private var busy = false

    init {
        emitLine("\u001B[36;1mOpenAI-compatible Agent\u001B[0m · ${sanitize(config.model)}")
        emitLine("\u001B[90mType a prompt, or /help for project context commands.\u001B[0m")
        emitPrompt()
    }

    private fun emitRaw(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        synchronized(replayLock) {
            replayChunks.addLast(bytes)
            replayBytes += bytes.size
            while (replayBytes > 256 * 1024 && replayChunks.size > 1) {
                replayBytes -= replayChunks.removeFirst().size
            }
        }
        liveOutput.tryEmit(bytes)
    }

    private fun emitLine(text: String) = emitRaw("$text\r\n")
    private fun emitPrompt() = emitRaw("\u001B[36mapi-agent > \u001B[0m")

    fun attach(): TerminalConnection = object : TerminalConnection {
        override val sessionId: TerminalId = id
        override val outputBytes: Flow<ByteArray> = flow {
            val snap = synchronized(replayLock) { replayChunks.toList() }
            snap.forEach { emit(it) }
            liveOutput.collect { emit(it) }
        }
        override val statusEvents: Flow<String> = statusFlow

        override suspend fun sendInput(bytes: ByteArray) {
            if (!isRunning) return
            val text = bytes.toString(Charsets.UTF_8)
                .replace("\u001B[200~", "")
                .replace("\u001B[201~", "")
            for (ch in text) {
                when (ch) {
                    '\u0003', '\u0004' -> {
                        emitLine("^C")
                        stop()
                        return
                    }
                    '\u007F', '\b' -> {
                        if (lineBuffer.isNotEmpty()) {
                            lineBuffer.deleteCharAt(lineBuffer.length - 1)
                            emitRaw("\b \b")
                        }
                    }
                    '\r', '\n' -> {
                        val submitted = lineBuffer.toString().trim()
                        lineBuffer.clear()
                        emitRaw("\r\n")
                        if (submitted.isNotEmpty()) {
                            handleCommand(submitted)
                        } else if (!busy) {
                            emitPrompt()
                        }
                    }
                    else -> {
                        if (!ch.isISOControl() || ch == '\t') {
                            lineBuffer.append(ch)
                            emitRaw(ch.toString())
                        }
                    }
                }
            }
        }

        override suspend fun resize(cols: Int, rows: Int) {
            this@OpenAiTerminalSession.cols = cols.coerceIn(20, 300)
            this@OpenAiTerminalSession.rows = rows.coerceIn(8, 150)
        }

        override fun close() = Unit
    }

    private fun handleCommand(input: String) {
        if (busy) {
            emitLine("\u001B[33mStill waiting for response...\u001B[0m")
            return
        }
        when {
            input == "/exit" -> {
                stop()
            }
            input == "/help" -> {
                emitLine("/add <project file>  Include a UTF-8 file in your next message")
                emitLine("/clear               Clear attached files and conversation history")
                emitLine("/exit                Close this terminal")
                emitPrompt()
            }
            input == "/clear" -> {
                attachedFiles.clear()
                history.clear()
                emitLine("\u001B[32mContext cleared.\u001B[0m")
                emitPrompt()
            }
            input.startsWith("/add ") -> {
                val rel = input.removePrefix("/add ").trim()
                runCatching { readProjectFile(rel) }
                    .onSuccess { (norm, content) ->
                        if (norm !in attachedFiles && attachedFiles.size >= 4) {
                            emitLine("\u001B[33mAdd up to four files per message.\u001B[0m")
                        } else {
                            attachedFiles[norm] = content
                            emitLine("\u001B[32mAdded $norm to the next message.\u001B[0m")
                        }
                    }
                    .onFailure { emitLine("\u001B[31m${it.message}\u001B[0m") }
                emitPrompt()
            }
            else -> {
                busy = true
                scope.launch {
                    try {
                        val contextBlock = attachedFiles.entries.joinToString("\n\n") { (p, c) ->
                            "Project file: $p\n$c"
                        }
                        val userContent = if (contextBlock.isNotEmpty()) "$input\n\n$contextBlock" else input
                        val answer = complete(userContent)
                        val clean = if (config.apiKey.isNotEmpty()) answer.replace(config.apiKey, "[redacted]") else answer
                        emitLine(sanitize(clean).replace("\n", "\r\n"))
                        history += "user" to userContent
                        history += "assistant" to clean
                        while (history.size > 12) history.removeAt(0)
                        attachedFiles.clear()
                    } catch (e: Exception) {
                        emitLine("\u001B[31m${sanitize(e.message ?: "Request failed.")}\u001B[0m")
                    } finally {
                        busy = false
                        if (isRunning) emitPrompt()
                    }
                }
            }
        }
    }

    private fun readProjectFile(relativePath: String): Pair<String, String> {
        val relFile = File(relativePath)
        require(!relFile.isAbsolute) { "Use a path relative to the project." }
        val canonicalRoot = projectRoot.canonicalFile
        val target = File(canonicalRoot, relativePath).canonicalFile
        require(target.path.startsWith(canonicalRoot.path + File.separator) && target.isFile) {
            "Choose a file inside this project."
        }
        require(target.length() <= 32 * 1024) { "The file exceeds the 32 KiB context limit." }
        val normalized = target.relativeTo(canonicalRoot).invariantSeparatorsPath
        return normalized to target.readText(Charsets.UTF_8)
    }

    private suspend fun complete(userContent: String): String = withContext(Dispatchers.IO) {
        val base = config.baseUrl.trim().trimEnd('/')
        val uri = URI(base)
        val loopback = uri.host?.lowercase() in setOf("localhost", "127.0.0.1", "::1")
        require(uri.scheme == "https" || (uri.scheme == "http" && loopback)) {
            "Use an HTTPS base URL or an HTTP loopback address."
        }
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val payload = buildJsonObject {
            put("model", config.model)
            put("messages", buildJsonArray {
                history.forEach { (role, content) ->
                    add(buildJsonObject { put("role", role); put("content", content) })
                }
                add(buildJsonObject { put("role", "user"); put("content", userContent) })
            })
        }.toString()

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (config.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = when (resp.code) {
                    401 -> " Check the API key."
                    403 -> " Check access to this model."
                    404 -> " Check the base URL and model ID."
                    429 -> " Check the provider's rate limit and quota."
                    else -> ""
                }
                error("Provider returned HTTP ${resp.code}.$hint")
            }
            val raw = resp.body?.string().orEmpty()
            val rootObj = json.parseToJsonElement(raw).jsonObject
            val text = rootObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: error("Provider did not return a Chat Completions message.")
            text
        }
    }

    private fun sanitize(text: String): String =
        text.filter { !it.isISOControl() || it == '\n' || it == '\t' }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        exitCode = 0
        statusFlow.tryEmit("EXITED:0")
        onExited(0)
        scope.cancel()
    }
}

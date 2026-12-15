package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

internal enum class ApiAgentProvider(val label: String) {
    OPENAI_COMPAT("OpenAI-Compatible"),
    GEMINI("Google Gemini"),
    ANTHROPIC("Anthropic Claude"),
    OLLAMA_LOCAL("Ollama Local");

    companion object {
        fun detect(baseUrl: String): ApiAgentProvider {
            val lower = baseUrl.lowercase()
            return when {
                "anthropic.com" in lower -> ANTHROPIC
                "generativelanguage.googleapis.com" in lower -> GEMINI
                "127.0.0.1" in lower || "localhost" in lower -> OLLAMA_LOCAL
                else -> OPENAI_COMPAT
            }
        }
    }
}

internal data class AgentToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

internal data class AgentTurnResult(
    val assistantText: String,
    val toolCalls: List<AgentToolCall>
)

/**
 * Pure-Kotlin SSE parser for OpenAI-compatible (OpenAI, Gemini OpenAI-compat, OpenRouter, Ollama)
 * and Anthropic Messages streaming responses.
 */
internal object AgentSseParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseOpenAiStream(
        reader: BufferedReader,
        onTextDelta: (String) -> Unit
    ): AgentTurnResult {
        val fullText = StringBuilder()
        val toolCallBuilders = linkedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>()

        var line: String?
        while (reader.readLine().also { line = it } != null) {
            val trimmed = line?.trim().orEmpty()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data == "[DONE]" || data.isEmpty()) break

            val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
            val delta = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: continue

            delta["content"]?.jsonPrimitive?.contentOrNull?.let { chunk ->
                if (chunk.isNotEmpty()) {
                    fullText.append(chunk)
                    onTextDelta(chunk)
                }
            }

            delta["tool_calls"]?.jsonArray?.forEach { elem ->
                val tc = elem.jsonObject
                val idx = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
                val triple = toolCallBuilders.getOrPut(idx) {
                    Triple(StringBuilder(), StringBuilder(), StringBuilder())
                }
                tc["id"]?.jsonPrimitive?.contentOrNull?.let { if (triple.first.isEmpty()) triple.first.append(it) }
                val fn = tc["function"]?.jsonObject
                fn?.get("name")?.jsonPrimitive?.contentOrNull?.let { triple.second.append(it) }
                fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { triple.third.append(it) }
            }
        }

        val calls = toolCallBuilders.values.mapIndexedNotNull { idx, (idBuf, nameBuf, argsBuf) ->
            val name = nameBuf.toString().trim()
            if (name.isEmpty()) null
            else AgentToolCall(
                id = idBuf.toString().ifBlank { "call_$idx" },
                name = name,
                argumentsJson = argsBuf.toString().ifBlank { "{}" }
            )
        }
        return AgentTurnResult(fullText.toString(), calls)
    }

    fun parseAnthropicStream(
        reader: BufferedReader,
        onTextDelta: (String) -> Unit
    ): AgentTurnResult {
        val fullText = StringBuilder()
        val toolCalls = mutableListOf<AgentToolCall>()
        var currentToolId: String? = null
        var currentToolName: String? = null
        val currentToolArgs = StringBuilder()

        var line: String?
        while (reader.readLine().also { line = it } != null) {
            val trimmed = line?.trim().orEmpty()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") continue

            val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
            when (root["type"]?.jsonPrimitive?.contentOrNull) {
                "content_block_start" -> {
                    val block = root["content_block"]?.jsonObject
                    if (block?.get("type")?.jsonPrimitive?.contentOrNull == "tool_use") {
                        currentToolId = block["id"]?.jsonPrimitive?.contentOrNull ?: "tool_${toolCalls.size}"
                        currentToolName = block["name"]?.jsonPrimitive?.contentOrNull
                        currentToolArgs.clear()
                    }
                }
                "content_block_delta" -> {
                    val delta = root["delta"]?.jsonObject ?: continue
                    when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                        "text_delta" -> {
                            delta["text"]?.jsonPrimitive?.contentOrNull?.let { chunk ->
                                if (chunk.isNotEmpty()) {
                                    fullText.append(chunk)
                                    onTextDelta(chunk)
                                }
                            }
                        }
                        "input_json_delta" -> {
                            delta["partial_json"]?.jsonPrimitive?.contentOrNull?.let {
                                currentToolArgs.append(it)
                            }
                        }
                    }
                }
                "content_block_stop" -> {
                    val name = currentToolName
                    if (name != null) {
                        toolCalls += AgentToolCall(
                            id = currentToolId ?: "tool_${toolCalls.size}",
                            name = name,
                            argumentsJson = currentToolArgs.toString().ifBlank { "{}" }
                        )
                        currentToolId = null
                        currentToolName = null
                        currentToolArgs.clear()
                    }
                }
            }
        }
        return AgentTurnResult(fullText.toString(), toolCalls)
    }
}

/**
 * Sandboxed project tool executor for the built-in streaming `api-agent`.
 */
internal class AgentWorkspaceTools(
    private val projectRoot: File,
    private val runtimeConfigProvider: () -> StandaloneRuntimeConfig? = { null }
) {
    private val canonicalRoot: File by lazy { projectRoot.canonicalFile }

    fun resolveSafeFile(relativePath: String, mustExist: Boolean = true): File {
        val clean = relativePath.trim().removePrefix("./")
        require(clean.isNotEmpty() && !File(clean).isAbsolute) { "Path must be relative to the project root." }
        val target = File(canonicalRoot, clean).canonicalFile
        require(target.path == canonicalRoot.path || target.path.startsWith(canonicalRoot.path + File.separator)) {
            "Access denied: path escapes project workspace."
        }
        if (mustExist) require(target.exists()) { "File not found: $clean" }
        return target
    }

    fun listFiles(relativeDir: String = "", maxResults: Int = 80): String {
        val base = if (relativeDir.isBlank()) canonicalRoot else resolveSafeFile(relativeDir, mustExist = true)
        if (!base.isDirectory) return "Not a directory: $relativeDir"
        val results = mutableListOf<String>()
        base.walkTopDown()
            .onEnter { dir -> dir.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules") }
            .forEach { file ->
                if (file.isFile && results.size < maxResults) {
                    results += file.relativeTo(canonicalRoot).invariantSeparatorsPath
                }
            }
        return if (results.isEmpty()) "(no files found)" else results.sorted().joinToString("\n")
    }

    fun readFile(relativePath: String, startLine: Int? = null, endLine: Int? = null): String {
        val file = resolveSafeFile(relativePath, mustExist = true)
        require(file.isFile) { "Target is not a regular file: $relativePath" }
        require(file.length() <= 256 * 1024) { "File exceeds 256 KiB read limit." }
        val lines = file.readLines(Charsets.UTF_8)
        val from = ((startLine ?: 1) - 1).coerceIn(0, lines.size)
        val to = (endLine ?: (from + 200)).coerceIn(from, lines.size)
        val header = "File: ${file.relativeTo(canonicalRoot).invariantSeparatorsPath} (lines ${from + 1}..$to of ${lines.size})"
        val body = lines.subList(from, to).mapIndexed { i, text -> "${from + i + 1}: $text" }.joinToString("\n")
        return "$header\n$body"
    }

    fun searchFiles(query: String, relativeDir: String = "", maxMatches: Int = 40): String {
        require(query.isNotBlank()) { "Search query must not be blank." }
        val base = if (relativeDir.isBlank()) canonicalRoot else resolveSafeFile(relativeDir, mustExist = true)
        val matches = mutableListOf<String>()
        base.walkTopDown()
            .onEnter { dir -> dir.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules") }
            .forEach { file ->
                if (!file.isFile || file.length() > 512 * 1024 || matches.size >= maxMatches) return@forEach
                val rel = file.relativeTo(canonicalRoot).invariantSeparatorsPath
                runCatching {
                    file.useLines(Charsets.UTF_8) { seq ->
                        seq.forEachIndexed { idx, line ->
                            if (matches.size < maxMatches && line.contains(query, ignoreCase = true)) {
                                matches += "$rel:${idx + 1}: ${line.trim().take(160)}"
                            }
                        }
                    }
                }
            }
        return if (matches.isEmpty()) "No matches for '$query'." else matches.joinToString("\n")
    }

    fun editFile(relativePath: String, oldText: String, newText: String): String {
        val file = resolveSafeFile(relativePath, mustExist = true)
        require(file.isFile) { "Target is not a file: $relativePath" }
        val current = file.readText(Charsets.UTF_8)
        require(oldText.isNotEmpty() && current.contains(oldText)) {
            "Could not find exact old_text in $relativePath."
        }
        val updated = current.replaceFirst(oldText, newText)
        file.writeText(updated, Charsets.UTF_8)
        return "Updated ${file.relativeTo(canonicalRoot).invariantSeparatorsPath} (${updated.length} chars)."
    }

    fun createFile(relativePath: String, content: String): String {
        val file = resolveSafeFile(relativePath, mustExist = false)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return "Wrote ${file.relativeTo(canonicalRoot).invariantSeparatorsPath} (${content.length} chars)."
    }

    fun gitDiff(relativePath: String? = null): String {
        val cfg = runtimeConfigProvider()
        val gitBin = cfg?.gitBinary?.takeIf { it.isFile }?.absolutePath ?: "git"
        val argv = buildList {
            add(gitBin); add("diff")
            if (!relativePath.isNullOrBlank()) { add("--"); add(relativePath.trim()) }
        }
        val (rc, stdout, stderr) = StandaloneUtils.runCommand(argv, canonicalRoot, cfg?.env.orEmpty(), timeoutSec = 20)
        return if (rc == 0) stdout.ifBlank { "(working tree clean)" }.take(12_000)
        else "git diff failed (exit $rc): ${stderr.take(400)}"
    }

    fun runGradle(task: String): String {
        val cleanTask = task.trim()
        require(cleanTask.matches(Regex("""^:?[A-Za-z0-9:_-]+$"""))) { "Invalid Gradle task name: $cleanTask" }
        val cfg = runtimeConfigProvider() ?: return "Standalone Gradle runtime not initialized."
        val argv = listOf(
            File(cfg.javaHomeDir, "bin/java").absolutePath,
            "-Xmx1536m",
            "-cp", cfg.gradleLauncherJar.absolutePath,
            "org.gradle.launcher.GradleMain",
            cleanTask,
            "--offline",
            "--no-daemon",
            "--console=plain"
        )
        val (rc, stdout, stderr) = StandaloneUtils.runCommand(argv, canonicalRoot, cfg.env, timeoutSec = 180)
        val combined = buildString {
            appendLine("Gradle `$cleanTask` exited with code $rc")
            val tail = (stdout + "\n" + stderr).lines().takeLast(60).joinToString("\n")
            append(SecretRedactor.redact(tail))
        }
        return combined.take(10_000)
    }

    companion object {
        val MUTATING_TOOLS = setOf("edit_file", "create_file", "run_gradle")

        fun openAiToolsSchema(): JsonArray = buildJsonArray {
            add(toolSchema("list_files", "List source files in the Android project workspace.", buildJsonObject {
                put("path", prop("string", "Optional relative subdirectory"))
            }))
            add(toolSchema("read_file", "Read lines from a project file.", buildJsonObject {
                put("path", prop("string", "Relative path to the file"))
                put("start_line", prop("integer", "1-based start line (optional)"))
                put("end_line", prop("integer", "1-based end line inclusive (optional)"))
            }, required = listOf("path")))
            add(toolSchema("search_files", "Search text across project files.", buildJsonObject {
                put("query", prop("string", "Substring to search for"))
                put("path", prop("string", "Optional relative subdirectory"))
            }, required = listOf("query")))
            add(toolSchema("git_diff", "Inspect current uncommitted git diff.", buildJsonObject {
                put("path", prop("string", "Optional file path to filter diff"))
            }))
            add(toolSchema("edit_file", "Replace an exact snippet in a project file (requires user approval).", buildJsonObject {
                put("path", prop("string", "Relative path to file"))
                put("old_text", prop("string", "Exact text to replace"))
                put("new_text", prop("string", "Replacement text"))
            }, required = listOf("path", "old_text", "new_text")))
            add(toolSchema("create_file", "Create or overwrite a project file (requires user approval).", buildJsonObject {
                put("path", prop("string", "Relative path to file"))
                put("content", prop("string", "Full file content"))
            }, required = listOf("path", "content")))
            add(toolSchema("run_gradle", "Run a Gradle task such as assembleDebug or testDebugUnitTest (requires user approval).", buildJsonObject {
                put("task", prop("string", "Gradle task name, e.g. assembleDebug or testDebugUnitTest"))
            }, required = listOf("task")))
        }

        fun anthropicToolsSchema(): JsonArray = buildJsonArray {
            openAiToolsSchema().forEach { elem ->
                val fn = elem.jsonObject["function"]!!.jsonObject
                add(buildJsonObject {
                    put("name", fn["name"]!!.jsonPrimitive.content)
                    put("description", fn["description"]!!.jsonPrimitive.content)
                    put("input_schema", fn["parameters"]!!)
                })
            }
        }

        private fun prop(type: String, desc: String): JsonObject = buildJsonObject {
            put("type", type)
            put("description", desc)
        }

        private fun toolSchema(
            name: String,
            description: String,
            properties: JsonObject,
            required: List<String> = emptyList()
        ): JsonObject = buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", name)
                put("description", description)
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", properties)
                    if (required.isNotEmpty()) {
                        put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
                    }
                })
            })
        }
    }
}

internal class OpenAiTerminalSession(
    val id: TerminalId,
    val projectId: String,
    val title: String,
    private val projectRoot: File,
    private val config: OpenAiAgentConfig,
    private val onExited: (Int) -> Unit,
    private val runtimeConfigProvider: () -> StandaloneRuntimeConfig? = { null },
    private val onBeforeMutatingTool: (() -> Unit)? = null
) {
    val agentId: AgentId = AgentId.OPENAI_COMPATIBLE
    @Volatile var cols: Int = 80
    @Volatile var rows: Int = 24
    @Volatile var isRunning: Boolean = true
    @Volatile var exitCode: Int? = null

    private val provider = ApiAgentProvider.detect(config.baseUrl)
    private val tools = AgentWorkspaceTools(projectRoot, runtimeConfigProvider)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val replayLock = Any()
    private val replayChunks = ArrayDeque<ByteArray>()
    private var replayBytes = 0
    private val liveOutput = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val statusFlow = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit("CONNECTED") }

    private val lineBuffer = StringBuilder()
    private val messages = mutableListOf<JsonObject>()
    private var busy = false
    private var autoApproveEdits = false
    @Volatile private var pendingApproval: CompletableDeferred<Boolean>? = null

    init {
        emitLine("\u001B[36;1mNarutama Agentic API Session\u001B[0m · ${provider.label} · ${sanitize(config.model)}")
        emitLine("\u001B[90mStreaming + Tools enabled (read_file, list_files, search_files, edit_file, git_diff, run_gradle).\u001B[0m")
        emitLine("\u001B[90mType a prompt, or /help for commands.\u001B[0m")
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
                        pendingApproval?.complete(false)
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
                        val approval = pendingApproval
                        if (approval != null) {
                            pendingApproval = null
                            approval.complete(submitted.equals("y", ignoreCase = true) || submitted.equals("yes", ignoreCase = true))
                        } else if (submitted.isNotEmpty()) {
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
            emitLine("\u001B[33mStill streaming response...\u001B[0m")
            return
        }
        when {
            input == "/exit" -> stop()
            input == "/help" -> {
                emitLine("/auto   Toggle auto-approval for mutating tool calls (currently: ${if (autoApproveEdits) "ON" else "OFF"})")
                emitLine("/diff   Show current workspace git diff")
                emitLine("/clear  Clear conversation history")
                emitLine("/exit   Close this session")
                emitPrompt()
            }
            input == "/auto" -> {
                autoApproveEdits = !autoApproveEdits
                emitLine("\u001B[33mAuto-approve edits/builds: ${if (autoApproveEdits) "ON" else "OFF"}\u001B[0m")
                emitPrompt()
            }
            input == "/diff" -> {
                emitLine(sanitize(tools.gitDiff()).replace("\n", "\r\n"))
                emitPrompt()
            }
            input == "/clear" -> {
                messages.clear()
                emitLine("\u001B[32mConversation cleared.\u001B[0m")
                emitPrompt()
            }
            else -> {
                busy = true
                scope.launch {
                    try {
                        runAgenticLoop(input)
                    } catch (e: Exception) {
                        emitLine("\r\n\u001B[31m${sanitize(e.message ?: "Request failed.")}\u001B[0m")
                    } finally {
                        busy = false
                        if (isRunning) emitPrompt()
                    }
                }
            }
        }
    }

    private suspend fun runAgenticLoop(userPrompt: String) {
        if (messages.isEmpty() && provider != ApiAgentProvider.ANTHROPIC) {
            messages += buildJsonObject {
                put("role", "system")
                put("content", SYSTEM_PROMPT)
            }
        }
        messages += buildJsonObject {
            put("role", "user")
            put("content", userPrompt)
        }

        var iterations = 0
        while (iterations < MAX_TOOL_ITERATIONS && isRunning) {
            iterations++
            val turn = if (provider == ApiAgentProvider.ANTHROPIC) {
                streamAnthropicTurn()
            } else {
                streamOpenAiTurn()
            }

            if (turn.assistantText.isNotEmpty()) emitRaw("\r\n")

            if (turn.toolCalls.isEmpty()) {
                messages += buildJsonObject {
                    put("role", "assistant")
                    put("content", turn.assistantText)
                }
                break
            }

            // Record assistant tool-call turn in history
            if (provider == ApiAgentProvider.ANTHROPIC) {
                messages += buildJsonObject {
                    put("role", "assistant")
                    put("content", buildJsonArray {
                        if (turn.assistantText.isNotEmpty()) {
                            add(buildJsonObject { put("type", "text"); put("text", turn.assistantText) })
                        }
                        turn.toolCalls.forEach { tc ->
                            val inputObj = runCatching { json.parseToJsonElement(tc.argumentsJson).jsonObject }
                                .getOrDefault(buildJsonObject {})
                            add(buildJsonObject {
                                put("type", "tool_use")
                                put("id", tc.id)
                                put("name", tc.name)
                                put("input", inputObj)
                            })
                        }
                    })
                }
            } else {
                messages += buildJsonObject {
                    put("role", "assistant")
                    put("content", turn.assistantText)
                    put("tool_calls", buildJsonArray {
                        turn.toolCalls.forEach { tc ->
                            add(buildJsonObject {
                                put("id", tc.id)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", tc.name)
                                    put("arguments", tc.argumentsJson)
                                })
                            })
                        }
                    })
                }
            }

            // Execute each tool call (with approval prompt for mutating tools)
            val anthropicResults = mutableListOf<JsonObject>()
            for (tc in turn.toolCalls) {
                val result = executeToolWithApproval(tc)
                if (provider == ApiAgentProvider.ANTHROPIC) {
                    anthropicResults += buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", tc.id)
                        put("content", result)
                    }
                } else {
                    messages += buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", tc.id)
                        put("content", result)
                    }
                }
            }
            if (provider == ApiAgentProvider.ANTHROPIC) {
                messages += buildJsonObject {
                    put("role", "user")
                    put("content", JsonArray(anthropicResults))
                }
            }
        }
        while (messages.size > 24) {
            val dropIdx = if (messages.firstOrNull()?.get("role")?.jsonPrimitive?.contentOrNull == "system") 1 else 0
            messages.removeAt(dropIdx)
        }
    }

    private suspend fun executeToolWithApproval(call: AgentToolCall): String {
        val args = runCatching { json.parseToJsonElement(call.argumentsJson).jsonObject }
            .getOrDefault(buildJsonObject {})
        val isMutating = call.name in AgentWorkspaceTools.MUTATING_TOOLS
        val summary = when (call.name) {
            "edit_file" -> "edit_file(${args["path"]?.jsonPrimitive?.contentOrNull})"
            "create_file" -> "create_file(${args["path"]?.jsonPrimitive?.contentOrNull})"
            "run_gradle" -> "run_gradle(${args["task"]?.jsonPrimitive?.contentOrNull})"
            else -> "${call.name}(${args.entries.joinToString(", ") { "${it.key}=${it.value.jsonPrimitive.contentOrNull?.take(40)}" }})"
        }

        if (isMutating && !autoApproveEdits) {
            emitLine("\u001B[33;1m[Approval Required]\u001B[0m $summary")
            if (call.name == "edit_file") {
                val oldSnippet = args["old_text"]?.jsonPrimitive?.contentOrNull.orEmpty().take(200)
                val newSnippet = args["new_text"]?.jsonPrimitive?.contentOrNull.orEmpty().take(200)
                emitLine("\u001B[31m- ${sanitize(oldSnippet).replace("\n", "\r\n- ")}\u001B[0m")
                emitLine("\u001B[32m+ ${sanitize(newSnippet).replace("\n", "\r\n+ ")}\u001B[0m")
            }
            emitRaw("\u001B[33mApprove? [y/N]: \u001B[0m")
            val deferred = CompletableDeferred<Boolean>()
            pendingApproval = deferred
            val approved = deferred.await()
            if (!approved) {
                emitLine("\u001B[90mDenied by user.\u001B[0m")
                return "Tool execution denied by user."
            }
        } else {
            emitLine("\u001B[90m[tool] $summary\u001B[0m")
        }

        if (isMutating) {
            runCatching { onBeforeMutatingTool?.invoke() }
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                when (call.name) {
                    "list_files" -> tools.listFiles(args["path"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    "read_file" -> tools.readFile(
                        relativePath = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        startLine = args["start_line"]?.jsonPrimitive?.intOrNull,
                        endLine = args["end_line"]?.jsonPrimitive?.intOrNull
                    )
                    "search_files" -> tools.searchFiles(
                        query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        relativeDir = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    "git_diff" -> tools.gitDiff(args["path"]?.jsonPrimitive?.contentOrNull)
                    "edit_file" -> tools.editFile(
                        relativePath = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        oldText = args["old_text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        newText = args["new_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    "create_file" -> tools.createFile(
                        relativePath = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    "run_gradle" -> tools.runGradle(args["task"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    else -> "Unknown tool: ${call.name}"
                }
            }.getOrElse { err -> "Tool error: ${err.message}" }
        }.also { out ->
            if (isMutating) {
                emitLine("\u001B[32m[ok]\u001B[0m ${sanitize(out.lineSequence().firstOrNull().orEmpty())}")
            }
        }
    }

    private suspend fun streamOpenAiTurn(): AgentTurnResult = withContext(Dispatchers.IO) {
        val base = validateBaseUrl(config.baseUrl)
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val payload = buildJsonObject {
            put("model", config.model)
            put("stream", true)
            put("messages", JsonArray(messages))
            put("tools", AgentWorkspaceTools.openAiToolsSchema())
        }.toString()

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream, application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (config.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${config.apiKey}")
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            ensureSuccess(resp.code)
            val contentType = resp.header("Content-Type").orEmpty()
            if (contentType.contains("text/event-stream", ignoreCase = true)) {
                val reader = resp.body?.charStream()?.buffered() ?: error("Empty SSE stream.")
                AgentSseParser.parseOpenAiStream(reader) { delta ->
                    emitRaw(redactAndFormat(delta))
                }
            } else {
                val raw = resp.body?.string().orEmpty()
                val rootObj = json.parseToJsonElement(raw).jsonObject
                val msg = rootObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                val text = msg?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (text.isNotEmpty()) emitRaw(redactAndFormat(text))
                val calls = msg?.get("tool_calls")?.jsonArray?.mapIndexedNotNull { idx, elem ->
                    val tc = elem.jsonObject
                    val fn = tc["function"]?.jsonObject ?: return@mapIndexedNotNull null
                    AgentToolCall(
                        id = tc["id"]?.jsonPrimitive?.contentOrNull ?: "call_$idx",
                        name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null,
                        argumentsJson = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                    )
                }.orEmpty()
                AgentTurnResult(text, calls)
            }
        }
    }

    private suspend fun streamAnthropicTurn(): AgentTurnResult = withContext(Dispatchers.IO) {
        val base = validateBaseUrl(config.baseUrl)
        val endpoint = if (base.endsWith("/messages")) base else "$base/messages"
        val payload = buildJsonObject {
            put("model", config.model)
            put("max_tokens", 4096)
            put("stream", true)
            put("system", SYSTEM_PROMPT)
            put("messages", JsonArray(messages))
            put("tools", AgentWorkspaceTools.anthropicToolsSchema())
        }.toString()

        val req = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        http.newCall(req).execute().use { resp ->
            ensureSuccess(resp.code)
            val reader = resp.body?.charStream()?.buffered() ?: error("Empty Anthropic SSE stream.")
            AgentSseParser.parseAnthropicStream(reader) { delta ->
                emitRaw(redactAndFormat(delta))
            }
        }
    }

    private fun validateBaseUrl(raw: String): String {
        val base = raw.trim().trimEnd('/')
        val uri = URI(base)
        val loopback = uri.host?.lowercase() in setOf("localhost", "127.0.0.1", "::1")
        require(uri.scheme == "https" || (uri.scheme == "http" && loopback)) {
            "Use an HTTPS base URL or an HTTP loopback address."
        }
        return base
    }

    private fun ensureSuccess(code: Int) {
        if (code in 200..299) return
        val hint = when (code) {
            401 -> " Check the API key."
            403 -> " Check access to this model."
            404 -> " Check the base URL and model ID."
            429 -> " Check the provider's rate limit and quota."
            else -> ""
        }
        error("Provider returned HTTP $code.$hint")
    }

    private fun redactAndFormat(delta: String): String {
        val redacted = if (config.apiKey.isNotEmpty()) delta.replace(config.apiKey, "[redacted]") else delta
        return sanitize(redacted).replace("\n", "\r\n")
    }

    private fun sanitize(text: String): String =
        text.filter { !it.isISOControl() || it == '\n' || it == '\t' }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        pendingApproval?.complete(false)
        exitCode = 0
        statusFlow.tryEmit("EXITED:0")
        onExited(0)
        scope.cancel()
    }

    companion object {
        private const val MAX_TOOL_ITERATIONS = 8
        private const val SYSTEM_PROMPT =
            "You are Narutama's built-in Android coding agent running on-device. " +
                "Use list_files, read_file, search_files, and git_diff to inspect the project before editing. " +
                "Propose targeted edits with edit_file or create_file, and verify changes with run_gradle when appropriate. " +
                "Be concise and accurate."
    }
}

package id.narutama.devkit.core.runtimetermux.standalone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.StringReader

class OpenAiTerminalSessionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sseParserStreamsOpenAiTextAndAccumulatesToolCalls() {
        val sse = """
            data: {"choices":[{"delta":{"content":"Inspecting "}}]}
            data: {"choices":[{"delta":{"content":"MainActivity.kt"}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"MainActivity.kt\"}"}}]}}]}
            data: [DONE]
        """.trimIndent()
        val chunks = mutableListOf<String>()
        val result = AgentSseParser.parseOpenAiStream(BufferedReader(StringReader(sse))) { chunks += it }

        assertEquals("Inspecting MainActivity.kt", result.assistantText)
        assertEquals(listOf("Inspecting ", "MainActivity.kt"), chunks)
        assertEquals(1, result.toolCalls.size)
        assertEquals("call_1", result.toolCalls[0].id)
        assertEquals("read_file", result.toolCalls[0].name)
        assertEquals("{\"path\":\"MainActivity.kt\"}", result.toolCalls[0].argumentsJson)
    }

    @Test
    fun sseParserStreamsAnthropicTextAndToolUse() {
        val sse = """
            event: content_block_delta
            data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Checking files"}}
            event: content_block_start
            data: {"type":"content_block_start","content_block":{"type":"tool_use","id":"toolu_1","name":"list_files"}}
            event: content_block_delta
            data: {"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{\"path\":\"app\"}"}}
            event: content_block_stop
            data: {"type":"content_block_stop"}
        """.trimIndent()
        val result = AgentSseParser.parseAnthropicStream(BufferedReader(StringReader(sse))) {}

        assertEquals("Checking files", result.assistantText)
        assertEquals(1, result.toolCalls.size)
        assertEquals("toolu_1", result.toolCalls[0].id)
        assertEquals("list_files", result.toolCalls[0].name)
        assertEquals("{\"path\":\"app\"}", result.toolCalls[0].argumentsJson)
    }

    @Test
    fun workspaceToolsEnforceSandboxAndEditFilesSafely() {
        val root = tempFolder.newFolder("proj")
        File(root, "app/src/Main.kt").apply {
            parentFile?.mkdirs()
            writeText("fun main() {\n    println(\"old\")\n}\n")
        }
        val tools = AgentWorkspaceTools(root)
        assertTrue(tools.listFiles().contains("app/src/Main.kt"))
        assertTrue(tools.searchFiles("println").contains("app/src/Main.kt:2"))
        tools.editFile("app/src/Main.kt", "println(\"old\")", "println(\"new\")")
        assertTrue(tools.readFile("app/src/Main.kt").contains("println(\"new\")"))

        val escaped = runCatching { tools.readFile("../outside.txt") }
        assertTrue(escaped.isFailure)
    }
}

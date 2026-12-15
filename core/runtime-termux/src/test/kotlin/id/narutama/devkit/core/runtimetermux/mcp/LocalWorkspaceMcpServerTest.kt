package id.narutama.devkit.core.runtimetermux.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI

class LocalWorkspaceMcpServerTest {

    private fun fakeProvider() = object : LocalWorkspaceMcpContextProvider {
        override fun getProjectModel() = McpProjectModelSnapshot(
            displayName = "DemoApp",
            packageName = "id.narutama.demo",
            profileId = "agp90-api36-arm64"
        )

        override fun getBuildDiagnostics() = listOf(
            McpBuildDiagnosticItem(
                file = "app/src/main/kotlin/MainActivity.kt",
                line = 42,
                column = 10,
                category = "KOTLIN_COMPILER",
                summary = "Unresolved reference: foo",
                excerpt = "val token = \"sk-proj-1234567890abcdefghijklmnop\""
            )
        )

        override fun getLogcatErrors(limit: Int) = listOf(
            "E/AndroidRuntime: FATAL EXCEPTION: main Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
        )

        override fun getGitStatus() = McpGitStatusSnapshot(
            branch = "main",
            modifiedPaths = listOf("app/build.gradle.kts"),
            stagedPaths = emptyList(),
            untrackedPaths = emptyList()
        )

        override fun createCheckpoint(label: String?): String =
            "refs/narutama/checkpoints/1700000000-${label ?: "mcp"}"
    }

    @Test
    fun toolsCallRedactsSecretsInDiagnosticsAndLogcat() {
        val server = LocalWorkspaceMcpServer(fakeProvider())
        val diagResp = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"narutama.get_build_diagnostics","arguments":{}}}"""
        )
        assertTrue(diagResp.contains("MainActivity.kt"))
        assertFalse("Secret key must be redacted", diagResp.contains("sk-proj-1234567890"))
        assertTrue(diagResp.contains("REDACTED_OPENAI_KEY"))

        val logResp = server.handleJsonRpc(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"narutama.get_logcat_errors","arguments":{"limit":10}}}"""
        )
        assertTrue(logResp.contains("FATAL EXCEPTION"))
        assertFalse("Bearer token must be redacted", logResp.contains("eyJhbGciOiJIUzI1Ni"))
    }

    @Test
    fun loopbackHttpRejectsUnauthorizedAndAcceptsValidBearerToken() {
        val server = LocalWorkspaceMcpServer(fakeProvider())
        val info = server.start()
        try {
            assertTrue(info.active)
            assertTrue(info.url.startsWith("http://127.0.0.1:"))

            // Unauthorized request -> 401
            val unauth = (URI(info.url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            unauth.outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()) }
            assertEquals(401, unauth.responseCode)
            unauth.disconnect()

            // Authorized request -> 200 with tools list
            val auth = (URI(info.url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer ${info.bearerToken}")
            }
            auth.outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()) }
            assertEquals(200, auth.responseCode)
            val body = auth.inputStream.bufferedReader().readText()
            auth.disconnect()
            assertTrue(body.contains("narutama.get_build_diagnostics"))
            assertTrue(body.contains("narutama.get_logcat_errors"))
            assertTrue(body.contains("narutama.create_checkpoint"))
        } finally {
            server.stop()
        }
    }
}

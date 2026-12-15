package id.narutama.devkit.core.runtimetermux.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class LightweightLspManagerTest {

    private class FakeProcess : Process() {
        val written = ByteArrayOutputStream()
        var destroyed = false
        override fun getOutputStream(): OutputStream = written
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() { destroyed = true }
    }

    @Test
    fun rejectsLowRamDevicesAndCapsHeapAt512MiB() {
        val lowRam = LightweightLspManager(totalRamMiB = 6000L)
        assertFalse(lowRam.isDeviceEligible)
        assertEquals(LspLifecycleState.INELIGIBLE_LOW_RAM, lowRam.state)

        val highRam = LightweightLspManager(totalRamMiB = 12000L, maxHeapMiB = 2048)
        val cmd = highRam.buildLaunchCommand(File("/bin/java"), File("/opt/kotlin-ls.jar"))
        assertTrue(cmd.contains("-Xmx512m"))
    }

    @Test
    fun suspendsDuringBuildAndResumesAfterward() {
        val launched = mutableListOf<FakeProcess>()
        val mgr = LightweightLspManager(totalRamMiB = 12000L) { _, _ ->
            FakeProcess().also { launched += it }
        }
        assertTrue(mgr.start(listOf("java", "-jar", "ls.jar"), File(".")))
        assertEquals(LspLifecycleState.RUNNING, mgr.state)
        assertEquals(1, launched.size)

        mgr.suspendForBuild()
        assertEquals(LspLifecycleState.SUSPENDED_FOR_BUILD, mgr.state)
        assertTrue(launched[0].destroyed)

        mgr.resumeAfterBuild()
        assertEquals(LspLifecycleState.RUNNING, mgr.state)
        assertEquals(2, launched.size)
        mgr.stop()
        assertEquals(LspLifecycleState.STOPPED, mgr.state)
    }

    @Test
    fun framesAndParsesLspDefinitionResponse() {
        val payload = """{"jsonrpc":"2.0","id":1,"result":[{"uri":"file:///app/Main.kt","range":{"start":{"line":10,"character":4}}}]}"""
        val framed = LightweightLspManager.frameLspMessage(payload)
        val parsedBack = LightweightLspManager.readJsonRpcMessage(BufferedInputStream(ByteArrayInputStream(framed)))
        assertEquals(payload, parsedBack)

        val mgr = LightweightLspManager(totalRamMiB = 12000L)
        val locs = mgr.parseDefinitionResponse(payload)
        assertEquals(1, locs.size)
        assertEquals(11, locs.first().line)
        assertEquals(5, locs.first().character)
    }
}

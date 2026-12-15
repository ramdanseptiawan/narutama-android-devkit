package id.narutama.devkit.core.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalFileReferenceMatcherTest {

    @Test
    fun `matches Kotlin compiler file line and column`() {
        val line = "e: file:///data/user/0/id.narutama.devkit/files/projects/demo/app/src/main/kotlin/MainActivity.kt:21:18 Unresolved reference"
        val refs = TerminalFileReferenceMatcher.findAll(line)
        assertEquals(1, refs.size)
        val ref = refs.first()
        assertTrue(ref.rawPath.endsWith("app/src/main/kotlin/MainActivity.kt"))
        assertEquals(21, ref.line)
        assertEquals(18, ref.column)
        assertEquals("MainActivity.kt:21:18", ref.displayLabel)
    }

    @Test
    fun `matches bare filename with line and column and resolves against project tree`() {
        val line = "Check MainActivity.kt:21:18 and build.gradle.kts:45"
        val refs = TerminalFileReferenceMatcher.findAll(line)
        assertEquals(2, refs.size)
        assertEquals("MainActivity.kt", refs[0].rawPath)
        assertEquals(21, refs[0].line)
        assertEquals(18, refs[0].column)
        assertEquals("build.gradle.kts", refs[1].rawPath)
        assertEquals(45, refs[1].line)
        assertEquals(1, refs[1].column)

        val projectFiles = setOf(
            "app/build.gradle.kts",
            "app/src/main/kotlin/id/narutama/demo/MainActivity.kt",
            "settings.gradle.kts"
        )
        assertEquals(
            "app/src/main/kotlin/id/narutama/demo/MainActivity.kt",
            TerminalFileReferenceMatcher.resolveWorkspacePath(refs[0].rawPath, projectFiles)
        )
        assertEquals(
            "app/build.gradle.kts",
            TerminalFileReferenceMatcher.resolveWorkspacePath(refs[1].rawPath, projectFiles)
        )
    }

    @Test
    fun `matches JVM stacktrace frame and skips HTTP URLs`() {
        val stack = "    at id.narutama.demo.MainActivity.onCreate(MainActivity.kt:42)"
        val ref = TerminalFileReferenceMatcher.findAtOffset(stack, stack.indexOf("MainActivity.kt") + 2)
        assertNotNull(ref)
        assertEquals("MainActivity.kt", ref!!.rawPath)
        assertEquals(42, ref.line)
        assertEquals(1, ref.column)

        val urlLine = "See https://example.com/MainActivity.kt:42 for docs"
        assertTrue(TerminalFileReferenceMatcher.findAll(urlLine).isEmpty())
    }

    @Test
    fun `rejects parent traversal paths during workspace resolution`() {
        val projectFiles = setOf("app/src/main/kotlin/MainActivity.kt")
        assertNull(TerminalFileReferenceMatcher.resolveWorkspacePath("../secret.kt", projectFiles))
    }

    @Test
    fun `recognizes Unicode box drawing and block elements for seamless canvas rendering`() {
        for (ch in listOf('╭', '─', '╮', '│', '╰', '╯', '┌', '┐', '└', '┘', '═', '║', '█', '▋', '▀', '▄')) {
            assertTrue("Expected $ch to be box/block char", isBoxOrBlockChar(ch))
        }
        for (ch in listOf('A', '0', ' ', ':', '/', '{')) {
            assertFalse("Expected $ch not to be box/block char", isBoxOrBlockChar(ch))
        }
    }
}

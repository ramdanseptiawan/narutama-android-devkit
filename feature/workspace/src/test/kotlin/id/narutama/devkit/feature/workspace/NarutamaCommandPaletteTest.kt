package id.narutama.devkit.feature.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NarutamaCommandPaletteTest {

    @Test
    fun exactAndPrefixMatchRankHigherThanSubsequence() {
        val exact = CommandPaletteFuzzyMatcher.score("MainActivity.kt", "MainActivity.kt")!!
        val prefix = CommandPaletteFuzzyMatcher.score("MainAct", "MainActivity.kt")!!
        val subseq = CommandPaletteFuzzyMatcher.score("mak", "MainActivity.kt")!!
        assertTrue(exact > prefix)
        assertTrue(prefix > subseq)
    }

    @Test
    fun nonMatchingQueryReturnsNull() {
        assertNull(CommandPaletteFuzzyMatcher.score("xyz", "MainActivity.kt"))
    }

    @Test
    fun filterAndRankRespectsCategoryAndFuzzyOrder() {
        val entries = listOf(
            CommandPaletteEntry("f1", "MainActivity.kt", "app/src/main/MainActivity.kt", CommandPaletteCategory.FILE) {},
            CommandPaletteEntry("b1", "Assemble Debug", ":app:assembleDebug", CommandPaletteCategory.BUILD) {},
            CommandPaletteEntry("g1", "Create Pre-AI Checkpoint", "git checkpoint", CommandPaletteCategory.GIT) {},
            CommandPaletteEntry("a1", "Launch Claude Code", "claude", CommandPaletteCategory.AGENT) {}
        )

        val buildOnly = CommandPaletteFuzzyMatcher.filterAndRank(entries, "dbg", CommandPaletteCategory.BUILD)
        assertEquals(1, buildOnly.size)
        assertEquals("b1", buildOnly.first().id)

        val allMatch = CommandPaletteFuzzyMatcher.filterAndRank(entries, "mact", CommandPaletteCategory.ALL)
        assertNotNull(allMatch.firstOrNull())
        assertEquals("f1", allMatch.first().id)
    }
}

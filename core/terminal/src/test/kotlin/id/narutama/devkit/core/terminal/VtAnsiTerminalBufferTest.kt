package id.narutama.devkit.core.terminal

import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VtAnsiTerminalBufferTest {

    @Test
    fun `preserves split multi-byte utf8 sequences across separate chunks`() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 24)
        val text = "agy ❯ Build ✓\r\n"
        val utf8 = text.toByteArray(Charsets.UTF_8)
        // Split right inside multi-byte UTF-8 characters '❯' and '✓'
        for (b in utf8) {
            buf.feedBytes(byteArrayOf(b))
        }
        assertTrue(buf.plainTextTranscript().contains("agy ❯ Build ✓"))
    }

    @Test
    fun `supports alternate screen buffer switch and restoration for tui agents`() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 24)
        buf.feedBytes("Primary shell history\r\n".toByteArray())
        assertFalse(buf.inAlternateScreen)

        buf.feedBytes("\u001B[?1049hFull-screen Claude TUI".toByteArray())
        assertTrue(buf.inAlternateScreen)
        assertTrue(buf.plainTextTranscript().contains("Full-screen Claude TUI"))
        assertFalse(buf.plainTextTranscript().contains("Primary shell history"))

        buf.feedBytes("\u001B[?1049l".toByteArray())
        assertFalse(buf.inAlternateScreen)
        assertTrue(buf.plainTextTranscript().contains("Primary shell history"))
    }

    @Test
    fun `blocks osc 52 clipboard injection escapes`() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 24)
        val replies = buf.feedBytes("Safe output\u001B]52;c;SGVsbG8=\u0007After".toByteArray())
        assertTrue(replies.isEmpty())
        assertEquals(1, buf.blockedOsc52Count)
        assertTrue(buf.plainTextTranscript().contains("Safe outputAfter"))
    }

    @Test
    fun `answers terminal queries split across output chunks`() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 24)
        assertTrue(buf.feedBytes("\u001B[4;12H\u001B[6".toByteArray()).isEmpty())
        val replies = buf.feedBytes("n\u001B[c\u001B]11;?\u0007".toByteArray())
        assertEquals("\u001B[4;12R\u001B[?1;0c\u001B]11;rgb:0707/0a0a/0f0f\u001B\\", replies.toString(Charsets.US_ASCII))
    }

    @Test
    fun wrappedLoginUrlRemainsComplete() {
        val buf = VtAnsiTerminalBuffer(cols = 24, rows = 8)
        val url = "https://example.com/oauth/authorize?state=abc%2Bdef&redirect_uri=http%3A%2F%2Flocalhost"
        val output = "Login: $url\r\n"
        output.chunked(7).forEach { buf.feedBytes(it.toByteArray()) }

        val links = buf.linkUrls()
        assertTrue(links.size > 1)
        assertEquals(setOf(url), links.toSet())
    }

    @Test
    fun urlEndsAtHardLineBreakOrSpace() {
        val buf = VtAnsiTerminalBuffer(cols = 24, rows = 8)
        buf.feedBytes("https://example.com/log\r\nNext\r\nhttps://example.com/log Next".toByteArray())

        assertEquals(listOf("https://example.com/log", "https://example.com/log"), buf.linkUrls())
    }

    @Test
    fun osc8SupportsLongWebDestinations() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 8)
        val url = "https://example.com/authorize?state=" + "a".repeat(800)
        val oversized = "https://example.com/" + "a".repeat(8192)
        buf.feedBytes("\u001B]8;;$url\u001B\\Sign in\u001B]8;;\u001B\\".toByteArray())
        buf.feedBytes(" \u001B]8;;intent://launch\u0007Ignored\u001B]8;;\u0007".toByteArray())
        buf.feedBytes(" \u001B]8;;$oversized\u0007Oversized".toByteArray())

        assertEquals(listOf(url), buf.linkUrls())
        assertTrue(buf.plainTextTranscript().contains("Sign in Ignored Oversized"))
        assertFalse(buf.plainTextTranscript().contains(url))
    }

    @Test
    fun decckmTranslatesArrowKeysBetweenCsiAndSs3() {
        val buf = VtAnsiTerminalBuffer(cols = 80, rows = 24)
        assertFalse(buf.applicationCursorKeys)
        assertEquals("\u001B[A", buf.translateOutboundBytes("\u001B[A".toByteArray()).decodeToString())

        // Compound private mode enabling both DECCKM (?1) and alternate screen (?1049)
        buf.feedBytes("\u001B[?1;1049h".toByteArray())
        assertTrue(buf.applicationCursorKeys)
        assertTrue(buf.inAlternateScreen)
        assertEquals("\u001BOA", buf.translateOutboundBytes("\u001B[A".toByteArray()).decodeToString())
        assertEquals("\u001BOB", buf.translateOutboundBytes("\u001B[B".toByteArray()).decodeToString())
        assertEquals("\u001BOC", buf.translateOutboundBytes("\u001B[C".toByteArray()).decodeToString())
        assertEquals("\u001BOD", buf.translateOutboundBytes("\u001B[D".toByteArray()).decodeToString())

        // Disable DECCKM
        buf.feedBytes("\u001B[?1l".toByteArray())
        assertFalse(buf.applicationCursorKeys)
        assertEquals("\u001B[A", buf.translateOutboundBytes("\u001B[A".toByteArray()).decodeToString())
    }

    @Test
    fun csiCursorEditAndScrollRegionWorkForTuiMenus() {
        val buf = VtAnsiTerminalBuffer(cols = 40, rows = 8)
        // Line editing: write "abcd", move left 2, delete 1 char (CSI P) -> "abd"
        buf.feedBytes("abcd\u001B[2D\u001B[1P".toByteArray())
        assertTrue(buf.plainTextTranscript().startsWith("abd"))

        // CSI E (next line) and CSI F (prev line)
        buf.feedBytes("\u001B[1EXYZ\u001B[1F123".toByteArray())
        val lines = buf.plainTextTranscript().lines()
        assertEquals("123", lines[0].replace("▋", "").trimEnd())
        assertEquals("XYZ", lines[1].replace("▋", "").trimEnd())
    }

    @Test
    fun decMode2026SynchronizedOutputCommitsFramesAtomically() {
        val buf = VtAnsiTerminalBuffer(cols = 60, rows = 8)
        buf.feedBytes("Frame 1".toByteArray())
        assertTrue(buf.plainTextTranscript().contains("Frame 1"))

        // Start synchronized frame (?2026h): partial updates stay hidden behind held snapshot
        buf.feedBytes("\u001B[?2026h\u001B[2J\u001B[HPartial Frame 2".toByteArray())
        assertTrue(buf.synchronizedOutputActive)
        assertTrue(buf.plainTextTranscript().contains("Frame 1"))
        assertFalse(buf.plainTextTranscript().contains("Partial Frame 2"))

        // End synchronized frame (?2026l): complete frame commits atomically
        buf.feedBytes(" Complete\u001B[?2026l".toByteArray())
        assertFalse(buf.synchronizedOutputActive)
        assertTrue(buf.plainTextTranscript().contains("Partial Frame 2 Complete"))
    }

    @Test
    fun bracketedPasteAndExtendedSgrModesAreTracked() {
        val buf = VtAnsiTerminalBuffer(cols = 60, rows = 8)
        assertFalse(buf.bracketedPasteMode)
        buf.feedBytes("\u001B[?2004h\u001B[2;3;7;9mStyled\u001B[0m".toByteArray())
        assertTrue(buf.bracketedPasteMode)
        val snap = buf.snapshotAnnotatedLines().first()
        assertTrue(snap.text.startsWith("Styled"))
        assertTrue(snap.spanStyles.isNotEmpty())

        buf.feedBytes("\u001B[?2004l".toByteArray())
        assertFalse(buf.bracketedPasteMode)
    }

    private fun VtAnsiTerminalBuffer.linkUrls(): List<String> =
        snapshotAnnotatedLines().flatMap { line ->
            line.getLinkAnnotations(0, line.length).map { (it.item as LinkAnnotation.Url).url }
        }
}

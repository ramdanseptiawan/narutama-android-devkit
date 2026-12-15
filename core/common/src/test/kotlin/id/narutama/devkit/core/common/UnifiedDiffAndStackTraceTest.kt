package id.narutama.devkit.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDiffAndStackTraceTest {

    @Test
    fun unifiedDiffHunkSplitterSplitsMultiHunkFilePatchCleanly() {
        val patch = """
            diff --git a/app/src/Main.kt b/app/src/Main.kt
            index 1111111..2222222 100644
            --- a/app/src/Main.kt
            +++ b/app/src/Main.kt
            @@ -1,3 +1,3 @@
             package demo
            -val a = 1
            +val a = 2
             val b = 3
            @@ -10,3 +10,3 @@
             fun hello() {
            -    println("old")
            +    println("new")
             }
        """.trimIndent()

        val hunks = UnifiedDiffHunkSplitter.split(patch)
        assertEquals(2, hunks.size)
        assertEquals("@@ -1,3 +1,3 @@", hunks[0].headerLine)
        assertTrue(hunks[0].standalonePatch.contains("--- a/app/src/Main.kt"))
        assertTrue(hunks[0].standalonePatch.contains("+val a = 2"))
        assertEquals("@@ -10,3 +10,3 @@", hunks[1].headerLine)
        assertTrue(hunks[1].standalonePatch.contains("+    println(\"new\")"))
    }

    @Test
    fun resolveStackTraceMatchesPackageQualifiedAndBasenameFiles() {
        val files = setOf(
            "app/src/main/kotlin/com/demo/MainActivity.kt",
            "app/src/main/kotlin/com/demo/ui/HomeScreen.kt"
        )
        val line = "    at com.demo.MainActivity.onCreate(MainActivity.kt:42)"
        val resolved = BuildLogLocations.resolveStackTrace(line, files)
        assertNotNull(resolved)
        assertEquals("app/src/main/kotlin/com/demo/MainActivity.kt", resolved!!.relativePath)
        assertEquals(42, resolved.line)
    }
}

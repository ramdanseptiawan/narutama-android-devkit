package id.narutama.devkit.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorIntelligenceTest {

    @Test
    fun `parses unified diff into added, modified, and deleted gutter line markers`() {
        val patch = """
            diff --git a/MainActivity.kt b/MainActivity.kt
            --- a/MainActivity.kt
            +++ b/MainActivity.kt
            @@ -2,5 +2,6 @@ class MainActivity {
             val unchanged = 1
            -val oldName = "a"
            +val newName = "b"
            +val addedLine = "c"
             val middle = 2
            -val deletedOnly = 3
             val tail = 4
        """.trimIndent()

        val markers = GitDiffGutterParser.parseLineMarkers(patch)
        assertEquals(GutterDiffKind.MODIFIED, markers[3])
        assertEquals(GutterDiffKind.ADDED, markers[4])
        assertEquals(GutterDiffKind.DELETED, markers[6])
        assertEquals(3, markers.size)
    }

    @Test
    fun `resolves nested Kotlin sticky scope breadcrumb for scrolled line`() {
        val source = """
            package demo

            class MainActivity {
                fun onCreate() {
                    val a = 1
                    val b = 2
                    val c = 3
                }

                fun helper() {
                    println("hi")
                }
            }
        """.trimIndent()

        val insideOnCreate = StickyScopeResolver.resolve(source, EditorLanguage.KOTLIN, firstVisibleLine = 6)
        assertEquals(2, insideOnCreate.size)
        assertEquals("class", insideOnCreate[0].kind)
        assertEquals("MainActivity", insideOnCreate[0].name)
        assertEquals("fun", insideOnCreate[1].kind)
        assertEquals("onCreate", insideOnCreate[1].name)

        val insideHelper = StickyScopeResolver.resolve(source, EditorLanguage.KOTLIN, firstVisibleLine = 11)
        assertEquals(2, insideHelper.size)
        assertEquals("MainActivity", insideHelper[0].name)
        assertEquals("helper", insideHelper[1].name)
    }

    @Test
    fun `resolves TOML section and Markdown heading sticky scopes`() {
        val toml = """
            [versions]
            kotlin = "2.3.20"

            [libraries]
            sora = "0.24.7"
        """.trimIndent()

        val tomlScope = StickyScopeResolver.resolve(toml, EditorLanguage.TOML, firstVisibleLine = 5)
        assertEquals(1, tomlScope.size)
        assertEquals("[libraries]", tomlScope[0].name)

        val md = """
            # Architecture
            Intro
            ## Editor
            Body line
        """.trimIndent()
        val mdScope = StickyScopeResolver.resolve(md, EditorLanguage.MARKDOWN, firstVisibleLine = 4)
        assertEquals(listOf("Architecture", "Editor"), mdScope.map { it.name })
    }

    @Test
    fun `provides context-aware symbol sets per file extension`() {
        assertEquals(EditorLanguage.TOML, EditorLanguage.fromPath("gradle/libs.versions.toml"))
        assertEquals(EditorLanguage.GRADLE, EditorLanguage.fromPath("app/build.gradle.kts"))

        val ktSymbols = ContextualSymbolBarProvider.symbolsFor(EditorLanguage.KOTLIN)
        assertTrue("val" in ktSymbols && "fun" in ktSymbols && "?." in ktSymbols && "?:" in ktSymbols)

        val xmlSymbols = ContextualSymbolBarProvider.symbolsFor(EditorLanguage.XML)
        assertTrue("android:" in xmlSymbols && "@+id/" in xmlSymbols && "/>" in xmlSymbols)

        val gradleSymbols = ContextualSymbolBarProvider.symbolsFor(EditorLanguage.GRADLE)
        assertTrue("implementation(\"\")" in gradleSymbols)
    }
}

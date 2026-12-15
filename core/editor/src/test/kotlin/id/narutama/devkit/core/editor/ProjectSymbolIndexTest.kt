package id.narutama.devkit.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSymbolIndexTest {

    @Test
    fun indexesKotlinDeclarationsXmlResourcesAndVersionCatalog() {
        val index = ProjectSymbolIndex()
        index.indexInMemory(
            mapOf(
                "app/src/main/kotlin/id/demo/MainActivity.kt" to """
                    package id.demo
                    class MainActivity {
                        fun renderHome() {}
                    }
                """.trimIndent(),
                "app/src/main/res/values/strings.xml" to """
                    <resources>
                        <string name="app_title">Demo</string>
                        <color name="brand_cyan">#38BDF8</color>
                    </resources>
                """.trimIndent(),
                "gradle/libs.versions.toml" to """
                    [versions]
                    okhttp = "4.12.0"
                    kotlin = "2.3.20"

                    [libraries]
                    okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }

                    [plugins]
                    kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
                """.trimIndent()
            )
        )

        val defs = index.resolveDefinition("MainActivity")
        assertEquals(1, defs.size)
        assertEquals("id.demo.MainActivity", defs.first().qualifiedName)
        assertEquals(2, defs.first().line)

        val rMatches = index.complete("R.string.")
        assertTrue(rMatches.any { it.name == "R.string.app_title" })

        val libsMatches = index.complete("libs.okhttp")
        assertEquals(1, libsMatches.size)
        assertEquals("com.squareup.okhttp3:okhttp:4.12.0", libsMatches.first().detail)

        assertEquals(2, index.versionCatalog.size)
        assertEquals("4.12.0", index.versionCatalog.first { it.alias == "okhttp" }.resolvedVersion)
    }
}

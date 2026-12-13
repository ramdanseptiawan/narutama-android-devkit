package id.narutama.devkit.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuildLogLocationsTest {
    private val root = "projects/demo"
    private val kotlinPath = "app/src/main/kotlin/Example Screen.kt"
    private val javaPath = "app/src/main/java/Example.java"
    private val otherKotlinPath = "library/src/main/kotlin/Example Screen.kt"
    private val files = setOf(kotlinPath, javaPath, otherKotlinPath)

    @Test
    fun resolvesKotlinUriAndRelativePath() {
        val uri = "file:///data/user/0/devkit/files/runtime/$root/${kotlinPath.replace(" ", "%20")}"
        assertEquals(BuildLogLocation(kotlinPath, 10, 5), resolve("e: $uri:10:5 Unresolved reference"))
        assertEquals(BuildLogLocation(otherKotlinPath, 4, 9), resolve("w: $otherKotlinPath: (4, 9): Deprecated"))
    }

    @Test
    fun resolvesJavacLineWithDefaultColumn() {
        assertEquals(
            BuildLogLocation(javaPath, 17, 1),
            resolve("/data/data/com.termux/files/home/.narutama/$root/$javaPath:17: error: cannot find symbol")
        )
    }

    @Test
    fun ignoresOutsideAndMissingFiles() {
        assertNull(resolve("e: file:///data/projects/other/$kotlinPath:2:5 Unresolved reference"))
        assertNull(resolve("e: file://remote/$kotlinPath:2:5 Unresolved reference"))
        assertNull(resolve("e: file:///data/$root/../demo/$kotlinPath:2:5 Unresolved reference"))
        assertNull(resolve("e: Example Screen.kt:2:5 Unresolved reference"))
        assertNull(resolve("e: $otherKotlinPath:0:5 Unresolved reference"))
        assertNull(resolve("e: $otherKotlinPath:99999999999:5 Unresolved reference"))
    }

    private fun resolve(message: String) = BuildLogLocations.resolve(message, root, files)
}

package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.ProjectTemplate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectTemplatesTest {
    @Test fun bothTemplatesUseThePrimaryProfile() {
        for ((template, source) in listOf(
            ProjectTemplate.JAVA_XML to "java/dev/sample/MainActivity.java",
            ProjectTemplate.KOTLIN_COMPOSE to "kotlin/dev/sample/MainActivity.kt"
        )) {
            val files = templateFiles("Demo", "dev.sample", template)
            assertTrue(files.getValue("app/src/main/$source").contains("package dev.sample"))
            assertTrue(files.getValue("app/build.gradle.kts").contains("compileSdk = 36"))
            assertTrue(files.getValue("build.gradle.kts").contains("9.0.1"))
            assertEquals(template == ProjectTemplate.KOTLIN_COMPOSE, "compose" in files.getValue("build.gradle.kts"))
        }
    }

    @Test fun streamedRevisionMatchesTheEditorAcrossBlockBoundaries() {
        val file = File.createTempFile("revision", ".txt")
        try {
            val bytes = ByteArray(131_073) { it.toByte() }
            file.writeBytes(bytes)
            assertEquals(StandaloneUtils.revHex(bytes), StandaloneUtils.revHex(file))
        } finally {
            file.delete()
        }
    }
}

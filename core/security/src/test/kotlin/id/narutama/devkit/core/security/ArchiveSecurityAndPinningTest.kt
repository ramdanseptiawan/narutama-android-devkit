package id.narutama.devkit.core.security

import id.narutama.devkit.core.model.DevKitException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveSecurityAndPinningTest {

    private fun buildZipBytes(entries: List<Pair<String, String>>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test
    fun `extracts clean project archive safely`() {
        val tmpDir = Files.createTempDirectory("narutama_zip_ok").toFile()
        try {
            val zip = buildZipBytes(
                listOf(
                    "settings.gradle.kts" to "rootProject.name = \"Sample\"",
                    "app/src/main/MainActivity.kt" to "class MainActivity"
                )
            )
            val summary = ArchiveSecurityValidator.extractValidatedZip(ByteArrayInputStream(zip), tmpDir)
            assertEquals(2, summary.fileCount)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `blocks zip slip traversal entry`() {
        val tmpDir = Files.createTempDirectory("narutama_zip_slip").toFile()
        try {
            val malicious = buildZipBytes(listOf("../../outside_pwn.sh" to "id"))
            ArchiveSecurityValidator.extractValidatedZip(ByteArrayInputStream(malicious), tmpDir)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `rejects non-loopback bridge endpoints`() {
        PinnedLoopbackTls.validateLoopbackEndpoint("https://0.0.0.0:49152")
    }

    @Test
    fun `accepts strictly loopback 127_0_0_1 bridge endpoint`() {
        val (host, port) = PinnedLoopbackTls.validateLoopbackEndpoint("https://127.0.0.1:49152")
        assertEquals("127.0.0.1", host)
        assertEquals(49152, port)
    }
}

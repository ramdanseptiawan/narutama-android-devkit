package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.security.CompanionPackInspection
import id.narutama.devkit.core.security.CompanionToolingPackVerifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class AgentPackBuilderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun catalogUsesHttpsAndValidSha256() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        val all = AgentPackCatalog.RECIPES.values.map { it.primaryArtifact } + AgentPackCatalog.GLIBC_ARTIFACT
        assertEquals(setOf(AgentId.CODEX, AgentId.CLAUDE_CODE, AgentId.ANTIGRAVITY), AgentPackCatalog.RECIPES.keys)
        for (artifact in all) {
            AgentPackCatalog.requireHttpsUrl(artifact.url)
            assertTrue("Invalid SHA-256 for ${artifact.cacheFileName}", hex64.matches(artifact.sha256Hex))
        }
    }

    @Test
    fun patchGlibcLibcPreservesLengthAndReplacesPaths() {
        val prefix = "HEADER_BYTES_".toByteArray(StandardCharsets.US_ASCII)
        val p1 = "/data/data/com.termux/files/usr/glibc/etc/resolv.conf\u0000".toByteArray(StandardCharsets.US_ASCII)
        val p2 = "/data/data/com.termux/files/usr/glibc/etc/nsswitch.conf\u0000".toByteArray(StandardCharsets.US_ASCII)
        val p3 = "/data/data/com.termux/files/usr/glibc/etc/hosts\u0000".toByteArray(StandardCharsets.US_ASCII)
        val suffix = "_TAIL".toByteArray(StandardCharsets.US_ASCII)
        val original = prefix + p1 + p2 + p3 + suffix

        val patched = AgentArchiveExtractor.patchGlibcLibc(original)
        assertEquals(original.size, patched.size)
        val text = String(patched, StandardCharsets.US_ASCII)
        assertTrue(text.contains("/proc/self/fd/198\u0000"))
        assertTrue(text.contains("/proc/self/fd/199\u0000"))
        assertTrue(text.contains("/system/etc/hosts\u0000"))
        assertFalse(text.contains("com.termux"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun patchGlibcLibcRejectsDuplicatePath() {
        val p1 = "/data/data/com.termux/files/usr/glibc/etc/resolv.conf\u0000".toByteArray(StandardCharsets.US_ASCII)
        AgentArchiveExtractor.patchGlibcLibc(p1 + p1)
    }

    @Test
    fun verifyArm64Elf16KbAcceptsAlignedAndRejects4Kb() {
        val valid = tmp.newFile("valid.so").apply { writeBytes(makeMinimalArm64Elf(align = 16_384L, offset = 0x4000L, vaddr = 0x4000L)) }
        AgentArchiveExtractor.verifyArm64Elf16Kb(valid)

        val badAlign = tmp.newFile("bad.so").apply { writeBytes(makeMinimalArm64Elf(align = 4_096L, offset = 0x1000L, vaddr = 0x1000L)) }
        try {
            AgentArchiveExtractor.verifyArm64Elf16Kb(badAlign)
            fail("Expected 4 KB aligned ELF to fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun alignedApkBuilderAlignsNativeLibrariesTo16Kb() {
        val manifest = "dummy-binary-manifest-content".toByteArray(StandardCharsets.UTF_8)
        val so1Bytes = ByteArray(12345) { (it * 31).toByte() }
        val so2Bytes = ByteArray(54321) { (it * 17).toByte() }
        val so1 = tmp.newFile("liba.so").apply { writeBytes(so1Bytes) }
        val so2 = tmp.newFile("libb.so").apply { writeBytes(so2Bytes) }
        val outApk = File(tmp.root, "out.apk")

        AlignedApkBuilder.writeAlignedApk(
            outApk,
            listOf(
                AlignedApkBuilder.EntrySource.Bytes("AndroidManifest.xml", manifest, stored = false),
                AlignedApkBuilder.EntrySource.FileRef("lib/arm64-v8a/liba.so", so1, stored = true),
                AlignedApkBuilder.EntrySource.FileRef("lib/arm64-v8a/libb.so", so2, stored = true)
            )
        )

        ZipFile(outApk).use { zip ->
            assertArrayEquals(manifest, zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes())
            for ((name, expected) in listOf("lib/arm64-v8a/liba.so" to so1Bytes, "lib/arm64-v8a/libb.so" to so2Bytes)) {
                val entry = zip.getEntry(name)
                assertEquals(ZipEntry.STORED, entry.method)
                assertArrayEquals(expected, zip.getInputStream(entry).readBytes())
            }
        }

        // Verify local file header data offsets are exact multiples of 16384.
        val raw = outApk.readBytes()
        for (name in listOf("lib/arm64-v8a/liba.so", "lib/arm64-v8a/libb.so")) {
            val dataOffset = findZipEntryDataOffset(raw, name)
            assertTrue("Expected $name to be found", dataOffset > 0)
            assertEquals("Expected $name data offset $dataOffset to be 16 KB aligned", 0, dataOffset % 16_384)
        }
    }

    @Test
    fun debAndTarXzExtractionWorks() {
        val tarBytes = buildMinimalTar(
            mapOf("./data/data/com.termux/files/usr/glibc/lib/libc.so.6" to "fake-libc".toByteArray())
        )
        val xzOut = ByteArrayOutputStream()
        XZOutputStream(xzOut, LZMA2Options(1)).use { it.write(tarBytes) }
        val dataTarXz = xzOut.toByteArray()

        val deb = tmp.newFile("glibc.deb")
        ByteArrayOutputStream().use { ar ->
            ar.write("!<arch>\n".toByteArray(StandardCharsets.US_ASCII))
            writeArHeader(ar, "debian-binary", 4)
            ar.write("2.0\n".toByteArray(StandardCharsets.US_ASCII))
            writeArHeader(ar, "data.tar.xz", dataTarXz.size)
            ar.write(dataTarXz)
            if (dataTarXz.size % 2 == 1) ar.write('\n'.code)
            deb.writeBytes(ar.toByteArray())
        }

        val (memberName, raw) = AgentArchiveExtractor.readArMember(deb, "data.tar")
        assertEquals("data.tar.xz", memberName)
        var extracted: ByteArray? = null
        AgentArchiveExtractor.openCompressedTar(memberName, raw).use { stream ->
            AgentArchiveExtractor.extractTarEntries(
                stream,
                setOf("${AgentPackCatalog.GLIBC_ARCHIVE_ROOT}/libc.so.6")
            ) { _, content, _ ->
                extracted = content.readBytes()
            }
        }
        assertArrayEquals("fake-libc".toByteArray(), extracted)
    }

    @Test
    fun tarGzExtractionStripsDotSlash() {
        val tarBytes = buildMinimalTar(mapOf("./bin/codex" to "codex-elf".toByteArray()))
        val gz = tmp.newFile("codex.tar.gz")
        GZIPOutputStream(gz.outputStream()).use { it.write(tarBytes) }
        var extracted: ByteArray? = null
        AgentArchiveExtractor.openTarGz(gz).use { stream ->
            AgentArchiveExtractor.extractTarEntries(stream, setOf("bin/codex")) { _, content, _ ->
                extracted = content.readBytes()
            }
        }
        assertArrayEquals("codex-elf".toByteArray(), extracted)
    }

    @Test
    fun companionLinkerLinksAndPrunesDanglingSymlinks() {
        val toolchain = tmp.newFolder("toolchain")
        val nativeDir = tmp.newFolder("native")
        File(nativeDir, "libnarutama_cli_launcher.so").writeBytes(byteArrayOf(1, 2, 3))

        val packNative = tmp.newFolder("pack_codex")
        File(packNative, "libnarutama_agent_codex.so").writeBytes(byteArrayOf(4))
        File(packNative, "libnarutama_agent_codex_code_mode_host.so").writeBytes(byteArrayOf(5))

        val pack = CompanionPackInspection(
            packageName = CompanionToolingPackVerifier.CODEX_PACK_PACKAGE,
            displayName = "OpenAI Codex CLI Pack",
            installed = true,
            signatureVerified = true,
            versionName = "0.177.3",
            nativeLibraryDir = packNative.absolutePath
        )

        val linked = CompanionAgentLinker.syncLinks(toolchain, nativeDir, listOf(pack))
        assertTrue(AgentId.CODEX.id in linked)
        assertTrue(toolchain.resolve("bin/codex").exists())
        assertTrue(toolchain.resolve("agents/codex/bin/codex").exists())

        // Simulate uninstall by deleting pack native dir and re-syncing.
        packNative.deleteRecursively()
        val after = CompanionAgentLinker.syncLinks(toolchain, nativeDir, listOf(pack.copy(installed = false)))
        assertTrue(after.isEmpty())
        assertFalse(Files.isSymbolicLink(toolchain.resolve("agents/codex/bin/codex").toPath()))
        assertFalse(toolchain.resolve("bin/codex").exists())
    }

    private fun makeMinimalArm64Elf(align: Long, offset: Long, vaddr: Long): ByteArray {
        val bytes = ByteArray(64 + 56)
        bytes[0] = 0x7f
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELFCLASS64
        bytes[5] = 1 // ELFDATA2LSB
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(18, 183) // EM_AARCH64
        buf.putLong(32, 64L)  // e_phoff
        buf.putShort(54, 56)  // e_phentsize
        buf.putShort(56, 1)   // e_phnum
        buf.putInt(64, 1)     // PT_LOAD
        buf.putLong(64 + 8, offset)
        buf.putLong(64 + 16, vaddr)
        buf.putLong(64 + 48, align)
        return bytes
    }

    private fun findZipEntryDataOffset(raw: ByteArray, entryName: String): Int {
        val nameBytes = entryName.toByteArray(StandardCharsets.UTF_8)
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i + 30 + nameBytes.size < raw.size) {
            if (buf.getInt(i) == 0x04034b50) {
                val nameLen = buf.getShort(i + 26).toInt() and 0xFFFF
                val extraLen = buf.getShort(i + 28).toInt() and 0xFFFF
                if (nameLen == nameBytes.size && raw.copyOfRange(i + 30, i + 30 + nameLen).contentEquals(nameBytes)) {
                    return i + 30 + nameLen + extraLen
                }
            }
            i++
        }
        return -1
    }

    private fun buildMinimalTar(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, data) in entries) {
            val header = ByteArray(512)
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
            val sizeOctal = data.size.toString(8).padStart(11, '0').toByteArray(StandardCharsets.US_ASCII)
            System.arraycopy(sizeOctal, 0, header, 124, 11)
            header[156] = '0'.code.toByte()
            out.write(header)
            out.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private fun writeArHeader(out: ByteArrayOutputStream, name: String, size: Int) {
        val header = String.format("%-16s%-12d%-6d%-6d%-8s%-10d`\n", "$name/", 0, 0, 0, "100644", size)
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
    }
}

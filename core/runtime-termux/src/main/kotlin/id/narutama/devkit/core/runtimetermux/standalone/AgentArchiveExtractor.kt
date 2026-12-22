package id.narutama.devkit.core.runtimetermux.standalone

import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/**
 * Pure-Kotlin streaming archive helpers, glibc Termux-path patcher, and 16 KB ELF verifier
 * used by the on-device companion agent APK builder (mirrors runtime/standalone/bundle_agent_clis.py).
 */
object AgentArchiveExtractor {
    const val PAGE_SIZE: Long = 16_384L
    private const val TAR_BLOCK = 512
    private const val MAX_DEB_DATA_BYTES = 64 * 1024 * 1024
    private const val TERMUX_GLIBC_ETC = "/data/data/com.termux/files/usr/glibc/etc/"
    private val AR_MAGIC = "!<arch>\n".toByteArray(StandardCharsets.US_ASCII)

    /**
     * Extracts the raw bytes of the first `ar` member whose name starts with [memberPrefix]
     * (e.g. `"data.tar"` inside a Debian `.deb` package).
     */
    fun readArMember(debFile: File, memberPrefix: String): Pair<String, ByteArray> {
        BufferedInputStream(FileInputStream(debFile), 65_536).use { input ->
            val magic = readExact(input, 8)
            require(magic.contentEquals(AR_MAGIC)) { "Expected a Debian .deb archive (invalid ar magic)." }
            val header = ByteArray(60)
            while (true) {
                val read = readUpTo(input, header, 60)
                if (read == 0) break
                if (read < 60) throw EOFException("Truncated ar member header.")
                val name = String(header, 0, 16, StandardCharsets.US_ASCII).trim().trimEnd('/')
                val sizeStr = String(header, 48, 10, StandardCharsets.US_ASCII).trim()
                val size = sizeStr.toLongOrNull() ?: error("Invalid ar member size: $sizeStr")
                require(size >= 0) { "Negative ar member size." }
                if (name.startsWith(memberPrefix)) {
                    require(size <= MAX_DEB_DATA_BYTES) { "ar member $name exceeds $MAX_DEB_DATA_BYTES bytes." }
                    return name to readExact(input, size.toInt())
                }
                val skip = size + (size % 2L)
                skipExact(input, skip)
            }
        }
        error("Missing $memberPrefix entry inside ${debFile.name}.")
    }

    fun openCompressedTar(memberName: String, rawBytes: ByteArray): InputStream {
        val base = ByteArrayInputStream(rawBytes)
        return when {
            memberName.endsWith(".xz") -> XZInputStream(base)
            memberName.endsWith(".gz") -> GZIPInputStream(base, 65_536)
            memberName.endsWith(".tar") -> base
            else -> error("Unsupported tar compression: $memberName")
        }
    }

    fun openTarGz(file: File): InputStream =
        GZIPInputStream(BufferedInputStream(FileInputStream(file), 65_536), 65_536)

    /**
     * Streams entries from a POSIX/USTAR/PAX/GNU tar stream without buffering full archives in RAM.
     * Invokes [onMatch] for each regular file whose normalized path (leading `./` stripped) is in [wantedPaths].
     */
    fun extractTarEntries(
        tarStream: InputStream,
        wantedPaths: Set<String>,
        onMatch: (normalizedPath: String, content: InputStream, size: Long) -> Unit
    ) {
        val normalizedWanted = wantedPaths.map(::normalizeTarPath).toSet()
        val header = ByteArray(TAR_BLOCK)
        var pendingLongName: String? = null
        var pendingPaxPath: String? = null

        while (true) {
            val count = readUpTo(tarStream, header, TAR_BLOCK)
            if (count == 0) break
            if (count < TAR_BLOCK) throw EOFException("Truncated tar block header.")
            if (header.all { it == 0.toByte() }) break

            val rawName = readNullTerminated(header, 0, 100)
            val prefix = readNullTerminated(header, 345, 155)
            val size = parseTarSize(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val padding = ((TAR_BLOCK - (size % TAR_BLOCK)) % TAR_BLOCK)

            when (typeFlag) {
                'L' -> {
                    require(size <= 65_536) { "GNU long tar name too large." }
                    pendingLongName = String(readExact(tarStream, size.toInt()), StandardCharsets.UTF_8).trimEnd('\u0000')
                    skipExact(tarStream, padding)
                }
                'x' -> {
                    require(size <= 1_048_576) { "PAX header too large." }
                    val pax = String(readExact(tarStream, size.toInt()), StandardCharsets.UTF_8)
                    skipExact(tarStream, padding)
                    pendingPaxPath = parsePaxPath(pax) ?: pendingPaxPath
                }
                'g', 'K' -> {
                    skipExact(tarStream, size + padding)
                }
                '0', '\u0000' -> {
                    val fullName = pendingPaxPath
                        ?: pendingLongName
                        ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                    pendingPaxPath = null
                    pendingLongName = null
                    val normalized = normalizeTarPath(fullName)
                    if (normalized in normalizedWanted) {
                        val bounded = BoundedInputStream(tarStream, size)
                        onMatch(normalized, bounded, size)
                        if (bounded.remaining > 0) skipExact(tarStream, bounded.remaining)
                        skipExact(tarStream, padding)
                    } else {
                        skipExact(tarStream, size + padding)
                    }
                }
                else -> {
                    pendingPaxPath = null
                    pendingLongName = null
                    skipExact(tarStream, size + padding)
                }
            }
        }
    }

    fun normalizeTarPath(raw: String): String =
        raw.trimStart('/').removePrefix("./").trimStart('/')

    /**
     * Replaces Termux-only glibc resolver paths in-place with null-padded `/proc/self/fd/198`,
     * `/proc/self/fd/199`, and `/system/etc/hosts` so the ELF layout remains byte-for-byte intact.
     */
    fun patchGlibcLibc(original: ByteArray): ByteArray {
        val result = original.copyOf()
        val replacements = listOf(
            "resolv.conf" to "/proc/self/fd/198",
            "nsswitch.conf" to "/proc/self/fd/199",
            "hosts" to "/system/etc/hosts"
        )
        for ((name, replacement) in replacements) {
            val needle = ("$TERMUX_GLIBC_ETC$name\u0000").toByteArray(StandardCharsets.US_ASCII)
            val repBytes = replacement.toByteArray(StandardCharsets.US_ASCII)
            require(repBytes.size < needle.size) { "Replacement too long for $name" }
            val padded = ByteArray(needle.size)
            System.arraycopy(repBytes, 0, padded, 0, repBytes.size)
            val matches = findAllOccurrences(result, needle)
            require(matches.size == 1) {
                "Expected exactly 1 pinned glibc path for '$name', found ${matches.size}."
            }
            System.arraycopy(padded, 0, result, matches.first(), padded.size)
        }
        return result
    }

    /**
     * Verifies that [file] is an ELF64 AArch64 binary whose PT_LOAD segments are 16 KB page-aligned.
     * Streams only the ELF header and program headers so large (300–500 MB) binaries use minimal RAM.
     */
    fun verifyArm64Elf16Kb(file: File) {
        RandomAccessFile(file, "r").use { raf ->
            require(raf.length() >= 64) { "${file.name}: too small to be an ELF64 binary." }
            val ehdr = ByteArray(64)
            raf.readFully(ehdr)
            val isElf64Le = ehdr[0] == 0x7f.toByte() &&
                ehdr[1] == 'E'.code.toByte() &&
                ehdr[2] == 'L'.code.toByte() &&
                ehdr[3] == 'F'.code.toByte() &&
                ehdr[4] == 2.toByte() &&
                ehdr[5] == 1.toByte()
            val buf = ByteBuffer.wrap(ehdr).order(ByteOrder.LITTLE_ENDIAN)
            val machine = buf.getShort(18).toInt() and 0xFFFF
            require(isElf64Le && machine == 183) { "${file.name}: expected an ARM64 ELF64 binary." }

            val phOff = buf.getLong(32)
            val phEntSize = buf.getShort(54).toInt() and 0xFFFF
            val phNum = buf.getShort(56).toInt() and 0xFFFF
            require(phEntSize >= 56 && phNum > 0) { "${file.name}: invalid ELF program header table." }
            require(phOff >= 0 && phOff + phEntSize.toLong() * phNum <= raf.length()) {
                "${file.name}: ELF program headers exceed file length."
            }

            var loads = 0
            val phdr = ByteArray(phEntSize)
            val pBuf = ByteBuffer.wrap(phdr).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until phNum) {
                raf.seek(phOff + i.toLong() * phEntSize)
                raf.readFully(phdr)
                val pType = pBuf.getInt(0)
                if (pType == 1) { // PT_LOAD
                    loads++
                    val pOffset = pBuf.getLong(8)
                    val pVaddr = pBuf.getLong(16)
                    val pAlign = pBuf.getLong(48)
                    require(pAlign >= PAGE_SIZE && ((pOffset - pVaddr) and (PAGE_SIZE - 1L)) == 0L) {
                        "${file.name}: ELF PT_LOAD segment is not 16 KB aligned (align=$pAlign)."
                    }
                }
            }
            require(loads > 0) { "${file.name}: ELF has no PT_LOAD segments." }
        }
    }

    private fun parsePaxPath(pax: String): String? {
        for (line in pax.lineSequence()) {
            val space = line.indexOf(' ')
            if (space <= 0) continue
            val kv = line.substring(space + 1)
            if (kv.startsWith("path=")) return kv.removePrefix("path=")
        }
        return null
    }

    private fun parseTarSize(header: ByteArray, offset: Int, length: Int): Long {
        // Base-256 GNU binary size encoding (for files >= 8 GiB, just in case).
        if ((header[offset].toInt() and 0x80) != 0) {
            var value = 0L
            for (i in 1 until length) {
                value = (value shl 8) or (header[offset + i].toLong() and 0xFFL)
            }
            return value
        }
        val text = readNullTerminated(header, offset, length).trim()
        if (text.isEmpty()) return 0L
        return text.toLong(8)
    }

    private fun readNullTerminated(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = offset + length
        while (end < limit && bytes[end] != 0.toByte()) end++
        return String(bytes, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun findAllOccurrences(haystack: ByteArray, needle: ByteArray): List<Int> {
        val hits = mutableListOf<Int>()
        val last = haystack.size - needle.size
        val first = needle[0]
        var i = 0
        while (i <= last) {
            if (haystack[i] == first) {
                var j = 1
                while (j < needle.size && haystack[i + j] == needle[j]) j++
                if (j == needle.size) hits += i
            }
            i++
        }
        return hits
    }

    private fun readUpTo(input: InputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buffer, total, length - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        val n = readUpTo(input, buf, length)
        if (n < length) throw EOFException("Expected $length bytes, got $n.")
        return buf
    }

    private fun skipExact(input: InputStream, length: Long) {
        var remaining = length
        val scratch = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val n = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (n < 0) throw EOFException("Unexpected EOF while skipping $remaining bytes.")
                remaining -= n
            }
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        size: Long
    ) : InputStream() {
        var remaining: Long = size
            private set

        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }
    }
}

package id.narutama.devkit.core.runtimetermux.standalone

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin streaming APK/ZIP writer that places uncompressed (`STORED`) entries
 * on exact byte boundaries (16 KB for ARM64 `.so` libraries under `lib/arm64-v8a/`,
 * 4 bytes for other stored entries) without requiring a separate `zipalign` binary
 * or loading huge `.so` files into RAM.
 */
object AlignedApkBuilder {
    const val ELF_ALIGNMENT: Int = 16_384
    const val DEFAULT_ALIGNMENT: Int = 4
    private const val LOCAL_FILE_HEADER_FIXED_BYTES = 30L
    private const val BUFFER_BYTES = 1024 * 1024
    // 1981-01-01T00:00:00Z (inside valid MS-DOS ZIP epoch 1980..2107 so ZipOutputStream
    // does not inject a 9-byte 0x5455 Extended Timestamp extra field that shifts alignment).
    private const val DETERMINISTIC_DOS_TIME_MS = 347_155_200_000L

    sealed interface EntrySource {
        val entryPath: String
        val stored: Boolean
        val alignment: Int

        data class Bytes(
            override val entryPath: String,
            val data: ByteArray,
            override val stored: Boolean = false,
            override val alignment: Int = DEFAULT_ALIGNMENT
        ) : EntrySource

        data class FileRef(
            override val entryPath: String,
            val file: File,
            override val stored: Boolean = true,
            override val alignment: Int = ELF_ALIGNMENT
        ) : EntrySource
    }

    fun writeAlignedApk(
        outputApk: File,
        entries: List<EntrySource>,
        onBytesWritten: ((written: Long, total: Long) -> Unit)? = null
    ) {
        outputApk.parentFile?.mkdirs()
        val totalBytes = entries.sumOf {
            when (it) {
                is EntrySource.Bytes -> it.data.size.toLong()
                is EntrySource.FileRef -> it.file.length()
            }
        }
        var copiedSoFar = 0L
        val buffer = ByteArray(BUFFER_BYTES)

        BufferedOutputStream(FileOutputStream(outputApk), BUFFER_BYTES).use { buffered ->
            val counter = CountingOutputStream(buffered)
            ZipOutputStream(counter).use { zos ->
                for (source in entries) {
                    val entry = ZipEntry(source.entryPath).apply {
                        time = DETERMINISTIC_DOS_TIME_MS
                    }
                    if (source.stored) {
                        entry.method = ZipEntry.STORED
                        val (size, crc) = when (source) {
                            is EntrySource.Bytes -> {
                                val c = CRC32().apply { update(source.data) }
                                source.data.size.toLong() to c.value
                            }
                            is EntrySource.FileRef -> computeCrcAndSize(source.file, buffer)
                        }
                        entry.size = size
                        entry.compressedSize = size
                        entry.crc = crc

                        val align = source.alignment.coerceAtLeast(1)
                        val nameLen = source.entryPath.toByteArray(StandardCharsets.UTF_8).size
                        val dataStart = counter.bytesWritten + LOCAL_FILE_HEADER_FIXED_BYTES + nameLen
                        val pad = ((align - (dataStart % align)) % align).toInt()
                        if (pad > 0) {
                            entry.extra = ByteArray(pad)
                        }
                    } else {
                        entry.method = ZipEntry.DEFLATED
                    }

                    zos.putNextEntry(entry)
                    if (source.stored) {
                        val align = source.alignment.coerceAtLeast(1)
                        check(counter.bytesWritten % align == 0L) {
                            "Entry ${source.entryPath} misaligned at offset ${counter.bytesWritten} (expected multiple of $align)."
                        }
                    }
                    when (source) {
                        is EntrySource.Bytes -> {
                            zos.write(source.data)
                            copiedSoFar += source.data.size
                            onBytesWritten?.invoke(copiedSoFar, totalBytes)
                        }
                        is EntrySource.FileRef -> {
                            BufferedInputStream(FileInputStream(source.file), BUFFER_BYTES).use { input ->
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    zos.write(buffer, 0, n)
                                    copiedSoFar += n
                                    onBytesWritten?.invoke(copiedSoFar, totalBytes)
                                }
                            }
                        }
                    }
                    zos.closeEntry()
                }
            }
        }
    }

    private fun computeCrcAndSize(file: File, buffer: ByteArray): Pair<Long, Long> {
        val crc = CRC32()
        var total = 0L
        BufferedInputStream(FileInputStream(file), buffer.size).use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                crc.update(buffer, 0, n)
                total += n
            }
        }
        return total to crc.value
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }
}

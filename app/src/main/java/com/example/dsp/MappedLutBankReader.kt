package com.example.dsp

import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Thread-safe, zero-heap-bloat [MappedByteBuffer] utility for reading centroid-indexed
 * binary LUT / DSP banks directly from private storage or uncompressed APK assets.
 *
 * 4 GB RAM & Android 16/17+ Safety Guarantees:
 * - Maps binary files with [FileChannel.MapMode.READ_ONLY] and [ByteOrder.LITTLE_ENDIAN]
 *   so bank payloads live in OS page cache instead of JVM heap.
 * - Validates canonical paths (blocks path traversal), enforces strict file size caps,
 *   and checks 4-byte magic headers before mapping.
 * - Clamps every absolute read offset against [capacity] to prevent BufferUnderflow / OOB crashes.
 * - Releases [FileChannel] / [RandomAccessFile] / [AssetFileDescriptor] cleanly without
 *   using restricted `sun.misc.Cleaner` reflection (100% Android 16/17+ compliant).
 */
class MappedLutBankReader private constructor(
    private val buffer: MappedByteBuffer,
    private val closeAction: () -> Unit
) : Closeable {

    val capacity: Int = buffer.capacity()

    @Volatile
    private var closed: Boolean = false

    fun getByteAt(offset: Int): Byte {
        if (closed || capacity <= 0) return 0
        val safeOffset = offset.coerceIn(0, capacity - 1)
        return buffer.get(safeOffset)
    }

    fun getIntAt(offset: Int): Int {
        if (closed || capacity < 4) return 0
        val safeOffset = offset.coerceIn(0, capacity - 4)
        return buffer.getInt(safeOffset)
    }

    fun getFloatAt(offset: Int): Float {
        if (closed || capacity < 4) return 0f
        val safeOffset = offset.coerceIn(0, capacity - 4)
        val value = buffer.getFloat(safeOffset)
        return if (value.isFinite()) value else 0f
    }

    /**
     * Zero-allocation slice copy into a caller-owned primitive [dest] scratch array.
     */
    fun readBytesInto(offset: Int, dest: ByteArray, length: Int = dest.size): Int {
        if (closed || capacity <= 0 || length <= 0) return 0
        val start = offset.coerceIn(0, capacity - 1)
        val count = length.coerceAtMost(dest.size).coerceAtMost(capacity - start)
        for (i in 0 until count) {
            dest[i] = buffer.get(start + i)
        }
        return count
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { closeAction() }
    }

    companion object {
        const val MAX_BANK_FILE_BYTES: Long = 64L * 1024L * 1024L // 64 MB security cap

        /**
         * Opens a binary LUT/DSP bank file inside [allowedRootDir] with strict canonical-path
         * traversal protection, file-size bounds, and 4-byte magic header validation.
         */
        fun openFile(
            file: File,
            allowedRootDir: File,
            expectedMagic: String,
            expectedMinBytes: Long
        ): MappedLutBankReader {
            require(expectedMagic.length == 4) { "Magic header must be 4 ASCII bytes" }
            val canonicalRoot = allowedRootDir.canonicalFile
            val canonicalTarget = file.canonicalFile
            val rootPath = canonicalRoot.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
            if (!canonicalTarget.path.startsWith(rootPath)) {
                throw SecurityException("Path traversal blocked for LUT bank: ${file.name}")
            }

            val length = canonicalTarget.length()
            if (length < expectedMinBytes || length > MAX_BANK_FILE_BYTES) {
                throw IllegalArgumentException("Invalid LUT bank size: $length bytes")
            }

            val raf = RandomAccessFile(canonicalTarget, "r")
            return try {
                val channel = raf.channel
                val mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0L, length)
                mapped.order(ByteOrder.LITTLE_ENDIAN)
                validateMagic(mapped, expectedMagic)
                MappedLutBankReader(mapped) {
                    runCatching { channel.close() }
                    runCatching { raf.close() }
                }
            } catch (t: Throwable) {
                runCatching { raf.close() }
                throw t
            }
        }

        /**
         * Opens an uncompressed APK asset (configured via `noCompress += listOf("bin", "npz")`)
         * directly as a read-only [MappedByteBuffer] without copying into heap or temp files.
         */
        fun openAsset(
            context: Context,
            assetFileName: String,
            expectedMagic: String,
            expectedMinBytes: Long
        ): MappedLutBankReader {
            require(!assetFileName.contains("..")) { "Invalid asset path" }
            val afd: AssetFileDescriptor = context.assets.openFd(assetFileName)
            val fis = FileInputStream(afd.fileDescriptor)
            return try {
                val length = afd.length
                if (length < expectedMinBytes || length > MAX_BANK_FILE_BYTES) {
                    throw IllegalArgumentException("Invalid asset LUT size: $length")
                }
                val channel = fis.channel
                val mapped = channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, length)
                mapped.order(ByteOrder.LITTLE_ENDIAN)
                validateMagic(mapped, expectedMagic)
                MappedLutBankReader(mapped) {
                    runCatching { channel.close() }
                    runCatching { fis.close() }
                    runCatching { afd.close() }
                }
            } catch (t: Throwable) {
                runCatching { fis.close() }
                runCatching { afd.close() }
                throw t
            }
        }

        private fun validateMagic(buf: MappedByteBuffer, expectedMagic: String) {
            if (buf.capacity() < 4) throw IllegalArgumentException("Truncated LUT bank header")
            for (i in 0 until 4) {
                if (buf.get(i).toInt().toChar() != expectedMagic[i]) {
                    throw IllegalArgumentException("Corrupt LUT bank magic header")
                }
            }
        }
    }
}

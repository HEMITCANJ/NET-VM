package net.netvm.app.core.ingest

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Thrown when a sparse image is malformed. */
class SparseImageException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Android sparse image (`system.img` as shipped by GSI and most factory packages).
 *
 * The format is a sequence of chunks over a fixed block size; `DON'T_CARE` chunks carry no data at
 * all, which is why an 8 GB sparse image can be a few megabytes on disk and why the guest cannot
 * boot one until it has been expanded back to a plain image.
 *
 * Little-endian throughout — see [FormatDetector] for why every read here is explicitly LE.
 */
object SparseImage {

    const val MAGIC = 0xED26FF3AL

    /** `magic, major, minor, file_hdr_sz, chunk_hdr_sz, blk_sz, total_blks, total_chunks, checksum`. */
    const val HEADER_SIZE = 28
    const val CHUNK_HEADER_SIZE = 12

    const val CHUNK_RAW = 0xCAC1
    const val CHUNK_DONT_CARE = 0xCAC2
    const val CHUNK_FILL = 0xCAC3
    const val CHUNK_CRC32 = 0xCAC4

    /** Refuse to expand into more than this — a corrupt `total_blks` must not fill the disk. */
    const val MAX_OUTPUT_BYTES = 64L * 1024 * 1024 * 1024

    data class Header(
        val majorVersion: Int,
        val minorVersion: Int,
        val blockSize: Int,
        val totalBlocks: Int,
        val totalChunks: Int,
        val fileHeaderSize: Int,
        val chunkHeaderSize: Int,
    ) {
        val expandedSizeBytes: Long get() = totalBlocks.toLong() * blockSize.toLong()
    }

    fun readHeader(input: InputStream): Header {
        val raw = readFully(input, HEADER_SIZE, "sparse header")
        if (readU32LE(raw, 0) != MAGIC) {
            throw SparseImageException("not an Android sparse image (bad magic)")
        }
        val major = readU16LE(raw, 4)
        val minor = readU16LE(raw, 6)
        val fileHeaderSize = readU16LE(raw, 8)
        val chunkHeaderSize = readU16LE(raw, 10)
        val blockSize = readU32LE(raw, 12).toInt()
        val totalBlocks = readU32LE(raw, 16).toInt()
        val totalChunks = readU32LE(raw, 20).toInt()

        if (fileHeaderSize < HEADER_SIZE || chunkHeaderSize < CHUNK_HEADER_SIZE) {
            throw SparseImageException("unsupported sparse header sizes ($fileHeaderSize/$chunkHeaderSize)")
        }
        if (blockSize <= 0 || blockSize and (blockSize - 1) != 0) {
            throw SparseImageException("sparse block size $blockSize is not a power of two")
        }
        if (totalBlocks < 0 || totalChunks < 0) {
            throw SparseImageException("sparse image declares negative block or chunk counts")
        }

        // Skip any header extension the format allows beyond the fixed 28 bytes.
        skipFully(input, fileHeaderSize - HEADER_SIZE)

        return Header(
            majorVersion = major,
            minorVersion = minor,
            blockSize = blockSize,
            totalBlocks = totalBlocks,
            totalChunks = totalChunks,
            fileHeaderSize = fileHeaderSize,
            chunkHeaderSize = chunkHeaderSize,
        )
    }

    /**
     * Expands a sparse image into a plain one, returning the number of bytes written.
     *
     * `DON'T_CARE` chunks are materialised as zeros rather than skipped, because the output is a
     * plain partition image the guest will mount directly.
     *
     * @param onProgress invoked with (bytes written, expected total) after each chunk.
     */
    fun unsparse(
        input: InputStream,
        output: OutputStream,
        onProgress: ((written: Long, total: Long) -> Unit)? = null,
    ): Long {
        val header = readHeader(input)
        if (header.majorVersion != 1) {
            throw SparseImageException("sparse image format version ${header.majorVersion} is not supported")
        }
        if (header.expandedSizeBytes > MAX_OUTPUT_BYTES) {
            throw SparseImageException(
                "sparse image would expand to ${header.expandedSizeBytes} bytes, over the limit",
            )
        }

        var written = 0L
        repeat(header.totalChunks) {
            val chunkHeader = readFully(input, header.chunkHeaderSize, "chunk header")
            val type = readU16LE(chunkHeader, 0)
            val chunkBlocks = readU32LE(chunkHeader, 4).toInt()
            val chunkTotalSize = readU32LE(chunkHeader, 8).toInt()
            val payloadSize = chunkTotalSize - header.chunkHeaderSize

            if (chunkBlocks < 0 || payloadSize < 0) {
                throw SparseImageException("chunk $it declares a negative size")
            }

            val expectedPayload = when (type) {
                CHUNK_RAW -> chunkBlocks * header.blockSize
                CHUNK_FILL -> 4
                CHUNK_CRC32 -> 4
                CHUNK_DONT_CARE -> 0
                else -> throw SparseImageException(
                    "chunk $it has unknown type 0x${type.toString(16)}",
                )
            }
            if (payloadSize != expectedPayload) {
                throw SparseImageException(
                    "chunk $it payload is $payloadSize bytes, expected $expectedPayload",
                )
            }

            val chunkBytes = chunkBlocks.toLong() * header.blockSize.toLong()

            when (type) {
                CHUNK_RAW -> written += copyFully(input, output, payloadSize.toLong())
                CHUNK_FILL -> {
                    val pattern = readFully(input, 4, "fill pattern")
                    writePattern(output, pattern, chunkBytes)
                    written += chunkBytes
                }
                CHUNK_DONT_CARE -> {
                    writeZeros(output, chunkBytes)
                    written += chunkBytes
                }
                CHUNK_CRC32 -> skipFully(input, 4)
            }

            onProgress?.invoke(written, header.expandedSizeBytes)
        }

        if (written != header.expandedSizeBytes) {
            throw SparseImageException(
                "sparse image wrote $written bytes but declared ${header.expandedSizeBytes}",
            )
        }
        return written
    }

    /** True when [header] starts with the sparse magic — cheaper than a full header read. */
    fun looksLikeSparse(header: ByteArray): Boolean =
        header.size >= 4 && readU32LE(header, 0) == MAGIC

    private fun writePattern(output: OutputStream, pattern: ByteArray, totalBytes: Long) {
        val block = ByteArray(64 * 1024)
        var offset = 0
        var remaining = totalBytes
        while (remaining > 0) {
            val count = minOf(block.size.toLong(), remaining).toInt()
            for (i in 0 until count) {
                block[i] = pattern[offset % pattern.size]
                offset++
            }
            output.write(block, 0, count)
            remaining -= count
        }
    }

    private fun writeZeros(output: OutputStream, totalBytes: Long) {
        val block = ByteArray(64 * 1024)
        var remaining = totalBytes
        while (remaining > 0) {
            val count = minOf(block.size.toLong(), remaining).toInt()
            output.write(block, 0, count)
            remaining -= count
        }
    }

    private fun copyFully(input: InputStream, output: OutputStream, bytes: Long): Long {
        var remaining = bytes
        val block = ByteArray(64 * 1024)
        while (remaining > 0) {
            val count = minOf(block.size.toLong(), remaining).toInt()
            val read = input.read(block, 0, count)
            if (read < 0) throw SparseImageException("sparse image truncated mid-chunk")
            output.write(block, 0, read)
            remaining -= read
        }
        return bytes
    }

    internal fun readFully(input: InputStream, count: Int, what: String): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw IOException("sparse image truncated while reading $what")
            offset += read
        }
        return buffer
    }

    private fun skipFully(input: InputStream, count: Int) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skip(remaining.toLong())
            if (skipped <= 0) {
                if (input.read() < 0) throw IOException("sparse image truncated while skipping")
                remaining--
            } else {
                remaining -= skipped.toInt()
            }
        }
    }

    internal fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    internal fun readU32LE(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 3 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }
}

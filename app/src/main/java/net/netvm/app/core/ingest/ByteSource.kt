package net.netvm.app.core.ingest

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Random-access byte reader.
 *
 * The import pipeline needs to peek at headers and read a manifest from three different places —
 * a plain file, a window inside a zip entry, and an in-memory buffer in tests — so the payload
 * reader is written against this instead of `File`.
 */
interface ByteSource {
    /** Total size in bytes of the whole source (not just the window). */
    val size: Long

    /** Reads [length] bytes starting at absolute [offset] into [destination] at [destinationOffset]. */
    fun read(offset: Long, destination: ByteArray, destinationOffset: Int = 0, length: Int = destination.size)
}

class FileByteSource(private val file: File) : ByteSource {

    override val size: Long = file.length()

    override fun read(offset: Long, destination: ByteArray, destinationOffset: Int, length: Int) {
        require(offset >= 0) { "offset must not be negative" }
        require(length >= 0) { "length must not be negative" }
        if (offset + length > size) {
            throw IOException("read of $length bytes at $offset runs past end of ${file.name} ($size bytes)")
        }
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(destination, destinationOffset, length)
        }
    }
}

/** A source that is itself already in memory — used for tests and for zip entries held on disk. */
class ByteArrayByteSource(
    private val bytes: ByteArray,
    override val size: Long = bytes.size.toLong(),
) : ByteSource {

    override fun read(offset: Long, destination: ByteArray, destinationOffset: Int, length: Int) {
        require(offset >= 0 && length >= 0) { "offset and length must not be negative" }
        if (offset + length > bytes.size) {
            throw IOException("read of $length bytes at $offset runs past end of buffer (${bytes.size} bytes)")
        }
        System.arraycopy(bytes, offset.toInt(), destination, destinationOffset, length)
    }
}

/**
 * A byte range inside a larger source, used to address `payload.bin` when it is a stored entry of
 * an OTA zip rather than a standalone file.
 */
class WindowedByteSource(
    private val delegate: ByteSource,
    private val windowOffset: Long,
    private val windowLength: Long,
) : ByteSource {

    init {
        require(windowOffset >= 0) { "windowOffset must not be negative" }
        require(windowLength >= 0) { "windowLength must not be negative" }
        require(windowOffset + windowLength <= delegate.size) {
            "window [$windowOffset, ${windowOffset + windowLength}) exceeds source size ${delegate.size}"
        }
    }

    override val size: Long get() = windowLength

    override fun read(offset: Long, destination: ByteArray, destinationOffset: Int, length: Int) {
        require(offset >= 0) { "offset must not be negative" }
        if (offset + length > windowLength) {
            throw IOException("read of $length bytes at $offset runs past end of window ($windowLength bytes)")
        }
        delegate.read(windowOffset + offset, destination, destinationOffset, length)
    }
}

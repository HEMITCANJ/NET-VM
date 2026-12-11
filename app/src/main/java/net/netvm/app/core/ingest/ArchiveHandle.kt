package net.netvm.app.core.ingest

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.zip.ZipFile

/** One member of a ROM archive or recovery ZIP. */
data class ArchiveEntry(
    val name: String,
    val size: Long,
    /** Byte offset of the member's payload inside the archive; -1 when not addressable (deflated zip). */
    val offset: Long,
) {
    val isDirectory: Boolean get() = name.endsWith("/")
}

/** Thrown when an archive cannot be read. */
class ArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Read-only view of a ZIP or TAR container.
 *
 * Both the recovery-ZIP and whole-ROM import paths need the same three things — enumerate members,
 * probe a member's first bytes for magic detection, and copy a member out — so they share this.
 */
abstract class ArchiveHandle : Closeable {

    abstract val entries: List<ArchiveEntry>

    abstract fun open(entry: ArchiveEntry): InputStream

    fun find(name: String): ArchiveEntry? =
        entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Reads up to [length] bytes from the start of [entry] — used for format detection. */
    fun probe(entry: ArchiveEntry, length: Int = FormatDetector.PROBE_SIZE): ByteArray {
        open(entry).use { stream ->
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = stream.read(buffer, read, length - read)
                if (n < 0) break
                read += n
            }
            return if (read == length) buffer else buffer.copyOf(read)
        }
    }

    companion object {
        /** Opens whichever container the file actually is, or throws [ArchiveException]. */
        fun open(file: File): ArchiveHandle {
            val probe = ByteArray(8)
            file.inputStream().use { stream ->
                val read = stream.read(probe)
                if (read < 4) throw ArchiveException("${file.name} is too small to be an archive")
            }
            return when {
                probe.startsWithAscii("PK\u0003\u0004") || probe.startsWithAscii("PK\u0005\u0006") ->
                    ZipArchiveHandle(file)
                probe.startsWithAscii("ustar") || looksLikeTar(file) ->
                    TarArchiveHandle(file)
                probe.isGzip() -> throw ArchiveException(
                    "${file.name} is gzip-compressed; unpack it first (NETVM reads .tar/.zip directly)",
                )
                else -> throw ArchiveException("${file.name} is not a ZIP or TAR archive")
            }
        }

        /** ustar puts its magic at 257, but old V7 tars have no magic at all — sniff the size field. */
        private fun looksLikeTar(file: File): Boolean {
            if (file.length() < 512) return false
            val header = ByteArray(512)
            file.inputStream().use { stream ->
                var read = 0
                while (read < 512) {
                    val n = stream.read(header, read, 512 - read)
                    if (n < 0) break
                    read += n
                }
                if (read < 512) return false
            }
            val sizeField = String(header, 124, 12, Charsets.US_ASCII)
            if (!sizeField.all { it in '0'..'7' || it == ' ' || it == '\u0000' }) return false
            if (sizeField.isBlank()) return false
            val typeFlag = header[156].toInt().toChar()
            return typeFlag in setOf('\u0000', '0', '5', 'L', 'x', 'g')
        }

        private fun ByteArray.startsWithAscii(prefix: String): Boolean {
            if (size < prefix.length) return false
            return prefix.indices.all { this[it] == prefix[it].code.toByte() }
        }

        private fun ByteArray.isGzip(): Boolean =
            size >= 2 && this[0] == 0x1F.toByte() && this[1] == 0x8B.toByte()
    }
}

class ZipArchiveHandle(private val file: File) : ArchiveHandle() {

    private val zip = try {
        ZipFile(file)
    } catch (e: IOException) {
        throw ArchiveException("${file.name} is not a readable ZIP: ${e.message}", e)
    }

    override val entries: List<ArchiveEntry> = zip.entries().asSequence()
        .filter { !it.isDirectory }
        .map { ArchiveEntry(it.name, it.size, offset = -1L) }
        .toList()

    override fun open(entry: ArchiveEntry): InputStream {
        val zipEntry = zip.getEntry(entry.name)
            ?: throw ArchiveException("entry '${entry.name}' vanished from ${file.name}")
        return zip.getInputStream(zipEntry)
    }

    override fun close() {
        zip.close()
    }
}

/**
 * Sequential TAR reader.
 *
 * TAR has no central directory, so the only way to enumerate is to walk the 512-byte headers. GNU
 * long-name (`L`) and pax (`x`) members are handled because real ROM archives routinely exceed the
 * 100-byte ustar name field.
 */
class TarArchiveHandle(private val file: File) : ArchiveHandle() {

    override val entries: List<ArchiveEntry> = scan()

    private fun scan(): List<ArchiveEntry> {
        val result = mutableListOf<ArchiveEntry>()
        var pendingLongName: String? = null
        var offset = 0L
        val length = file.length()

        RandomAccessReader(file).use { reader ->
            while (offset + BLOCK_SIZE <= length) {
                val header = reader.readBlock(offset) ?: break
                if (isZeroBlock(header)) break

                val storedName = String(header, 0, 100, CHARSET).trimEnd('\u0000')
                val size = parseOctal(header, 124, 12) ?: break
                val typeFlag = header[156].toInt().toChar()

                val dataOffset = offset + BLOCK_SIZE
                val paddedSize = roundUpToBlock(size)

                when (typeFlag) {
                    TYPE_LONG_NAME -> {
                        // The member's data is the real file name, NUL-terminated. Cap the read:
                        // a corrupt size field must not turn into a multi-gigabyte allocation.
                        val nameLength = minOf(size, MAX_LONG_NAME_BYTES.toLong()).toInt()
                        val nameBytes = reader.readRange(dataOffset, nameLength)
                        pendingLongName = String(nameBytes, CHARSET).trimEnd('\u0000')
                    }
                    TYPE_PAX_EXTENDED, TYPE_PAX_GLOBAL -> {
                        // Only carries overrides we do not need for partition discovery; skip it.
                    }
                    TYPE_REGULAR, TYPE_REGULAR_ALT, TYPE_DIRECTORY -> {
                        val name = (pendingLongName ?: storedName).trimEnd('/')
                        if (name.isNotEmpty() && typeFlag != TYPE_DIRECTORY) {
                            result += ArchiveEntry(
                                name = name,
                                size = size,
                                offset = if (size > 0) dataOffset else -1L,
                            )
                        }
                        pendingLongName = null
                    }
                    else -> pendingLongName = null
                }

                offset = dataOffset + paddedSize
            }
        }

        return result
    }

    override fun open(entry: ArchiveEntry): InputStream {
        if (entry.offset < 0) throw ArchiveException("entry '${entry.name}' has no addressable data")
        val reader = RandomAccessReader(file)
        return object : InputStream() {
            private var position = entry.offset
            private val remaining: Long get() = entry.offset + entry.size - position
            private val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

            override fun read(): Int {
                val single = ByteArray(1)
                return if (read(single, 0, 1) <= 0) -1 else single[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (remaining <= 0) return -1
                val want = minOf(len.toLong(), remaining, buffer.size.toLong()).toInt()
                reader.readRange(position, buffer, 0, want)
                System.arraycopy(buffer, 0, b, off, want)
                position += want
                return want
            }

            override fun close() {
                reader.close()
            }
        }
    }

    override fun close() = Unit

    companion object {
        const val BLOCK_SIZE = 512

        /** Longest GNU long-name member we will read; real paths never come close. */
        const val MAX_LONG_NAME_BYTES = 64 * 1024

        private val CHARSET: Charset = Charsets.UTF_8
        private const val TYPE_REGULAR = '\u0000'
        private const val TYPE_REGULAR_ALT = '0'
        private const val TYPE_DIRECTORY = '5'
        private const val TYPE_LONG_NAME = 'L'
        private const val TYPE_PAX_EXTENDED = 'x'
        private const val TYPE_PAX_GLOBAL = 'g'

        internal fun roundUpToBlock(size: Long): Long =
            ((size + BLOCK_SIZE - 1) / BLOCK_SIZE) * BLOCK_SIZE

        internal fun isZeroBlock(block: ByteArray): Boolean = block.all { it == 0.toByte() }

        /** TAR sizes are NUL/space-padded octal; returns null when the field is not a number. */
        internal fun parseOctal(header: ByteArray, offset: Int, length: Int): Long? {
            if (header.size < offset + length) return null
            val raw = String(header, offset, length, Charsets.US_ASCII).trimEnd('\u0000', ' ')
            if (raw.isBlank()) return 0L
            if (!raw.all { it in '0'..'7' }) return null
            return raw.fold(0L) { acc, c -> acc * 8 + (c - '0') }
        }
    }
}

/** Small RandomAccessFile wrapper that never leaves a descriptor open between calls. */
internal class RandomAccessReader(private val file: File) : Closeable {

    private val raf = java.io.RandomAccessFile(file, "r")

    fun readBlock(offset: Long): ByteArray? {
        if (offset >= raf.length()) return null
        val block = ByteArray(TarArchiveHandle.BLOCK_SIZE)
        raf.seek(offset)
        val read = raf.read(block)
        return if (read == block.size) block else null
    }

    fun readRange(offset: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        raf.seek(offset)
        raf.readFully(bytes)
        return bytes
    }

    fun readRange(offset: Long, destination: ByteArray, destinationOffset: Int, length: Int) {
        raf.seek(offset)
        raf.readFully(destination, destinationOffset, length)
    }

    override fun close() {
        raf.close()
    }
}

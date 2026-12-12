/* NETVM addition, 2026-12-12: block-level image writer (host-side "fastboot flash"). GPL-3.0; see LICENSE. */
package app.aemu.core

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Overwrites a partition image file block by block, the way `fastboot flash` writes a partition: the source image is
 * copied into the target in 512-byte blocks, at the same offsets, with nothing in between.
 *
 * What makes it safe to point at a file that matters:
 *  - the target is copied to "<target>.bak" before the first byte is written;
 *  - every write goes to the offset it was read from (the target's size is checked against the running count), so a
 *    short read or a short write can never shift the rest of the image;
 *  - the SHA-256 of what was written is computed on the way, and the target is read back afterwards: a size or checksum
 *    mismatch is a failure, not a silent half-flash;
 *  - anything that throws (IO error, cancellation, mismatch) rolls the target back to the backup - or deletes it when
 *    there was none - before the exception leaves this method.
 *
 * It is deliberately free: no partition name is checked, no package is verified, no signature is required. Whatever the
 * caller hands over as [source] is written. What the guest makes of the bytes is the caller's business (see
 * [FlashPartitions]); this object only guarantees that the bytes land exactly, or not at all.
 */
object ImageBlockWriter {
    /** The unit every write is aligned to. */
    const val BLOCK = 512L
    /** Bytes moved per read/write: 128 blocks, a multiple of [BLOCK]. */
    private const val CHUNK = BLOCK * 128

    /** What a successful write did: [backup] is null when the target did not exist before. */
    class Result(val target: File, val backup: File?, val bytes: Long, val sha256: String)

    /** The file the target is backed up to before a write. */
    fun backupOf(target: File): File = File(target.parentFile, target.name + ".bak")

    /** Lower-case hex SHA-256 of a file. */
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val buf = ByteBuffer.allocate(CHUNK.toInt())
            var pos = 0L
            val size = ch.size()
            while (pos < size) {
                buf.clear()
                val n = ch.read(buf, pos)
                if (n <= 0) break
                md.update(buf.array(), 0, n)
                pos += n
            }
        }
        return hex(md.digest())
    }

    /**
     * Writes [source] over [target] in 512-byte blocks. The target's previous content is kept as "<target>.bak" and put
     * back if anything goes wrong; a failure is always reported, never swallowed.
     *
     * @param progress (bytes written, bytes to write)
     * @param cancelled polled between blocks; a true value aborts and rolls back
     */
    fun write(
        source: File,
        target: File,
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): Result {
        if (!source.isFile) throw IOException("the source image does not exist: ${source.name}")
        val parent = target.parentFile ?: throw IOException("the target has no parent folder: ${target.name}")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create ${parent.name}")
        if (Files.isSymbolicLink(target.toPath())) throw IOException("refusing to write through a link: ${target.name}")
        val total = source.length()
        val backup = backupOf(target)
        val existed = target.isFile
        var done = false
        try {
            if (existed) copy(target, backup, null)
            val md = MessageDigest.getInstance("SHA-256")
            FileChannel.open(source.toPath(), StandardOpenOption.READ).use { src ->
                FileChannel.open(target.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING).use { dst ->
                    val buf = ByteBuffer.allocate(CHUNK.toInt())
                    var pos = 0L
                    while (pos < total) {
                        if (cancelled()) throw IOException("cancelled")
                        val want = minOf(CHUNK, total - pos).toInt()
                        buf.clear()
                        buf.limit(want)
                        while (buf.hasRemaining()) {
                            val n = src.read(buf, pos + (want - buf.remaining()))
                            // a positional read that moves nothing would spin forever: treat it as the end of the source
                            if (n <= 0) throw IOException("the source image ends early (at $pos of $total bytes)")
                        }
                        md.update(buf.array(), 0, want)
                        buf.flip()
                        var at = pos
                        while (buf.hasRemaining()) {
                            val n = dst.write(buf, at)
                            if (n <= 0) throw IOException("the target cannot take more data (at $at of $total bytes)")
                            at += n
                        }
                        pos += want
                        // the block lands exactly where it was read from: a drifted offset would shift every later block.
                        // The writes are positional, so they never move the channel position: the file size is what tells.
                        if (dst.size() != pos) throw IOException("the target position drifted ($pos expected, ${dst.size()} found)")
                        progress(pos, total)
                    }
                    dst.force(true)
                }
            }
            val digest = hex(md.digest())
            if (target.length() != total) throw IOException("the target is ${target.length()} bytes, $total were written")
            if (sha256(target) != digest) throw IOException("the target does not match what was written (checksum)")
            done = true
            return Result(target, if (existed) backup else null, total, digest)
        } finally {
            if (!done) rollback(target, backup, existed)
        }
    }

    /** Puts [backup] back over [target]; false when there is nothing to restore. */
    fun restore(target: File, backup: File): Boolean {
        if (!backup.isFile) return false
        return runCatching { copy(backup, target, null); true }.getOrDefault(false)
    }

    private fun rollback(target: File, backup: File, existed: Boolean) {
        runCatching {
            if (existed && backup.isFile) copy(backup, target, null) else target.delete()
        }
    }

    /** A plain block copy that replaces [to] with [from]; no backup, no rollback (the caller owns those). */
    private fun copy(from: File, to: File, progress: ((Long, Long) -> Unit)?) {
        val total = from.length()
        FileChannel.open(from.toPath(), StandardOpenOption.READ).use { src ->
            FileChannel.open(to.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING).use { dst ->
                val buf = ByteBuffer.allocate(CHUNK.toInt())
                var pos = 0L
                while (pos < total) {
                    val want = minOf(CHUNK, total - pos).toInt()
                    buf.clear()
                    buf.limit(want)
                    while (buf.hasRemaining()) {
                        val n = src.read(buf, pos + (want - buf.remaining()))
                        if (n <= 0) throw IOException("${from.name} ends early")
                    }
                    buf.flip()
                    var at = pos
                    while (buf.hasRemaining()) {
                        val n = dst.write(buf, at)
                        if (n <= 0) throw IOException("${to.name} cannot take more data")
                        at += n
                    }
                    pos += want
                    progress?.invoke(pos, total)
                }
                dst.force(true)
            }
        }
    }

    private fun hex(b: ByteArray) = StringBuilder(b.size * 2).apply {
        for (x in b) append(Character.forDigit((x.toInt() shr 4) and 0xf, 16)).append(Character.forDigit(x.toInt() and 0xf, 16))
    }.toString()
}

package net.netvm.app.core.transfer

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Thrown when a transfer is refused before any bytes move. */
class TransferException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Direction of a VM ⇄ host exchange. */
enum class TransferDirection {
    /** Host file copied into the guest. */
    INTO_VM,

    /** Guest file copied out to the host. */
    OUT_OF_VM,
}

/** Result of a completed copy. */
data class TransferResult(
    val direction: TransferDirection,
    val bytesCopied: Long,
    val sourceLabel: String,
    val targetLabel: String,
)

/**
 * Resolves a path *inside* a virtual machine against that VM's root directory.
 *
 * This is the security boundary of the whole transfer feature: a guest-supplied path such as
 * `../../../../data/data/com.android.providers.settings/databases/settings.db` must not be able to
 * reach outside the VM. The check is canonical-path based rather than string based, so symlinks and
 * `..` segments are both covered.
 */
object GuestPaths {

    /**
     * @throws TransferException when [guestPath] is absolute-and-hostile, relative in a way that
     *   escapes the root, or otherwise resolves outside it.
     */
    fun resolve(root: File, guestPath: String): File {
        if (guestPath.isBlank()) throw TransferException("guest path must not be blank")

        // Guest paths are always absolute from the guest's point of view; strip the leading slash
        // so it becomes relative to the VM root we are resolving against.
        val relative = guestPath.removePrefix("/")
        if (relative.isEmpty()) throw TransferException("'$guestPath' refers to the VM root itself")

        val candidate = File(root, relative)
        val rootCanonical = root.canonicalFile
        val candidateCanonical = candidate.canonicalFile

        val rootPrefix = rootCanonical.path + File.separator
        if (candidateCanonical.path != rootCanonical.path &&
            !candidateCanonical.path.startsWith(rootPrefix)
        ) {
            throw TransferException("'$guestPath' escapes the virtual machine's directory")
        }
        return candidateCanonical
    }

    /** Inverse of [resolve]: the path to show the user for a file inside the VM. */
    fun toGuestPath(root: File, file: File): String {
        val relative = file.canonicalFile.toRelativeString(root.canonicalFile)
        return "/" + relative.replace(File.separatorChar, '/')
    }
}

/**
 * Byte movement shared by both transfer directions.
 *
 * Deliberately stream-based: VM images and host media are routinely larger than available heap, so
 * nothing here may ever call `readBytes()`.
 */
object FileTransfer {

    /** 256 KiB balances syscall count against the memory a single copy reserves. */
    const val BUFFER_SIZE = 256 * 1024

    /**
     * Copies [source] to [sink], returning the number of bytes moved.
     *
     * Both streams are always closed, including on failure — an import that throws halfway must not
     * leave a file handle pinned against a multi-gigabyte image.
     */
    fun copy(
        source: InputStream,
        sink: OutputStream,
        expectedBytes: Long? = null,
        onProgress: ((copied: Long, total: Long?) -> Unit)? = null,
    ): Long {
        var copied = 0L
        try {
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                sink.write(buffer, 0, read)
                copied += read
                onProgress?.invoke(copied, expectedBytes)
            }
            sink.flush()
        } finally {
            runCatching { source.close() }
            runCatching { sink.close() }
        }

        if (expectedBytes != null && expectedBytes >= 0 && copied != expectedBytes) {
            throw TransferException(
                "expected $expectedBytes bytes but copied $copied — the file is truncated",
            )
        }
        return copied
    }

    /** Copies one file into another, refusing to clobber unless [overwrite] is set. */
    fun copyFile(
        source: File,
        target: File,
        overwrite: Boolean = false,
        onProgress: ((copied: Long, total: Long?) -> Unit)? = null,
    ): TransferResult {
        if (!source.isFile) throw TransferException("no such file: ${source.path}")
        if (target.exists() && !overwrite) {
            throw TransferException("${target.name} already exists")
        }

        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw TransferException("cannot create directory ${parent.path}")
            }
        }

        val bytes = try {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    copy(input, output, source.length(), onProgress)
                }
            }
        } catch (e: IOException) {
            // A failed copy must not leave a half-written target behind for the next attempt.
            target.delete()
            throw TransferException("copy failed: ${e.message}", e)
        }

        return TransferResult(
            direction = TransferDirection.INTO_VM,
            bytesCopied = bytes,
            sourceLabel = source.name,
            targetLabel = target.name,
        )
    }
}

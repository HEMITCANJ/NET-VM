package net.netvm.app.importing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/** Thrown when a picked document cannot be materialised onto local storage. */
class ContentUriException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Turns a `content://` URI from the Storage Access Framework into a plain file the import
 * pipeline can seek in.
 *
 * The ingest layer needs random access (the payload header and TAR indexes are both
 * offset-addressed), which `ContentResolver.openInputStream` cannot provide — so the document is
 * copied into the cache directory once and everything downstream works against that file.
 */
object ContentUris {

    /** How many bytes to read before giving up on a document name. */
    private const val NAME_PROBE = 64 * 1024

    fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path ?: "import").name

        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                        cursor.getString(index)
                    } else {
                        null
                    }
                }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                ?: "import"
        } catch (_: Exception) {
            "import"
        }
    }

    /**
     * Copies [uri] into [cacheDir] and returns the local file.
     *
     * The copy is written to a `.part` name first and renamed on completion, so an interrupted
     * import can never be mistaken for a finished one.
     */
    fun materialize(context: Context, uri: Uri, cacheDir: File, onProgress: ((Long) -> Unit)? = null): File {
        val name = sanitize(displayName(context, uri))
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw ContentUriException("cannot create ${cacheDir.absolutePath}")
        }

        val target = File(cacheDir, name)
        if (target.isFile && target.length() > 0) return target

        val partial = File(cacheDir, "$name.part")
        try {
            val source = context.contentResolver.openInputStream(uri)
                ?: throw ContentUriException("cannot open $uri")

            source.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        onProgress?.invoke(copied)
                    }
                    output.flush()
                }
            }

            if (target.exists()) target.delete()
            if (!partial.renameTo(target)) {
                throw ContentUriException("cannot move ${partial.name} into place")
            }
            return target
        } catch (e: IOException) {
            partial.delete()
            throw ContentUriException("cannot read the picked document: ${e.message}", e)
        } catch (e: SecurityException) {
            partial.delete()
            throw ContentUriException("permission to read the picked document was revoked", e)
        }
    }

    /** Keeps the file name filesystem-safe without losing its meaning. */
    internal fun sanitize(name: String): String {
        val cleaned = name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .trim()
            .trim('.')
        return if (cleaned.isEmpty()) "import" else cleaned.take(120)
    }

    /** Guard against absurd document names before allocating for them. */
    internal fun probeLimit(): Int = NAME_PROBE
}

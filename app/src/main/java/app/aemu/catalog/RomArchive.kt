/* NETVM addition, 2026-12-12: README and preview detection for ROM archives (the market's "auto preview"). GPL-3.0. */
package app.aemu.catalog

import java.io.File
import java.util.zip.ZipFile

/**
 * What a ROM archive says about itself: the README text the author put in, the preview images it ships, and a title
 * guessed from the README. Detection is name-based first (cheap, no unpacking) and only then reads the README itself;
 * images are listed, not decoded, so even a 4 GB firmware archive is inspected in a fraction of a second.
 */
data class RomArchiveInfo(
    val title: String?,
    val readmeName: String?,
    val readme: String?,
    val previewEntries: List<String>,
    val entryCount: Int,
) {
    val hasPreview: Boolean get() = previewEntries.isNotEmpty()
}

object RomArchive {
    /** A README is an introduction, not a payload: never read more than this. */
    private const val README_LIMIT = 256 * 1024

    /** Only the first few preview images are shown; more would just slow the screen down. */
    const val PREVIEW_LIMIT = 8

    private val README_NAMES = setOf("readme.md", "readme.txt", "readme", "readme.markdown", "说明.txt", "说明.md")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "gif")
    private val PREVIEW_HINT = setOf("preview", "screenshot", "screenshots", "screen", "banner", "cover", "shot")
    private val IGNORE_HINT = setOf("icon", "logo", "sprite", "thumb", "avatar", "badge")

    /** Depth of an archive entry (0 = at the root), with a stable tie-breaker. */
    private fun depth(name: String) = name.count { it == '/' }

    internal fun baseName(name: String) = name.substringAfterLast('/').lowercase()

    internal fun isReadme(name: String): Boolean {
        if (name.endsWith("/")) return false
        val base = baseName(name)
        return base in README_NAMES || base.startsWith("readme.") && base.substringAfterLast('.').length in 1..4
    }

    internal fun isPreviewImage(name: String): Boolean {
        if (name.endsWith("/")) return false
        val base = baseName(name)
        if (base.isEmpty() || base.startsWith(".")) return false
        val ext = base.substringAfterLast('.', "")
        if (ext !in IMAGE_EXT) return false
        if (IGNORE_HINT.any { it in base }) return false
        // images in a screenshot/preview folder count even when their own name does not say so
        val dirs = name.lowercase().substringBeforeLast('/', "").split('/')
        val byFolder = dirs.any { part -> part in PREVIEW_HINT || part.endsWith("screenshot") }
        return byFolder || PREVIEW_HINT.any { it in base }
    }

    /** The README nearest the archive root (a packaged firmware often carries several). */
    internal fun pickReadme(names: List<String>): String? =
        names.filter(::isReadme).minWithOrNull(compareBy({ depth(it) }, { it.lowercase() }))

    /** Preview images, nearest the root first, up to [PREVIEW_LIMIT], no duplicates. */
    internal fun pickPreviews(names: List<String>): List<String> =
        names.filter(::isPreviewImage)
            .distinctBy { it.lowercase() }
            .sortedWith(compareBy({ depth(it) }, { it.lowercase() }))
            .take(PREVIEW_LIMIT)

    /** A market title from the README's first heading, else its first non-empty line. */
    internal fun titleFrom(readme: String?): String? {
        val lines = readme?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toList() ?: return null
        val heading = lines.firstOrNull { it.startsWith("#") }?.trimStart('#')?.trim()
        val title = heading?.takeIf { it.isNotEmpty() } ?: lines.firstOrNull()
        return title?.take(80)?.takeIf { it.isNotBlank() }
    }

    /** Reads the archive's table of contents and, if present, its README. A non-zip archive is reported as empty. */
    fun inspect(file: File): RomArchiveInfo {
        if (!file.isFile) return RomArchiveInfo(null, null, null, emptyList(), 0)
        return runCatching {
            ZipFile(file).use { zip ->
                val names = zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
                val readmeName = pickReadme(names)
                val readme = readmeName?.let { name ->
                    val entry = zip.getEntry(name)
                    if (entry.size in 0..README_LIMIT.toLong() || entry.size < 0) {
                        zip.getInputStream(entry).use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            while (out.size() < README_LIMIT) {
                                val n = input.read(buffer, 0, minOf(buffer.size, README_LIMIT - out.size()))
                                if (n < 0) break
                                out.write(buffer, 0, n)
                            }
                            String(out.toByteArray(), Charsets.UTF_8)
                        }
                    } else null
                }
                RomArchiveInfo(titleFrom(readme), readmeName, readme?.trim()?.takeIf { it.isNotEmpty() },
                    pickPreviews(names), names.size)
            }
        }.getOrElse { RomArchiveInfo(null, null, null, emptyList(), 0) }
    }

    /**
     * Unpacks one preview entry into [outDir]; returns the file, or null when the entry is not a reasonable image
     * (a decompression bomb, a missing entry, or anything over [maxBytes]).
     */
    fun extractPreview(file: File, entryName: String, outDir: File, maxBytes: Long = 12L * 1024 * 1024): File? {
        if (!isPreviewImage(entryName)) return null
        return runCatching {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry(entryName) ?: return null
                if (entry.size > maxBytes || entry.size == 0L) return null
                outDir.mkdirs()
                val target = File(outDir, "preview-" + entry.crc + "-" + baseName(entryName))
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) { target.delete(); return null }
                            output.write(buffer, 0, n)
                        }
                    }
                }
                target.takeIf { it.length() > 0 }
            }
        }.getOrNull()
    }
}

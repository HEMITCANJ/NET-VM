package net.netvm.app.core.market

import java.net.URI

/** An image referenced by a README, resolved to something fetchable. */
data class PreviewImage(
    /** As written in the README — kept so the UI can show the original relative path. */
    val raw: String,
    /** Absolute URL after resolving against the README's location. */
    val url: String,
    val altText: String = "",
)

/** Everything the market needs to know about one ROM's README. */
data class ReadmeContent(
    val markdown: String,
    val previews: List<PreviewImage>,
    /** Headings found, so the UI can offer a jump list on long ROM pages. */
    val headings: List<String>,
    /** True when the README describes an image NETVM cannot yet import — surfaced as a warning. */
    val mentionsUnsupportedFormat: Boolean,
)

/**
 * Extracts structure from a ROM's README.
 *
 * The spec calls for the market to auto-detect the README's introduction and any preview images,
 * which is exactly this: parse the markdown, find the images, and resolve them against wherever the
 * README came from so relative paths like `docs/screenshot.png` still work.
 */
object ReadmeParser {

    /** File names tried, in order, when a catalog entry does not name its README explicitly. */
    val CANDIDATE_NAMES = listOf(
        "README.md",
        "readme.md",
        "README.MD",
        "README",
        "README_CN.md",
        "README.zh-CN.md",
    )

    private val MARKDOWN_IMAGE = Regex("""!\[([^\]]*)\]\(\s*<?([^)\s>]+)>?(?:\s+["'][^"']*["'])?\s*\)""")
    private val HTML_IMAGE = Regex("""<img[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_IMAGE_ALT = Regex("""\balt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val HEADING = Regex("""^#{1,6}\s+(.+)$""")
    private val SETEXT_HEADING = Regex("""^(?:=+|-{2,})\s*$""")

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp")

    /**
     * File formats NETVM cannot import yet — mentioned in a README these are worth flagging, since
     * a user downloading a ROM they cannot load is a support ticket.
     */
    private val UNSUPPORTED_MARKERS = listOf(
        "flashfire", "fastboot flashing", "odin `.tar` with `.lz4`", "encrypted payload",
        "requires unlocked bootloader",
    )

    fun parse(markdown: String, baseUrl: String? = null): ReadmeContent {
        val previews = LinkedHashMap<String, PreviewImage>()

        MARKDOWN_IMAGE.findAll(markdown).forEach { match ->
            val alt = match.groupValues[1]
            val target = match.groupValues[2]
            addPreview(previews, target, alt, baseUrl)
        }

        HTML_IMAGE.findAll(markdown).forEach { match ->
            val target = match.groupValues[1]
            val alt = HTML_IMAGE_ALT.find(match.value)?.groupValues?.get(1) ?: ""
            addPreview(previews, target, alt, baseUrl)
        }

        return ReadmeContent(
            markdown = markdown,
            previews = previews.values.toList(),
            headings = extractHeadings(markdown),
            mentionsUnsupportedFormat = UNSUPPORTED_MARKERS.any {
                markdown.contains(it, ignoreCase = true)
            },
        )
    }

    /**
     * Resolves an image reference and keeps it only if it really looks like an image.
     *
     * Relative references (`./shots/a.png`) are resolved against [baseUrl]; absolute URLs pass
     * through; `data:` URIs are dropped because the market should be fetching, not embedding.
     */
    private fun addPreview(
        into: LinkedHashMap<String, PreviewImage>,
        target: String,
        alt: String,
        baseUrl: String?,
    ) {
        val trimmed = target.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("data:")) return

        val resolved = resolveUrl(trimmed, baseUrl) ?: return
        if (!looksLikeImage(resolved, trimmed)) return
        into.putIfAbsent(resolved, PreviewImage(raw = trimmed, url = resolved, altText = alt))
    }

    /** Returns null when the reference cannot be made absolute. */
    fun resolveUrl(reference: String, baseUrl: String?): String? {
        val candidate = reference.trim()
        if (candidate.startsWith("http://") || candidate.startsWith("https://")) return candidate
        if (baseUrl.isNullOrBlank()) return null

        return try {
            URI(baseUrl).resolve(candidate).toString()
        } catch (_: Exception) {
            // Relative resolution against a malformed base is not worth failing the whole parse over.
            val separator = if (baseUrl.endsWith("/")) "" else "/"
            (baseUrl + separator + candidate.removePrefix("./")).takeIf {
                it.startsWith("http://") || it.startsWith("https://")
            }
        }
    }

    fun looksLikeImage(absoluteUrl: String, raw: String = absoluteUrl): Boolean {
        val path = try {
            URI(absoluteUrl).path
        } catch (_: Exception) {
            absoluteUrl
        }
        val extension = path.substringAfterLast('.', "").substringBefore('?').lowercase()
        if (extension in IMAGE_EXTENSIONS) return true
        // No extension: GitHub-style raw URLs and signed blob URLs still often serve images.
        return extension.isEmpty() &&
            (raw.contains("raw") || raw.contains("blob") || raw.contains("media"))
    }

    private fun extractHeadings(markdown: String): List<String> {
        val headings = mutableListOf<String>()
        val lines = markdown.lines()
        for (index in lines.indices) {
            val line = lines[index]
            HEADING.find(line)?.let { headings += it.groupValues[1].trim(); return@let }
            // Setext headings: the line above a run of `---` or `===`.
            if (index + 1 < lines.size && SETEXT_HEADING.matches(lines[index + 1].trim()) &&
                line.isNotBlank() && !line.startsWith("#")
            ) {
                headings += line.trim()
            }
        }
        return headings
    }
}

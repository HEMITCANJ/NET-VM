package net.netvm.app.core.market

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One ROM offered by the market. */
data class RomEntry(
    val id: String,
    val name: String,
    /** Where the ROM itself is downloaded from. */
    val downloadUrl: String,
    /** Explicit README location; when null the market probes [ReadmeParser.CANDIDATE_NAMES]. */
    val readmeUrl: String? = null,
    /** Preview images known up front, merged with whatever the README turns up. */
    val previewUrls: List<String> = emptyList(),
    val version: String? = null,
    val androidVersion: String? = null,
    val sizeBytes: Long? = null,
    val author: String? = null,
) {
    init {
        require(id.isNotBlank()) { "rom id must not be blank" }
        require(downloadUrl.startsWith("http://") || downloadUrl.startsWith("https://")) {
            "rom '$id' downloadUrl must be an http(s) URL, was '$downloadUrl'"
        }
        readmeUrl?.let {
            require(it.startsWith("http://") || it.startsWith("https://")) {
                "rom '$id' readmeUrl must be an http(s) URL, was '$it'"
            }
        }
    }
}

/** A ROM page with its README and previews already resolved. */
data class RomDetail(
    val entry: RomEntry,
    /** null when no README could be fetched — the market still lists the ROM, just without prose. */
    val readme: ReadmeContent?,
    /** Deduplicated, absolute URLs: the entry's own previews plus those found in the README. */
    val previewImages: List<String>,
    val warnings: List<String>,
)

/** Fetches a URL's text body. Injected so the market is testable without a network. */
fun interface TextFetcher {
    suspend fun fetch(url: String): String
}

class RomMarketException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The built-in ROM market.
 *
 * Version 0.1 ships as a **placeholder catalog** — the list of download links will be filled in as
 * they become available — but the parts that make the market useful are real: a ROM's README is
 * fetched and parsed for its introduction, and preview images are auto-detected from it, whether
 * they are written as markdown, as HTML `<img>` tags, or as relative paths next to the README.
 */
class RomMarket(
    private val fetcher: TextFetcher,
    private val entries: List<RomEntry> = emptyList(),
) {

    /** The placeholder catalog. */
    fun catalog(): List<RomEntry> = entries

    fun find(id: String): RomEntry? = entries.firstOrNull { it.id == id }

    /**
     * Builds the full page for one ROM: README prose plus every preview we can find.
     *
     * A missing README is not an error — plenty of ROMs ship without one — so it degrades to
     * [RomDetail.readme] = null with a warning instead of failing the whole screen.
     */
    suspend fun detail(entry: RomEntry): RomDetail = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val readmeUrl = entry.readmeUrl ?: guessReadmeUrl(entry)
        val readme: ReadmeContent? = if (readmeUrl == null) {
            warnings += "No README found for ${entry.name}."
            null
        } else {
            runCatching { ReadmeParser.parse(fetcher.fetch(readmeUrl), baseUrl = readmeUrl) }
                .onFailure { warnings += "README unavailable: ${it.message}" }
                .getOrNull()
        }

        val previews = LinkedHashMap<String, String>()
        entry.previewUrls.forEach { previews.putIfAbsent(it, it) }
        readme?.previews?.forEach { previews.putIfAbsent(it.url, it.url) }

        if (previews.isEmpty()) warnings += "No preview images detected for ${entry.name}."
        if (readme?.mentionsUnsupportedFormat == true) {
            warnings += "This ROM's README mentions a format NETVM does not import yet."
        }

        RomDetail(
            entry = entry,
            readme = readme,
            previewImages = previews.keys.toList(),
            warnings = warnings,
        )
    }

    /**
     * Best-effort README location: an explicit URL wins, otherwise the entry's own URL with the
     * file name swapped for each candidate — which is what makes a GitHub release page or a repo
     * root work without configuration.
     */
    private fun guessReadmeUrl(entry: RomEntry): String? {
        val base = entry.readmeUrl ?: entry.downloadUrl
        val directory = base.substringBeforeLast('/', "")
        if (directory.isEmpty()) return null
        return ReadmeParser.CANDIDATE_NAMES.firstOrNull()
            ?.let { "$directory/$it" }
    }
}

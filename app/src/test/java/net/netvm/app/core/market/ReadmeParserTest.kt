package net.netvm.app.core.market

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReadmeParserTest {

    @Test
    fun `extracts markdown images with their alt text`() {
        val readme = """
            # My ROM
            ![boot animation](docs/boot.png)
            ![settings](./shots/settings.jpg "title")
        """.trimIndent()

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/rom/README.md")

        assertThat(parsed.previews).hasSize(2)
        assertThat(parsed.previews[0].url).isEqualTo("https://example.com/rom/docs/boot.png")
        assertThat(parsed.previews[0].altText).isEqualTo("boot animation")
        assertThat(parsed.previews[1].url).isEqualTo("https://example.com/rom/shots/settings.jpg")
    }

    @Test
    fun `extracts html img tags and their alt attributes`() {
        val readme = """<img src="preview.png" alt="home screen">"""

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/r/README.md")

        assertThat(parsed.previews).hasSize(1)
        assertThat(parsed.previews[0].url).isEqualTo("https://example.com/r/preview.png")
        assertThat(parsed.previews[0].altText).isEqualTo("home screen")
    }

    @Test
    fun `keeps absolute urls untouched`() {
        val readme = "![](https://cdn.example.com/shot.png)"

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/README.md")

        assertThat(parsed.previews[0].url).isEqualTo("https://cdn.example.com/shot.png")
    }

    @Test
    fun `resolves a relative path against the readme location`() {
        val readme = "![](images/a.png)"

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/repo/blob/main/README.md")

        assertThat(parsed.previews[0].url)
            .isEqualTo("https://example.com/repo/blob/main/images/a.png")
    }

    @Test
    fun `resolves a parent-relative path`() {
        val readme = "![](../assets/shot.webp)"

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/repo/docs/README.md")

        assertThat(parsed.previews[0].url).isEqualTo("https://example.com/repo/assets/shot.webp")
    }

    @Test
    fun `drops data uris and non-image links`() {
        val readme = """
            ![inline](data:image/png;base64,AAAA)
            [docs](https://example.com/docs)
            ![diagram](https://example.com/flow.svg)
        """.trimIndent()

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/README.md")

        // data: is dropped, the markdown link is not an image, svg counts as an image.
        assertThat(parsed.previews.map { it.url })
            .containsExactly("https://example.com/flow.svg")
    }

    @Test
    fun `deduplicates the same image referenced twice`() {
        val readme = """
            ![a](shot.png)
            ![b](shot.png)
        """.trimIndent()

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/README.md")

        assertThat(parsed.previews).hasSize(1)
    }

    @Test
    fun `keeps the first alt text when an image repeats`() {
        val readme = """
            ![first](shot.png)
            ![second](shot.png)
        """.trimIndent()

        val parsed = ReadmeParser.parse(readme, baseUrl = "https://example.com/README.md")

        assertThat(parsed.previews[0].altText).isEqualTo("first")
    }

    @Test
    fun `collects headings from both atx and setext styles`() {
        val readme = """
            # Title
            ## Install
            Body text
            ---
            ## Flash
        """.trimIndent()

        val parsed = ReadmeParser.parse(readme, null)

        assertThat(parsed.headings).contains("Title")
        assertThat(parsed.headings).contains("Install")
        assertThat(parsed.headings).contains("Flash")
    }

    @Test
    fun `flags a readme that mentions an unsupported format`() {
        val parsed = ReadmeParser.parse("This ROM requires unlocked bootloader.", null)

        assertThat(parsed.mentionsUnsupportedFormat).isTrue()

        val clean = ReadmeParser.parse("Just a normal GSI image.", null)

        assertThat(clean.mentionsUnsupportedFormat).isFalse()
    }

    @Test
    fun `does not resolve relative urls without a base`() {
        val parsed = ReadmeParser.parse("![](shot.png)", baseUrl = null)

        // Nothing to resolve against, so the reference cannot become fetchable.
        assertThat(parsed.previews).isEmpty()
    }

    @Test
    fun `resolveUrl passes absolute urls through and rejects hopeless bases`() {
        assertThat(ReadmeParser.resolveUrl("https://a/b.png", null)).isEqualTo("https://a/b.png")
        assertThat(ReadmeParser.resolveUrl("b.png", null)).isNull()
        assertThat(ReadmeParser.resolveUrl("b.png", "https://a/dir/")).isEqualTo("https://a/dir/b.png")
    }

    @Test
    fun `candidate readme names cover the common casings`() {
        assertThat(ReadmeParser.CANDIDATE_NAMES).contains("README.md")
        assertThat(ReadmeParser.CANDIDATE_NAMES).contains("README.MD")
    }
}

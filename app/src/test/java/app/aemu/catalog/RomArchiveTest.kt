/* NETVM addition, 2026-12-12: README and preview detection. GPL-3.0; see LICENSE. */
package app.aemu.catalog

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RomArchiveTest {
    @Test fun picksTheReadmeNearestTheRoot() {
        assertEquals("README.md", RomArchive.pickReadme(listOf("firmware/docs/README.md", "README.md", "META-INF/README.txt")))
        assertEquals("a/说明.txt", RomArchive.pickReadme(listOf("a/说明.txt")))
        assertNull(RomArchive.pickReadme(listOf("system.img", "boot.img", "payload.bin")))
    }

    @Test fun previewImagesComeFromScreenshotsNotIcons() {
        val previews = RomArchive.pickPreviews(listOf(
            "system/app/Icon.png",
            "screenshots/1.png",
            "screenshots/2.jpg",
            "preview.png",
            "banner.webp",
            "docs/logo.png",
            "firmware/system.img",
        ))
        assertEquals(listOf("banner.webp", "preview.png", "screenshots/1.png", "screenshots/2.jpg"), previews.sortedBy { it })
        assertEquals(4, previews.size)
        assertFalse(previews.any { it.contains("logo") || it.contains("Icon") })
    }

    @Test fun previewListIsCappedAndDeduplicated() {
        val many = (1..40).map { "screenshots/shot$it.png" }
        assertEquals(RomArchive.PREVIEW_LIMIT, RomArchive.pickPreviews(many).size)
        assertEquals(1, RomArchive.pickPreviews(listOf("Screenshots/1.png", "screenshots/1.png")).size)
    }

    @Test fun titleComesFromTheFirstHeadingOrLine() {
        assertEquals("Lineage 21 GSI", RomArchive.titleFrom("# Lineage 21 GSI\n\nSome text"))
        assertEquals("Pixel 8 ROM", RomArchive.titleFrom("\n\nPixel 8 ROM\nmore"))
        assertNull(RomArchive.titleFrom(null))
    }

    @Test fun inspectsARealArchive() {
        val zip = tempZip(
            "README.md" to "# NETVM test ROM\n\nLineage 21, arm64.".toByteArray(),
            "screenshots/home.png" to byteArrayOf(1, 2, 3, 4),
            "system.img" to ByteArray(64),
        )
        val info = RomArchive.inspect(zip)
        assertEquals("NETVM test ROM", info.title)
        assertEquals("README.md", info.readmeName)
        assertTrue(info.readme!!.contains("Lineage 21"))
        assertEquals(listOf("screenshots/home.png"), info.previewEntries)
        assertEquals(3, info.entryCount)
        assertTrue(info.hasPreview)

        val out = File(zip.parentFile, "out")
        val extracted = RomArchive.extractPreview(zip, "screenshots/home.png", out)
        assertNotNull(extracted)
        assertEquals(4L, extracted!!.length())
        // a payload entry is never written to disk by the inspector
        assertNull(RomArchive.extractPreview(zip, "system.img", out))
        zip.delete()
        out.deleteRecursively()
    }

    @Test fun aNonArchiveIsReportedAsEmpty() {
        val file = File.createTempFile("not-a-zip", ".bin")
        file.writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        val info = RomArchive.inspect(file)
        assertEquals(0, info.entryCount)
        assertNull(info.readme)
        assertFalse(info.hasPreview)
        file.delete()
        assertEquals(0, RomArchive.inspect(File(file.path + ".missing")).entryCount)
    }

    private fun tempZip(vararg entries: Pair<String, ByteArray>): File {
        val file = File.createTempFile("rom-archive", ".zip")
        ZipOutputStream(file.outputStream().buffered()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }
}

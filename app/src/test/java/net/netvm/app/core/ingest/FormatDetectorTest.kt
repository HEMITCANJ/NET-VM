package net.netvm.app.core.ingest

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormatDetectorTest {

    // ---------------------------------------------------------------- magics

    private fun blankHeader(): ByteArray = ByteArray(FormatDetector.PROBE_SIZE)

    private fun ext4Header(): ByteArray = blankHeader().apply {
        // superblock @1024, s_magic @0x38, little-endian 0xEF53
        this[1080] = 0x53
        this[1081] = 0xEF.toByte()
    }

    private fun sparseHeader(): ByteArray = blankHeader().apply {
        // little-endian 0xED26FF3A
        this[0] = 0x3A
        this[1] = 0xFF.toByte()
        this[2] = 0x26
        this[3] = 0xED.toByte()
    }

    private fun erofsHeader(): ByteArray = blankHeader().apply {
        // little-endian 0xE0F5E1E2
        this[1024] = 0xE2.toByte()
        this[1025] = 0xE1.toByte()
        this[1026] = 0xF5.toByte()
        this[1027] = 0xE0.toByte()
    }

    private fun f2fsHeader(): ByteArray = blankHeader().apply {
        // little-endian 0xF2F52010
        this[1024] = 0x10
        this[1025] = 0x20
        this[1026] = 0xF5.toByte()
        this[1027] = 0xF2.toByte()
    }

    private fun zipHeader(): ByteArray =
        byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(64)

    private fun payloadHeader(): ByteArray =
        byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()) + ByteArray(64)

    private fun tarHeader(): ByteArray = ByteArray(FormatDetector.PROBE_SIZE).apply {
        val magic = "ustar".toByteArray()
        System.arraycopy(magic, 0, this, 257, magic.size)
    }

    // ---------------------------------------------------------------- detection

    @Test
    fun `detects a payload by magic even when the name lies`() {
        assertThat(FormatDetector.detect("totally-an-img.img", payloadHeader()))
            .isEqualTo(ImportKind.PAYLOAD)
    }

    @Test
    fun `detects filesystem images by magic`() {
        assertThat(FormatDetector.detect("system.img", ext4Header())).isEqualTo(ImportKind.SYSTEM_IMAGE)
        assertThat(FormatDetector.detect("system.img", erofsHeader())).isEqualTo(ImportKind.SYSTEM_IMAGE)
        assertThat(FormatDetector.detect("system.img", f2fsHeader())).isEqualTo(ImportKind.SYSTEM_IMAGE)
        assertThat(FormatDetector.detect("system.img", sparseHeader())).isEqualTo(ImportKind.SYSTEM_IMAGE)
    }

    @Test
    fun `detects a tar by magic regardless of extension`() {
        assertThat(FormatDetector.detect("rom.bin", tarHeader())).isEqualTo(ImportKind.ROM_ARCHIVE)
    }

    @Test
    fun `a plain zip is a recovery zip`() {
        assertThat(FormatDetector.detect("update.zip", zipHeader())).isEqualTo(ImportKind.RECOVERY_ZIP)
    }

    @Test
    fun `falls back to the extension when there is no magic`() {
        assertThat(FormatDetector.detect("system.img", ByteArray(0))).isEqualTo(ImportKind.SYSTEM_IMAGE)
        assertThat(FormatDetector.detect("firmware.tgz", ByteArray(0))).isEqualTo(ImportKind.ROM_ARCHIVE)
        assertThat(FormatDetector.detect("payload.bin", ByteArray(0))).isEqualTo(ImportKind.PAYLOAD)
        assertThat(FormatDetector.detect("system.new.dat.br", ByteArray(0)))
            .isEqualTo(ImportKind.SYSTEM_IMAGE)
        assertThat(FormatDetector.detect("notes.txt", ByteArray(0))).isEqualTo(ImportKind.UNKNOWN)
    }

    @Test
    fun `classifies image containers`() {
        assertThat(FormatDetector.detectImageContainer(ext4Header())).isEqualTo(ImageContainer.EXT4)
        assertThat(FormatDetector.detectImageContainer(erofsHeader())).isEqualTo(ImageContainer.EROFS)
        assertThat(FormatDetector.detectImageContainer(f2fsHeader())).isEqualTo(ImageContainer.F2FS)
        assertThat(FormatDetector.detectImageContainer(sparseHeader())).isEqualTo(ImageContainer.SPARSE)
        assertThat(FormatDetector.detectImageContainer(ByteArray(0)))
            .isEqualTo(ImageContainer.UNKNOWN)
        // boot.img and vbmeta.img have no filesystem superblock and must still be accepted.
        assertThat(FormatDetector.detectImageContainer(ByteArray(16) { 1 }))
            .isEqualTo(ImageContainer.RAW)
    }

    // ---------------------------------------------------------------- names

    @Test
    fun `strips directories extensions and slot suffixes`() {
        assertThat(FormatDetector.partitionNameOf("/odm/images/system.img")).isEqualTo("system")
        assertThat(FormatDetector.partitionNameOf("system_a.img")).isEqualTo("system")
        assertThat(FormatDetector.partitionNameOf("vendor-b.img")).isEqualTo("vendor")
        assertThat(FormatDetector.partitionNameOf("system.new.dat")).isEqualTo("system")
        assertThat(FormatDetector.partitionNameOf("system.transfer.list")).isEqualTo("system")
        assertThat(FormatDetector.partitionNameOf("system_ext.img")).isEqualTo("system_ext")
    }

    @Test
    fun `maps known partition names and refuses containers of partitions`() {
        assertThat(FormatDetector.containerPartition("system.img")).isNotNull()
        assertThat(FormatDetector.containerPartition("vbmeta.img")).isNotNull()
        assertThat(FormatDetector.containerPartition("product.img")).isNotNull()

        // super.img and userdata.img hold other partitions; installing one as a system image
        // would silently produce an unbootable VM.
        assertThat(FormatDetector.containerPartition("super.img")).isNull()
        assertThat(FormatDetector.containerPartition("userdata.img")).isNull()
        assertThat(FormatDetector.containerPartition("random-name.img")).isNull()
    }

    @Test
    fun `every spec-listed partition resolves from its file name`() {
        listOf(
            "system", "vendor", "boot", "vbmeta", "system_ext", "oem", "product",
        ).forEach { label ->
            assertThat(FormatDetector.containerPartition("$label.img")).isNotNull()
        }
    }
}

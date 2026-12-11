package net.netvm.app.core.ingest

import net.netvm.app.core.partition.Partition

/** What kind of importable artefact a file turns out to be. */
enum class ImportKind {
    /** A raw filesystem image for a single partition (`system.img`, `vendor.img`, …). */
    SYSTEM_IMAGE,
    /** An Android OTA `payload.bin`. */
    PAYLOAD,
    /** A flashable recovery ZIP (TWRP/CWM/Lineage format). */
    RECOVERY_ZIP,
    /** A whole-ROM container: `.tar`, `.tgz`, Odin `.tar.md5`, factory `.tgz`, `.pac`, … */
    ROM_ARCHIVE,
    /** Something NETVM does not know how to read. */
    UNKNOWN,
}

/**
 * On-disk container of a filesystem image. GSI and factory images arrive as any of these, and the
 * guest needs them unwrapped before first boot.
 */
enum class ImageContainer {
    /** Plain image stream with no recognised superblock magic — usable as-is. */
    RAW,
    /** Android sparse image (`0xED26FF3A`) — must be unsparse'd first. */
    SPARSE,
    EXT4,
    EROFS,
    F2FS,
    /** Container recognised but not yet understood. */
    UNKNOWN,
}

/**
 * Detects what a file is from its name and its first bytes.
 *
 * Deliberately belt-and-braces: extensions lie (people rename `payload.bin` to `.bin.zip`) and
 * magics are absent from some containers (brotli streams have none at all), so the two are combined
 * rather than either being trusted alone.
 */
object FormatDetector {

    /** How many bytes to read for detection — every magic we test sits well inside this. */
    const val PROBE_SIZE = 4096

    private const val SPARSE_MAGIC = 0xED26FF3AL
    private const val EXT4_MAGIC = 0xEF53
    private const val EROFS_MAGIC = 0xE0F5E1E2L
    private const val F2FS_MAGIC = 0xF2F52010L

    /** ext4 superblock sits at 1024; `s_magic` is at 0x38 within it. */
    private const val EXT4_MAGIC_OFFSET = 1080

    /** erofs and f2fs both put their superblock at 1024 with `magic` first. */
    private const val FILESYSTEM_MAGIC_OFFSET = 1024

    private const val TAR_MAGIC_OFFSET = 257

    fun detect(fileName: String, header: ByteArray): ImportKind {
        val lower = fileName.lowercase()

        // Magics first: they beat a misleading extension.
        if (header.startsWithAscii("CrAU")) return ImportKind.PAYLOAD
        // ustar sits at offset 257, not at the start of the header block.
        if (header.startsWithAsciiAt("ustar", TAR_MAGIC_OFFSET)) return ImportKind.ROM_ARCHIVE
        if (header.startsWithAscii("BZh") || header.isGzip()) return ImportKind.ROM_ARCHIVE
        if (header.startsWithAscii("PK\u0003\u0004") || header.startsWithAscii("PK\u0005\u0006")) {
            return if (isArchiveName(lower)) ImportKind.ROM_ARCHIVE else ImportKind.RECOVERY_ZIP
        }
        if (isFilesystemImage(header) || isSparse(header)) return ImportKind.SYSTEM_IMAGE

        // No usable magic: fall back to the extension.
        return when {
            lower.endsWith(".img") || lower.endsWith(".image") -> ImportKind.SYSTEM_IMAGE
            lower.endsWith(".bin") && lower.contains("payload") -> ImportKind.PAYLOAD
            lower.endsWith(".new.dat") || lower.endsWith(".new.dat.br") -> ImportKind.SYSTEM_IMAGE
            lower.endsWith(".transfer.list") -> ImportKind.SYSTEM_IMAGE
            lower.endsWith(".zip") -> ImportKind.RECOVERY_ZIP
            isArchiveName(lower) -> ImportKind.ROM_ARCHIVE
            else -> ImportKind.UNKNOWN
        }
    }

    fun detectImageContainer(header: ByteArray): ImageContainer = when {
        header.isEmpty() -> ImageContainer.UNKNOWN
        isSparse(header) -> ImageContainer.SPARSE
        isErofs(header) -> ImageContainer.EROFS
        isF2fs(header) -> ImageContainer.F2FS
        isExt4(header) -> ImageContainer.EXT4
        // No superblock magic anywhere: treat as a plain raw image rather than refusing it,
        // since plenty of valid images (e.g. boot/vbmeta) have no filesystem superblock at all.
        else -> ImageContainer.RAW
    }

    fun isSparse(header: ByteArray): Boolean =
        header.size >= 4 && readU32LE(header, 0) == SPARSE_MAGIC

    fun isExt4(header: ByteArray): Boolean =
        header.size >= EXT4_MAGIC_OFFSET + 2 && readU16LE(header, EXT4_MAGIC_OFFSET) == EXT4_MAGIC

    fun isErofs(header: ByteArray): Boolean =
        header.size >= FILESYSTEM_MAGIC_OFFSET + 4 &&
            readU32LE(header, FILESYSTEM_MAGIC_OFFSET) == EROFS_MAGIC

    fun isF2fs(header: ByteArray): Boolean =
        header.size >= FILESYSTEM_MAGIC_OFFSET + 4 &&
            readU32LE(header, FILESYSTEM_MAGIC_OFFSET) == F2FS_MAGIC

    fun isFilesystemImage(header: ByteArray): Boolean =
        isExt4(header) || isErofs(header) || isF2fs(header)

    /** `boot.img` and `recovery.img` open with the boot magic; without it they look like junk. */
    fun isBootImage(header: ByteArray): Boolean = header.startsWithAscii("ANDROID!")

    /**
     * AVB vbmeta partitions open with `AVB0`. The spec lists vbmeta as an importable partition, so
     * it has to be recognised — a ROM archive whose vbmeta is skipped would fail verified boot.
     */
    fun isVbmeta(header: ByteArray): Boolean = header.startsWithAscii("AVB0")

    /** Any header NETVM recognises as something installable. */
    fun isInstallableImage(header: ByteArray): Boolean =
        isFilesystemImage(header) || isSparse(header) || isBootImage(header) || isVbmeta(header)

    /**
     * Maps a file name onto the partition it would install, or null when the name says nothing
     * useful. `super.img` and `userdata.img` deliberately map to null: they are containers *of*
     * partitions, and installing one as if it were a system image would yield an unbootable VM.
     */
    fun containerPartition(fileName: String): Partition? = Partition.fromLabel(partitionNameOf(fileName))

    /** Strips directories, extensions and A/B slot suffixes to get at the partition name. */
    fun partitionNameOf(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val withoutExtension = base.substringBeforeLast('.', base)
        return withoutExtension
            .substringBefore(".new")
            .substringBefore(".transfer")
            .removeSuffix("_a")
            .removeSuffix("_b")
            .removeSuffix("-a")
            .removeSuffix("-b")
            .lowercase()
    }

    private fun isArchiveName(lowerName: String): Boolean =
        listOf(".tar", ".tgz", ".tar.gz", ".tar.md5", ".zip.md5", ".pac", ".iso", ".nbh", ".sbf")
            .any { lowerName.endsWith(it) }

    private fun ByteArray.startsWithAscii(prefix: String): Boolean = startsWithAsciiAt(prefix, 0)

    private fun ByteArray.startsWithAsciiAt(prefix: String, offset: Int): Boolean {
        if (size < offset + prefix.length) return false
        return prefix.indices.all { this[offset + it] == prefix[it].code.toByte() }
    }

    private fun ByteArray.isGzip(): Boolean =
        size >= 2 && this[0] == 0x1F.toByte() && this[1] == 0x8B.toByte()

    /**
     * All four superblock magics are little-endian on disk, so every magic read here is LE —
     * getting this backwards silently reports every image as "unrecognised".
     */
    private fun readU16LE(bytes: ByteArray, offset: Int): Int {
        if (bytes.size < offset + 2) return -1
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32LE(bytes: ByteArray, offset: Int): Long {
        if (bytes.size < offset + 4) return -1L
        var value = 0L
        for (i in 3 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }
}

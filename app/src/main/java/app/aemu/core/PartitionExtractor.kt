/* NETVM addition, 2026-12-12: lists and unpacks every partition of a firmware package, freely. GPL-3.0; see LICENSE. */
package app.aemu.core

import app.aemu.importer.ChannelSource
import app.aemu.importer.ErofsReader
import app.aemu.importer.Ext4Reader
import app.aemu.importer.ExtentSource
import app.aemu.importer.GptDisk
import app.aemu.importer.ImageCodecs
import app.aemu.importer.LpMetadata
import app.aemu.importer.PartitionChoice
import app.aemu.importer.PartitionNames
import app.aemu.importer.RandomSource
import app.aemu.importer.Simg2Img
import app.aemu.importer.SparseSource
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile

/**
 * Finds every partition a firmware package carries, whatever the package is: a single image (raw, Android sparse, a boot
 * or recovery image, an ext4 / EROFS partition, a super image, a whole GPT disk), an `update_engine` payload.bin, or a
 * zip that holds any of those. Nothing is filtered by name and nothing is refused for being "not a partition this app
 * uses": what is found is listed, and the caller decides what to flash.
 *
 * A partition is described by where its bytes come from ([Source]) and what they are ([Kind]); [extract] turns any of
 * them into one plain raw image file on disk.
 */
object PartitionExtractor {
    enum class Kind { RAW, SPARSE, BOOT, EXT4, EROFS, SUPER, PAYLOAD }

    /** Where the bytes of a partition are. */
    sealed class Source {
        /** A byte range of a file: a standalone image, a member of an uncompressed tar, a GPT partition. */
        class Window(val file: File, val offset: Long, val length: Long) : Source()

        /** An entry of a zip; read through a stream, so it cannot be probed before it is unpacked. */
        class ZipEntry(val zip: File, val entry: String) : Source()

        /** A partition of an update_engine payload; [PayloadOta.apply] builds the image. */
        class Payload(
            val payload: PayloadOta.Payload,
            val manifest: PayloadOta.Manifest,
            val update: PayloadOta.PartitionUpdate,
        ) : Source()

        /** A logical partition of a super image: extents inside the super file. */
        class Super(val file: File, val extents: List<Pair<Long, Long>>) : Source()
    }

    /**
     * One partition found in a package.
     *
     * @param name the partition name without slot suffix ("boot", "system", "vendor", "product"...)
     * @param mount where the guest keeps it ("system", "system/product", "vendor"...)
     * @param size bytes of the image, -1 when the container does not say
     * @param needsSource an incremental payload partition: the old image is needed to rebuild it
     */
    class Part(
        val name: String,
        val label: String,
        val mount: String,
        val size: Long,
        val kind: Kind,
        val origin: String,
        val source: Source,
        val needsSource: Boolean = false,
    )

    private const val HEAD = 64 * 1024
    private const val SPARSE_MAGIC = 0xED26FF3A.toInt()
    /** Boot-side partitions that carry no file system; listed so that they can be flashed, never unpacked. */
    private val BOOT_SIDE = setOf("vendor_boot", "init_boot", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor", "bootloader", "aboot")

    /** Every partition [file] holds, in the order they are found. Empty when the file is not a firmware package. */
    fun list(file: File): List<Part> {
        if (!file.isFile) return emptyList()
        val head = readHead(file, HEAD)
        if (head.size < 4) return emptyList()
        return when {
            isPayload(head) -> payloadParts(PayloadOta.Payload(file, 0, file.length()), file.name)
            isZip(head) -> zipParts(file)
            else -> imageParts(file, head)
        }
    }

    /**
     * Unpacks [part] into [dest] as a plain raw image and returns it.
     *
     * @param old the old image of an incremental payload partition ([Part.needsSource]); null is fine for everything else
     */
    fun extract(part: Part, dest: File, old: File? = null, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        dest.parentFile?.mkdirs()
        when (val s = part.source) {
            is Source.Window -> FileChannel.open(s.file.toPath(), StandardOpenOption.READ).use { ch ->
                val src = ChannelSource(ch, s.offset, s.length)
                if (part.kind == Kind.SPARSE || SparseSource.probe(src)) Simg2Img.convert(listOf(src), dest, progress)
                else copySource(src, dest, progress)
            }
            is Source.Super -> FileChannel.open(s.file.toPath(), StandardOpenOption.READ).use { ch ->
                copySource(ExtentSource(ChannelSource(ch), s.extents), dest, progress)
            }
            is Source.ZipEntry -> {
                val spill = File(dest.parentFile, dest.name + ".entry")
                ZipFile(s.zip).use { zip ->
                    val e = zip.getEntry(s.entry) ?: throw IOException("${s.zip.name} has no entry ${s.entry}")
                    zip.getInputStream(e).use { i -> spill.outputStream().buffered(1 shl 16).use { o -> i.copyTo(o, 1 shl 16) } }
                }
                val sparse = FileChannel.open(spill.toPath(), StandardOpenOption.READ).use { ch -> SparseSource.probe(ChannelSource(ch)) }
                if (sparse) {
                    FileChannel.open(spill.toPath(), StandardOpenOption.READ).use { ch ->
                        Simg2Img.convert(listOf(ChannelSource(ch)), dest, progress)
                    }
                    spill.delete()
                } else if (!spill.renameTo(dest)) {
                    spill.copyTo(dest, overwrite = true)
                    spill.delete()
                }
            }
            is Source.Payload -> PayloadOta.apply(s.payload, s.manifest, s.update, old, dest, progress)
        }
        // a package can name anything "recovery": what counts is the unpacked image, which must be a real Android boot image
        if (part.name == "recovery" && !startsWithAndroidMagic(dest)) {
            dest.delete()
            throw IOException("not a recovery image: ${part.origin} does not start with ANDROID!")
        }
        return dest
    }

    // ------------------------------------------------------------------ containers

    private fun zipParts(zipFile: File): List<Part> {
        val out = ArrayList<Part>()
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
            for (e in entries) {
                val base = e.name.substringAfterLast('/')
                if (base.equals("payload.bin", true)) {
                    val window = storedWindow(zipFile, e.name)
                    if (window != null) {
                        out += payloadParts(PayloadOta.Payload(zipFile, window.first, window.second), "$zipFile!${e.name}")
                    } else {
                        // a compressed payload has no random access: it is unpacked as a whole, then read as a payload
                        out += Part("payload", base, "payload", e.size, Kind.PAYLOAD, "$zipFile!${e.name}",
                            Source.ZipEntry(zipFile, e.name))
                    }
                    continue
                }
                if (e.size < 4096 && e.size >= 0) continue
                val head = runCatching {
                    zip.getInputStream(e).use { i -> val b = ByteArray(4096); val n = i.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) }
                }.getOrDefault(ByteArray(0))
                val name = nameOf(base) ?: continue
                val kind = when {
                    isSparse(head) -> Kind.SPARSE
                    isAndroidImage(head) -> Kind.BOOT
                    else -> Kind.RAW
                }
                out += Part(name, base, PartitionChoice.mountOf(name), e.size, kind, "$zipFile!${e.name}", Source.ZipEntry(zipFile, e.name))
            }
        }
        return out
    }

    private fun payloadParts(payload: PayloadOta.Payload, origin: String): List<Part> {
        val manifest = runCatching { PayloadOta.readManifest(payload) }.getOrNull() ?: return emptyList()
        return manifest.partitions.map { pu ->
            val name = pu.name.removeSuffix("_a").removeSuffix("_b")
            Part(name, pu.name, PartitionChoice.mountOf(name), pu.newSize, Kind.PAYLOAD, "$origin#${pu.name}",
                Source.Payload(payload, manifest, pu), pu.needsSource)
        }
    }

    private fun imageParts(file: File, head: ByteArray): List<Part> {
        val base = file.name
        val named = nameOf(base)
        // a super image: its logical partitions are listed, cut out by their extents
        val superHead = LpMetadata.headSize(head)?.let { readHead(file, it) }
        if (superHead != null) {
            val parts = LpMetadata.parse(superHead).orEmpty()
            if (parts.isNotEmpty()) return parts.map { p ->
                val name = LpMetadata.baseName(p.name)
                Part(name, p.name, PartitionChoice.mountOf(name), p.size, Kind.SUPER, "$base!${p.name}",
                    Source.Super(file, p.extents.map { it.superOffset to it.length }))
            }
        }
        // a whole disk with a GPT: every partition of the table is listed
        if (GptDisk.probe(head) && file.length() > (1L shl 20)) {
            val need = GptDisk.headSize(head, head.size)
            val table = if (need != null && need <= head.size) head else if (need != null) readHead(file, need) else null
            val parts = table?.let { GptDisk.parse(it) }.orEmpty()
            if (parts.isNotEmpty()) return parts.filter { it.size > 0 }.map { p ->
                val name = p.name.removeSuffix("_a").removeSuffix("_b")
                Part(name, p.name, PartitionChoice.mountOf(name), p.size, Kind.RAW, "$base!${p.name}",
                    Source.Window(file, p.start, p.size))
            }
        }
        val kind = FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val src = ChannelSource(ch)
            when {
                isSparse(head) || SparseSource.probe(src) -> Kind.SPARSE
                isAndroidImage(head) -> Kind.BOOT
                Ext4Reader.probe(src) -> Kind.EXT4
                ErofsReader.probe(src) -> Kind.EROFS
                else -> Kind.RAW
            }
        }
        val name = named ?: if (kind == Kind.BOOT) "boot" else "image"
        return listOf(Part(name, base, PartitionChoice.mountOf(name), file.length(), kind, base, Source.Window(file, 0, file.length())))
    }

    // ------------------------------------------------------------------ helpers

    /** The partition a file name stands for, or null when the name says nothing. */
    private fun nameOf(base: String): String? {
        val plain = ImageCodecs.stripSuffix(PartitionNames.stripOdinMd5(base))
        val stem = plain.substringBeforeLast('.').lowercase().removeSuffix("_a").removeSuffix("_b")
        return when {
            PartitionNames.isRecovery(plain, true) -> "recovery"
            PartitionNames.isBoot(plain, true) -> "boot"
            PartitionNames.isSystem(plain, true) -> "system"
            PartitionNames.isVendor(plain, true) -> "vendor"
            PartitionNames.isOem(plain, true) -> "oem"
            PartitionNames.isSuper(plain, true) -> "super"
            else -> PartitionNames.extraMount(plain, true)?.substringAfterLast('/') ?: stem.takeIf { it in BOOT_SIDE }
        }
    }

    private fun readHead(file: File, n: Int): ByteArray {
        val want = minOf(n.toLong(), file.length()).toInt()
        if (want <= 0) return ByteArray(0)
        val b = ByteArray(want)
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val bb = ByteBuffer.wrap(b)
            while (bb.hasRemaining()) { if (ch.read(bb, bb.position().toLong()) < 0) break }
        }
        return b
    }

    private fun isPayload(h: ByteArray) = h.size >= 4 && h[0] == 'C'.code.toByte() && h[1] == 'r'.code.toByte() &&
        h[2] == 'A'.code.toByte() && h[3] == 'U'.code.toByte()

    private fun isZip(h: ByteArray) = h.size >= 4 && h[0] == 'P'.code.toByte() && h[1] == 'K'.code.toByte() &&
        h[2].toInt() == 3 && h[3].toInt() == 4

    private fun isAndroidImage(h: ByteArray) = h.size >= 8 && String(h, 0, 8, Charsets.ISO_8859_1) == "ANDROID!"

    /** True when [file] really starts with the "ANDROID!" magic of a boot / recovery image. */
    private fun startsWithAndroidMagic(file: File): Boolean {
        if (!file.isFile || file.length() < 8) return false
        val b = ByteArray(8)
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val bb = ByteBuffer.wrap(b)
            while (bb.hasRemaining()) if (ch.read(bb, bb.position().toLong()) < 0) return false
        }
        return isAndroidImage(b)
    }

    private fun isSparse(h: ByteArray) = h.size >= 4 && ByteBuffer.wrap(h, 0, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0) == SPARSE_MAGIC

    /** Where a stored zip entry starts in the file, so that it can be read in place; null when it is compressed. */
    private fun storedWindow(zip: File, entry: String): Pair<Long, Long>? = runCatching {
        org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(zip).get().use { z ->
            val e = z.getEntry(entry) ?: return@use null
            if (e.method != org.apache.commons.compress.archivers.zip.ZipArchiveEntry.STORED) return@use null
            runCatching { z.getRawInputStream(e).close() }
            if (e.dataOffset > 0 && e.size >= 0 && e.dataOffset + e.size <= zip.length()) e.dataOffset to e.size else null
        }
    }.getOrNull()

    /** Copies a random-access source to a file in 512-byte blocks. */
    private fun copySource(src: RandomSource, dest: File, progress: (Long, Long) -> Unit) {
        val total = src.size
        FileChannel.open(dest.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING).use { dst ->
            val buf = ByteBuffer.allocate((ImageBlockWriter.BLOCK * 128).toInt())
            var pos = 0L
            while (pos < total) {
                val want = minOf(buf.capacity().toLong(), total - pos).toInt()
                buf.clear()
                buf.limit(want)
                src.read(pos, buf)
                buf.flip()
                var at = pos
                while (buf.hasRemaining()) {
                    val n = dst.write(buf, at)
                    if (n <= 0) throw IOException("${dest.name} cannot take more data")
                    at += n
                }
                pos += want
                progress(pos, total)
            }
            dst.force(true)
        }
    }
}

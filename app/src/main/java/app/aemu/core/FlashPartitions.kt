/* NETVM addition, 2026-12-12: flashes chosen partitions into a stopped VM (bytes to disk, then made effective). GPL-3.0. */
package app.aemu.core

import android.content.Context
import app.aemu.importer.BootImage
import app.aemu.importer.ChannelSource
import app.aemu.importer.ErofsReader
import app.aemu.importer.Ext4Reader
import app.aemu.importer.Importer
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * Flashes partitions into a VM that is not running, the way `fastboot flash` does on a device - except that this engine
 * has no block layer: a partition is a folder of the guest tree ([VmPaths.root]), not a device. So every partition is
 * flashed in two steps:
 *
 *  1. the bytes land on disk as an image file through [ImageBlockWriter] (512-byte blocks, "<name>.bak", rollback on any
 *     failure, SHA-256 checked afterwards);
 *  2. the guest is made to consume them: a boot image's ramdisk is unpacked over the tree, a recovery image replaces the
 *     recovery, a file system image is unpacked and swapped in over the folder the guest mounts.
 *
 * Nothing is restricted: any partition [PartitionExtractor] found may be flashed, over whatever the VM has. A partition
 * the guest has no place for (vbmeta, dtbo, a bootloader image) is still written to disk and reported as such - the
 * bytes are there, the engine simply never reads them.
 *
 * What a flash replaces is kept, so it can be undone by hand: "<image>.bak" for the bytes, ".partition-old-<mount>" for the
 * folder the guest mounts and ".boot-old" for the files of the previous ramdisk. Each of them holds one generation: the
 * next flash of the same partition replaces it.
 *
 * The VM must be stopped: the storage lease is taken and every guest writer is refused for the whole run.
 */
internal object FlashPartitions {
    /** A recovery image is read into memory to unpack its ramdisk; anything bigger is not one. */
    private const val RECOVERY_LIMIT = 256L shl 20

    /** What happened to one partition. */
    class Outcome(
        val name: String,
        /** the image file the bytes were written to */
        val image: File,
        /** "<image>.bak" when the file existed before, null otherwise */
        val backup: File?,
        val bytes: Long,
        val sha256: String,
        /** how the guest was made to consume the image, or why it was not */
        val note: String,
    )

    /**
     * Flashes [parts], one after the other, into VM [id].
     *
     * @param old the old image of an incremental payload partition, asked for only when [PartitionExtractor.Part.needsSource]
     * @param progress short status lines
     */
    fun flashPartitions(
        ctx: Context,
        id: String,
        parts: List<PartitionExtractor.Part>,
        old: (PartitionExtractor.Part) -> File? = { null },
        progress: (String) -> Unit = {},
    ): List<Outcome> {
        require(parts.isNotEmpty()) { "no partition chosen" }
        val out = ArrayList<Outcome>()
        VmStorageLease(ctx.filesDir).use { lease ->
            lease.acquire()
            GuestStorageWriters.requireIdle(ctx)
            val paths = VmPaths(ctx, id)
            ImageStore.get(ctx, id) ?: error("VM no longer exists")
            require(paths.dir.isDirectory && !Files.isSymbolicLink(paths.dir.toPath())) { "unsafe VM folder" }
            require(paths.root.isDirectory && !Files.isSymbolicLink(paths.root.toPath())) { "unsafe guest tree" }
            val work = File(paths.dir, ".flash").also { ImageStore.wipe(it); check(it.mkdirs()) { "cannot create the working folder" } }
            try {
                for (p in parts) out += flashOne(ctx, paths, work, p, old, progress)
                ImageStore.update(ctx, id) { it.copy(sizeBytes = ImageStore.du(paths.dir)) }
            } finally {
                ImageStore.wipe(work)
            }
        }
        return out
    }

    private fun flashOne(
        ctx: Context,
        paths: VmPaths,
        work: File,
        p: PartitionExtractor.Part,
        old: (PartitionExtractor.Part) -> File?,
        progress: (String) -> Unit,
    ): Outcome {
        val name = p.name
        progress("unpacking $name")
        val raw = PartitionExtractor.extract(p, File(work, "$name.raw"), old(p)) { d, t ->
            progress("$name: unpacking ${if (t > 0) d * 100 / t else 100}%")
        }
        val target = when (name) {
            "boot" -> File(paths.dir, "boot.img")
            "recovery" -> File(paths.dir, "recovery.img")
            else -> File(File(paths.dir, "flash"), "$name.img")
        }
        progress("writing $name")
        val written = ImageBlockWriter.write(raw, target, progress = { d, t ->
            progress("$name: writing ${if (t > 0) d * 100 / t else 100}%")
        })
        val note = when {
            name == "boot" -> applyBoot(ctx, paths, raw)
            name == "recovery" -> applyRecovery(paths, raw)
            isFileSystem(raw) -> applyFileSystem(ctx, paths, work, target, p)
            else -> "written; the guest mounts no such partition, so only the image file changed"
        }
        return Outcome(name, target, written.backup, written.bytes, written.sha256, note)
    }

    // ------------------------------------------------------------------ making the guest consume the image

    /** A recovery image: its ramdisk replaces the one the VM boots into. */
    private fun applyRecovery(paths: VmPaths, raw: File): String {
        if (raw.length() > RECOVERY_LIMIT) error("not a recovery image (${raw.length()} bytes)")
        check(RecoveryImage.install(paths, raw.readBytes()) { }) { "the image has no ramdisk to unpack" }
        return "recovery replaced (${RecoveryImage.kind(paths)})"
    }

    /** A boot image: its ramdisk is unpacked over the guest tree; what it replaces is moved aside to .boot-old, put back on failure, kept on success. */
    private fun applyBoot(ctx: Context, paths: VmPaths, raw: File): String {
        val bytes = raw.readBytes()
        val entries = BootImage.ramdisk(bytes)
        if (entries == null) {
            if (!BootImage.isKernelOnly(bytes)) error("no supported boot ramdisk found")
            ImageStore.update(ctx, paths.id) { it.copy(settings = BootImage.withKernelBanner(it.settings, bytes)) }
            return "kernel-only boot image: nothing to unpack, the kernel banner was updated"
        }
        require(entries.any { it.name == "init.rc" && it.mode and 0xf000 == 0x8000 && it.data.isNotEmpty() }) { "the boot ramdisk has no init.rc" }
        val selected = BootPartitionImport.validate(entries)
        val aside = File(paths.dir, ".boot-old").apply { ImageStore.wipe(this); mkdirs() }
        val created = ArrayList<File>()
        val parked = ArrayList<Pair<File, File>>()
        try {
            for (entry in selected.sortedBy { if (it.mode and 0xf000 == 0xa000) 1 else 0 }) {
                val file = File(paths.root, entry.name)
                val parent = file.parentFile ?: error("invalid ramdisk path")
                require(parent.toPath().normalize().startsWith(paths.root.toPath())) { "ramdisk path escapes the VM" }
                require(!Files.isSymbolicLink(parent.toPath())) { "ramdisk path traverses a link" }
                parent.mkdirs()
                if (Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    val park = File(aside, entry.name.replace('/', '_'))
                    Files.move(file.toPath(), park.toPath())
                    parked.add(park to file)
                }
                when (entry.mode and 0xf000) {
                    0x4000 -> { check(file.mkdir()) { "cannot create ${entry.name}" }; created += file }
                    0x8000 -> { file.writeBytes(entry.data); file.setReadable(true, false); if (entry.mode and 0x49 != 0) file.setExecutable(true, false); created += file }
                    0xa000 -> {
                        val target = if (entry.data.toString(Charsets.UTF_8).startsWith('/')) File(paths.root, entry.data.toString(Charsets.UTF_8).drop(1)).toPath()
                        else file.toPath().parent.resolve(entry.data.toString(Charsets.UTF_8))
                        require(target.normalize().startsWith(paths.root.toPath())) { "ramdisk link escapes the VM" }
                        Files.createSymbolicLink(file.toPath(), file.toPath().parent.relativize(target.normalize()))
                        created += file
                    }
                }
            }
            require(File(paths.root, "init.rc").isFile)
            ImageStore.update(ctx, paths.id) { it.copy(settings = BootImage.withKernelBanner(it.settings, bytes)) }
        } catch (t: Throwable) {
            for (f in created.asReversed()) runCatching { Files.deleteIfExists(f.toPath()) }
            for ((park, file) in parked.asReversed()) runCatching { Files.move(park.toPath(), file.toPath()) }
            throw t
        }
        return "ramdisk unpacked over the guest tree (${selected.size} entries; what it replaced is kept in ${aside.name})"
    }

    /** A file system image: unpacked into a staging folder and swapped in over the folder the guest mounts. */
    private fun applyFileSystem(ctx: Context, paths: VmPaths, work: File, image: File, p: PartitionExtractor.Part): String {
        val mount = p.mount
        require(mount.matches(Regex("[a-z0-9_]+(/[a-z0-9_]+)?"))) { "unsafe mount point: $mount" }
        val target = File(paths.root, mount)
        require(!Files.isSymbolicLink(target.toPath())) { "the mount point is a link" }
        val stage = File(work, "stage-${p.name}").also { ImageStore.wipe(it); it.mkdirs() }
        Importer(ctx, { _, _ -> }, { }).importPartitionInto(image, stage, mount, paths)
        val staged = File(stage, mount)
        require(staged.list()?.isNotEmpty() == true) { "the ${p.name} image holds no files" }
        val park = File(paths.dir, ".partition-old-${mount.replace('/', '-')}").also { ImageStore.wipe(it) }
        val had = target.exists()
        if (had) check(target.renameTo(park)) { "cannot move the old /$mount aside" }
        try {
            check(staged.renameTo(target)) { "cannot place /$mount" }
        } catch (t: Throwable) {
            if (had) runCatching { park.renameTo(target) }
            throw t
        }
        // the old partition stays where it was moved to, next to the "<image>.bak" of the bytes: the way back
        // the layout recorded at import described the image that was just replaced
        SystemLayout.partitionOf(mount)?.let { SystemLayout.file(paths.dir, it).delete() }
        return "replaced /$mount (the old one is kept in ${park.name})"
    }

    /** True when the unpacked image is a file system the importer can read. */
    private fun isFileSystem(raw: File): Boolean = runCatching {
        FileChannel.open(raw.toPath(), StandardOpenOption.READ).use { ch ->
            val src = ChannelSource(ch)
            Ext4Reader.probe(src) || ErofsReader.probe(src)
        }
    }.getOrDefault(false)
}

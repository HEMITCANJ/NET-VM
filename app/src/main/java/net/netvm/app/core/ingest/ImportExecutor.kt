package net.netvm.app.core.ingest

import net.netvm.app.core.partition.ImageSource
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/** Thrown when an import cannot complete. */
class ImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Progress of one partition being written. */
data class ImportProgress(
    val partition: Partition,
    val bytesDone: Long,
    val bytesTotal: Long,
) {
    val fraction: Float
        get() = if (bytesTotal <= 0L) 0f
        else (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
}

/** What an import produced. */
data class ImportResult(val images: Map<Partition, PartitionImage>)

/**
 * Writes the partitions an [ImportPlan] selected into a VM's image directory.
 *
 * Stateless and independent of [net.netvm.app.core.vm.VmManager]: it only turns bytes on disk into
 * files on disk, which is what makes it possible to exercise a real import in a JVM unit test.
 */
object ImportExecutor {

    private const val BUFFER_SIZE = 256 * 1024

    /**
     * @param sourcePath the file the user picked
     * @param plan what [ImportPlanner] decided it contains
     * @param selected which of the plan's items to write; must include `system`
     * @param targetDir per-VM directory the images land in
     */
    fun execute(
        sourcePath: String,
        plan: ImportPlan,
        selected: Set<Partition>,
        targetDir: File,
        onProgress: (ImportProgress) -> Unit = {},
    ): ImportResult {
        if (!plan.isValid) {
            throw ImportException(plan.notes.firstOrNull() ?: "the import plan is not usable")
        }
        if (Partition.SYSTEM !in selected) {
            throw ImportException(
                "${Partition.SYSTEM.label} must be imported — a VM cannot boot without it",
            )
        }

        val source = File(sourcePath)
        if (!source.isFile) throw ImportException("no such file: $sourcePath")
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw ImportException("cannot create ${targetDir.absolutePath}")
        }

        val wanted = plan.items.filter { it.partition in selected && it.available }
        if (wanted.none { it.required }) {
            throw ImportException("the selection does not include ${Partition.SYSTEM.label}")
        }

        return when (plan.kind) {
            ImportKind.SYSTEM_IMAGE -> importSingleImage(source, wanted.first(), targetDir, onProgress)
            ImportKind.PAYLOAD -> importPayload(source, wanted, targetDir, onProgress)
            ImportKind.RECOVERY_ZIP, ImportKind.ROM_ARCHIVE ->
                importFromArchive(source, wanted, targetDir, onProgress)
            ImportKind.UNKNOWN -> throw ImportException("cannot import an unrecognised file")
        }
    }

    // ---------------------------------------------------------------- kinds

    private fun importSingleImage(
        source: File,
        item: ImportableItem,
        targetDir: File,
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult {
        val header = probe(source)
        val target = imageFile(targetDir, item.partition)

        val written = if (SparseImage.looksLikeSparse(header)) {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    SparseImage.unsparse(input, output) { done, total ->
                        onProgress(ImportProgress(item.partition, done, total))
                    }
                }
            }
        } else {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    pump(input, output) { done -> onProgress(ImportProgress(item.partition, done, item.sizeBytes)) }
                }
            }
        }

        return ImportResult(
            mapOf(
                item.partition to PartitionImage(
                    partition = item.partition,
                    path = target.absolutePath,
                    source = ImageSource.SYSTEM_IMAGE,
                    sizeBytes = written,
                ),
            ),
        )
    }

    private fun importFromArchive(
        source: File,
        wanted: List<ImportableItem>,
        targetDir: File,
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult {
        val images = LinkedHashMap<Partition, PartitionImage>()

        ArchiveHandle.open(source).use { archive ->
            val consumed = mutableSetOf<String>()

            wanted.forEach { item ->
                // Any unconsumed entry whose name maps to this partition; `system.img` naturally
                // wins over `system_ext.img` because `containerPartition` matches exactly.
                val entry = archive.entries.firstOrNull { candidate ->
                    candidate.name !in consumed &&
                        !candidate.isDirectory &&
                        FormatDetector.containerPartition(candidate.name) == item.partition
                } ?: throw ImportException("no ${item.partition.label} image inside ${source.name}")

                consumed += entry.name
                val target = imageFile(targetDir, item.partition)

                // A GSI shipped as a zip routinely stores the image sparsely; writing it through
                // untouched would leave the guest with something it cannot mount.
                val entryHeader = archive.probe(entry)
                val written = archive.open(entry).use { input ->
                    target.outputStream().use { output ->
                        if (SparseImage.looksLikeSparse(entryHeader)) {
                            SparseImage.unsparse(input, output) { done, total ->
                                onProgress(ImportProgress(item.partition, done, total))
                            }
                        } else {
                            pump(input, output) { done ->
                                onProgress(ImportProgress(item.partition, done, entry.size))
                            }
                        }
                    }
                }

                images[item.partition] = PartitionImage(
                    partition = item.partition,
                    path = target.absolutePath,
                    source = item.source,
                    sizeBytes = written,
                )
            }
        }

        return ImportResult(images)
    }

    private fun importPayload(
        source: File,
        wanted: List<ImportableItem>,
        targetDir: File,
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult {
        val manifest = try {
            PayloadReader.readManifest(FileByteSource(source))
        } catch (e: Exception) {
            throw ImportException("cannot read the payload manifest: ${e.message}", e)
        }

        val images = LinkedHashMap<Partition, PartitionImage>()

        wanted.forEach { item ->
            val partition = manifest.partition(item.partition.label)
                ?: throw ImportException("the payload does not contain ${item.partition.label}")

            val target = imageFile(targetDir, item.partition)
            val written = applyPayloadPartition(source, manifest, partition, target) { done ->
                onProgress(ImportProgress(item.partition, done, partition.outputBytes))
            }

            images[item.partition] = PartitionImage(
                partition = item.partition,
                path = target.absolutePath,
                source = ImageSource.PAYLOAD,
                sizeBytes = written,
            )
        }

        return ImportResult(images)
    }

    // ---------------------------------------------------------------- payload operations

    /**
     * Applies one partition's operations.
     *
     * Full OTAs ship `REPLACE`/`ZERO`/`DISCARD` only, and those are implemented. Operations that
     * patch against an existing image (`SOURCE_COPY` and the bsdiff/zucchini family) are refused
     * with a precise message rather than half-applied — the planner already marks such payloads
     * unavailable, so reaching this branch means something changed underneath us.
     *
     * Each operation addresses the data region with an **absolute** offset, so the source is
     * re-positioned per operation rather than read sequentially; sequential reading would silently
     * apply every patch at the wrong offset.
     */
    private fun applyPayloadPartition(
        source: File,
        manifest: PayloadManifest,
        partition: PayloadPartition,
        target: File,
        onProgress: (written: Long) -> Unit,
    ): Long {
        if (partition.needsSource) {
            throw ImportException(
                "${partition.name} is patched against an existing image; " +
                    "NETVM can only apply full (non-incremental) payloads",
            )
        }

        var written = 0L

        RandomAccessFile(source, "r").use { raf ->
            target.outputStream().use { out ->
                partition.operations.forEach { op ->
                    when (op.type) {
                        OP_REPLACE, OP_REPLACE_BZ -> {
                            raf.seek(manifest.dataOffset + op.dataOffset)
                            copyExactly(raf, out, op.dataLength)
                            written += op.dataLength
                        }
                        OP_ZERO, OP_DISCARD -> {
                            val bytes = op.outputBytes
                            writeZeros(out, bytes)
                            written += bytes
                        }
                        else -> throw ImportException(
                            "operation type ${op.type} on ${partition.name} is not supported by this build",
                        )
                    }
                    onProgress(written)
                }

                // A payload that declares a size but stops short must not yield a short image.
                if (partition.outputBytes > written) {
                    writeZeros(out, partition.outputBytes - written)
                    written = partition.outputBytes
                }
            }
        }

        return written
    }

    // ---------------------------------------------------------------- helpers

    private fun imageFile(targetDir: File, partition: Partition): File =
        File(targetDir, "${partition.label}.img")

    private fun pump(input: InputStream, output: OutputStream, onProgress: (Long) -> Unit): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var done = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            done += read
            onProgress(done)
        }
        output.flush()
        return done
    }

    private fun copyExactly(raf: RandomAccessFile, output: OutputStream, bytes: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = bytes
        while (remaining > 0) {
            val count = minOf(buffer.size.toLong(), remaining).toInt()
            val read = raf.read(buffer, 0, count)
            if (read < 0) throw ImportException("payload data region truncated")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun writeZeros(output: OutputStream, bytes: Long) {
        val block = ByteArray(BUFFER_SIZE)
        var remaining = bytes
        while (remaining > 0) {
            val count = minOf(block.size.toLong(), remaining).toInt()
            output.write(block, 0, count)
            remaining -= count
        }
    }

    private fun probe(file: File): ByteArray {
        val buffer = ByteArray(FormatDetector.PROBE_SIZE)
        file.inputStream().use { input ->
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            return if (read == buffer.size) buffer else buffer.copyOf(read)
        }
    }

    // InstallOperation.OpType values from the OTA payload format.
    private const val OP_REPLACE = 0
    private const val OP_REPLACE_BZ = 1
    private const val OP_ZERO = 6
    private const val OP_DISCARD = 7
}

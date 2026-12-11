package net.netvm.app.core.recovery

import net.netvm.app.core.ingest.ArchiveHandle
import net.netvm.app.core.ingest.FormatDetector
import net.netvm.app.core.ingest.ImportException
import net.netvm.app.core.ingest.ImportExecutor
import net.netvm.app.core.ingest.ImportKind
import net.netvm.app.core.ingest.ImportPlanner
import net.netvm.app.core.ingest.ImportProgress
import net.netvm.app.core.ingest.SparseImage
import net.netvm.app.core.partition.ImageSource
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage
import java.io.File
import java.io.InputStream

/** Thrown when a flash cannot be carried out. */
class FlashException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Progress for one partition being flashed. */
data class FlashProgress(val partition: Partition, val bytesDone: Long, val bytesTotal: Long)

/**
 * Carries out a [FlashPlan].
 *
 * The recovery writes into a VM that is installed but not running, so the only real risk is a
 * half-written image left behind after a failure. Every target is therefore written to a `.part`
 * name and renamed into place, and a failed target is removed rather than kept.
 */
object RecoveryExecutor {

    /**
     * @param plan a plan already validated by [RecoveryPlanner]
     * @param targetDir the VM's image directory
     * @return the images that were written, ready for [net.netvm.app.core.vm.VmManager.recordImages]
     */
    fun execute(
        plan: FlashPlan,
        targetDir: File,
        onProgress: (FlashProgress) -> Unit = {},
    ): Map<Partition, PartitionImage> {
        if (!plan.isValid) {
            throw FlashException(plan.blockers.firstOrNull() ?: "the flash plan is not usable")
        }
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw FlashException("cannot create ${targetDir.absolutePath}")
        }

        val source = File(plan.targets.first().sourcePath)
        if (!source.isFile) throw FlashException("no such file: ${source.path}")

        val header = probe(source)

        // A payload is partition-indexed and cannot be addressed entry-by-entry, so it goes through
        // the same path the importer uses rather than being re-implemented here.
        if (FormatDetector.detect(source.name, header) == ImportKind.PAYLOAD) {
            return flashPayload(plan, source, targetDir, onProgress)
        }

        val written = LinkedHashMap<Partition, PartitionImage>()

        // One archive may back several targets; open it once.
        val archive = if (looksLikeArchive(header)) ArchiveHandle.open(source) else null

        try {
            plan.targets.forEach { target ->
                val partial = File(targetDir, "${target.partition.label}.img.part")
                val final = File(targetDir, "${target.partition.label}.img")

                try {
                    val bytes = writeTarget(
                        target = target,
                        source = source,
                        header = header,
                        archive = archive,
                        partial = partial,
                        onProgress = onProgress,
                    )

                    if (final.exists() && !final.delete()) {
                        throw FlashException("cannot replace ${final.name}")
                    }
                    if (!partial.renameTo(final)) {
                        throw FlashException("cannot move ${partial.name} into place")
                    }

                    written[target.partition] = PartitionImage(
                        partition = target.partition,
                        path = final.absolutePath,
                        source = target.source,
                        sizeBytes = bytes,
                    )
                } catch (e: Exception) {
                    partial.delete()
                    throw e
                }
            }
        } finally {
            archive?.close()
        }

        return written
    }

    // ---------------------------------------------------------------- per-target writing

    private fun writeTarget(
        target: FlashTarget,
        source: File,
        header: ByteArray,
        archive: ArchiveHandle?,
        partial: File,
        onProgress: (FlashProgress) -> Unit,
    ): Long {
        val input: InputStream = when {
            archive != null -> {
                val entry = archive.entries.firstOrNull {
                    !it.isDirectory && FormatDetector.containerPartition(it.name) == target.partition
                } ?: throw FlashException(
                    "${source.name} contains no ${target.partition.label} image",
                )
                archive.open(entry)
            }
            else -> source.inputStream()
        }

        input.use { stream ->
            partial.outputStream().use { output ->
                // Sparse images must be expanded: the guest mounts a plain partition image.
                return if (SparseImage.looksLikeSparse(header) && archive == null) {
                    SparseImage.unsparse(stream, output) { done, total ->
                        onProgress(FlashProgress(target.partition, done, total))
                    }
                } else {
                    pump(stream, output) { done ->
                        onProgress(FlashProgress(target.partition, done, target.sizeBytes))
                    }
                }
            }
        }
    }

    private fun flashPayload(
        plan: FlashPlan,
        source: File,
        targetDir: File,
        onProgress: (FlashProgress) -> Unit,
    ): Map<Partition, PartitionImage> {
        val selected = plan.targets.map { it.partition }.toSet()
        val manifest = try {
            net.netvm.app.core.ingest.PayloadReader.readManifest(
                net.netvm.app.core.ingest.FileByteSource(source),
            )
        } catch (e: Exception) {
            throw FlashException("cannot read the payload manifest: ${e.message}", e)
        }

        val importPlan = ImportPlanner.fromPayload(source.name, manifest, source.length())

        if (Partition.SYSTEM !in selected) {
            throw FlashException(
                "flashing ${selected.joinToString { it.label }} from a payload needs the " +
                    "${Partition.SYSTEM.label} image as well; flash the whole payload instead",
            )
        }
        if (importPlan.items.none { it.partition in selected }) {
            throw FlashException("the payload does not carry ${selected.joinToString { it.label }}")
        }

        val result = try {
            ImportExecutor.execute(
                sourcePath = source.absolutePath,
                plan = importPlan,
                selected = selected,
                targetDir = targetDir,
            ) { progress -> onProgress(toFlashProgress(progress)) }
        } catch (e: ImportException) {
            throw FlashException(e.message ?: "payload flash failed", e)
        }

        return result.images.mapValues { (_, image) ->
            image.copy(source = ImageSource.RECOVERY_FLASH)
        }
    }

    private fun toFlashProgress(progress: ImportProgress): FlashProgress =
        FlashProgress(progress.partition, progress.bytesDone, progress.bytesTotal)

    // ---------------------------------------------------------------- helpers

    private fun looksLikeArchive(header: ByteArray): Boolean =
        header.startsWithAscii("PK\u0003\u0004") ||
            header.startsWithAscii("PK\u0005\u0006") ||
            (header.size > 262 && header.startsWithAsciiAt("ustar", 257))

    private fun pump(input: InputStream, output: java.io.OutputStream, onProgress: (Long) -> Unit): Long {
        val buffer = ByteArray(256 * 1024)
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

    private fun ByteArray.startsWithAscii(prefix: String): Boolean =
        startsWithAsciiAt(prefix, 0)

    private fun ByteArray.startsWithAsciiAt(prefix: String, offset: Int): Boolean {
        if (size < offset + prefix.length) return false
        return prefix.indices.all { this[offset + it] == prefix[it].code.toByte() }
    }
}

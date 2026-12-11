package net.netvm.app.core.recovery

import net.netvm.app.core.ingest.ArchiveEntry
import net.netvm.app.core.ingest.ArchiveHandle
import net.netvm.app.core.ingest.FormatDetector
import net.netvm.app.core.ingest.ImportKind
import net.netvm.app.core.ingest.ImportPlanner
import net.netvm.app.core.ingest.ImportPlan
import net.netvm.app.core.partition.ImageSource
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage
import net.netvm.app.core.vm.VmState
import net.netvm.app.core.vm.VirtualMachine

/** What the built-in recovery is being asked to write. */
enum class FlashKind {
    /** Magisk / KernelSU / other root package — patches at least `boot`, sometimes `vbmeta`. */
    ROOT,
    /** An OTA: `payload.bin` or a recovery ZIP carrying an update. */
    OTA,
    /** A custom recovery image (`recovery.img`) so the VM can flash things itself later. */
    RECOVERY,
    /** A whole ROM, written partition by partition. */
    ROM,
}

/** One partition the recovery will write, and where the bytes come from. */
data class FlashTarget(
    val partition: Partition,
    val sourcePath: String,
    val sizeBytes: Long,
    val source: ImageSource,
)

/** Thrown when a flash cannot even be planned. */
class RecoveryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * What the recovery will do, decided before anything is written.
 *
 * Kept separate from execution so the whole decision — which partitions, from where, and whether the
 * machine is in a legal state to receive them — can be unit-tested without touching a disk.
 */
data class FlashPlan(
    val kind: FlashKind,
    val vmId: String,
    val targets: List<FlashTarget>,
    /** Why this plan cannot run right now; empty means it can. */
    val blockers: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    val isValid: Boolean get() = blockers.isEmpty() && targets.isNotEmpty()

    /** Partitions the plan will overwrite, for the confirmation dialog. */
    val overwrittenPartitions: List<Partition> get() = targets.map { it.partition }
}

/**
 * Decides what a flash would write.
 *
 * The central rule from the spec: the recovery targets *installed but unstarted* virtual machines.
 * A running guest's block devices are in use, and writing under it would corrupt the very image the
 * user is trying to fix, so [VmState.isFlashable] is the gate.
 */
object RecoveryPlanner {

    fun plan(vm: VirtualMachine, kind: FlashKind, sourcePath: String, sourceSizeBytes: Long): FlashPlan {
        val blockers = mutableListOf<String>()
        val notes = mutableListOf<String>()

        if (!vm.state.isFlashable) {
            blockers += "VM \"${vm.name}\" is ${vm.state.label}; it must be installed and not running " +
                "before it can be flashed."
        }
        if (Partition.SYSTEM !in vm.images) {
            blockers += "VM \"${vm.name}\" has no system image — a flash needs a VM to flash into."
        }

        val header = probeHeader(sourcePath)
        val detected = FormatDetector.detect(sourcePath, header)

        val targets = when (kind) {
            FlashKind.ROOT -> planRoot(vm, sourcePath, detected, blockers, notes)
            FlashKind.OTA -> planFromImport(vm, sourcePath, sourceSizeBytes, detected, blockers, notes)
            FlashKind.RECOVERY -> planRecoveryImage(vm, sourcePath, detected, blockers, notes)
            FlashKind.ROM -> planFromImport(vm, sourcePath, sourceSizeBytes, detected, blockers, notes)
        }

        if (targets.isEmpty() && blockers.isEmpty()) {
            blockers += "Nothing in \"$sourcePath\" maps to a partition NETVM can write."
        }

        return FlashPlan(
            kind = kind,
            vmId = vm.id.value,
            targets = targets,
            blockers = blockers,
            notes = notes,
        )
    }

    /**
     * Root packages ship either a pre-patched `boot.img` or a payload that the engine's `magiskboot`
     * has to patch. NETVM writes what the package provides directly; when the package only carries
     * a patcher, the engine performs the patch and this planner records where the result lands.
     */
    private fun planRoot(
        vm: VirtualMachine,
        sourcePath: String,
        detected: ImportKind,
        blockers: MutableList<String>,
        notes: MutableList<String>,
    ): List<FlashTarget> {
        val header = probeHeader(sourcePath)
        return when (detected) {
            ImportKind.SYSTEM_IMAGE -> {
                val partition = FormatDetector.containerPartition(sourcePath)
                    ?: run {
                        blockers += "Root package does not name the partition it patches."
                        return emptyList()
                    }
                notes += "Root package patches ${partition.label} directly."
                listOf(
                    FlashTarget(
                        partition = partition,
                        sourcePath = sourcePath,
                        sizeBytes = header.size.toLong(),
                        source = ImageSource.RECOVERY_FLASH,
                    ),
                )
            }
            ImportKind.RECOVERY_ZIP, ImportKind.ROM_ARCHIVE -> archiveTargets(
                vm = vm,
                sourcePath = sourcePath,
                sourceKind = detected,
                wanted = ROOT_PARTITIONS,
                blockers = blockers,
                notes = notes,
            )
            else -> {
                blockers += "A root package must be an image or a flashable ZIP, not a $detected."
                emptyList()
            }
        }
    }

    private fun planRecoveryImage(
        vm: VirtualMachine,
        sourcePath: String,
        detected: ImportKind,
        blockers: MutableList<String>,
        notes: MutableList<String>,
    ): List<FlashTarget> {
        if (detected != ImportKind.SYSTEM_IMAGE) {
            blockers += "A recovery image must be a raw .img file, not a $detected."
            return emptyList()
        }
        notes += "The VM will boot this recovery on its next start."
        return listOf(
            FlashTarget(
                partition = Partition.BOOT,
                sourcePath = sourcePath,
                sizeBytes = probeHeader(sourcePath).size.toLong(),
                source = ImageSource.RECOVERY_FLASH,
            ),
        )
    }

    /** OTA and ROM both reduce to "run the import planner and write what it offers". */
    private fun planFromImport(
        vm: VirtualMachine,
        sourcePath: String,
        sourceSizeBytes: Long,
        detected: ImportKind,
        blockers: MutableList<String>,
        notes: MutableList<String>,
    ): List<FlashTarget> {
        if (detected == ImportKind.UNKNOWN) {
            blockers += "NETVM does not recognise \"$sourcePath\" as something it can flash."
            return emptyList()
        }

        val plan: ImportPlan = if (detected == ImportKind.PAYLOAD) {
            // The manifest must be read from the real file, not from a probe window.
            planPayloadFromFile(sourcePath)
        } else {
            planContainer(sourcePath, detected, sourceSizeBytes)
        }

        notes += plan.notes
        plan.unsupportedPartitions.forEach { notes += "No slot for \"$it\"; skipped." }

        if (!plan.isValid) {
            blockers += plan.notes.firstOrNull { it.startsWith("NETVM does not recognise") }
                ?: "The payload does not provide a system image."
            return emptyList()
        }

        return plan.items
            .filter { it.available }
            .map {
                FlashTarget(
                    partition = it.partition,
                    sourcePath = sourcePath,
                    sizeBytes = it.sizeBytes,
                    source = ImageSource.RECOVERY_FLASH,
                )
            }
    }

    private fun archiveTargets(
        vm: VirtualMachine,
        sourcePath: String,
        sourceKind: ImportKind,
        wanted: Set<Partition>,
        blockers: MutableList<String>,
        notes: MutableList<String>,
    ): List<FlashTarget> {
        val plan = planContainer(sourcePath, sourceKind, 0L)
        notes += plan.notes
        val targets = plan.items
            .filter { it.available && it.partition in wanted }
            .map {
                FlashTarget(
                    partition = it.partition,
                    sourcePath = sourcePath,
                    sizeBytes = it.sizeBytes,
                    source = ImageSource.RECOVERY_FLASH,
                )
            }
        if (targets.isEmpty()) blockers += "The package contains none of ${wanted.joinToString { it.label }}."
        return targets
    }

    private fun planContainer(sourcePath: String, kind: ImportKind, sizeBytes: Long): ImportPlan {
        val header = probeHeader(sourcePath)
        if (kind == ImportKind.SYSTEM_IMAGE || kind == ImportKind.PAYLOAD) {
            return ImportPlanner.plan(sourcePath, kind, sizeBytes, header)
        }
        return ArchiveHandle.open(java.io.File(sourcePath)).use { archive ->
            ImportPlanner.plan(
                fileName = sourcePath,
                kind = kind,
                sizeBytes = sizeBytes,
                probeHeader = header,
                archiveEntries = archive.entries,
                probe = { entry: ArchiveEntry -> archive.probe(entry) },
            )
        }
    }

    private fun planPayloadFromFile(sourcePath: String): ImportPlan {
        val file = java.io.File(sourcePath)
        return try {
            val manifest = net.netvm.app.core.ingest.PayloadReader.readManifest(
                net.netvm.app.core.ingest.FileByteSource(file),
            )
            ImportPlanner.fromPayload(sourcePath, manifest, file.length())
        } catch (e: Exception) {
            ImportPlan(
                fileName = sourcePath,
                kind = ImportKind.PAYLOAD,
                items = emptyList(),
                notes = listOf("Could not read the payload manifest: ${e.message}"),
            )
        }
    }

    private fun probeHeader(path: String): ByteArray {
        val file = java.io.File(path)
        if (!file.isFile) throw RecoveryException("no such file: $path")
        val buffer = ByteArray(FormatDetector.PROBE_SIZE)
        file.inputStream().use { stream ->
            var read = 0
            while (read < buffer.size) {
                val n = stream.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            return if (read == buffer.size) buffer else buffer.copyOf(read)
        }
    }

    /** Partitions a root package is allowed to touch. */
    private val ROOT_PARTITIONS = setOf(Partition.BOOT, Partition.VBMETA, Partition.SYSTEM)

    private val VmState.label: String
        get() = name.lowercase()
}

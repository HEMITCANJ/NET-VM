package net.netvm.app.core.ingest

import net.netvm.app.core.partition.ImageSource
import net.netvm.app.core.partition.Partition

/** One thing the user could install into a VM from the file they picked. */
data class ImportableItem(
    val partition: Partition,
    val source: ImageSource,
    val sizeBytes: Long,
    /** Always true for `system`; it is the only partition a VM cannot boot without. */
    val required: Boolean = partition.required,
    /** Selected by default in the import UI — required partitions, plus everything when unsure. */
    val selected: Boolean = required,
    /** Why this item cannot be imported right now, if it cannot. */
    val unavailableReason: String? = null,
) {
    val available: Boolean get() = unavailableReason == null
}

/**
 * What the import screen will offer for one picked file.
 *
 * The contract the spec calls for: `system` is required, and `vendor`, `boot`, `vbmeta`,
 * `system_ext`, `oem` and `product` are each optional because AEMU can emulate them when the ROM
 * does not ship them. Anything the file contains that NETVM does not model is reported in [notes]
 * rather than dropped, so nothing silently disappears.
 */
data class ImportPlan(
    val fileName: String,
    val kind: ImportKind,
    val items: List<ImportableItem>,
    /** Partitions present in the file that NETVM has no slot for. */
    val unsupportedPartitions: List<String> = emptyList(),
    /** Human-readable remarks about how this file has to be handled. */
    val notes: List<String> = emptyList(),
) {
    val hasRequiredPartition: Boolean get() = items.any { it.required }

    val requiredItem: ImportableItem? get() = items.firstOrNull { it.required }

    val totalSelectedBytes: Long
        get() = items.filter { it.selected && it.available }.sumOf { it.sizeBytes }

    /** True when the plan is safe to execute. */
    val isValid: Boolean get() = hasRequiredPartition && items.any { it.available }
}

/**
 * Turns a detected file into an [ImportPlan].
 *
 * Kept free of Android types so the whole decision table can be unit-tested on the JVM.
 */
object ImportPlanner {

    /**
     * @param probe reads the first [FormatDetector.PROBE_SIZE] bytes of an archive member, so
     *   archive entries can be classified exactly like standalone files.
     */
    fun plan(
        fileName: String,
        kind: ImportKind,
        sizeBytes: Long,
        probeHeader: ByteArray,
        archiveEntries: List<ArchiveEntry> = emptyList(),
        probe: (ArchiveEntry) -> ByteArray = { ByteArray(0) },
        payloadManifest: PayloadManifest? = null,
    ): ImportPlan = when (kind) {
        ImportKind.SYSTEM_IMAGE -> planSingleImage(fileName, probeHeader, sizeBytes)
        ImportKind.PAYLOAD -> planPayload(fileName, probeHeader, payloadManifest)
        ImportKind.RECOVERY_ZIP, ImportKind.ROM_ARCHIVE ->
            planArchive(fileName, kind, archiveEntries, probe)
        ImportKind.UNKNOWN -> ImportPlan(
            fileName = fileName,
            kind = kind,
            items = emptyList(),
            notes = listOf("NETVM does not recognise \"$fileName\" as an importable image."),
        )
    }

    private fun planSingleImage(fileName: String, header: ByteArray, sizeBytes: Long): ImportPlan {
        val partition = FormatDetector.containerPartition(fileName)
        val container = FormatDetector.detectImageContainer(header)
        val notes = buildList {
            if (container == ImageContainer.SPARSE) {
                add("Android sparse image — NETVM unsparse's it during import.")
            }
        }

        if (partition == null) {
            return ImportPlan(
                fileName = fileName,
                kind = ImportKind.SYSTEM_IMAGE,
                items = emptyList(),
                notes = notes + listOf(
                    "\"${fileName.substringAfterLast('/')}\" does not name a partition NETVM knows " +
                        "(${Partition.entries.joinToString { it.label }}). Rename it to e.g. system.img.",
                ),
            )
        }

        return ImportPlan(
            fileName = fileName,
            kind = ImportKind.SYSTEM_IMAGE,
            items = listOf(
                ImportableItem(
                    partition = partition,
                    source = ImageSource.SYSTEM_IMAGE,
                    sizeBytes = sizeBytes,
                ),
            ),
            notes = notes,
        )
    }

    private fun planPayload(
        fileName: String,
        header: ByteArray,
        manifest: PayloadManifest?,
    ): ImportPlan {
        if (manifest != null) return fromPayload(fileName, manifest, 0L)

        if (!PayloadReader.looksLikePayload(ByteArrayByteSource(header))) {
            return ImportPlan(
                fileName = fileName,
                kind = ImportKind.PAYLOAD,
                items = emptyList(),
                notes = listOf("\"$fileName\" is named like a payload but has no CrAU header."),
            )
        }

        // The manifest sits after the header and can be hundreds of KB, so it never fits in the
        // detection window. The caller reads it from the real file and re-plans.
        return ImportPlan(
            fileName = fileName,
            kind = ImportKind.PAYLOAD,
            items = emptyList(),
            notes = listOf("payload.bin detected — manifest must be read from the file before import."),
        )
    }

    /** Plans a payload whose manifest has already been read from the real file. */
    fun fromPayload(fileName: String, manifest: PayloadManifest, sizeBytes: Long): ImportPlan {
        val items = mutableListOf<ImportableItem>()
        val unsupported = mutableListOf<String>()

        manifest.partitions.forEach { partition ->
            val target = Partition.fromLabel(partition.name)
            if (target == null) {
                unsupported += partition.name
                return@forEach
            }
            items += ImportableItem(
                partition = target,
                source = ImageSource.PAYLOAD,
                sizeBytes = partition.outputBytes,
                unavailableReason = if (partition.needsSource) {
                    "Incremental payload: needs the VM's current ${target.label} image as input."
                } else {
                    null
                },
            )
        }

        val notes = buildList {
            if (manifest.incremental) {
                add("Incremental payload — only usable on a VM that already has the matching images.")
            }
            if (manifest.securityPatch != null) {
                add("Security patch level ${manifest.securityPatch}.")
            }
            add("Payload uses ${manifest.partitions.size} partition(s), block size ${manifest.blockSize}.")
        }

        return ImportPlan(
            fileName = fileName,
            kind = ImportKind.PAYLOAD,
            items = items.sortedBy { !it.required },
            unsupportedPartitions = unsupported.sorted(),
            notes = notes,
        )
    }

    private fun planArchive(
        fileName: String,
        kind: ImportKind,
        entries: List<ArchiveEntry>,
        probe: (ArchiveEntry) -> ByteArray,
    ): ImportPlan {
        val items = mutableListOf<ImportableItem>()
        val unsupported = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var seenSystem = false

        entries.filterNot { it.isDirectory }.forEach { entry ->
            val base = entry.name.substringAfterLast('/')
            if (base.startsWith(".")) return@forEach

            if (base.endsWith(".transfer.list") || base.endsWith(".new.dat") ||
                base.endsWith(".new.dat.br")
            ) {
                notes += "\"${entry.name}\" is a block-mode OTA (dat + transfer.list); " +
                    "NETVM reads payload.bin and raw images directly."
                return@forEach
            }

            val header = probe(entry)
            if (header.isEmpty()) return@forEach
            if (!looksLikeImage(header)) return@forEach

            val partition = FormatDetector.containerPartition(entry.name)
            if (partition == null) {
                unsupported += base
                return@forEach
            }

            if (partition == Partition.SYSTEM) seenSystem = true
            items += ImportableItem(
                partition = partition,
                source = if (kind == ImportKind.ROM_ARCHIVE) ImageSource.ROM_ARCHIVE else ImageSource.RECOVERY_ZIP,
                sizeBytes = entry.size,
                // A second image for the same partition (e.g. both system.img and system_a.img)
                // would be ambiguous; the first one found wins.
                unavailableReason = items.firstOrNull { it.partition == partition }
                    ?.let { "Already found \"${it.partition.label}\" earlier in the archive." },
            )
        }

        if (!seenSystem && items.isEmpty()) {
            notes += "No partition images found in \"$fileName\"."
        }

        return ImportPlan(
            fileName = fileName,
            kind = kind,
            items = items.sortedBy { !it.required },
            unsupportedPartitions = unsupported.distinct().sorted(),
            notes = notes,
        )
    }

    /** Filesystem superblocks, sparse images and boot images all qualify. */
    private fun looksLikeImage(header: ByteArray): Boolean =
        FormatDetector.isSparse(header) ||
            FormatDetector.isFilesystemImage(header) ||
            header.startsWithAscii("ANDROID!")

    private fun ByteArray.startsWithAscii(prefix: String): Boolean {
        if (size < prefix.length) return false
        return prefix.indices.all { this[it] == prefix[it].code.toByte() }
    }
}

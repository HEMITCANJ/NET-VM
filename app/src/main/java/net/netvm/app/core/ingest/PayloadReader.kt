package net.netvm.app.core.ingest

/** Thrown when a `payload.bin` cannot be recognised or its manifest is malformed. */
class PayloadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Header framing of an Android OTA payload.
 *
 * The 18-byte header (`u16 version @4, u64 manifestSize @6, u32 sigSize @14`) and the 24-byte one
 * (`u64 version @4, u64 manifestSize @12, u32 sigSize @20`) both circulate, and payloads built by
 * different toolchains genuinely disagree. Rather than picking a side and failing on half the ROMs
 * out there, [PayloadReader] probes both and keeps whichever frames a manifest that parses — which
 * is the compatibility this project is supposed to improve on.
 */
enum class PayloadHeaderLayout(val headerSize: Int) {
    /** `u64 version @4, u64 manifestSize @12, u32 metadataSignatureSize @20`. */
    WIDE(24),

    /** `u16 version @4, u64 manifestSize @6, u32 metadataSignatureSize @14`. */
    NARROW(18),
    ;

    companion object {
        /** Largest header we ever read to make the decision. */
        const val MAX_SIZE = 24
    }
}

/** One `InstallOperation` of a partition update. */
data class PayloadOperation(
    val type: Int,
    val dataOffset: Long,
    val dataLength: Long,
    val hasSourceExtents: Boolean,
    /** Bytes this operation writes into the destination partition. */
    val outputBytes: Long,
)

/** One partition the payload will write, plus enough sizing information to plan the import. */
data class PayloadPartition(
    val name: String,
    /** Size of the partition after the payload is applied. */
    val outputBytes: Long,
    /** Size of the existing partition; 0 for a full (non-incremental) payload. */
    val inputBytes: Long,
    val operations: List<PayloadOperation>,
) {
    /** True when applying this partition needs the guest's *current* image as input. */
    val needsSource: Boolean get() = operations.any { it.hasSourceExtents }
}

/** Parsed `DeltaArchiveManifest`. */
data class PayloadManifest(
    val blockSize: Int,
    val minorVersion: Int,
    val maxTimestamp: Long,
    val securityPatch: String?,
    val partitions: List<PayloadPartition>,
    /** Offset of the data blob region, relative to the start of the payload. */
    val dataOffset: Long,
    val headerLayout: PayloadHeaderLayout,
) {
    /** True when any partition reads its old image — such a payload cannot be applied from scratch. */
    val incremental: Boolean get() = partitions.any { it.needsSource }

    fun partition(name: String): PayloadPartition? =
        partitions.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

object PayloadReader {

    val MAGIC = byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte())

    /** Only version 2 carries the manifest layout NETVM understands. */
    const val SUPPORTED_VERSION = 2L

    /** Refuse absurd manifest sizes before allocating for them — a truncated download must not OOM us. */
    const val MAX_MANIFEST_BYTES = 1L shl 28

    private const val DEFAULT_BLOCK_SIZE = 4096

    fun looksLikePayload(source: ByteSource): Boolean {
        if (source.size < MAGIC.size) return false
        val probe = ByteArray(MAGIC.size)
        return try {
            source.read(0, probe, 0, probe.size)
            probe.contentEquals(MAGIC)
        } catch (_: Exception) {
            false
        }
    }

    fun readManifest(source: ByteSource): PayloadManifest {
        if (source.size < PayloadHeaderLayout.NARROW.headerSize) {
            throw PayloadException("payload is only ${source.size} bytes — too short for a header")
        }
        val header = ByteArray(PayloadHeaderLayout.MAX_SIZE)
        source.read(0, header, 0, minOf(header.size.toLong(), source.size).toInt())
        if (!MAGIC.withIndex().all { (i, b) -> header[i] == b }) {
            throw PayloadException("not an update payload (no CrAU header)")
        }

        val (layout, frame) = PayloadHeaderLayout.entries
            .asSequence()
            .mapNotNull { candidate -> frame(header, candidate, source.size)?.let { candidate to it } }
            .firstOrNull { (_, candidate) -> candidate.manifestSize > 0 }
            ?: throw PayloadException("payload header is damaged (truncated download?)")

        val manifestBytes = ByteArray(frame.manifestSize.toInt())
        source.read(frame.manifestOffset, manifestBytes, 0, manifestBytes.size)
        return parseManifest(manifestBytes, frame.dataOffset, layout)
    }

    private data class Frame(val manifestSize: Long, val manifestOffset: Long, val dataOffset: Long)

    private fun frame(header: ByteArray, layout: PayloadHeaderLayout, sourceSize: Long): Frame? {
        val size = layout.headerSize
        if (sourceSize < size) return null
        val version: Long
        val manifestSize: Long
        val sigSize: Long
        when (layout) {
            PayloadHeaderLayout.WIDE -> {
                version = readU64(header, 4)
                manifestSize = readU64(header, 12)
                sigSize = readU32(header, 20)
            }
            PayloadHeaderLayout.NARROW -> {
                version = readU16(header, 4).toLong()
                manifestSize = readU64(header, 6)
                sigSize = readU32(header, 14)
            }
        }
        if (version != SUPPORTED_VERSION) return null
        if (manifestSize <= 0 || manifestSize > MAX_MANIFEST_BYTES) return null
        if (size + manifestSize + sigSize > sourceSize) return null
        return Frame(manifestSize, size.toLong(), size + manifestSize + sigSize)
    }

    internal fun parseManifest(
        bytes: ByteArray,
        dataOffset: Long,
        headerLayout: PayloadHeaderLayout,
    ): PayloadManifest {
        val reader = ProtoReader(bytes)
        var blockSize = DEFAULT_BLOCK_SIZE
        var minorVersion = 0
        var maxTimestamp = 0L
        var securityPatch: String? = null
        // Block size may be declared after the partitions, so partitions are held raw until the
        // whole manifest has been read and the block size is definitely known.
        val rawPartitions = mutableListOf<RawPartition>()

        while (reader.remaining > 0) {
            val (field, wire) = reader.readTag()
            when {
                field == FIELD_BLOCK_SIZE && wire == ProtoReader.WIRETYPE_VARINT ->
                    blockSize = reader.readVarint().toInt()
                field == FIELD_MINOR_VERSION && wire == ProtoReader.WIRETYPE_VARINT ->
                    minorVersion = reader.readVarint().toInt()
                field == FIELD_PARTITIONS && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    rawPartitions += parsePartition(reader.readLengthDelimited())
                field == FIELD_MAX_TIMESTAMP && wire == ProtoReader.WIRETYPE_VARINT ->
                    maxTimestamp = reader.readVarint()
                field == FIELD_SECURITY_PATCH && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    securityPatch = reader.readLengthDelimited().decodeToString()
                else -> reader.skipField(wire)
            }
        }

        if (blockSize <= 0 || blockSize and (blockSize - 1) != 0) {
            throw PayloadException("payload declares an odd block size ($blockSize)")
        }
        if (rawPartitions.isEmpty()) {
            throw PayloadException("the payload lists no partitions")
        }

        return PayloadManifest(
            blockSize = blockSize,
            minorVersion = minorVersion,
            maxTimestamp = maxTimestamp,
            securityPatch = securityPatch,
            partitions = rawPartitions.map { it.resolve(blockSize) },
            dataOffset = dataOffset,
            headerLayout = headerLayout,
        )
    }

    private class RawOperation(
        val type: Int,
        val dataOffset: Long,
        val dataLength: Long,
        val hasSourceExtents: Boolean,
        val extentBlocks: Long,
        val dstLength: Long?,
    )

    private class RawPartition(
        val name: String,
        val inputBytes: Long,
        val outputBytes: Long?,
        val operations: List<RawOperation>,
    ) {
        fun resolve(blockSize: Int): PayloadPartition = PayloadPartition(
            name = name,
            outputBytes = outputBytes ?: operations.sumOf { it.resolve(blockSize) },
            inputBytes = inputBytes,
            operations = operations.map {
                PayloadOperation(it.type, it.dataOffset, it.dataLength, it.hasSourceExtents, it.resolve(blockSize))
            },
        )
    }

    private fun RawOperation.resolve(blockSize: Int): Long =
        dstLength ?: extentBlocks * blockSize.toLong()

    private fun parsePartition(bytes: ByteArray): RawPartition {
        val reader = ProtoReader(bytes)
        var name = ""
        var inputBytes = 0L
        var outputBytes: Long? = null
        val operations = mutableListOf<RawOperation>()

        while (reader.remaining > 0) {
            val (field, wire) = reader.readTag()
            when {
                field == FIELD_PARTITION_NAME && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    name = reader.readLengthDelimited().decodeToString()
                field == FIELD_OLD_PARTITION_INFO && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    inputBytes = readInfoSize(reader.readLengthDelimited()) ?: 0L
                field == FIELD_NEW_PARTITION_INFO && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    outputBytes = readInfoSize(reader.readLengthDelimited()) ?: outputBytes
                field == FIELD_OPERATIONS && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    operations += parseOperation(reader.readLengthDelimited())
                else -> reader.skipField(wire)
            }
        }

        if (name.isBlank()) throw PayloadException("payload contains a partition with no name")
        return RawPartition(name, inputBytes, outputBytes, operations)
    }

    /** `PartitionInfo.size` is field 1; returns null when the message declares no size. */
    private fun readInfoSize(bytes: ByteArray): Long? {
        val reader = ProtoReader(bytes)
        var size: Long? = null
        while (reader.remaining > 0) {
            val (field, wire) = reader.readTag()
            if (field == FIELD_INFO_SIZE && wire == ProtoReader.WIRETYPE_VARINT) {
                size = reader.readVarint()
            } else {
                reader.skipField(wire)
            }
        }
        return size
    }

    private fun parseOperation(bytes: ByteArray): RawOperation {
        val reader = ProtoReader(bytes)
        var type = 0
        var dataOffset = 0L
        var dataLength = 0L
        var hasSourceExtents = false
        var extentBlocks = 0L
        var dstLength: Long? = null

        while (reader.remaining > 0) {
            val (field, wire) = reader.readTag()
            when {
                field == FIELD_OP_TYPE && wire == ProtoReader.WIRETYPE_VARINT ->
                    type = reader.readVarint().toInt()
                field == FIELD_OP_DATA_OFFSET && wire == ProtoReader.WIRETYPE_VARINT ->
                    dataOffset = reader.readVarint()
                field == FIELD_OP_DATA_LENGTH && wire == ProtoReader.WIRETYPE_VARINT ->
                    dataLength = reader.readVarint()
                field == FIELD_OP_SRC_EXTENTS && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED -> {
                    reader.readLengthDelimited()
                    hasSourceExtents = true
                }
                field == FIELD_OP_DST_EXTENTS && wire == ProtoReader.WIRETYPE_LENGTH_DELIMITED ->
                    extentBlocks += readExtentBlocks(reader.readLengthDelimited())
                field == FIELD_OP_DST_LENGTH && wire == ProtoReader.WIRETYPE_VARINT ->
                    dstLength = reader.readVarint()
                else -> reader.skipField(wire)
            }
        }

        return RawOperation(type, dataOffset, dataLength, hasSourceExtents, extentBlocks, dstLength)
    }

    /** An `Extent` is `start_block @1, num_blocks @2`; only the block count matters for sizing. */
    private fun readExtentBlocks(bytes: ByteArray): Long {
        val reader = ProtoReader(bytes)
        var blocks = 0L
        while (reader.remaining > 0) {
            val (field, wire) = reader.readTag()
            if (field == FIELD_EXTENT_NUM_BLOCKS && wire == ProtoReader.WIRETYPE_VARINT) {
                blocks += reader.readVarint()
            } else {
                reader.skipField(wire)
            }
        }
        return blocks
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readU32(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    // DeltaArchiveManifest
    private const val FIELD_BLOCK_SIZE = 3
    private const val FIELD_MINOR_VERSION = 12
    private const val FIELD_PARTITIONS = 13
    private const val FIELD_MAX_TIMESTAMP = 14
    private const val FIELD_SECURITY_PATCH = 18

    // PartitionUpdate
    private const val FIELD_PARTITION_NAME = 1
    private const val FIELD_OLD_PARTITION_INFO = 6
    private const val FIELD_NEW_PARTITION_INFO = 7
    private const val FIELD_OPERATIONS = 8

    // PartitionInfo
    private const val FIELD_INFO_SIZE = 1

    // InstallOperation
    private const val FIELD_OP_TYPE = 1
    private const val FIELD_OP_DATA_OFFSET = 2
    private const val FIELD_OP_DATA_LENGTH = 3
    private const val FIELD_OP_SRC_EXTENTS = 4
    private const val FIELD_OP_DST_EXTENTS = 6
    private const val FIELD_OP_DST_LENGTH = 7

    // Extent
    private const val FIELD_EXTENT_NUM_BLOCKS = 2
}

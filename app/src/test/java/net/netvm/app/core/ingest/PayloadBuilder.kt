package net.netvm.app.core.ingest

/**
 * Builds synthetic `payload.bin` files for tests.
 *
 * Written from the wire format itself (see [PayloadReader]) rather than by round-tripping through
 * the parser under test, so a bug in the parser cannot hide behind the same bug in the fixture.
 */
internal object PayloadBuilder {

    fun varint(value: Long): ByteArray {
        var v = value
        val out = ArrayList<Byte>()
        while (true) {
            val b = (v and 0x7F).toByte()
            v = v ushr 7
            if (v == 0L) {
                out += b
                return out.toByteArray()
            }
            out += (b.toInt() or 0x80).toByte()
        }
    }

    fun tag(field: Int, wireType: Int): ByteArray = varint((field.toLong() shl 3) or wireType.toLong())

    fun varField(field: Int, value: Long): ByteArray = tag(field, 0) + varint(value)

    fun bytesField(field: Int, value: ByteArray): ByteArray =
        tag(field, 2) + varint(value.size.toLong()) + value

    fun stringField(field: Int, value: String): ByteArray = bytesField(field, value.toByteArray())

    fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        parts.forEach {
            System.arraycopy(it, 0, out, offset, it.size)
            offset += it.size
        }
        return out
    }

    data class Extent(val startBlock: Long, val numBlocks: Long)

    data class Operation(
        val type: Int,
        val dstExtents: List<Extent> = emptyList(),
        val srcExtents: List<Extent> = emptyList(),
        val dataOffset: Long? = null,
        val dataLength: Long? = null,
        val dstLength: Long? = null,
    )

    fun encodeExtent(extent: Extent): ByteArray =
        concat(varField(1, extent.startBlock), varField(2, extent.numBlocks))

    fun encodeOperation(op: Operation): ByteArray = buildList {
        add(varField(1, op.type.toLong()))
        op.dataOffset?.let { add(varField(2, it)) }
        op.dataLength?.let { add(varField(3, it)) }
        op.srcExtents.forEach { add(bytesField(4, encodeExtent(it))) }
        op.dstExtents.forEach { add(bytesField(6, encodeExtent(it))) }
        op.dstLength?.let { add(varField(7, it)) }
    }.let { concat(*it.toTypedArray()) }

    data class Partition(
        val name: String,
        val oldSize: Long? = null,
        val newSize: Long? = null,
        val operations: List<Operation> = emptyList(),
    )

    fun encodePartition(partition: Partition): ByteArray = buildList {
        add(stringField(1, partition.name))
        partition.oldSize?.let {
            add(bytesField(6, concat(varField(1, it), bytesField(2, ByteArray(32)))))
        }
        partition.newSize?.let {
            add(bytesField(7, concat(varField(1, it), bytesField(2, ByteArray(32)))))
        }
        partition.operations.forEach { add(bytesField(8, encodeOperation(it))) }
    }.let { concat(*it.toTypedArray()) }

    data class Manifest(
        val blockSize: Int = 4096,
        val minorVersion: Int = 0,
        val maxTimestamp: Long = 0L,
        val securityPatch: String? = null,
        val partitions: List<Partition>,
        /** Some toolchains number `partitions` as 2 rather than 13; exercised by the tests. */
        val partitionsField: Int = 13,
    )

    fun encodeManifest(manifest: Manifest): ByteArray = buildList {
        add(varField(3, manifest.blockSize.toLong()))
        add(varField(12, manifest.minorVersion.toLong()))
        manifest.partitions.forEach { add(bytesField(manifest.partitionsField, encodePartition(it))) }
        add(varField(14, manifest.maxTimestamp))
        manifest.securityPatch?.let { add(stringField(18, it)) }
    }.let { concat(*it.toTypedArray()) }

    /**
     * @param headerLayout [PayloadHeaderLayout.WIDE] writes an 8-byte version at offset 4;
     *   [PayloadHeaderLayout.NARROW] writes a 2-byte version and shifts everything after it.
     */
    fun buildPayload(
        manifest: Manifest,
        headerLayout: PayloadHeaderLayout = PayloadHeaderLayout.WIDE,
        trailingData: ByteArray = ByteArray(0),
        metadataSignatureSize: Long = 0L,
    ): ByteArray {
        val manifestBytes = encodeManifest(manifest)
        val header = when (headerLayout) {
            PayloadHeaderLayout.WIDE -> concat(
                byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()),
                bigEndian(2L, 8),
                bigEndian(manifestBytes.size.toLong(), 8),
                bigEndian(metadataSignatureSize, 4),
            )
            PayloadHeaderLayout.NARROW -> concat(
                byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()),
                bigEndian(2L, 2),
                bigEndian(manifestBytes.size.toLong(), 8),
                bigEndian(metadataSignatureSize, 4),
            )
        }
        return concat(header, manifestBytes, trailingData)
    }

    fun bigEndian(value: Long, bytes: Int): ByteArray =
        ByteArray(bytes) { i -> ((value shr (8 * (bytes - 1 - i))) and 0xFF).toByte() }
}

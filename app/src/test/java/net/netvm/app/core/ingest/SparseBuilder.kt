package net.netvm.app.core.ingest

/** Builds synthetic Android sparse images for tests, independent of [SparseImage]'s reader. */
internal object SparseBuilder {

    const val DEFAULT_BLOCK_SIZE = 4096

    class Chunk(val type: Int, val blocks: Int, val payload: ByteArray)

    fun raw(blocks: Int, data: ByteArray): Chunk = Chunk(SparseImage.CHUNK_RAW, blocks, data)

    fun dontCare(blocks: Int): Chunk = Chunk(SparseImage.CHUNK_DONT_CARE, blocks, ByteArray(0))

    fun fill(blocks: Int, pattern: ByteArray): Chunk =
        Chunk(SparseImage.CHUNK_FILL, blocks, pattern)

    fun crc32(blocks: Int, value: Int): Chunk = Chunk(
        SparseImage.CHUNK_CRC32,
        blocks,
        le32(value),
    )

    fun build(
        chunks: List<Chunk>,
        blockSize: Int = DEFAULT_BLOCK_SIZE,
        totalBlocks: Int = chunks.sumOf { it.blocks },
        majorVersion: Int = 1,
    ): ByteArray {
        val out = ArrayList<Byte>()
        out += le32(SparseImage.MAGIC.toInt())
        out += le16(majorVersion)
        out += le16(0) // minor
        out += le16(SparseImage.HEADER_SIZE)
        out += le16(SparseImage.CHUNK_HEADER_SIZE)
        out += le32(blockSize)
        out += le32(totalBlocks)
        out += le32(chunks.size)
        out += le32(0) // checksum

        chunks.forEach { chunk ->
            out += le16(chunk.type)
            out += le16(0) // reserved
            out += le32(chunk.blocks)
            out += le32(SparseImage.CHUNK_HEADER_SIZE + chunk.payload.size)
            out += chunk.payload
        }

        return out.toByteArray()
    }

    fun le16(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )

    fun le32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    // `out += byteArray` resolves to plusAssign, not add.
    private operator fun ArrayList<Byte>.plusAssign(bytes: ByteArray) {
        bytes.forEach { add(it) }
    }
}

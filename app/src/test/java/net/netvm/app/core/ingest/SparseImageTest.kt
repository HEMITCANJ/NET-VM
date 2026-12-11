package net.netvm.app.core.ingest

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class SparseImageTest {

    private fun expand(bytes: ByteArray): Pair<ByteArray, Long> {
        val out = ByteArrayOutputStream()
        val written = SparseImage.unsparse(ByteArrayInputStream(bytes), out)
        return out.toByteArray() to written
    }

    @Test
    fun `expands a raw chunk verbatim`() {
        val data = ByteArray(SparseBuilder.DEFAULT_BLOCK_SIZE) { (it % 251).toByte() }
        val image = SparseBuilder.build(listOf(SparseBuilder.raw(blocks = 1, data = data)))

        val (expanded, written) = expand(image)

        assertThat(written).isEqualTo(data.size.toLong())
        assertThat(expanded).isEqualTo(data)
    }

    @Test
    fun `materialises a don't-care chunk as zeros`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.dontCare(blocks = 3)))

        val (expanded, written) = expand(image)

        assertThat(written).isEqualTo(3L * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(expanded).hasLength(3 * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(expanded.all { it == 0.toByte() }).isTrue()
    }

    @Test
    fun `expands a fill chunk by repeating its 4-byte pattern`() {
        val image = SparseBuilder.build(
            listOf(SparseBuilder.fill(blocks = 1, pattern = byteArrayOf(0x01, 0x02, 0x03, 0x04))),
        )

        val (expanded, _) = expand(image)

        assertThat(expanded).hasLength(SparseBuilder.DEFAULT_BLOCK_SIZE)
        for (i in expanded.indices) {
            assertThat(expanded[i]).isEqualTo(byteArrayOf(0x01, 0x02, 0x03, 0x04)[i % 4])
        }
    }

    @Test
    fun `expands mixed chunks in order`() {
        val raw = ByteArray(SparseBuilder.DEFAULT_BLOCK_SIZE) { 7 }
        val image = SparseBuilder.build(
            listOf(
                SparseBuilder.raw(1, raw),
                SparseBuilder.dontCare(2),
                SparseBuilder.fill(1, byteArrayOf(0xFF.toByte(), 0, 0, 0)),
            ),
        )

        val (expanded, written) = expand(image)

        assertThat(written).isEqualTo(4L * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(expanded.size).isEqualTo(4 * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(expanded.copyOfRange(0, SparseBuilder.DEFAULT_BLOCK_SIZE)).isEqualTo(raw)
        // The two don't-care blocks follow the raw block.
        assertThat(
            expanded.copyOfRange(
                SparseBuilder.DEFAULT_BLOCK_SIZE,
                3 * SparseBuilder.DEFAULT_BLOCK_SIZE,
            ).all { it == 0.toByte() },
        ).isTrue()
    }

    @Test
    fun `reports progress against the declared expanded size`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.dontCare(blocks = 4)))
        val reports = mutableListOf<Pair<Long, Long>>()

        SparseImage.unsparse(ByteArrayInputStream(image), ByteArrayOutputStream()) { done, total ->
            reports += done to total
        }

        assertThat(reports).hasSize(1)
        assertThat(reports[0].second).isEqualTo(4L * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(reports[0].first).isEqualTo(reports[0].second)
    }

    @Test
    fun `rejects a file that is not sparse`() {
        val notSparse = ByteArray(64) { 1 }

        val thrown = assertThrows(SparseImageException::class.java) {
            SparseImage.unsparse(ByteArrayInputStream(notSparse), ByteArrayOutputStream())
        }

        assertThat(thrown).hasMessageThat().contains("magic")
    }

    @Test
    fun `rejects a truncated image`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.raw(1, ByteArray(16))))
        val truncated = image.copyOfRange(0, image.size - 8)

        assertThrows(Exception::class.java) {
            SparseImage.unsparse(ByteArrayInputStream(truncated), ByteArrayOutputStream())
        }
    }

    @Test
    fun `rejects an unknown chunk type`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.Chunk(0xBEEF, 1, ByteArray(4))))

        val thrown = assertThrows(SparseImageException::class.java) { expand(image) }

        assertThat(thrown).hasMessageThat().contains("unknown type")
    }

    @Test
    fun `rejects a chunk whose payload size does not match its block count`() {
        // Declares 1 block (4096 bytes) but supplies 8 bytes of payload.
        val image = SparseBuilder.build(listOf(SparseBuilder.Chunk(SparseImage.CHUNK_RAW, 1, ByteArray(8))))

        val thrown = assertThrows(SparseImageException::class.java) { expand(image) }

        assertThat(thrown).hasMessageThat().contains("expected")
    }

    @Test
    fun `rejects a non power-of-two block size`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.dontCare(1)), blockSize = 4095)

        val thrown = assertThrows(SparseImageException::class.java) { expand(image) }

        assertThat(thrown).hasMessageThat().contains("power of two")
    }

    @Test
    fun `rejects an unsupported major version`() {
        val image = SparseBuilder.build(listOf(SparseBuilder.dontCare(1)), majorVersion = 2)

        val thrown = assertThrows(SparseImageException::class.java) { expand(image) }

        assertThat(thrown).hasMessageThat().contains("version")
    }

    @Test
    fun `looksLikeSparse only claims files carrying the magic`() {
        val sparse = SparseBuilder.build(listOf(SparseBuilder.dontCare(1)))

        assertThat(SparseImage.looksLikeSparse(sparse)).isTrue()
        assertThat(SparseImage.looksLikeSparse(ByteArray(32))).isFalse()
        assertThat(SparseImage.looksLikeSparse(ByteArray(2))).isFalse()
    }
}

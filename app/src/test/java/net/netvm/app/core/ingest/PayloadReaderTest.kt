package net.netvm.app.core.ingest

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PayloadReaderTest {

    private fun read(bytes: ByteArray): PayloadManifest =
        PayloadReader.readManifest(ByteArrayByteSource(bytes))

    @Test
    fun `reads a payload built with the wide header`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                partitions = listOf(
                    PayloadBuilder.Partition(name = "system", newSize = 1_073_741_824L),
                    PayloadBuilder.Partition(name = "vendor", newSize = 268_435_456L),
                ),
            ),
        )

        val manifest = read(payload)

        assertThat(manifest.headerLayout).isEqualTo(PayloadHeaderLayout.WIDE)
        assertThat(manifest.blockSize).isEqualTo(4096)
        assertThat(manifest.partitions.map { it.name }).containsExactly("system", "vendor").inOrder()
        assertThat(manifest.partition("system")!!.outputBytes).isEqualTo(1_073_741_824L)
        assertThat(manifest.partition("vendor")!!.outputBytes).isEqualTo(268_435_456L)
        assertThat(manifest.incremental).isFalse()
    }

    @Test
    fun `reads a payload built with the narrow header`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(partitions = listOf(PayloadBuilder.Partition("system", newSize = 4096L))),
            headerLayout = PayloadHeaderLayout.NARROW,
        )

        val manifest = read(payload)

        assertThat(manifest.headerLayout).isEqualTo(PayloadHeaderLayout.NARROW)
        assertThat(manifest.partition("system")).isNotNull()
    }

    @Test
    fun `keeps trailing blob data out of the manifest`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(partitions = listOf(PayloadBuilder.Partition("system", newSize = 4096L))),
            trailingData = ByteArray(64) { 0x5A },
        )

        val manifest = read(payload)

        // header (24) + manifest + signature (0) is where the blobs begin.
        assertThat(manifest.dataOffset).isEqualTo(payload.size - 64)
        assertThat(manifest.partition("system")).isNotNull()
    }

    @Test
    fun `reports security patch level and minor version`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                minorVersion = 7,
                maxTimestamp = 1_795_020_573L,
                securityPatch = "2026-11-01",
                partitions = listOf(PayloadBuilder.Partition("system", newSize = 4096L)),
            ),
        )

        val manifest = read(payload)

        assertThat(manifest.minorVersion).isEqualTo(7)
        assertThat(manifest.maxTimestamp).isEqualTo(1_795_020_573L)
        assertThat(manifest.securityPatch).isEqualTo("2026-11-01")
    }

    @Test
    fun `marks a payload incremental when an operation reads source extents`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                partitions = listOf(
                    PayloadBuilder.Partition(
                        name = "system",
                        oldSize = 1000L,
                        newSize = 2000L,
                        operations = listOf(
                            PayloadBuilder.Operation(
                                type = 4,
                                srcExtents = listOf(PayloadBuilder.Extent(20, 10)),
                                dstExtents = listOf(PayloadBuilder.Extent(0, 10)),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val manifest = read(payload)

        assertThat(manifest.incremental).isTrue()
        assertThat(manifest.partition("system")!!.needsSource).isTrue()
    }

    @Test
    fun `derives output size from destination extents when new_partition_info is absent`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                blockSize = 4096,
                partitions = listOf(
                    PayloadBuilder.Partition(
                        name = "system",
                        operations = listOf(
                            PayloadBuilder.Operation(
                                type = 0,
                                dstExtents = listOf(
                                    PayloadBuilder.Extent(0, 100),
                                    PayloadBuilder.Extent(200, 50),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val manifest = read(payload)

        // (100 + 50) blocks * 4096 bytes.
        assertThat(manifest.partition("system")!!.outputBytes).isEqualTo(150L * 4096)
    }

    @Test
    fun `honours dst_length over destination extents when both are present`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                partitions = listOf(
                    PayloadBuilder.Partition(
                        name = "system",
                        operations = listOf(
                            PayloadBuilder.Operation(
                                type = 0,
                                dstExtents = listOf(PayloadBuilder.Extent(0, 100)),
                                dstLength = 12345L,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val manifest = read(payload)

        assertThat(manifest.partition("system")!!.outputBytes).isEqualTo(12345L)
    }

    @Test
    fun `skips unknown fields instead of desynchronising`() {
        // Field 99 with a length-delimited payload the parser does not know about.
        val unknown = PayloadBuilder.bytesField(99, ByteArray(32) { 7 })
        val manifestBytes = PayloadBuilder.concat(
            PayloadBuilder.varField(3, 4096),
            unknown,
            PayloadBuilder.bytesField(
                13,
                PayloadBuilder.encodePartition(PayloadBuilder.Partition("system", newSize = 4096L)),
            ),
        )
        val payload = buildHeader(manifestBytes) + manifestBytes

        val manifest = read(payload)

        assertThat(manifest.blockSize).isEqualTo(4096)
        assertThat(manifest.partitions.map { it.name }).containsExactly("system")
    }

    @Test
    fun `rejects a file that is not a payload`() {
        val notAPayload = ByteArray(64) { 0x11 }

        val thrown = assertThrows(PayloadException::class.java) { read(notAPayload) }

        assertThat(thrown).hasMessageThat().contains("CrAU")
    }

    @Test
    fun `rejects a manifest that claims more bytes than the file holds`() {
        val manifestBytes = PayloadBuilder.encodeManifest(
            PayloadBuilder.Manifest(partitions = listOf(PayloadBuilder.Partition("system", newSize = 4096L))),
        )
        // Valid header, but the payload stops before the manifest ends.
        val payload = buildHeader(manifestBytes) + manifestBytes.copyOf(manifestBytes.size - 8)

        assertThrows(PayloadException::class.java) { read(payload) }
    }

    @Test
    fun `rejects a payload that declares an odd block size`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(
                blockSize = 4095,
                partitions = listOf(PayloadBuilder.Partition("system", newSize = 4096L)),
            ),
        )

        val thrown = assertThrows(PayloadException::class.java) { read(payload) }

        assertThat(thrown).hasMessageThat().contains("block size")
    }

    @Test
    fun `rejects a payload listing no partitions`() {
        val payload = PayloadBuilder.buildPayload(PayloadBuilder.Manifest(partitions = emptyList()))

        val thrown = assertThrows(PayloadException::class.java) { read(payload) }

        assertThat(thrown).hasMessageThat().contains("no partitions")
    }

    @Test
    fun `rejects a partition with no name`() {
        val payload = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(partitions = listOf(PayloadBuilder.Partition(name = ""))),
        )

        assertThrows(PayloadException::class.java) { read(payload) }
    }

    @Test
    fun `looksLikePayload only accepts the magic`() {
        val good = PayloadBuilder.buildPayload(
            PayloadBuilder.Manifest(partitions = listOf(PayloadBuilder.Partition("system", newSize = 1L))),
        )

        assertThat(PayloadReader.looksLikePayload(ByteArrayByteSource(good))).isTrue()
        assertThat(PayloadReader.looksLikePayload(ByteArrayByteSource(ByteArray(16)))).isFalse()
        assertThat(PayloadReader.looksLikePayload(ByteArrayByteSource(byteArrayOf('C'.code.toByte())))).isFalse()
    }

    private fun buildHeader(manifestBytes: ByteArray): ByteArray = PayloadBuilder.concat(
        byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()),
        PayloadBuilder.bigEndian(2L, 8),
        PayloadBuilder.bigEndian(manifestBytes.size.toLong(), 8),
        PayloadBuilder.bigEndian(0L, 4),
    )
}

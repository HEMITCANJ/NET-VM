package net.netvm.app.core.ingest

import com.google.common.truth.Truth.assertThat
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.recovery.FlashException
import net.netvm.app.core.recovery.FlashKind
import net.netvm.app.core.recovery.RecoveryExecutor
import net.netvm.app.core.recovery.RecoveryPlanner
import net.netvm.app.core.vm.VmId
import net.netvm.app.core.vm.VmState
import net.netvm.app.core.vm.VirtualMachine
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exercises the whole import path end to end against real files on disk: detect → plan → write.
 * This is the flow a user actually triggers, so it is worth pinning down as one test rather than
 * only checking each stage in isolation.
 */
class IngestPipelineTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** A minimal ext4-looking superblock so detection treats the bytes as a filesystem image. */
    private fun ext4Bytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        bytes[1080] = 0x53
        bytes[1081] = 0xEF.toByte()
        return bytes
    }

    private fun magicBytes(magic: String, size: Int): ByteArray {
        val bytes = ByteArray(size)
        magic.toByteArray().copyInto(bytes)
        return bytes
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): File {
        val file = folder.newFile("rom-${System.nanoTime()}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun probeOf(file: File): ByteArray {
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

    private fun planOf(file: File): ImportPlan = ArchiveHandle.open(file).use { archive ->
        ImportPlanner.plan(
            fileName = file.name,
            kind = ImportKind.RECOVERY_ZIP,
            sizeBytes = file.length(),
            probeHeader = probeOf(file),
            archiveEntries = archive.entries,
            probe = { entry -> archive.probe(entry) },
        )
    }

    // ---------------------------------------------------------------- detect + plan

    @Test
    fun `a rom zip is detected and planned into the spec's partition list`() {
        val rom = zipOf(
            "system.img" to ext4Bytes(4096),
            "vendor.img" to ext4Bytes(2048),
            "boot.img" to magicBytes("ANDROID!", 1024),
            "vbmeta.img" to magicBytes("AVB0", 512),
            // Must be at least 1082 bytes for the ext4 superblock magic to be present at all.
            "product.img" to ext4Bytes(2048),
            "README.md" to "# A ROM".toByteArray(),
        )

        val kind = FormatDetector.detect(rom.name, probeOf(rom))
        val plan = planOf(rom)

        assertThat(kind).isEqualTo(ImportKind.RECOVERY_ZIP)
        assertThat(plan.items.map { it.partition })
            .containsExactly(
                Partition.SYSTEM,
                Partition.VENDOR,
                Partition.BOOT,
                Partition.VBMETA,
                Partition.PRODUCT,
            )
        assertThat(plan.hasRequiredPartition).isTrue()
        assertThat(plan.isValid).isTrue()

        // The README is not an image and must not become an importable item.
        assertThat(plan.items.none { it.partition.label == "README" }).isTrue()
    }

    @Test
    fun `a zip with no system image produces an invalid plan`() {
        val rom = zipOf("vendor.img" to ext4Bytes(2048))

        val plan = planOf(rom)

        assertThat(plan.hasRequiredPartition).isFalse()
        assertThat(plan.isValid).isFalse()
    }

    @Test
    fun `entries that do not name a partition are reported rather than dropped silently`() {
        val rom = zipOf(
            "system.img" to ext4Bytes(4096),
            // Large enough to carry a real ext4 superblock, so it survives image detection and
            // reaches the partition-name mapping — where "mystery" has no slot.
            "mystery.bin" to ext4Bytes(2048),
        )

        val plan = planOf(rom)

        assertThat(plan.unsupportedPartitions).contains("mystery.bin")
        assertThat(plan.hasRequiredPartition).isTrue()
    }

    // ---------------------------------------------------------------- execute

    @Test
    fun `importing a rom zip writes the selected partitions into the vm directory`() {
        val systemData = ext4Bytes(8192)
        val vendorData = ext4Bytes(4096)
        val rom = zipOf("system.img" to systemData, "vendor.img" to vendorData)
        val plan = planOf(rom)
        val target = folder.newFolder("vm-images")

        val result = ImportExecutor.execute(
            sourcePath = rom.absolutePath,
            plan = plan,
            selected = setOf(Partition.SYSTEM, Partition.VENDOR),
            targetDir = target,
        )

        val system = File(target, "system.img")
        val vendor = File(target, "vendor.img")
        assertThat(system.isFile).isTrue()
        assertThat(vendor.isFile).isTrue()
        assertThat(system.readBytes()).isEqualTo(systemData)
        assertThat(vendor.readBytes()).isEqualTo(vendorData)
        assertThat(result.images).containsKey(Partition.SYSTEM)
        assertThat(result.images[Partition.SYSTEM]!!.sizeBytes).isEqualTo(systemData.size.toLong())
    }

    @Test
    fun `importing refuses a selection that omits system`() {
        val rom = zipOf("system.img" to ext4Bytes(4096), "vendor.img" to ext4Bytes(4096))
        val plan = planOf(rom)
        val target = folder.newFolder("vm-images-2")

        val thrown = assertThrows(ImportException::class.java) {
            ImportExecutor.execute(
                sourcePath = rom.absolutePath,
                plan = plan,
                selected = setOf(Partition.VENDOR),
                targetDir = target,
            )
        }

        assertThat(thrown).hasMessageThat().contains("system")
    }

    @Test
    fun `a sparse system image is expanded during import`() {
        val sparse = SparseBuilder.build(listOf(SparseBuilder.dontCare(blocks = 2)))
        val rom = zipOf("system.img" to sparse)
        val plan = planOf(rom)
        val target = folder.newFolder("vm-images-3")

        ImportExecutor.execute(
            sourcePath = rom.absolutePath,
            plan = plan,
            selected = setOf(Partition.SYSTEM),
            targetDir = target,
        )

        val written = File(target, "system.img")
        assertThat(written.length()).isEqualTo(2L * SparseBuilder.DEFAULT_BLOCK_SIZE)
        assertThat(SparseImage.looksLikeSparse(written.readBytes())).isFalse()
    }

    @Test
    fun `a standalone sparse system image is expanded too`() {
        val sparse = SparseBuilder.build(listOf(SparseBuilder.dontCare(blocks = 3)))
        val file = folder.newFile("system.img").apply { writeBytes(sparse) }

        val plan = ImportPlanner.plan(
            fileName = file.name,
            kind = ImportKind.SYSTEM_IMAGE,
            sizeBytes = file.length(),
            probeHeader = probeOf(file),
        )
        val target = folder.newFolder("vm-images-4")

        ImportExecutor.execute(file.absolutePath, plan, setOf(Partition.SYSTEM), target)

        assertThat(File(target, "system.img").length())
            .isEqualTo(3L * SparseBuilder.DEFAULT_BLOCK_SIZE)
    }

    // ---------------------------------------------------------------- recovery gating

    private fun vmIn(state: VmState): VirtualMachine = VirtualMachine(
        id = VmId("test-vm"),
        name = "Test VM",
        config = VmConfig(),
        state = state,
        images = if (state == VmState.CREATED || state == VmState.INSTALLING) {
            emptyMap()
        } else {
            mapOf(
                Partition.SYSTEM to net.netvm.app.core.partition.PartitionImage(
                    partition = Partition.SYSTEM,
                    path = "/nonexistent/system.img",
                    source = net.netvm.app.core.partition.ImageSource.SYSTEM_IMAGE,
                    sizeBytes = 1L,
                ),
            )
        },
    )

    @Test
    fun `the recovery refuses to flash a running machine`() {
        val rom = zipOf("system.img" to ext4Bytes(4096))

        val plan = RecoveryPlanner.plan(vmIn(VmState.RUNNING), FlashKind.ROM, rom.absolutePath, rom.length())

        assertThat(plan.isValid).isFalse()
        assertThat(plan.blockers.first()).contains("running")
    }

    @Test
    fun `the recovery accepts an installed but unstarted machine`() {
        val rom = zipOf("system.img" to ext4Bytes(4096))

        val plan = RecoveryPlanner.plan(vmIn(VmState.INSTALLED), FlashKind.ROM, rom.absolutePath, rom.length())

        assertThat(plan.isValid).isTrue()
        assertThat(plan.overwrittenPartitions).contains(Partition.SYSTEM)
    }

    @Test
    fun `flashing a running machine fails at execution time as well`() {
        val rom = zipOf("system.img" to ext4Bytes(4096))
        val plan = RecoveryPlanner.plan(vmIn(VmState.RUNNING), FlashKind.ROM, rom.absolutePath, rom.length())

        assertThrows(FlashException::class.java) {
            RecoveryExecutor.execute(plan, folder.newFolder("flash-target"))
        }
    }

    @Test
    fun `the recovery refuses a file it cannot map to a partition`() {
        val file = folder.newFile("notes.txt").apply { writeText("hello") }

        val plan = RecoveryPlanner.plan(vmIn(VmState.INSTALLED), FlashKind.ROM, file.absolutePath, file.length())

        assertThat(plan.isValid).isFalse()
    }

    @Test
    fun `flashing writes the images and reports them as recovery-sourced`() {
        val systemData = ext4Bytes(4096)
        val rom = zipOf("system.img" to systemData)
        val plan = RecoveryPlanner.plan(vmIn(VmState.STOPPED), FlashKind.ROM, rom.absolutePath, rom.length())
        val target = folder.newFolder("flash-ok")

        val images = RecoveryExecutor.execute(plan, target)

        assertThat(File(target, "system.img").readBytes()).isEqualTo(systemData)
        assertThat(images[Partition.SYSTEM]!!.source)
            .isEqualTo(net.netvm.app.core.partition.ImageSource.RECOVERY_FLASH)
    }

    @Test
    fun `no partial file survives a failed flash`() {
        // The archive claims a system image but the entry is a payload the writer cannot handle.
        val rom = zipOf("system.img" to ByteArray(16) { 0x7F })
        val plan = RecoveryPlanner.plan(vmIn(VmState.INSTALLED), FlashKind.ROM, rom.absolutePath, rom.length())
        val target = folder.newFolder("flash-fail")

        // 16 bytes of 0x7F is not sparse and not ext4, but it is still bytes to copy — so build a
        // plan that cannot succeed instead: a target with no matching entry.
        val badPlan = plan.copy(targets = plan.targets.map { it.copy(partition = Partition.OEM) })

        assertThrows(FlashException::class.java) {
            RecoveryExecutor.execute(badPlan, target)
        }
        assertThat(File(target, "oem.img.part").exists()).isFalse()
        assertThat(File(target, "oem.img").exists()).isFalse()
    }
}

package net.netvm.app.core.engine

import com.google.common.truth.Truth.assertThat
import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.config.SelinuxMode
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.partition.ImageSource
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage
import net.netvm.app.core.vm.VmId
import net.netvm.app.core.vm.VmState
import net.netvm.app.core.vm.VirtualMachine
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EngineBackendTest {

    @get:Rule
    val folder = TemporaryFolder()

    /**
     * A real file on disk: [EngineBackend] validates that image paths exist, so a made-up path
     * would trip the "image file missing" check and mask the assertion under test.
     */
    private fun image(partition: Partition, path: String? = null): PartitionImage {
        val file = path?.let { File(it) } ?: folder.newFile("${partition.label}.img").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        return PartitionImage(
            partition = partition,
            path = file.absolutePath,
            source = ImageSource.SYSTEM_IMAGE,
            sizeBytes = file.length(),
        )
    }

    private fun vm(
        config: VmConfig,
        vararg partitions: Partition,
        // CREATED is the only state legal with no images, which is exactly what the
        // "missing system image" case needs; validate() does not look at state anyway.
        state: VmState = VmState.CREATED,
    ): VirtualMachine {
        val images = partitions.associateWith { image(it) }
        return VirtualMachine(
            id = VmId("vm-under-test"),
            name = "VM under test",
            config = config,
            state = state,
            images = images,
        )
    }

    // ---------------------------------------------------------------- backend selection

    @Test
    fun `the factory returns the backend matching the config`() {
        assertThat(EngineBackends.forMode(EngineMode.AEMU)).isInstanceOf(AemuBackend::class.java)
        assertThat(EngineBackends.forMode(EngineMode.SHARED_KERNEL))
            .isInstanceOf(SharedKernelBackend::class.java)
    }

    // ---------------------------------------------------------------- validation

    @Test
    fun `aemu rejects a machine with no system image`() {
        val problems = AemuBackend().validate(vm(VmConfig()))

        assertThat(problems).hasSize(1)
        assertThat(problems.first()).contains("system image")
    }

    @Test
    fun `aemu accepts a machine with a system image and a budget`() {
        val problems = AemuBackend().validate(vm(VmConfig(), Partition.SYSTEM))

        assertThat(problems).isEmpty()
    }

    @Test
    fun `shared kernel rejects a machine configured for aemu`() {
        val problems = SharedKernelBackend()
            .validate(vm(VmConfig(engine = EngineMode.AEMU), Partition.SYSTEM))

        assertThat(problems.first()).contains(EngineMode.SHARED_KERNEL.name)
    }

    @Test
    fun `aemu rejects a machine configured for shared kernel`() {
        val problems = AemuBackend()
            .validate(vm(VmConfig(engine = EngineMode.SHARED_KERNEL, resources = null), Partition.SYSTEM))

        assertThat(problems.first()).contains(EngineMode.AEMU.name)
    }

    @Test
    fun `a machine whose image file has vanished is reported`() {
        val problems = AemuBackend().validate(
            vm(VmConfig(), Partition.SYSTEM).copy(
                images = mapOf(
                    Partition.SYSTEM to image(Partition.SYSTEM, path = "/definitely/not/here.img"),
                ),
            ),
        )

        assertThat(problems).hasSize(1)
        assertThat(problems.first()).contains("missing")
    }

    // ---------------------------------------------------------------- launch specs

    @Test
    fun `an aemu spec carries the full virtual hardware model`() {
        val config = VmConfig(
            engine = EngineMode.AEMU,
            selinux = SelinuxMode.PERMISSIVE,
        )
        val spec = AemuBackend().buildLaunchSpec(vm(config, Partition.SYSTEM), PerformanceProfile.PERFORMANCE)

        assertThat(spec.mode).isEqualTo(EngineMode.AEMU)
        assertThat(spec.kernelMode).isEqualTo(KernelMode.FULL)
        assertThat(spec.resources).isNotNull()
        assertThat(spec.abi).isEqualTo("arm64-v8a")
        assertThat(spec.images).containsKey(Partition.SYSTEM)
    }

    @Test
    fun `a shared kernel spec has no budget and no kernel command line`() {
        val config = VmConfig(engine = EngineMode.SHARED_KERNEL, resources = null)
        val spec = SharedKernelBackend()
            .buildLaunchSpec(vm(config, Partition.SYSTEM), PerformanceProfile.BALANCED)

        assertThat(spec.mode).isEqualTo(EngineMode.SHARED_KERNEL)
        assertThat(spec.kernelMode).isEqualTo(KernelMode.SHARED)
        assertThat(spec.resources).isNull()
        assertThat(spec.kernelCommandLine).isEmpty()
        // No device model, so an omitted partition cannot be synthesised.
        assertThat(spec.emulatedPartitions).isEmpty()
    }

    @Test
    fun `optional partitions omitted by the rom are emulated in aemu mode`() {
        val config = VmConfig(engine = EngineMode.AEMU)
        val spec = AemuBackend()
            .buildLaunchSpec(vm(config, Partition.SYSTEM, Partition.VENDOR), PerformanceProfile.BALANCED)

        assertThat(spec.emulatedPartitions)
            .containsExactly(Partition.BOOT, Partition.VBMETA, Partition.SYSTEM_EXT, Partition.OEM, Partition.PRODUCT)
        assertThat(Partition.SYSTEM).isNotIn(spec.emulatedPartitions)
        assertThat(Partition.VENDOR).isNotIn(spec.emulatedPartitions)
    }

    @Test
    fun `the kernel command line records selinux density and hardware`() {
        val config = VmConfig(
            engine = EngineMode.AEMU,
            selinux = SelinuxMode.DISABLED,
            identity = net.netvm.app.core.config.SystemIdentity(hardware = "netvm_hw"),
        )
        val spec = AemuBackend().buildLaunchSpec(vm(config, Partition.SYSTEM), PerformanceProfile.BALANCED)

        assertThat(spec.kernelCommandLine).contains("androidboot.selinux=disabled")
        assertThat(spec.kernelCommandLine).contains("selinux=0")
        assertThat(spec.kernelCommandLine).contains("androidboot.hardware=netvm_hw")
        assertThat(spec.kernelCommandLine).contains("androidboot.density=${config.display.dpi}")
    }

    @Test
    fun `enforcing selinux does not disable it on the command line`() {
        val spec = AemuBackend().buildLaunchSpec(
            vm(VmConfig(selinux = SelinuxMode.ENFORCING), Partition.SYSTEM),
            PerformanceProfile.BALANCED,
        )

        assertThat(spec.kernelCommandLine).doesNotContain("selinux=0")
        assertThat(spec.kernelCommandLine).contains("androidboot.selinux=enforcing")
    }

    // ---------------------------------------------------------------- spec invariants

    @Test
    fun `a spec cannot claim an imaged partition is also emulated`() {
        assertThrows(IllegalArgumentException::class.java) {
            LaunchSpec(
                vmId = "x",
                mode = EngineMode.AEMU,
                kernelMode = KernelMode.FULL,
                profile = PerformanceProfile.BALANCED,
                display = net.netvm.app.core.config.DisplaySpec(),
                resources = net.netvm.app.core.config.ResourceAllocation(),
                selinux = SelinuxMode.ENFORCING,
                adb = net.netvm.app.core.config.AdbConfig(),
                images = mapOf(Partition.SYSTEM to "/s.img"),
                emulatedPartitions = setOf(Partition.SYSTEM),
                deviceMappings = emptyList(),
                systemProperties = emptyMap(),
                kernelCommandLine = emptyList(),
            )
        }
    }

    @Test
    fun `a spec without a system image is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            LaunchSpec(
                vmId = "x",
                mode = EngineMode.AEMU,
                kernelMode = KernelMode.FULL,
                profile = PerformanceProfile.BALANCED,
                display = net.netvm.app.core.config.DisplaySpec(),
                resources = net.netvm.app.core.config.ResourceAllocation(),
                selinux = SelinuxMode.ENFORCING,
                adb = net.netvm.app.core.config.AdbConfig(),
                images = mapOf(Partition.VENDOR to "/v.img"),
                emulatedPartitions = emptySet(),
                deviceMappings = emptyList(),
                systemProperties = emptyMap(),
                kernelCommandLine = emptyList(),
            )
        }
    }

    @Test
    fun `density comes straight from the display spec`() {
        val config = VmConfig(display = net.netvm.app.core.config.DisplaySpec(dpi = 320))
        val spec = AemuBackend().buildLaunchSpec(vm(config, Partition.SYSTEM), PerformanceProfile.BALANCED)

        assertThat(spec.density).isEqualTo(320)
    }

    @Test
    fun `the engine runtime reports a missing binary instead of pretending`() {
        // locate() needs a Context; the reason string is what the UI shows when it returns null.
        assertThat(EngineRuntime.missingReason()).contains(EngineRuntime.ENGINE_DIR)
        assertThat(EngineRuntime.EXECUTABLE_NAMES).isNotEmpty()
    }

    @Test
    fun `a launch spec round-trips through json for the native side`() {
        val spec = AemuBackend().buildLaunchSpec(
            vm(VmConfig(systemProperties = mapOf("ro.product.model" to "Test")), Partition.SYSTEM),
            PerformanceProfile.PERFORMANCE,
        )

        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val encoded = json.encodeToString(LaunchSpec.serializer(), spec)
        val decoded = json.decodeFromString(LaunchSpec.serializer(), encoded)

        assertThat(decoded).isEqualTo(spec)
        assertThat(decoded.kernelCommandLine).isEqualTo(spec.kernelCommandLine)
    }
}

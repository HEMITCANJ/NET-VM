package net.netvm.app.core.engine

import kotlinx.serialization.Serializable
import net.netvm.app.core.config.AdbConfig
import net.netvm.app.core.config.DeviceMapping
import net.netvm.app.core.config.DisplaySpec
import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.config.ResourceAllocation
import net.netvm.app.core.config.SelinuxMode
import net.netvm.app.core.partition.Partition

/**
 * Whether the guest runs on its own kernel or borrows the host's.
 *
 * This is the distinction the spec draws between the two startup methods, and it is a property of
 * the *launch*, not of the image — the same imported ROM can be booted either way.
 */
@Serializable
enum class KernelMode {
    /** AEMU boots the guest's own kernel under full hardware virtualisation. */
    FULL,

    /**
     * The guest shares the host kernel: cheaper, faster, but the guest inherits the host's kernel
     * version and capabilities and cannot change its own command line or SELinux state.
     */
    SHARED,
}

/** Which knobs the engine is allowed to move when tuning for speed. */
@Serializable
enum class PerformanceProfile {
    /** Favour frame time over battery — the default for interactive use. */
    PERFORMANCE,
    /** Balanced: full feature set, no aggressive tuning. */
    BALANCED,
    /** Throttle the guest and defer background work to save power. */
    POWER_SAVER,
}

/**
 * Everything the engine needs to boot one VM, with nothing left to decide at launch time.
 *
 * Built by an [EngineBackend] and then handed to whatever actually executes it, so the argument
 * construction is testable without an emulator present.
 */
@Serializable
data class LaunchSpec(
    val vmId: String,
    val mode: EngineMode,
    val kernelMode: KernelMode,
    val profile: PerformanceProfile,
    val display: DisplaySpec,
    /** Null in shared-kernel mode: there is no virtual hardware to budget for. */
    val resources: ResourceAllocation?,
    val selinux: SelinuxMode,
    val adb: AdbConfig,
    /** Partition → absolute image path. Always contains [Partition.SYSTEM]. */
    val images: Map<Partition, String>,
    /** Optional partitions with no image that the engine must synthesise. */
    val emulatedPartitions: Set<Partition>,
    val deviceMappings: List<DeviceMapping>,
    val systemProperties: Map<String, String>,
    /** Guest kernel command line. Empty in shared-kernel mode. */
    val kernelCommandLine: List<String>,
) {
    init {
        require(images.containsKey(Partition.SYSTEM)) {
            "a launch spec needs a ${Partition.SYSTEM.label} image"
        }
        require(
            if (mode == EngineMode.AEMU) resources != null else resources == null,
        ) {
            "resource allocation must be present exactly when the engine is ${EngineMode.AEMU}"
        }
        require(
            if (kernelMode == KernelMode.FULL) mode == EngineMode.AEMU else mode == EngineMode.SHARED_KERNEL,
        ) {
            "kernel mode $kernelMode does not match engine mode $mode"
        }
        emulatedPartitions.forEach {
            require(it !in images) { "${it.label} cannot be both imaged and emulated" }
        }
        require(emulatedPartitions.all { it.emulableByAemu }) {
            "partition(s) ${emulatedPartitions.filterNot { it.emulableByAemu }} cannot be emulated"
        }
    }

    /** The guest's `ro.sf.lcd_density`, taken straight from the display spec. */
    val density: Int get() = display.dpi

    /** Guest ABI the engine must provide — NETVM is arm64-only. */
    val abi: String get() = "arm64-v8a"
}

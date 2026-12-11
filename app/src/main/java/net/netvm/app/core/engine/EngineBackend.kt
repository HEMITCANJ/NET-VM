package net.netvm.app.core.engine

import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.vm.VirtualMachine

/**
 * One of the two ways NETVM runs a guest.
 *
 * The backend owns everything that differs between them: whether a hardware budget applies, which
 * kernel runs, and what the guest is told about itself. Everything else — import, recovery,
 * configuration — is engine-agnostic and lives above this interface.
 */
interface EngineBackend {

    val mode: EngineMode

    /**
     * Reasons the VM cannot be booted as configured. Empty means "go".
     *
     * Returned as data rather than thrown so the UI can list every problem at once instead of
     * making the user fix them one crash at a time.
     */
    fun validate(vm: VirtualMachine): List<String>

    /** Turns a stored VM into an immutable launch description. */
    fun buildLaunchSpec(
        vm: VirtualMachine,
        profile: PerformanceProfile = PerformanceProfile.BALANCED,
    ): LaunchSpec
}

/** Shared plumbing both backends need: image paths and emulated-partition resolution. */
abstract class BaseEngineBackend : EngineBackend {

    protected fun imagePaths(vm: VirtualMachine): Map<Partition, String> =
        vm.images.mapValues { (_, image) -> image.path }

    protected fun baseProblems(vm: VirtualMachine): List<String> {
        val problems = mutableListOf<String>()
        if (Partition.SYSTEM !in vm.images) {
            problems += "No system image installed — import one before starting."
        }
        vm.images.values
            .filter { !java.io.File(it.path).exists() }
            .forEach { problems += "Image file missing: ${it.path}" }
        return problems
    }

    protected fun emulatedPartitionsFor(vm: VirtualMachine): Set<Partition> =
        if (mode == EngineMode.AEMU) vm.emulatedPartitions(EngineMode.AEMU) else emptySet()
}

/**
 * Full hardware virtualisation: the guest boots its own kernel behind AEMU's device model.
 *
 * This is the mode the resource allocation, custom resolution and SELinux controls apply to, and
 * the only mode in which an omitted optional partition can be emulated rather than installed.
 */
class AemuBackend : BaseEngineBackend() {

    override val mode: EngineMode = EngineMode.AEMU

    override fun validate(vm: VirtualMachine): List<String> {
        val problems = baseProblems(vm).toMutableList()
        val config = vm.config

        if (config.engine != EngineMode.AEMU) {
            problems += "VM is configured for ${config.engine}, not ${EngineMode.AEMU}."
            return problems
        }
        if (config.resources == null) {
            problems += "AEMU needs a resource allocation (CPUs / RAM / disk)."
        }

        // A machine whose images are all present but whose optional partitions are missing is
        // perfectly bootable — that is exactly what the emulation path is for — so this is not a
        // problem, just something the caller may want to know about.
        return problems
    }

    override fun buildLaunchSpec(
        vm: VirtualMachine,
        profile: PerformanceProfile,
    ): LaunchSpec {
        val config = vm.config
        val resources = config.resources ?: error("AEMU launch without a resource allocation")
        return LaunchSpec(
            vmId = vm.id.value,
            mode = EngineMode.AEMU,
            kernelMode = KernelMode.FULL,
            profile = profile,
            display = config.display,
            resources = resources,
            selinux = config.selinux,
            adb = config.adb,
            images = imagePaths(vm),
            emulatedPartitions = emulatedPartitionsFor(vm),
            deviceMappings = config.deviceMappings,
            systemProperties = config.systemProperties,
            kernelCommandLine = kernelCommandLine(config, resources.cpus),
        )
    }

    /**
     * Guest command line.
     *
     * `androidboot.selinux` and `androidboot.density` are the two the guest actually reads at boot,
     * so they are set explicitly rather than left to whatever the ROM's own boot image carries —
     * that is what makes the SELinux and DPI controls stick across a ROM swap.
     */
    private fun kernelCommandLine(config: VmConfig, cpus: Int): List<String> = buildList {
        add("root=/dev/sda")
        add("androidboot.hardware=${config.identity.hardware}")
        add("androidboot.selinux=${config.selinux.name.lowercase()}")
        add("androidboot.density=${config.display.dpi}")
        add("androidboot.${config.identity.device}=1")
        add("console=ttyS0")
        // Pinning the guest to its allocated cores avoids the scheduler handing it to a little
        // core mid-frame, which is one of the cheapest wins available in this mode.
        if (cpus > 0) add("maxcpus=$cpus")
        when (config.selinux) {
            net.netvm.app.core.config.SelinuxMode.DISABLED -> add("selinux=0")
            net.netvm.app.core.config.SelinuxMode.PERMISSIVE -> add("androidboot.selinux=permissive")
            net.netvm.app.core.config.SelinuxMode.ENFORCING -> Unit
        }
    }
}

/**
 * Shared-kernel mode: the guest runs directly on the host kernel.
 *
 * Much cheaper than full virtualisation, but the guest cannot pick its own kernel, so every
 * control that would change kernel behaviour is unavailable and is reported as ignored rather than
 * silently pretending to work.
 */
class SharedKernelBackend : BaseEngineBackend() {

    override val mode: EngineMode = EngineMode.SHARED_KERNEL

    override fun validate(vm: VirtualMachine): List<String> {
        val problems = baseProblems(vm).toMutableList()
        val config = vm.config

        if (config.engine != EngineMode.SHARED_KERNEL) {
            problems += "VM is configured for ${config.engine}, not ${EngineMode.SHARED_KERNEL}."
            return problems
        }
        if (config.resources != null) {
            problems += "Shared-kernel mode has no virtual hardware; clear the resource allocation."
        }
        return problems
    }

    override fun buildLaunchSpec(
        vm: VirtualMachine,
        profile: PerformanceProfile,
    ): LaunchSpec {
        val config = vm.config
        return LaunchSpec(
            vmId = vm.id.value,
            mode = EngineMode.SHARED_KERNEL,
            kernelMode = KernelMode.SHARED,
            profile = profile,
            display = config.display,
            resources = null,
            selinux = config.selinux,
            adb = config.adb,
            images = imagePaths(vm),
            // No device model to fall back on: an omitted partition simply has to be installed.
            emulatedPartitions = emptySet(),
            deviceMappings = config.deviceMappings,
            systemProperties = config.systemProperties,
            kernelCommandLine = emptyList(),
        )
    }
}

/** Selects the backend matching [mode]. */
object EngineBackends {
    fun forMode(mode: EngineMode): EngineBackend = when (mode) {
        EngineMode.AEMU -> AemuBackend()
        EngineMode.SHARED_KERNEL -> SharedKernelBackend()
    }

    fun forVm(vm: VirtualMachine): EngineBackend = forMode(vm.config.engine)
}

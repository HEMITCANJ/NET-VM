package net.netvm.app.core.config

import kotlinx.serialization.Serializable

/**
 * How a virtual machine is executed.
 *
 * [SHARED_KERNEL] runs the guest on the host's own kernel — cheap, fast, but the guest sees the
 * host kernel's capabilities. [AEMU] boots the guest behind a full virtual hardware model, which is
 * what makes the resource allocation below meaningful.
 */
@Serializable
enum class EngineMode {
    SHARED_KERNEL,
    AEMU,
}

/** Guest SELinux policy state, written into the guest's kernel command line / `selinux=`, `androidboot.selinux`. */
@Serializable
enum class SelinuxMode {
    ENFORCING,
    PERMISSIVE,
    DISABLED,
}

/**
 * Guest display geometry.
 *
 * Everything the guest renders is scaled into this surface, so it doubles as the AEMU `-gpu` surface
 * size and as the `ro.sf.lcd_density` source.
 */
@Serializable
data class DisplaySpec(
    val width: Int = DEFAULT_WIDTH,
    val height: Int = DEFAULT_HEIGHT,
    val dpi: Int = DEFAULT_DPI,
) {
    init {
        require(width in MIN_DIMENSION..MAX_DIMENSION) {
            "display width $width outside $MIN_DIMENSION..$MAX_DIMENSION"
        }
        require(height in MIN_DIMENSION..MAX_DIMENSION) {
            "display height $height outside $MIN_DIMENSION..$MAX_DIMENSION"
        }
        require(dpi in MIN_DPI..MAX_DPI) { "dpi $dpi outside $MIN_DPI..$MAX_DPI" }
    }

    /** Short side, used to pick a sane boot animation / density bucket. */
    val shortSide: Int get() = minOf(width, height)

    companion object {
        const val MIN_DIMENSION = 320
        const val MAX_DIMENSION = 7680
        const val MIN_DPI = 96
        const val MAX_DPI = 640
        const val DEFAULT_WIDTH = 1080
        const val DEFAULT_HEIGHT = 2400
        const val DEFAULT_DPI = 440
    }
}

/**
 * Virtual hardware budget. Only honoured by [EngineMode.AEMU]; shared-kernel guests inherit the
 * host's real resources, so a non-null allocation is meaningless there and is validated away.
 */
@Serializable
data class ResourceAllocation(
    val cpus: Int = DEFAULT_CPUS,
    val ramMb: Int = DEFAULT_RAM_MB,
    val diskMb: Int = DEFAULT_DISK_MB,
) {
    init {
        require(cpus in MIN_CPUS..MAX_CPUS) { "cpus $cpus outside $MIN_CPUS..$MAX_CPUS" }
        require(ramMb in MIN_RAM_MB..MAX_RAM_MB) { "ram $ramMb MB outside $MIN_RAM_MB..$MAX_RAM_MB" }
        require(diskMb in MIN_DISK_MB..MAX_DISK_MB) { "disk $diskMb MB outside $MIN_DISK_MB..$MAX_DISK_MB" }
    }

    companion object {
        const val MIN_CPUS = 1
        const val MAX_CPUS = 16
        const val MIN_RAM_MB = 512
        const val MAX_RAM_MB = 12288
        const val MIN_DISK_MB = 2048
        const val MAX_DISK_MB = 262144
        const val DEFAULT_CPUS = 4
        const val DEFAULT_RAM_MB = 3072
        const val DEFAULT_DISK_MB = 16384
    }
}

/** A file exposed from the guest to the host (or the reverse) — see `core.transfer`. */
@Serializable
data class DeviceMapping(
    val guestPath: String,
    val hostPath: String,
    val readOnly: Boolean = false,
) {
    init {
        require(guestPath.startsWith("/")) { "guestPath must be absolute: $guestPath" }
        require(hostPath.isNotBlank()) { "hostPath must not be blank" }
    }
}

/** adb availability for the guest, including the TCP (`adb connect`) transport. */
@Serializable
data class AdbConfig(
    val enabled: Boolean = true,
    val networkAdb: Boolean = false,
    val port: Int = DEFAULT_PORT,
) {
    init {
        require(port in MIN_PORT..MAX_PORT) { "adb port $port outside $MIN_PORT..$MAX_PORT" }
    }

    companion object {
        const val DEFAULT_PORT = 5555
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
    }
}

/**
 * Guest system identity, applied at file level: these values are patched into the guest's
 * `build.prop` (and `default.prop`) before first boot, so the guest genuinely believes it is the
 * device described here.
 */
@Serializable
data class SystemIdentity(
    val brand: String = "NETVM",
    val manufacturer: String = "NETVM",
    val model: String = "NETVM Virtual Device",
    val device: String = "netvm",
    val board: String = "netvm_board",
    val hardware: String = "netvm",
    val fingerprint: String = DEFAULT_FINGERPRINT,
) {
    init {
        listOf(
            "brand" to brand,
            "manufacturer" to manufacturer,
            "model" to model,
            "device" to device,
            "board" to board,
            "hardware" to hardware,
            "fingerprint" to fingerprint,
        ).forEach { (name, value) ->
            require(value.isNotBlank()) { "$name must not be blank" }
            require(!value.contains('\n')) { "$name must be a single line" }
        }
    }

    companion object {
        const val DEFAULT_FINGERPRINT =
            "NETVM/netvm/netvm:14/AP2A.240605.024/eng.netvm:userdebug/release-keys"
    }
}

/**
 * Version strings aimed at developers: what the guest reports in *Settings › About phone* and what
 * apps read through `ro.build.*`. Kept separate from [SystemIdentity] because these change far more
 * often and are the usual thing to tweak when working around app device checks.
 */
@Serializable
data class VersionInfo(
    val androidRelease: String = "14",
    val sdkInt: Int = 34,
    val buildId: String = "AP2A.240605.024",
    val buildDisplay: String = "netvm-userdebug 14 AP2A.240605.024",
    val buildDescription: String = "netvm-userdebug 14 release-keys",
    val buildType: String = "userdebug",
    val incremental: String = "eng.netvm.20261211",
) {
    init {
        require(sdkInt in MIN_SDK..MAX_SDK) { "sdkInt $sdkInt outside $MIN_SDK..$MAX_SDK" }
        require(androidRelease.isNotBlank()) { "androidRelease must not be blank" }
        require(buildId.isNotBlank()) { "buildId must not be blank" }
        require(buildType in SUPPORTED_BUILD_TYPES) {
            "buildType must be one of $SUPPORTED_BUILD_TYPES, was $buildType"
        }
    }

    companion object {
        const val MIN_SDK = 26
        const val MAX_SDK = 36
        val SUPPORTED_BUILD_TYPES = setOf("user", "userdebug", "eng")
    }
}

/**
 * Complete, serialisable description of one virtual machine. This is the only object that needs to
 * round-trip through disk; everything else is derived from it.
 */
@Serializable
data class VmConfig(
    val engine: EngineMode = EngineMode.AEMU,
    val display: DisplaySpec = DisplaySpec(),
    /** Null in shared-kernel mode — the host kernel owns the resources then. */
    val resources: ResourceAllocation? = ResourceAllocation(),
    val selinux: SelinuxMode = SelinuxMode.ENFORCING,
    val adb: AdbConfig = AdbConfig(),
    val identity: SystemIdentity = SystemIdentity(),
    val version: VersionInfo = VersionInfo(),
    val deviceMappings: List<DeviceMapping> = emptyList(),
    /** Extra `key=value` pairs merged into the guest `build.prop`. */
    val systemProperties: Map<String, String> = emptyMap(),
) {
    init {
        // Shared-kernel guests borrow the host kernel, so a virtual hardware budget cannot apply.
        if (engine == EngineMode.SHARED_KERNEL) {
            require(resources == null) {
                "${EngineMode.SHARED_KERNEL} cannot carry a ${ResourceAllocation::class.simpleName}"
            }
        }
        require(deviceMappings.size <= MAX_DEVICE_MAPPINGS) {
            "at most $MAX_DEVICE_MAPPINGS device mappings, was ${deviceMappings.size}"
        }
        require(deviceMappings.map { it.guestPath }.toSet().size == deviceMappings.size) {
            "duplicate guest path in deviceMappings"
        }
        systemProperties.forEach { (key, value) ->
            require(KEY_PATTERN.matches(key)) { "invalid system property key: $key" }
            require(!value.contains('\n')) { "system property value must be a single line: $key" }
        }
    }

    /** AEMU is the only mode with a real hardware model behind it. */
    val hasVirtualHardware: Boolean get() = engine == EngineMode.AEMU && resources != null

    companion object {
        const val MAX_DEVICE_MAPPINGS = 64

        /**
         * Android property keys are dot-separated segments of `[A-Za-z0-9_-]`. Requiring at least
         * one dot rejects bare words like `nodot`, and forbidding empty segments rejects `a..b`.
         */
        private val KEY_PATTERN = Regex("""^[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+$""")
    }
}

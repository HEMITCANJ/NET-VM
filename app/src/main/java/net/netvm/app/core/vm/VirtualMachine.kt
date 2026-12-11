package net.netvm.app.core.vm

import kotlinx.serialization.Serializable
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage

/** Opaque, stable identifier for a virtual machine. */
@Serializable
@JvmInline
value class VmId(val value: String) {
    init {
        require(value.isNotBlank()) { "vm id must not be blank" }
        require(ID_PATTERN.matches(value)) { "vm id must match $ID_PATTERN, was '$value'" }
    }

    companion object {
        private val ID_PATTERN = Regex("""^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$""")

        /** Filesystem-safe, collision-free-enough id derived from a display name. */
        fun fromName(name: String): VmId {
            val slug = name.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "-")
                .trim('-')
                .take(48)
            return VmId(if (slug.isEmpty()) "vm" else slug)
        }
    }
}

/**
 * Lifecycle of a VM.
 *
 * ```
 * CREATED ─► INSTALLING ─► INSTALLED ─► STARTING ─► RUNNING ─► STOPPING ─► STOPPED
 *                │             ▲                                      │
 *                └── ERROR ◄───┴──────────────────────────────────────┘
 * ```
 * A VM that has never been started stays in [INSTALLED], which is exactly the state the built-in
 * recovery targets when it flashes root/OTA/ROM into an "installed but unstarted" machine.
 */
@Serializable
enum class VmState {
    CREATED,
    INSTALLING,
    INSTALLED,
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
    ERROR,
    ;

    val isActive: Boolean get() = this == STARTING || this == RUNNING || this == STOPPING

    /** True when the machine exists on disk but has never booted — the recovery's flashing window. */
    val isFlashable: Boolean get() = this == INSTALLED || this == STOPPED

    companion object {
        fun fromOrdinalOrNull(ordinal: Int): VmState? = entries.getOrNull(ordinal)
    }
}

/**
 * A virtual machine as the rest of the app sees it.
 *
 * Images are stored as an explicit [images] map rather than a directory listing so that a missing
 * optional partition is distinguishable from a partition AEMU emulates — see
 * [net.netvm.app.core.engine.AemuBackend].
 */
@Serializable
data class VirtualMachine(
    val id: VmId,
    val name: String,
    val config: VmConfig,
    val state: VmState = VmState.CREATED,
    val images: Map<Partition, PartitionImage> = emptyMap(),
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val lastError: String? = null,
) {
    init {
        require(name.isNotBlank()) { "vm name must not be blank" }
        require(name.length <= MAX_NAME_LENGTH) {
            "vm name must be at most $MAX_NAME_LENGTH chars, was ${name.length}"
        }
        // A machine without a system image can never boot, whatever state it claims.
        require(images.containsKey(Partition.SYSTEM) || state == VmState.CREATED || state == VmState.INSTALLING) {
            "vm '$id' has no ${Partition.SYSTEM.label} image but is in state $state"
        }
        require(state != VmState.ERROR || !lastError.isNullOrBlank()) {
            "vm '$id' is in ERROR state without a lastError"
        }
    }

    /** Partitions the ROM shipped. */
    val providedPartitions: Set<Partition> get() = images.keys

    /**
     * Partitions that will be emulated rather than backed by an image, i.e. the optional ones the
     * ROM omitted. Only meaningful for AEMU.
     */
    fun emulatedPartitions(mode: net.netvm.app.core.config.EngineMode): Set<Partition> =
        if (mode != net.netvm.app.core.config.EngineMode.AEMU) emptySet()
        else Partition.emulable.filter { it !in images }.toSet()

    fun withState(newState: VmState, error: String? = null): VirtualMachine = copy(
        state = newState,
        lastError = if (newState == VmState.ERROR) error else null,
        updatedAtEpochMs = updatedAtEpochMs,
    )

    companion object {
        const val MAX_NAME_LENGTH = 48
    }
}

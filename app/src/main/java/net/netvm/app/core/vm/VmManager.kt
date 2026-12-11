package net.netvm.app.core.vm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.partition.PartitionImage

/**
 * Registry and state machine for every VM on the device.
 *
 * All mutations go through here so that the repository and the observable list can never disagree
 * about what state a machine is in — the UI reads [vms], the service reads [get], and both see the
 * same transition.
 */
class VmManager(private val repository: VmRepository) {

    private val _vms = MutableStateFlow<List<VirtualMachine>>(emptyList())
    val vms: StateFlow<List<VirtualMachine>> = _vms.asStateFlow()

    suspend fun refresh() {
        _vms.value = repository.list()
    }

    fun get(id: VmId): VirtualMachine? = _vms.value.firstOrNull { it.id == id }

    suspend fun create(name: String, config: VmConfig): VirtualMachine {
        val now = System.currentTimeMillis()
        val vm = VirtualMachine(
            id = uniqueId(VmId.fromName(name)),
            name = name.trim(),
            config = config,
            state = VmState.CREATED,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )
        repository.save(vm)
        insert(vm)
        return vm
    }

    /** Moves [id] to [to], validating the transition and persisting the result. */
    suspend fun transition(id: VmId, to: VmState, error: String? = null): VirtualMachine {
        val current = requireExisting(id)
        VmTransitions.requireTransition(current, to)
        val updated = current.copy(
            state = to,
            lastError = if (to == VmState.ERROR) (error ?: "unknown error") else null,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        repository.save(updated)
        replace(updated)
        return updated
    }

    /** Records the images an import wrote, which is what flips a machine into [VmState.INSTALLED]. */
    suspend fun recordImages(id: VmId, images: Map<Partition, PartitionImage>) {
        val current = requireExisting(id)
        val updated = current.copy(
            images = images,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        repository.save(updated)
        replace(updated)
    }

    suspend fun updateConfig(id: VmId, config: VmConfig): VirtualMachine {
        val current = requireExisting(id)
        val updated = current.copy(config = config, updatedAtEpochMs = System.currentTimeMillis())
        repository.save(updated)
        replace(updated)
        return updated
    }

    suspend fun rename(id: VmId, name: String): VirtualMachine {
        require(name.isNotBlank()) { "vm name must not be blank" }
        require(name.length <= VirtualMachine.MAX_NAME_LENGTH) {
            "vm name must be at most ${VirtualMachine.MAX_NAME_LENGTH} chars"
        }
        val current = requireExisting(id)
        val updated = current.copy(name = name.trim(), updatedAtEpochMs = System.currentTimeMillis())
        repository.save(updated)
        replace(updated)
        return updated
    }

    suspend fun delete(id: VmId) {
        repository.delete(id)
        _vms.update { list -> list.filterNot { it.id == id } }
    }

    /** Any machine currently occupying the host, used to decide whether the service must run. */
    fun activeMachines(): List<VirtualMachine> = _vms.value.filter { it.state.isActive }

    private fun requireExisting(id: VmId): VirtualMachine =
        _vms.value.firstOrNull { it.id == id }
            ?: throw NoSuchElementException("no VM with id '${id.value}'")

    private fun insert(vm: VirtualMachine) {
        _vms.update { list -> (list.filterNot { it.id == vm.id } + vm) }
    }

    private fun replace(vm: VirtualMachine) {
        _vms.update { list -> list.map { if (it.id == vm.id) vm else it } }
    }

    /**
     * Appends `-2`, `-3`, … until the derived id is free, so two VMs called "Test" do not end up
     * fighting over one directory.
     */
    private fun uniqueId(base: VmId): VmId {
        if (_vms.value.none { it.id == base }) return base
        var suffix = 2
        while (true) {
            val candidate = VmId("${base.value}-$suffix")
            if (_vms.value.none { it.id == candidate }) return candidate
            suffix++
        }
    }
}

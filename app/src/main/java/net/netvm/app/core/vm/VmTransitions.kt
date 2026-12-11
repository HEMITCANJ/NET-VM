package net.netvm.app.core.vm

/** Thrown when something tries to move a VM into a state its lifecycle does not allow. */
class IllegalVmStateException(
    val from: VmState,
    val to: VmState,
    val vmId: VmId,
) : IllegalStateException("VM '$vmId' cannot go from $from to $to")

/**
 * The legal VM lifecycle.
 *
 * Encoding it as data rather than as ad-hoc `if` calls at each call site means the foreground
 * service, the import pipeline and the recovery all agree on what a VM is allowed to do — and the
 * whole table can be checked by a test instead of by a crash in the field.
 */
object VmTransitions {

    private val allowed: Map<VmState, Set<VmState>> = mapOf(
        VmState.CREATED to setOf(VmState.INSTALLING, VmState.ERROR),
        VmState.INSTALLING to setOf(VmState.INSTALLED, VmState.ERROR),
        // A finished machine is the recovery's flashing window (installed but unstarted).
        VmState.INSTALLED to setOf(VmState.STARTING, VmState.ERROR),
        VmState.STARTING to setOf(VmState.RUNNING, VmState.STOPPING, VmState.ERROR),
        VmState.RUNNING to setOf(VmState.STOPPING, VmState.ERROR),
        VmState.STOPPING to setOf(VmState.STOPPED, VmState.ERROR),
        VmState.STOPPED to setOf(VmState.STARTING, VmState.ERROR),
        // From an error the only ways out are a re-flash, a re-import, or acknowledging the stop.
        VmState.ERROR to setOf(VmState.INSTALLED, VmState.STOPPED, VmState.INSTALLING),
    )

    fun canTransition(from: VmState, to: VmState): Boolean =
        from == to || to in allowed.getValue(from)

    fun requireTransition(vm: VirtualMachine, to: VmState) {
        if (!canTransition(vm.state, to)) throw IllegalVmStateException(vm.state, to, vm.id)
    }

    /** States from which the built-in recovery may flash into the machine. */
    fun isFlashable(state: VmState): Boolean = state.isFlashable

    /** States in which the machine occupies the host (and therefore the foreground service). */
    fun isBusy(state: VmState): Boolean = state.isActive
}

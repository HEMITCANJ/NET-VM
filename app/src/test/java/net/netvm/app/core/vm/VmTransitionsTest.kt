package net.netvm.app.core.vm

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class VmTransitionsTest {

    @Test
    fun `the happy path from creation to running and back is legal`() {
        val path = listOf(
            VmState.CREATED to VmState.INSTALLING,
            VmState.INSTALLING to VmState.INSTALLED,
            VmState.INSTALLED to VmState.STARTING,
            VmState.STARTING to VmState.RUNNING,
            VmState.RUNNING to VmState.STOPPING,
            VmState.STOPPING to VmState.STOPPED,
            VmState.STOPPED to VmState.STARTING,
        )

        path.forEach { (from, to) ->
            assertThat(VmTransitions.canTransition(from, to)).isTrue()
        }
    }

    @Test
    fun `a machine cannot start before it is installed`() {
        assertThat(VmTransitions.canTransition(VmState.CREATED, VmState.STARTING)).isFalse()
        assertThat(VmTransitions.canTransition(VmState.INSTALLING, VmState.RUNNING)).isFalse()
    }

    @Test
    fun `a machine cannot be installed without passing through installing`() {
        assertThat(VmTransitions.canTransition(VmState.CREATED, VmState.INSTALLED)).isFalse()
    }

    @Test
    fun `a running machine cannot go straight back to installed`() {
        assertThat(VmTransitions.canTransition(VmState.RUNNING, VmState.INSTALLED)).isFalse()
        assertThat(VmTransitions.canTransition(VmState.RUNNING, VmState.STOPPED)).isFalse()
    }

    @Test
    fun `every state can reach error`() {
        VmState.entries.forEach { from ->
            if (from == VmState.ERROR) return@forEach
            assertThat(VmTransitions.canTransition(from, VmState.ERROR)).isTrue()
        }
    }

    @Test
    fun `error can only be left through install or stop`() {
        listOf(VmState.INSTALLED, VmState.STOPPED, VmState.INSTALLING).forEach { to ->
            assertThat(VmTransitions.canTransition(VmState.ERROR, to)).isTrue()
        }
        assertThat(VmTransitions.canTransition(VmState.ERROR, VmState.RUNNING)).isFalse()
        assertThat(VmTransitions.canTransition(VmState.ERROR, VmState.STARTING)).isFalse()
    }

    @Test
    fun `staying in the same state is always allowed`() {
        VmState.entries.forEach { state ->
            assertThat(VmTransitions.canTransition(state, state)).isTrue()
        }
    }

    @Test
    fun `requireTransition throws with the state pair in the message`() {
        val vm = VirtualMachine(
            id = VmId("test"),
            name = "Test",
            config = net.netvm.app.core.config.VmConfig(),
            state = VmState.CREATED,
            images = emptyMap(),
        )

        val thrown = assertThrows(IllegalVmStateException::class.java) {
            VmTransitions.requireTransition(vm, VmState.RUNNING)
        }

        assertThat(thrown.from).isEqualTo(VmState.CREATED)
        assertThat(thrown.to).isEqualTo(VmState.RUNNING)
        assertThat(thrown).hasMessageThat().contains("test")
    }

    @Test
    fun `only installed and stopped machines are flashable`() {
        assertThat(VmState.INSTALLED.isFlashable).isTrue()
        assertThat(VmState.STOPPED.isFlashable).isTrue()
        assertThat(VmState.RUNNING.isFlashable).isFalse()
        assertThat(VmState.STARTING.isFlashable).isFalse()
        assertThat(VmState.INSTALLING.isFlashable).isFalse()
        assertThat(VmState.CREATED.isFlashable).isFalse()
        assertThat(VmState.ERROR.isFlashable).isFalse()
    }

    @Test
    fun `busy states are exactly starting running and stopping`() {
        assertThat(VmState.entries.filter { VmTransitions.isBusy(it) })
            .containsExactly(VmState.STARTING, VmState.RUNNING, VmState.STOPPING)
    }

    @Test
    fun `a machine cannot be installed without a system image`() {
        // The data class forbids INSTALLED with no images, so this must not even construct.
        assertThrows(IllegalArgumentException::class.java) {
            VirtualMachine(
                id = VmId("fresh"),
                name = "Fresh",
                config = net.netvm.app.core.config.VmConfig(),
                state = VmState.INSTALLED,
            )
        }
    }

    @Test
    fun `error state requires a reason`() {
        assertThrows(IllegalArgumentException::class.java) {
            VirtualMachine(
                id = VmId("broken"),
                name = "Broken",
                config = net.netvm.app.core.config.VmConfig(),
                state = VmState.ERROR,
                lastError = null,
            )
        }
    }
}

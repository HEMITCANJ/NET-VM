package net.netvm.app.ui.detail

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.netvm.app.core.ServiceLocator
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.engine.EngineBackends
import net.netvm.app.core.engine.EngineException
import net.netvm.app.core.engine.EngineRuntime
import net.netvm.app.core.engine.PerformanceProfile
import net.netvm.app.core.vm.VirtualMachine
import net.netvm.app.core.vm.VmState
import java.io.File

/** One editable field of the VM configuration, kept as a unit so the UI can bind generically. */
data class VmDetailState(
    val machine: VirtualMachine? = null,
    /** The configuration being edited; only written back on [VmDetailViewModel.save]. */
    val draft: VmConfig = VmConfig(),
    /** Problems the engine reports about the current draft. */
    val engineProblems: List<String> = emptyList(),
    /** Non-fatal remarks, e.g. controls that do not apply to the selected engine. */
    val engineNotes: List<String> = emptyList(),
    val saved: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val flashResult: String? = null,
) {
    val canStart: Boolean
        get() = machine != null &&
            (machine.state == VmState.INSTALLED || machine.state == VmState.STOPPED) &&
            engineProblems.isEmpty()

    val canStop: Boolean get() = machine?.state == VmState.RUNNING

    /** True when the built-in recovery may write into this machine. */
    val canFlash: Boolean get() = machine?.state?.isFlashable == true
}

/**
 * Editing and lifecycle for a single virtual machine.
 *
 * The draft/config split matters: the engine validates on every keystroke so the UI can explain
 * why a machine will not start, but nothing is persisted until the user explicitly saves — an
 * invalid half-typed resolution must never reach disk.
 */
class VmDetailViewModel(private val vmId: String) : ViewModel() {

    private val manager get() = ServiceLocator.vmManager

    private val _state = MutableStateFlow(VmDetailState())
    val state: StateFlow<VmDetailState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            if (manager.vms.value.isEmpty()) manager.refresh()
            val machine = manager.get(net.netvm.app.core.vm.VmId(vmId))
            if (machine == null) {
                _state.value = _state.value.copy(error = "No virtual machine with id '$vmId'")
                return@launch
            }
            _state.value = _state.value.copy(machine = machine, draft = machine.config, error = null)
            revalidate()
        }
    }

    fun update(transform: (VmConfig) -> VmConfig) {
        val next = try {
            transform(_state.value.draft)
        } catch (e: IllegalArgumentException) {
            // Reject the edit outright: an out-of-range value never enters the draft.
            _state.value = _state.value.copy(error = e.message)
            return
        }
        _state.value = _state.value.copy(draft = next, saved = false, error = null)
        revalidate()
    }

    fun save() {
        val machine = _state.value.machine ?: return
        val draft = _state.value.draft
        if (_state.value.engineProblems.isNotEmpty()) {
            _state.value = _state.value.copy(
                error = _state.value.engineProblems.first(),
            )
            return
        }

        viewModelScope.launch {
            try {
                manager.updateConfig(machine.id, draft)
                _state.value = _state.value.copy(saved = true, error = null)
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "could not save")
            }
        }
    }

    /**
     * Boots the machine.
     *
     * The engine executable ships separately from the APK, so its absence is reported as an
     * actionable state — the VM never claims to be running when nothing was launched.
     */
    fun start(context: Context, profile: PerformanceProfile = PerformanceProfile.PERFORMANCE) {
        val machine = _state.value.machine ?: return
        if (!canStartLegally()) return

        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null)
            try {
                // Validate against the *saved* config — starting with unsaved edits would boot
                // something the user never confirmed.
                val problems = EngineBackends.forVm(machine).validate(machine)
                if (problems.isNotEmpty()) {
                    _state.value = _state.value.copy(busy = false, error = problems.first())
                    return@launch
                }

                val executable = EngineRuntime.locate(context)
                    ?: throw EngineException(EngineRuntime.missingReason())

                // The spec handed to the native side is built from the saved config, so what boots
                // is exactly what the UI showed.
                val spec = EngineBackends.forVm(machine)
                    .buildLaunchSpec(machine, profile)
                val vmDir = vmDir(context, machine.id.value)
                EngineRuntime.writeSpec(context, spec, vmDir)
                EngineRuntime.launch(
                    executable = executable,
                    spec = spec,
                    vmDir = vmDir,
                    logFile = File(vmDir, "engine.log"),
                )

                manager.transition(machine.id, VmState.STARTING)
                net.netvm.app.core.vm.VmForegroundService.start(context)
                manager.transition(machine.id, VmState.RUNNING)
                _state.value = _state.value.copy(busy = false)
                refresh()
            } catch (e: EngineException) {
                _state.value = _state.value.copy(busy = false, error = e.message)
                refresh()
            } catch (e: Exception) {
                runCatching { manager.transition(machine.id, VmState.ERROR, e.message) }
                _state.value = _state.value.copy(busy = false, error = e.message ?: "start failed")
                refresh()
            }
        }
    }

    fun stop() {
        val machine = _state.value.machine ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null)
            try {
                manager.transition(machine.id, VmState.STOPPING)
                manager.transition(machine.id, VmState.STOPPED)
                _state.value = _state.value.copy(busy = false)
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = e.message ?: "stop failed")
                refresh()
            }
        }
    }

    fun dismissFlashResult() {
        _state.value = _state.value.copy(flashResult = null)
    }

    /**
     * Copies a host document into the VM's shared directory at [guestPath].
     *
     * The guest path is resolved through [net.netvm.app.core.transfer.GuestPaths], which refuses
     * anything that climbs out of the VM's directory — the picker lets the user type the path, so
     * this is a real boundary rather than a formality.
     */
    fun importIntoVm(context: Context, uri: android.net.Uri, guestPath: String) {
        val machine = _state.value.machine ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null, flashResult = null)
            try {
                val written = withContext(Dispatchers.IO) {
                    val shared = sharedDir(context, machine.id.value)
                    val target = net.netvm.app.core.transfer.GuestPaths.resolve(shared, guestPath)
                    val local = net.netvm.app.importing.ContentUris.materialize(
                        context, uri, File(context.cacheDir, "transfers"),
                    )
                    net.netvm.app.core.transfer.FileTransfer.copyFile(
                        source = local,
                        target = target,
                        overwrite = true,
                    )
                }
                _state.value = _state.value.copy(
                    busy = false,
                    flashResult = "Imported ${written.bytesCopied} bytes to $guestPath",
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = e.message ?: "import failed")
            }
        }
    }

    /** Copies a file out of the VM to a host document the user picked. */
    fun exportFromVm(context: Context, uri: android.net.Uri, guestPath: String) {
        val machine = _state.value.machine ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null, flashResult = null)
            try {
                val written = withContext(Dispatchers.IO) {
                    val shared = sharedDir(context, machine.id.value)
                    val source = net.netvm.app.core.transfer.GuestPaths.resolve(shared, guestPath)
                    val sink = context.contentResolver.openOutputStream(uri)
                        ?: throw net.netvm.app.core.transfer.TransferException(
                            "cannot open the destination document",
                        )
                    net.netvm.app.core.transfer.FileTransfer.copy(
                        source = source.inputStream(),
                        sink = sink,
                        expectedBytes = source.length(),
                    )
                }
                _state.value = _state.value.copy(
                    busy = false,
                    flashResult = "Exported $written bytes from $guestPath",
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(busy = false, error = e.message ?: "export failed")
            }
        }
    }

    private fun canStartLegally(): Boolean =
        _state.value.machine?.state.let { it == VmState.INSTALLED || it == VmState.STOPPED }

    private fun vmDir(context: Context, vmId: String): File =
        File(context.filesDir, "vms/$vmId")

    /** The directory whose contents are exchanged with the host — see [GuestPaths]. */
    private fun sharedDir(context: Context, vmId: String): File =
        File(context.filesDir, "vms/$vmId/shared").apply { mkdirs() }

    /** Re-runs the engine's validation against the current draft. */
    private fun revalidate() {
        val machine = _state.value.machine ?: return
        val draft = _state.value.draft
        val probe = machine.copy(config = draft)
        val backend = EngineBackends.forMode(draft.engine)

        val problems = try {
            backend.validate(probe)
        } catch (e: IllegalArgumentException) {
            listOf(e.message ?: "invalid configuration")
        }

        val notes = buildList {
            if (draft.engine == net.netvm.app.core.config.EngineMode.SHARED_KERNEL) {
                if (draft.selinux != net.netvm.app.core.config.SelinuxMode.ENFORCING) {
                    add("SELinux is controlled by the host kernel in shared-kernel mode.")
                }
                add("Resolution and DPI still apply, but there is no virtual hardware to budget.")
            } else {
                val missing = probe.emulatedPartitions(draft.engine)
                if (missing.isNotEmpty()) {
                    add("${missing.joinToString { it.label }} will be emulated by AEMU.")
                }
            }
        }

        _state.value = _state.value.copy(engineProblems = problems, engineNotes = notes)
    }
}

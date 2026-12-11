package net.netvm.app.ui.importing

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.netvm.app.core.ServiceLocator
import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.ingest.FormatDetector
import net.netvm.app.core.ingest.ImportException
import net.netvm.app.core.ingest.ImportExecutor
import net.netvm.app.core.ingest.ImportKind
import net.netvm.app.core.ingest.ImportPlan
import net.netvm.app.core.ingest.ImportPlanner
import net.netvm.app.core.ingest.ImportProgress
import net.netvm.app.core.ingest.PayloadReader
import net.netvm.app.core.ingest.FileByteSource
import net.netvm.app.core.partition.Partition
import net.netvm.app.core.vm.VmState
import net.netvm.app.importing.ContentUris
import java.io.File

/** What the import screen is currently showing. */
sealed interface ImportUiState {
    /** Nothing picked yet. */
    data object Idle : ImportUiState

    data class Planning(val fileName: String) : ImportUiState

    data class Ready(
        val fileName: String,
        val localPath: String,
        val sizeBytes: Long,
        val plan: ImportPlan,
        val selected: Set<Partition>,
        val targetVmName: String,
        val engine: EngineMode,
    ) : ImportUiState

    data class Importing(
        val targetVmName: String,
        val progress: ImportProgress?,
    ) : ImportUiState

    data class Done(val vmId: String, val vmName: String) : ImportUiState

    data class Failed(val message: String) : ImportUiState
}

/**
 * Drives the whole "add a virtual machine" flow: pick a document, work out what it contains,
 * let the user choose partitions, then write them and register the VM.
 */
class ImportViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    /** Called from the SAF picker. Materialises the document, then plans it. */
    fun pick(uri: Uri) {
        val current = _state.value
        val name = ContentUris.displayName(getApplication(), uri)
        _state.value = ImportUiState.Planning(name)

        viewModelScope.launch {
            try {
                val local = withContext(Dispatchers.IO) {
                    ContentUris.materialize(getApplication(), uri, cacheDir())
                }
                plan(local)
            } catch (e: Exception) {
                _state.value = ImportUiState.Failed(e.message ?: "could not read the picked file")
            }
        }
    }

    /** Plans an already-local file — also the entry point for tests and for the "open with" intent. */
    fun plan(localFile: File) {
        _state.value = ImportUiState.Planning(localFile.name)
        viewModelScope.launch {
            try {
                val planned = withContext(Dispatchers.IO) { buildPlan(localFile) }
                val required = planned.items.filter { it.required }.map { it.partition }.toSet()
                val defaults = required + planned.items
                    .filter { it.available && !it.required }
                    .map { it.partition }

                _state.value = ImportUiState.Ready(
                    fileName = localFile.name,
                    localPath = localFile.absolutePath,
                    sizeBytes = localFile.length(),
                    plan = planned,
                    selected = defaults,
                    targetVmName = suggestName(localFile.name, planned),
                    engine = EngineMode.AEMU,
                )
            } catch (e: Exception) {
                _state.value = ImportUiState.Failed(e.message ?: "could not analyse the file")
            }
        }
    }

    fun togglePartition(partition: Partition) {
        val ready = _state.value as? ImportUiState.Ready ?: return
        if (partition.required) return // system can never be deselected
        val next = ready.selected.toMutableSet().apply {
            if (!add(partition)) remove(partition)
        }
        _state.value = ready.copy(selected = next)
    }

    fun setVmName(name: String) {
        val ready = _state.value as? ImportUiState.Ready ?: return
        _state.value = ready.copy(targetVmName = name)
    }

    fun setEngine(mode: EngineMode) {
        val ready = _state.value as? ImportUiState.Ready ?: return
        _state.value = ready.copy(engine = mode)
    }

    fun reset() {
        _state.value = ImportUiState.Idle
    }

    /** Runs the import and registers the new VM. */
    fun startImport() {
        val ready = _state.value as? ImportUiState.Ready ?: return
        if (!ready.plan.isValid) {
            _state.value = ImportUiState.Failed(
                ready.plan.notes.firstOrNull() ?: "this file cannot be imported",
            )
            return
        }

        _state.value = ImportUiState.Importing(ready.targetVmName, null)

        viewModelScope.launch {
            val manager = ServiceLocator.vmManager
            try {
                val config = VmConfig(engine = ready.engine)
                val vm = withContext(Dispatchers.IO) {
                    manager.create(ready.targetVmName.ifBlank { "VM" }, config)
                }
                manager.transition(vm.id, VmState.INSTALLING)

                val imagesDir = imagesDir(vm.id.value)
                val result = withContext(Dispatchers.IO) {
                    ImportExecutor.execute(
                        sourcePath = ready.localPath,
                        plan = ready.plan,
                        selected = ready.selected,
                        targetDir = imagesDir,
                    ) { progress ->
                        _state.value = ImportUiState.Importing(ready.targetVmName, progress)
                    }
                }

                withContext(Dispatchers.IO) { manager.recordImages(vm.id, result.images) }
                manager.transition(vm.id, VmState.INSTALLED)
                _state.value = ImportUiState.Done(vm.id.value, vm.name)
            } catch (e: ImportException) {
                fail(manager, e)
            } catch (e: Exception) {
                fail(manager, e)
            }
        }
    }

    private suspend fun fail(manager: net.netvm.app.core.vm.VmManager, e: Exception) {
        // Leave the machine in a state the library can explain rather than a half-imported limbo.
        runCatching {
            val current = manager.vms.value.firstOrNull {
                it.state == VmState.INSTALLING || it.state == VmState.CREATED
            }
            current?.let { manager.transition(it.id, VmState.ERROR, e.message ?: "import failed") }
        }
        _state.value = ImportUiState.Failed(e.message ?: "import failed")
    }

    // ---------------------------------------------------------------- helpers

    private fun buildPlan(file: File): ImportPlan {
        val header = probe(file)
        val kind = FormatDetector.detect(file.name, header)
        val size = file.length()

        return when (kind) {
            ImportKind.PAYLOAD -> {
                val manifest = try {
                    PayloadReader.readManifest(FileByteSource(file))
                } catch (e: Exception) {
                    throw ImportException("cannot read the payload manifest: ${e.message}", e)
                }
                ImportPlanner.fromPayload(file.name, manifest, size)
            }
            ImportKind.SYSTEM_IMAGE -> ImportPlanner.plan(file.name, kind, size, header)
            else -> {
                net.netvm.app.core.ingest.ArchiveHandle.open(file).use { archive ->
                    ImportPlanner.plan(
                        fileName = file.name,
                        kind = kind,
                        sizeBytes = size,
                        probeHeader = header,
                        archiveEntries = archive.entries,
                        probe = { entry -> archive.probe(entry) },
                    )
                }
            }
        }
    }

    private fun probe(file: File): ByteArray {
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

    private fun suggestName(fileName: String, plan: ImportPlan): String {
        val base = fileName
            .substringAfterLast('/')
            .substringBeforeLast('.', fileName)
            .substringBefore(".new")
            .substringBefore(".tar")
            .trim()
            .replace(Regex("""[_-]+"""), " ")
            .trim()
        return base.ifBlank { "Virtual machine" }
    }

    private fun cacheDir(): File = File(getApplication<Application>().cacheDir, "imports").apply { mkdirs() }

    private fun imagesDir(vmId: String): File =
        File(getApplication<Application>().filesDir, "vms/$vmId/images").apply { mkdirs() }
}

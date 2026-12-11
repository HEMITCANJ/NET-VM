package net.netvm.app.ui.detail

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import net.netvm.app.core.config.AdbConfig
import net.netvm.app.core.config.DeviceMapping
import net.netvm.app.core.config.DisplaySpec
import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.config.ResourceAllocation
import net.netvm.app.core.config.SelinuxMode
import net.netvm.app.core.config.VersionInfo
import net.netvm.app.core.config.VmConfig
import net.netvm.app.core.vm.VmState
import net.netvm.app.ui.components.GlassSurface
import net.netvm.app.ui.theme.GlassStyle
import net.netvm.app.ui.theme.NetVmPalette
import net.netvm.app.ui.importing.formatBytes

/** Factory so the screen can be handed a VM id through navigation. */
fun vmDetailViewModelFactory(vmId: String): ViewModelProvider.Factory =
    object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            VmDetailViewModel(vmId) as T
    }

/**
 * Everything the spec asks to be configurable about a virtual machine, grouped the way a user
 * would look for it: how it runs, what it looks like, what it is allowed to do, and what it
 * claims to be.
 */
@Composable
fun VmDetailScreen(
    vmId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: VmDetailViewModel = viewModel(factory = vmDetailViewModelFactory(vmId)),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    Column(modifier = modifier.fillMaxSize()) {
        DetailHeader(
            onBack = onBack,
            title = state.machine?.name ?: "Virtual machine",
            subtitle = state.machine?.let { stateLabelFor(it.state) } ?: "loading…",
            error = state.error,
        )

        if (state.busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = NetVmPalette.Accent,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LifecycleActions(state = state, onStart = { viewModel.start(context) }, onStop = viewModel::stop)

            state.engineProblems.forEach { ProblemRow(it, NetVmPalette.Danger) }
            state.engineNotes.forEach { ProblemRow(it, NetVmPalette.Warning) }

            // ---------------------------------------------------------------- engine
            SectionTitle("Engine")
            ChoiceRow(
                label = "Startup method",
                options = EngineMode.entries.map {
                    it.name.replace('_', ' ').lowercase().replaceFirstChar { c -> c.uppercase() }
                },
                selectedIndex = state.draft.engine.ordinal,
                onSelect = { index ->
                    viewModel.update { config -> withEngine(config, EngineMode.entries[index]) }
                },
            )

            if (state.draft.engine == EngineMode.AEMU) {
                val resources = state.draft.resources ?: ResourceAllocation()
                NumberFieldRow("Virtual CPUs", resources.cpus, ResourceAllocation.MIN_CPUS..ResourceAllocation.MAX_CPUS) { value ->
                    viewModel.update { it.copy(resources = resources.copy(cpus = value)) }
                }
                NumberFieldRow("RAM (MB)", resources.ramMb, ResourceAllocation.MIN_RAM_MB..ResourceAllocation.MAX_RAM_MB) { value ->
                    viewModel.update { it.copy(resources = resources.copy(ramMb = value)) }
                }
                NumberFieldRow("Disk (MB)", resources.diskMb, ResourceAllocation.MIN_DISK_MB..ResourceAllocation.MAX_DISK_MB) { value ->
                    viewModel.update { it.copy(resources = resources.copy(diskMb = value)) }
                }
            }

            // ---------------------------------------------------------------- display
            SectionTitle("Display")
            val display = state.draft.display
            NumberFieldRow("Width", display.width, DisplaySpec.MIN_DIMENSION..DisplaySpec.MAX_DIMENSION) { value ->
                viewModel.update { it.copy(display = it.display.copy(width = value)) }
            }
            NumberFieldRow("Height", display.height, DisplaySpec.MIN_DIMENSION..DisplaySpec.MAX_DIMENSION) { value ->
                viewModel.update { it.copy(display = it.display.copy(height = value)) }
            }
            NumberFieldRow("DPI", display.dpi, DisplaySpec.MIN_DPI..DisplaySpec.MAX_DPI) { value ->
                viewModel.update { it.copy(display = it.display.copy(dpi = value)) }
            }

            // ---------------------------------------------------------------- security
            SectionTitle("SELinux")
            ChoiceRow(
                label = "Policy",
                options = SelinuxMode.entries.map { it.name.lowercase() },
                selectedIndex = state.draft.selinux.ordinal,
                onSelect = { index ->
                    viewModel.update { it.copy(selinux = SelinuxMode.entries[index]) }
                },
            )

            // ---------------------------------------------------------------- adb
            SectionTitle("adb")
            SwitchRow(
                label = "Enable adb",
                checked = state.draft.adb.enabled,
                onCheckedChange = { checked ->
                    viewModel.update { it.copy(adb = it.adb.copy(enabled = checked)) }
                },
            )
            SwitchRow(
                label = "Network adb (adb connect)",
                checked = state.draft.adb.networkAdb,
                enabled = state.draft.adb.enabled,
                onCheckedChange = { checked ->
                    viewModel.update { it.copy(adb = it.adb.copy(networkAdb = checked)) }
                },
            )
            if (state.draft.adb.enabled && state.draft.adb.networkAdb) {
                NumberFieldRow(
                    label = "Port",
                    value = state.draft.adb.port,
                    range = AdbConfig.MIN_PORT..AdbConfig.MAX_PORT,
                    onChange = { value ->
                        viewModel.update { it.copy(adb = it.adb.copy(port = value)) }
                    },
                )
            }

            // ---------------------------------------------------------------- identity
            SectionTitle("System information")
            val identity = state.draft.identity
            TextFieldRow("Brand", identity.brand) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(brand = v)) }
            }
            TextFieldRow("Manufacturer", identity.manufacturer) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(manufacturer = v)) }
            }
            TextFieldRow("Model", identity.model) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(model = v)) }
            }
            TextFieldRow("Device", identity.device) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(device = v)) }
            }
            TextFieldRow("Board", identity.board) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(board = v)) }
            }
            TextFieldRow("Hardware", identity.hardware) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(hardware = v)) }
            }
            TextFieldRow("Fingerprint", identity.fingerprint) { v ->
                viewModel.update { it.copy(identity = it.identity.copy(fingerprint = v)) }
            }

            // ---------------------------------------------------------------- version
            SectionTitle("Version (for developers)")
            val version = state.draft.version
            TextFieldRow("Android release", version.androidRelease) { v ->
                viewModel.update { it.copy(version = it.version.copy(androidRelease = v)) }
            }
            NumberFieldRow("SDK", version.sdkInt, VersionInfo.MIN_SDK..VersionInfo.MAX_SDK) { value ->
                viewModel.update { it.copy(version = it.version.copy(sdkInt = value)) }
            }
            TextFieldRow("Build ID", version.buildId) { v ->
                viewModel.update { it.copy(version = it.version.copy(buildId = v)) }
            }
            TextFieldRow("Build display", version.buildDisplay) { v ->
                viewModel.update { it.copy(version = it.version.copy(buildDisplay = v)) }
            }
            TextFieldRow("Build description", version.buildDescription) { v ->
                viewModel.update { it.copy(version = it.version.copy(buildDescription = v)) }
            }
            ChoiceRow(
                label = "Build type",
                options = VersionInfo.SUPPORTED_BUILD_TYPES.toList(),
                selectedIndex = VersionInfo.SUPPORTED_BUILD_TYPES.indexOf(version.buildType).coerceAtLeast(0),
                onSelect = { index ->
                    viewModel.update {
                        it.copy(version = it.version.copy(buildType = VersionInfo.SUPPORTED_BUILD_TYPES.elementAt(index)))
                    }
                },
            )
            TextFieldRow("Incremental", version.incremental) { v ->
                viewModel.update { it.copy(version = it.version.copy(incremental = v)) }
            }

            // ---------------------------------------------------------------- mappings
            SectionTitle("Device mapping")
            state.draft.deviceMappings.forEachIndexed { index, mapping ->
                GlassSurface(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = mapping.guestPath,
                                style = MaterialTheme.typography.titleMedium,
                                color = NetVmPalette.TextPrimary,
                            )
                            Text(
                                text = "${mapping.hostPath} · ${if (mapping.readOnly) "read-only" else "read-write"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NetVmPalette.TextTertiary,
                            )
                        }
                        IconButton(onClick = {
                            viewModel.update { config ->
                                config.copy(deviceMappings = config.deviceMappings.filterIndexed { i, _ -> i != index })
                            }
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove mapping", tint = NetVmPalette.Danger)
                        }
                    }
                }
            }
            AddMappingRow(onAdd = { guest, host, readOnly ->
                viewModel.update {
                    it.copy(deviceMappings = it.deviceMappings + DeviceMapping(guest, host, readOnly))
                }
            })

            // ---------------------------------------------------------------- files
            SectionTitle("Files (VM ⇄ host)")
            FilesSection(
                onImport = { uri, path -> viewModel.importIntoVm(context, uri, path) },
                onExport = { uri, path -> viewModel.exportFromVm(context, uri, path) },
            )
            state.flashResult?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.Root,
                )
            }

            // ---------------------------------------------------------------- properties
            SectionTitle("System properties")
            state.draft.systemProperties.forEach { (key, value) ->
                GlassSurface(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(key, style = MaterialTheme.typography.labelSmall, color = NetVmPalette.AccentSoft)
                            Text(value, style = MaterialTheme.typography.bodyMedium, color = NetVmPalette.TextPrimary)
                        }
                        IconButton(onClick = {
                            viewModel.update { config ->
                                config.copy(systemProperties = config.systemProperties - key)
                            }
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove property", tint = NetVmPalette.Danger)
                        }
                    }
                }
            }
            AddPropertyRow(onAdd = { key, value ->
                viewModel.update { it.copy(systemProperties = it.systemProperties + (key to value)) }
            })

            // ---------------------------------------------------------------- installed images
            val machine = state.machine
            if (machine != null && machine.images.isNotEmpty()) {
                SectionTitle("Installed partitions")
                machine.images.values.forEach { image ->
                    GlassSurface(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = image.partition.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = NetVmPalette.TextPrimary,
                                modifier = Modifier.width(110.dp),
                            )
                            Text(
                                text = "${formatBytes(image.sizeBytes)} · ${image.source.name.lowercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NetVmPalette.TextTertiary,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            GlassSurface(
                onClick = viewModel::save,
                style = GlassStyle.Floating,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (state.saved) "Saved" else "Save configuration",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    textAlign = TextAlign.Center,
                    color = Color.White,
                )
            }

            Spacer(Modifier.height(28.dp))
        }
    }
}

// ---------------------------------------------------------------- pieces

@Composable
private fun DetailHeader(onBack: () -> Unit, title: String, subtitle: String, error: String?) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 24.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = NetVmPalette.TextPrimary,
                )
            }
            Column {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = NetVmPalette.TextPrimary)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = NetVmPalette.TextTertiary)
            }
        }
        error?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = NetVmPalette.Danger,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun LifecycleActions(state: VmDetailState, onStart: () -> Unit, onStop: () -> Unit) {
    GlassSurface(
        onClick = if (state.canStop) onStop else if (state.canStart) onStart else null,
        style = if (state.canStop) GlassStyle.Inset else GlassStyle.Floating,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (state.canStop) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = if (state.canStop || state.canStart) Color.White else NetVmPalette.TextTertiary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    state.canStop -> "Stop"
                    state.canStart -> "Start"
                    state.machine?.state == VmState.RUNNING -> "Running"
                    else -> "Cannot start yet"
                },
                color = if (state.canStop || state.canStart) Color.White else NetVmPalette.TextTertiary,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = NetVmPalette.AccentSoft,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/**
 * Bidirectional file exchange. Both directions go through the Storage Access Framework, so NETVM
 * never needs broad storage permission: the user picks what to share, in both directions.
 */
@Composable
private fun FilesSection(
    onImport: (android.net.Uri, String) -> Unit,
    onExport: (android.net.Uri, String) -> Unit,
) {
    var guestPath by remember { mutableStateOf("/sdcard/Download/example.zip") }

    val importPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) onImport(uri, guestPath)
    }

    val exportPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        if (uri != null) onExport(uri, guestPath)
    }

    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(
                value = guestPath,
                onValueChange = { guestPath = it },
                label = { Text("Path inside the VM") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = NetVmPalette.TextPrimary),
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassSurface(
                    onClick = { importPicker.launch("*/*") },
                    style = GlassStyle.Floating,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "Import into VM",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        textAlign = TextAlign.Center,
                        color = Color.White,
                    )
                }
                GlassSurface(
                    onClick = { exportPicker.launch(guestPath.substringAfterLast('/')) },
                    style = GlassStyle.Inset,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "Export from VM",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        textAlign = TextAlign.Center,
                        color = NetVmPalette.TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProblemRow(text: String, color: Color) {
    Text(text = text, style = MaterialTheme.typography.bodyMedium, color = color)
}

@Composable
private fun ChoiceRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = NetVmPalette.TextTertiary)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEachIndexed { index, option ->
                    val selected = index == selectedIndex
                    GlassSurface(
                        onClick = { onSelect(index) },
                        style = if (selected) GlassStyle.Floating else GlassStyle.Inset,
                    ) {
                        Text(
                            text = option,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) Color.White else NetVmPalette.TextSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TextFieldRow(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = NetVmPalette.TextPrimary),
    )
}

@Composable
private fun NumberFieldRow(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    OutlinedTextField(
        value = value.toString(),
        onValueChange = { raw ->
            val parsed = raw.filter { it.isDigit() }.toIntOrNull()
            // Only commit values inside the accepted range, so the draft never holds a bad number.
            if (parsed != null && parsed in range) onChange(parsed)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = NetVmPalette.TextPrimary),
        supportingText = { Text("${range.first}–${range.last}") },
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) NetVmPalette.TextPrimary else NetVmPalette.TextTertiary,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun AddMappingRow(onAdd: (guest: String, host: String, readOnly: Boolean) -> Unit) {
    val state = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(Triple("", "", false)) }
    val (guest, host, readOnly) = state.value

    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = guest,
                    onValueChange = { state.value = state.value.copy(first = it) },
                    label = { Text("Guest path") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { state.value = state.value.copy(second = it) },
                    label = { Text("Host path") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = readOnly,
                    onCheckedChange = { state.value = state.value.copy(third = it) },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Read-only",
                    style = MaterialTheme.typography.labelSmall,
                    color = NetVmPalette.TextSecondary,
                )
                Spacer(Modifier.weight(1f))
                GlassSurface(
                    onClick = {
                        if (guest.isNotBlank() && host.isNotBlank()) {
                            onAdd(guest.trim(), host.trim(), readOnly)
                            state.value = Triple("", "", false)
                        }
                    },
                    style = GlassStyle.Floating,
                ) {
                    Text(
                        text = "Add",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddPropertyRow(onAdd: (key: String, value: String) -> Unit) {
    val state = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("" to "") }
    val (key, value) = state.value

    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { state.value = state.value.copy(first = it) },
                    label = { Text("Key") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { state.value = state.value.copy(second = it) },
                    label = { Text("Value") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End) {
                GlassSurface(
                    onClick = {
                        if (key.isNotBlank()) {
                            onAdd(key.trim(), value)
                            state.value = "" to ""
                        }
                    },
                    style = GlassStyle.Floating,
                ) {
                    Text(
                        text = "Add property",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

/** Engine mode swap: shared-kernel guests cannot carry a virtual hardware budget. */
private fun withEngine(config: VmConfig, mode: EngineMode): VmConfig = when (mode) {
    EngineMode.SHARED_KERNEL -> config.copy(engine = mode, resources = null)
    EngineMode.AEMU -> config.copy(engine = mode, resources = config.resources ?: ResourceAllocation())
}

private fun stateLabelFor(state: VmState): String = when (state) {
    VmState.CREATED -> "created"
    VmState.INSTALLING -> "installing"
    VmState.INSTALLED -> "installed · ready to start"
    VmState.STARTING -> "starting"
    VmState.RUNNING -> "running"
    VmState.STOPPING -> "stopping"
    VmState.STOPPED -> "stopped"
    VmState.ERROR -> "error"
}

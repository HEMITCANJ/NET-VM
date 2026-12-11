package net.netvm.app.ui.importing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import net.netvm.app.core.config.EngineMode
import net.netvm.app.core.ingest.ImportPlan
import net.netvm.app.core.partition.Partition
import net.netvm.app.ui.components.GlassSurface
import net.netvm.app.ui.theme.GlassStyle
import net.netvm.app.ui.theme.NetVmPalette

/**
 * "Add a virtual machine": pick a GSI / img / payload.bin / ROM, review what NETVM found in it,
 * choose partitions, and install.
 */
@Composable
fun ImportScreen(
    onBack: () -> Unit,
    onImported: (vmId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ImportViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) viewModel.pick(uri)
    }

    Column(modifier = modifier.fillMaxSize()) {
        ImportHeader(
            onBack = onBack,
            title = when (val s = state) {
                is ImportUiState.Done -> "Installed"
                is ImportUiState.Failed -> "Import failed"
                ImportUiState.Idle -> "Add virtual machine"
                is ImportUiState.Importing -> "Importing"
                is ImportUiState.Planning -> "Analysing"
                is ImportUiState.Ready -> "Review import"
            },
        )

        when (val s = state) {
            ImportUiState.Idle -> IdleState(onPick = { picker.launch("*/*") })

            is ImportUiState.Planning -> CenteredMessage {
                CircularProgressIndicator(color = NetVmPalette.Accent)
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Analysing ${s.fileName}…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.TextSecondary,
                )
            }

            is ImportUiState.Ready -> ReadyState(
                state = s,
                onToggle = viewModel::togglePartition,
                onNameChange = viewModel::setVmName,
                onEngineChange = viewModel::setEngine,
                onStart = viewModel::startImport,
            )

            is ImportUiState.Importing -> ImportingState(s)

            is ImportUiState.Done -> CenteredMessage {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = NetVmPalette.Root,
                    modifier = Modifier.width(48.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "${s.vmName} is installed",
                    style = MaterialTheme.typography.headlineSmall,
                    color = NetVmPalette.TextPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                GlassSurface(onClick = { onImported(s.vmId) }, style = GlassStyle.Floating) {
                    Text(
                        text = "Open",
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                        color = Color.White,
                    )
                }
            }

            is ImportUiState.Failed -> CenteredMessage {
                Text(
                    text = s.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.Danger,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                GlassSurface(onClick = viewModel::reset, style = GlassStyle.Floating) {
                    Text(
                        text = "Try another file",
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportHeader(onBack: () -> Unit, title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = NetVmPalette.TextPrimary,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = NetVmPalette.TextPrimary,
        )
    }
}

@Composable
private fun CenteredMessage(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        content = content,
    )
}

@Composable
private fun IdleState(onPick: () -> Unit) {
    CenteredMessage {
        Text(
            text = "Pick an image",
            style = MaterialTheme.typography.headlineSmall,
            color = NetVmPalette.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "GSI system images, .img files, payload.bin and whole-ROM archives are all " +
                "detected automatically. NETVM lists the partitions it finds so you choose " +
                "what to install.",
            style = MaterialTheme.typography.bodyMedium,
            color = NetVmPalette.TextSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        GlassSurface(onClick = onPick, style = GlassStyle.Floating) {
            Text(
                text = "Choose file",
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 14.dp),
                color = Color.White,
            )
        }
    }
}

@Composable
private fun ReadyState(
    state: ImportUiState.Ready,
    onToggle: (Partition) -> Unit,
    onNameChange: (String) -> Unit,
    onEngineChange: (EngineMode) -> Unit,
    onStart: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassSurface(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    text = state.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = NetVmPalette.TextPrimary,
                )
                Text(
                    text = "${state.plan.kind} · ${formatBytes(state.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = NetVmPalette.TextTertiary,
                )
            }
        }

        OutlinedTextField(
            value = state.targetVmName,
            onValueChange = onNameChange,
            label = { Text("Virtual machine name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        EnginePicker(selected = state.engine, onSelect = onEngineChange)

        Text(
            text = "Partitions",
            style = MaterialTheme.typography.titleMedium,
            color = NetVmPalette.TextPrimary,
        )

        state.plan.items.forEach { item ->
            PartitionRow(
                item = item,
                checked = item.partition in state.selected,
                onToggle = { onToggle(item.partition) },
            )
        }

        state.plan.unsupportedPartitions.forEach { name ->
            NoteRow(
                text = "\"$name\" has no slot in NETVM and will be skipped.",
                color = NetVmPalette.Warning,
            )
        }

        state.plan.notes.forEach { note -> NoteRow(text = note, color = NetVmPalette.TextSecondary) }

        if (!state.plan.isValid) {
            NoteRow(
                text = state.plan.notes.firstOrNull() ?: "This file cannot be imported.",
                color = NetVmPalette.Danger,
            )
        }

        Spacer(Modifier.height(4.dp))

        GlassSurface(
            onClick = onStart,
            style = if (state.plan.isValid) GlassStyle.Floating else GlassStyle.Inset,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Install " +
                    state.plan.items.count { it.partition in state.selected && it.available } +
                    " partition(s)",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
                color = if (state.plan.isValid) Color.White else NetVmPalette.TextTertiary,
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PartitionRow(
    item: net.netvm.app.core.ingest.ImportableItem,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    GlassSurface(onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.partition.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (item.available) NetVmPalette.TextPrimary else NetVmPalette.TextTertiary,
                    )
                    if (item.required) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "required",
                            style = MaterialTheme.typography.labelSmall,
                            color = NetVmPalette.Accent,
                        )
                    } else {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "optional · emulable",
                            style = MaterialTheme.typography.labelSmall,
                            color = NetVmPalette.TextTertiary,
                        )
                    }
                }
                Text(
                    text = item.unavailableReason ?: formatBytes(item.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.available) NetVmPalette.TextTertiary else NetVmPalette.Warning,
                )
            }
            if (checked) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Selected",
                    tint = if (item.available) NetVmPalette.Accent else NetVmPalette.TextTertiary,
                )
            }
        }
    }
}

@Composable
private fun NoteRow(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun EnginePicker(selected: EngineMode, onSelect: (EngineMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        EngineMode.entries.forEach { mode ->
            val isSelected = mode == selected
            GlassSurface(
                onClick = { onSelect(mode) },
                style = if (isSelected) GlassStyle.Floating else GlassStyle.Inset,
                modifier = Modifier.weight(1f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (mode == EngineMode.AEMU) "AEMU" else "Shared kernel",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) Color.White else NetVmPalette.TextSecondary,
                    )
                    Text(
                        text = if (mode == EngineMode.AEMU) "virtual hardware" else "host kernel",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) NetVmPalette.AccentSoft else NetVmPalette.TextTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportingState(state: ImportUiState.Importing) {
    CenteredMessage {
        val progress = state.progress
        if (progress == null) {
            CircularProgressIndicator(color = NetVmPalette.Accent)
        } else {
            Text(
                text = "${progress.partition.label} · ${(progress.fraction * 100).toInt()}%",
                style = MaterialTheme.typography.titleMedium,
                color = NetVmPalette.TextPrimary,
            )
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier.fillMaxWidth(),
                color = NetVmPalette.Accent,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "${formatBytes(progress.bytesDone)} of ${formatBytes(progress.bytesTotal)}",
                style = MaterialTheme.typography.labelSmall,
                color = NetVmPalette.TextTertiary,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Installing into ${state.targetVmName}…",
            style = MaterialTheme.typography.bodyMedium,
            color = NetVmPalette.TextSecondary,
        )
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 0 -> "unknown"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KiB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GiB".format(bytes / (1024.0 * 1024 * 1024))
}

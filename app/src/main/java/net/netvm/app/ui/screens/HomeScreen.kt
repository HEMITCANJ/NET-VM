package net.netvm.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.netvm.app.core.ServiceLocator
import net.netvm.app.core.vm.VirtualMachine
import net.netvm.app.core.vm.VmState
import net.netvm.app.ui.components.GlassSurface
import net.netvm.app.ui.theme.NetVmPalette

/**
 * The library: every VM on the device, with enough state to tell at a glance which ones can be
 * started and which are mid-import.
 */
@Composable
fun HomeScreen(
    onOpenVm: (String) -> Unit,
    onOpenMarket: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val manager = ServiceLocator.vmManager
    val machines by manager.vms.collectAsState()

    // The repository is the source of truth; the in-memory list starts empty on every process start.
    LaunchedEffect(manager) { manager.refresh() }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            HomeHeader(
                subtitle = "${machines.size} virtual machine${if (machines.size == 1) "" else "s"}",
                onOpenMarket = onOpenMarket,
                onOpenImport = onOpenImport,
                onOpenSettings = onOpenSettings,
            )

            if (machines.isEmpty()) {
                EmptyLibrary(modifier = Modifier.weight(1f))
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(machines, key = { it.id.value }) { machine ->
                        VmRow(machine = machine, onClick = { onOpenVm(machine.id.value) })
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = onOpenImport,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(24.dp),
            containerColor = NetVmPalette.Accent,
            contentColor = androidx.compose.ui.graphics.Color.White,
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add virtual machine")
        }
    }
}

@Composable
private fun HomeHeader(
    subtitle: String,
    onOpenMarket: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "NETVM",
                style = MaterialTheme.typography.displaySmall,
                color = NetVmPalette.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = NetVmPalette.TextTertiary,
            )
        }
        HeaderAction("Market", onOpenMarket)
        HeaderAction("Import", onOpenImport)
        HeaderAction("Settings", onOpenSettings)
    }
}

@Composable
private fun HeaderAction(label: String, onClick: () -> Unit) {
    GlassSurface(
        onClick = onClick,
        style = net.netvm.app.ui.theme.GlassStyle.Inset,
        modifier = Modifier.padding(start = 8.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelSmall,
            color = NetVmPalette.TextSecondary,
        )
    }
}

@Composable
private fun VmRow(machine: VirtualMachine, onClick: () -> Unit) {
    GlassSurface(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(state = machine.state)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = machine.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = NetVmPalette.TextPrimary,
                )
                Text(
                    text = stateLabel(machine.state) + " · " + machine.config.engine.name.lowercase()
                        .replace('_', ' '),
                    style = MaterialTheme.typography.labelSmall,
                    color = NetVmPalette.TextTertiary,
                )
            }
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = if (machine.state.isFlashable || machine.state == VmState.STOPPED) {
                    NetVmPalette.Accent
                } else {
                    NetVmPalette.TextTertiary
                },
            )
        }
    }
}

@Composable
private fun StatusDot(state: VmState) {
    val color = when (state) {
        VmState.RUNNING -> NetVmPalette.Root
        VmState.ERROR -> NetVmPalette.Danger
        VmState.STARTING, VmState.STOPPING, VmState.INSTALLING -> NetVmPalette.Warning
        else -> NetVmPalette.TextTertiary
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, CircleShape),
    )
}

@Composable
private fun EmptyLibrary(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 48.dp),
        ) {
            Text(
                text = "No virtual machines yet",
                style = MaterialTheme.typography.headlineSmall,
                color = NetVmPalette.TextPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Import a GSI, an img file, a payload.bin or a whole ROM to get started.",
                style = MaterialTheme.typography.bodyMedium,
                color = NetVmPalette.TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

internal fun stateLabel(state: VmState): String = when (state) {
    VmState.CREATED -> "created"
    VmState.INSTALLING -> "installing"
    VmState.INSTALLED -> "installed"
    VmState.STARTING -> "starting"
    VmState.RUNNING -> "running"
    VmState.STOPPING -> "stopping"
    VmState.STOPPED -> "stopped"
    VmState.ERROR -> "error"
}

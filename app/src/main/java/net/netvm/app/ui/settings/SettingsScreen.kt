package net.netvm.app.ui.settings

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.netvm.app.ui.components.GlassSurface
import net.netvm.app.ui.theme.NetVmPalette

/** App-level settings that do not belong to any one virtual machine. */
@Composable
fun SettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    // Persisted through SharedPreferences by the caller once the host wiring lands; kept as local
    // state here so the screen is self-contained and previewable.
    var keepAwake by remember { mutableStateOf(true) }
    var showFps by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(true) }

    Column(modifier = modifier.fillMaxSize()) {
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
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall,
                color = NetVmPalette.TextPrimary,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ToggleRow(
                title = "Keep running while a VM is up",
                subtitle = "Holds the process alive with a foreground notification",
                checked = keepAwake,
                onChange = { keepAwake = it },
            )
            ToggleRow(
                title = "Show frame rate",
                subtitle = "Overlay an FPS counter on the guest screen",
                checked = showFps,
                onChange = { showFps = it },
            )
            ToggleRow(
                title = "Confirm before deleting a VM",
                subtitle = "Recommended — deleting removes every installed image",
                checked = confirmDelete,
                onChange = { confirmDelete = it },
            )

            GlassSurface(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = "About",
                        style = MaterialTheme.typography.titleMedium,
                        color = NetVmPalette.TextPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "NETVM runs Android virtual machines two ways: on the host's " +
                            "shared kernel, or behind AEMU virtual hardware with adjustable " +
                            "resources.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = NetVmPalette.TextSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Engine runtime: see files/engines",
                        style = MaterialTheme.typography.labelSmall,
                        color = NetVmPalette.TextTertiary,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = NetVmPalette.TextPrimary)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = NetVmPalette.TextTertiary)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}

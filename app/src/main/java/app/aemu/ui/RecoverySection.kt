/* NETVM addition, 2026-12-12: the built-in recovery hub for a machine that is not running. GPL-3.0; see LICENSE. */
package app.aemu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aemu.R
import app.aemu.core.GuestImage
import app.aemu.core.ImageStore
import app.aemu.core.PartitionImport
import app.aemu.core.RecoveryImage
import app.aemu.core.VmPaths
import app.aemu.core.VmSettings
import app.aemu.core.VmSlots
import app.aemu.core.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Recovery" block: shows what recovery the machine has, lets it boot straight into that recovery, and can flash a
 * recovery / boot / vendor image into a machine that is not running. Root packages and OTA imports sit next to it (see
 * RootSection and OtaSection), so everything the spec calls "the built-in recovery" lives in one place.
 *
 * The "flash partitions" button opens [RecoveryBottomSheet] (the 刷入 / 管理 tabs).
 *
 * @param applySettings the settings [RecoveryBottomSheet] changed on disk, so that an open settings sheet does not
 *   write the old ones back on save
 */
@Composable
internal fun RecoverySection(
    img: GuestImage,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    onBootRecovery: () -> Unit,
    applySettings: (VmSettings) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val paths = remember(img.id) { VmPaths(ctx, img.id) }
    var kind by remember(img.id) { mutableStateOf(RecoveryImage.Kind.STOCK) }
    var installed by remember(img.id) { mutableStateOf(false) }
    var running by remember(img.id) { mutableStateOf(false) }
    var message by remember(img.id) { mutableStateOf<String?>(null) }
    var picking by remember(img.id) { mutableStateOf(false) }
    var sheet by remember(img.id) { mutableStateOf(false) }

    LaunchedEffect(img.id, busy) {
        withContext(Dispatchers.IO) {
            installed = RecoveryImage.installed(paths)
            kind = runCatching { RecoveryImage.kind(paths) }.getOrDefault(RecoveryImage.Kind.STOCK)
            running = VmSlots.slotOf(ctx, img.id) != null
        }
    }
    val status = when {
        !installed -> stringResource(R.string.netvm_recovery_none)
        else -> when (kind) {
            RecoveryImage.Kind.TWRP -> "TWRP"
            RecoveryImage.Kind.ORANGEFOX -> "OrangeFox"
            RecoveryImage.Kind.CWM -> "ClockworkMod"
            RecoveryImage.Kind.STOCK -> stringResource(R.string.netvm_recovery_stock)
        }
    }

    val pick = rememberSingleFilePicker { uri ->
        picking = false
        if (uri != null) {
            setBusy(true)
            message = ctx.getString(R.string.netvm_recovery_flashing)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { PartitionImport.install(ctx, img.id, uri, PartitionImport.RECOVERY) }
                }
                // the machine's directory grew or shrank: keep the library's size honest
                if (result.isSuccess) withContext(Dispatchers.IO) {
                    ImageStore.get(ctx, img.id)?.let { ImageStore.save(ctx, it.copy(sizeBytes = ImageStore.du(paths.dir))) }
                }
                setBusy(false)
                message = result.fold(
                    { ctx.getString(R.string.netvm_recovery_flashed) },
                    { ctx.getString(R.string.vm_import_failed, it.userMessage(ctx)) },
                )
            }
        }
    }

    GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.HealthAndSafety, null, tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.netvm_recovery_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                GlassPill(stringResource(if (installed) R.string.netvm_recovery_ready else R.string.netvm_recovery_missing))
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.netvm_recovery_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onBootRecovery,
                    enabled = !busy && !picking && installed && !running,
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.netvm_recovery_boot))
                }
                TextButton(
                    enabled = !busy && !picking && !running,
                    onClick = { picking = true; pick.launch(arrayOf("*/*")) },
                ) { Text(stringResource(R.string.netvm_recovery_flash)) }
                TextButton(
                    enabled = !busy && !picking && !running,
                    onClick = { sheet = true },
                ) { Text(stringResource(R.string.netvm_flash_open)) }
            }
            if (running) {
                Text(stringResource(R.string.netvm_recovery_stop_first), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            message?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            // KernelSU needs a guest kernel; this engine runs the firmware in userspace. Say so where the choice is made.
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.SystemUpdateAlt, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.netvm_kernelsu_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    // the 刷入 / 管理 sheet: flashing, what is flashed, and the two rescue actions
    if (sheet) RecoveryBottomSheet(img, onDismiss = { sheet = false }, onSettings = applySettings)
}

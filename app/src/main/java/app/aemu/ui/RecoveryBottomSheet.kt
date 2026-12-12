/* NETVM addition, 2026-12-12: the "Recovery & flash" sheet (flash partitions, see what is flashed, roll back). GPL-3.0; see LICENSE. */
package app.aemu.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Inventory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.aemu.R
import app.aemu.core.FlashPartitions
import app.aemu.core.GuestImage
import app.aemu.core.GuestStorageWriters
import app.aemu.core.ImageBlockWriter
import app.aemu.core.ImageStore
import app.aemu.core.MagiskCore
import app.aemu.core.PartitionExtractor
import app.aemu.core.PartitionImport
import app.aemu.core.RootMethod
import app.aemu.core.VmPaths
import app.aemu.core.VmSettings
import app.aemu.core.VmSlots
import app.aemu.core.VmStorageLease
import app.aemu.core.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** What the "manage" tab shows: read from the machine's settings and from its folder. */
internal class FlashedInfo(
    /** Android version of the firmware, from the machine's record. */
    val system: String,
    /** "version (code)" of the Magisk in the guest tree, null when none is installed. */
    val magisk: String?,
    val rootMethod: RootMethod,
    /** The patch switches of the settings, in the order they are shown: (which, on). */
    val patches: List<Pair<Int, Boolean>>,
    /** Image files the engine keeps for this machine ("boot.img", "flash/system.img", ...). */
    val images: List<String>,
    /** What the last flash replaced and left behind (".partition-old-system", "flash/system.img.bak", ...). */
    val rollbacks: List<String>,
    val running: Boolean,
)

/** The patch switches "disable patches and Magisk" turns off; [FlashedInfo.patches] lists them in this order. */
private val PATCH_SWITCHES = listOf(
    R.string.netvm_flash_patch_watchdog,
    R.string.netvm_flash_patch_permission,
    R.string.netvm_flash_patch_bootimage,
    R.string.netvm_flash_patch_dex2oat,
)

/** The folder a replaced partition is parked in; the mount point follows, with "/" written as "-". */
private const val OLD_PREFIX = ".partition-old-"

/**
 * The sheet's events and state. Everything that touches the disk runs on [Dispatchers.IO]; the UI only calls the
 * event functions and reads the state. No engine logic lives here: [PartitionExtractor], [FlashPartitions] and
 * [ImageBlockWriter] do the work.
 */
internal class RecoveryFlashModel(app: Application, val id: String) : AndroidViewModel(app) {
    private val ctx: Context = app
    private val paths = VmPaths(app, id)

    /** 0 = 刷入 (flash), 1 = 管理 (manage). */
    var tab by mutableIntStateOf(0)
        private set
    var sourceName by mutableStateOf<String?>(null)
        private set
    var parts by mutableStateOf<List<PartitionExtractor.Part>>(emptyList())
        private set
    /** Indices into [parts]. */
    var selected by mutableStateOf<Set<Int>>(emptySet())
        private set
    var busy by mutableStateOf(false)
        private set
    /** 1 = 提取 (extract), 2 = 块写入 (block write), 3 = 生效 (take effect); 0 = nothing running. */
    var step by mutableIntStateOf(0)
        private set
    var stepLine by mutableStateOf("")
        private set
    /** 0..1, or -1 when the step has no percentage (indeterminate). */
    var progress by mutableFloatStateOf(-1f)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var outcomes by mutableStateOf<List<FlashPartitions.Outcome>>(emptyList())
        private set
    var info by mutableStateOf<FlashedInfo?>(null)
        private set

    /** The picked package; kept until the flash is over, because the parts read their bytes from it. */
    private var source: File? = null
    /** True when [source] is our copy in the cache (a content: URI), so that it can be deleted. */
    private var copied = false

    /** The tab the person picked. (Not "setTab": the property's own setter already has that JVM name.) */
    fun selectTab(i: Int) {
        tab = i
        if (i == 1) refresh()
    }

    fun toggle(index: Int) {
        if (busy || index !in parts.indices) return
        selected = if (index in selected) selected - index else selected + index
    }

    fun selectAll() {
        if (!busy) selected = parts.indices.toSet()
    }

    fun clearSelection() {
        if (!busy) selected = emptySet()
    }

    /** The picked file is listed: its partitions become the list of the flash tab. */
    fun pick(uri: Uri?) {
        if (uri == null || busy) return
        busy = true
        message = null
        outcomes = emptyList()
        parts = emptyList()
        selected = emptySet()
        sourceName = null
        step = 0
        progress = -1f
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { open(uri) } }
            busy = false
            result.onSuccess { (file, list) ->
                dropSource()
                source = file
                // a content: URI was copied into the cache: that copy is ours to delete afterwards
                copied = uri.scheme != "file" || uri.path == null
                sourceName = file.name
                parts = list
                // system is what a ROM is imported for; everything else is one tap away
                selected = list.mapIndexedNotNull { i, p -> i.takeIf { p.name == "system" } }.toSet()
                if (list.isEmpty()) message = ctx.getString(R.string.netvm_flash_no_parts)
            }.onFailure { message = failure(it) }
        }
    }

    /** Flashes the selected partitions. The machine must be stopped: the engine refuses otherwise. */
    fun flash() {
        if (busy) return
        val chosen = parts.filterIndexed { i, _ -> i in selected }
        if (chosen.isEmpty()) return
        busy = true
        message = null
        outcomes = emptyList()
        step = 1
        stepLine = ""
        progress = -1f
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    FlashPartitions.flashPartitions(ctx, id, chosen, { p -> oldImageOf(p) }) { line -> onLine(line) }
                }
            }
            busy = false
            step = 0
            progress = -1f
            result.onSuccess { out ->
                outcomes = out
                message = ctx.getString(R.string.netvm_flash_done, out.size)
                // the package is no longer needed: the list would read from a file that is about to go
                dropSource()
                parts = emptyList()
                selected = emptySet()
                sourceName = null
            }.onFailure { message = failure(it) }
            refresh()
        }
    }

    /** Puts back what the last flash replaced: "<image>.bak" over its image, ".partition-old-*" over the folder the guest mounts. */
    fun rollback() {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { rollbackNow() } }
            busy = false
            result.onSuccess { notes ->
                message = if (notes.isEmpty()) ctx.getString(R.string.netvm_flash_rollback_none)
                else ctx.getString(R.string.netvm_flash_rollback_done, notes.joinToString(", "))
            }.onFailure { message = failure(it) }
            refresh()
        }
    }

    /** Turns every patch switch and Magisk off in the machine's settings; it takes effect at the next cold boot. */
    fun disablePatchesAndMagisk(onSettings: (VmSettings) -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ImageStore.update(ctx, id) { img ->
                        img.copy(settings = img.settings.copy(
                            rootMethod = RootMethod.NONE,
                            disableWatchdog = false,
                            skipPermissionWait = false,
                            useArtBootImage = false,
                            disableDex2oat = false,
                        ))
                    } ?: throw IOException("the machine no longer exists")
                }
            }
            busy = false
            result.onSuccess { updated ->
                onSettings(updated.settings)
                message = ctx.getString(R.string.netvm_flash_disabled)
            }.onFailure { message = failure(it) }
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch { info = withContext(Dispatchers.IO) { readInfo() } }
    }

    override fun onCleared() {
        dropSource()
        super.onCleared()
    }

    // ------------------------------------------------------------------ the disk side

    private fun open(uri: Uri): Pair<File, List<PartitionExtractor.Part>> {
        val own = uri.scheme != "file" || uri.path == null
        val file = if (own) copyIn(uri) else File(uri.path!!)
        if (!file.isFile) throw IOException("the picked file cannot be read")
        return try {
            file to PartitionExtractor.list(file)
        } catch (t: Throwable) {
            // a copy of ours that cannot be listed is of no use to anyone
            if (own) file.delete()
            throw t
        }
    }

    /** A content: URI has no path: the package is copied into the cache, where the parts can read it at random. */
    private fun copyIn(uri: Uri): File {
        val name = PartitionImport.displayName(ctx, uri, "package.bin").substringAfterLast('/')
        val out = File(ctx.cacheDir, "flash-src-${System.nanoTime()}-$name")
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("the picked file cannot be opened")
        input.use { i -> out.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        return out
    }

    private fun dropSource() {
        if (copied) source?.delete()
        source = null
        copied = false
    }

    /** The old image of an incremental payload partition: the one the engine already keeps for it, if any. */
    private fun oldImageOf(p: PartitionExtractor.Part): File? = when (p.name) {
        "boot" -> File(paths.dir, "boot.img")
        "recovery" -> File(paths.dir, "recovery.img")
        else -> File(File(paths.dir, "flash"), "${p.name}.img")
    }.takeIf { it.isFile }

    /** A progress line of the engine: "system: unpacking 42%", "system: writing 30%", ... */
    private fun onLine(line: String) {
        stepLine = line
        step = when {
            line.contains("unpacking") -> 1
            line.contains("writing") -> 2
            else -> 3
        }
        progress = PERCENT.find(line)?.groupValues?.get(1)?.toFloatOrNull()?.let { (it / 100f).coerceIn(0f, 1f) } ?: -1f
        // the last block is written: what is left is making the guest consume the image, which reports no percentage
        if (step == 2 && progress >= 1f) {
            step = 3
            progress = -1f
        }
    }

    private fun readInfo(): FlashedInfo {
        val img = ImageStore.get(ctx, id)
        val s = img?.settings
        val images = ArrayList<String>()
        val rollbacks = ArrayList<String>()
        for (f in paths.dir.listFiles().orEmpty()) {
            when {
                // only what the rollback below puts back is listed: ".boot-old" holds single files of a ramdisk, which this does not restore
                f.name.startsWith(OLD_PREFIX) || f.name.endsWith(".bak") -> rollbacks += f.name
                f.isFile && (f.name == "boot.img" || f.name == "recovery.img") -> images += f.name
            }
        }
        for (f in File(paths.dir, "flash").listFiles().orEmpty()) {
            when {
                f.name.endsWith(".bak") -> rollbacks += "flash/${f.name}"
                f.isFile && f.name.endsWith(".img") -> images += "flash/${f.name}"
            }
        }
        return FlashedInfo(
            system = img?.displayVersion ?: "",
            magisk = runCatching { MagiskCore.info(paths.root) }.getOrNull()?.let { "${it.version} (${it.code})" },
            rootMethod = s?.rootMethod ?: RootMethod.NONE,
            patches = listOf(
                s?.disableWatchdog == true,
                s?.skipPermissionWait == true,
                s?.useArtBootImage == true,
                s?.disableDex2oat == true,
            ).mapIndexed { i, on -> PATCH_SWITCHES[i] to on },
            images = images,
            rollbacks = rollbacks,
            running = VmSlots.slotOf(ctx, id) != null,
        )
    }

    private fun rollbackNow(): List<String> {
        val notes = ArrayList<String>()
        VmStorageLease(ctx.filesDir).use { lease ->
            lease.acquire()
            GuestStorageWriters.requireIdle(ctx)
            // the bytes: every "<image>.bak" goes back over its image
            val backups = (paths.dir.listFiles().orEmpty().toList() + File(paths.dir, "flash").listFiles().orEmpty().toList())
                .filter { it.isFile && it.name.endsWith(".bak") }
            for (b in backups) {
                val target = File(b.parentFile, b.name.removeSuffix(".bak"))
                if (ImageBlockWriter.restore(target, b)) notes += target.name
            }
            // the folders the guest mounts: ".partition-old-<mount>" goes back to <root>/<mount>
            for (d in paths.dir.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(OLD_PREFIX) }) {
                val name = d.name.removePrefix(OLD_PREFIX)
                val mount = mountOf(name) ?: continue
                val target = File(paths.root, mount)
                // what is there now is kept too, so that the rollback itself can be undone
                val aside = File(paths.dir, ".rollback-new-$name")
                ImageStore.wipe(aside)
                val had = target.exists()
                if (had && !target.renameTo(aside)) throw IOException("cannot move the current /$mount aside")
                if (!d.renameTo(target)) {
                    if (had) runCatching { aside.renameTo(target) }
                    throw IOException("cannot put /$mount back")
                }
                notes += "/$mount"
            }
        }
        return notes
    }

    /** ".partition-old-system-product" was made from a mount point whose "/" is written as "-": the one the guest has wins. */
    private fun mountOf(sanitized: String): String? {
        val candidates = ArrayList<String>()
        candidates += sanitized
        for (i in sanitized.indices) if (sanitized[i] == '-') candidates += sanitized.replaceRange(i, i + 1, "/")
        return candidates.firstOrNull { File(paths.root, it).isDirectory }
    }

    private fun failure(t: Throwable): String = ctx.getString(R.string.vm_import_failed, t.userMessage(ctx))

    private companion object {
        val PERCENT = Regex("(\\d+)%")
    }
}

/**
 * The "Recovery & flash" sheet: two tabs over one glass surface. "刷入" lists what a picked package holds and flashes the
 * chosen partitions; "管理" shows what is flashed and offers the two rescue actions.
 *
 * @param onSettings called with the settings after "disable patches and Magisk" changed them, so that an open settings
 *   sheet does not write the old ones back on save
 */
@Composable
internal fun RecoveryBottomSheet(img: GuestImage, onDismiss: () -> Unit, onSettings: (VmSettings) -> Unit = {}) {
    val app = LocalContext.current.applicationContext as Application
    val model: RecoveryFlashModel = viewModel(
        key = "netvm-recovery-flash-${img.id}",
        factory = viewModelFactory { initializer<RecoveryFlashModel> { RecoveryFlashModel(app, img.id) } },
    )
    LaunchedEffect(img.id) { model.refresh() }
    val pick = rememberSingleFilePicker { model.pick(it) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { if (!model.busy) onDismiss() },
        sheetState = state,
        containerColor = Color.Transparent,
    ) {
        // the sheet itself is transparent, so that its corners are rounded: everything it shows sits on one opaque
        // surface, otherwise the settings page underneath reads through the glass
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).navigationBarsPadding(),
            shape = RoundedCornerShape(30.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.HealthAndSafety, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.netvm_flash_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(img.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (model.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                Spacer(Modifier.height(14.dp))
                SegmentedTabs(
                    selected = model.tab,
                    labels = listOf(stringResource(R.string.netvm_flash_tab_flash), stringResource(R.string.netvm_flash_tab_manage)),
                    enabled = !model.busy,
                    onSelect = model::selectTab,
                )
                Spacer(Modifier.height(14.dp))
                if (model.tab == 0) FlashTab(model) { pick.launch(arrayOf("*/*")) } else ManageTab(model, onSettings)
            }
        }
    }
}

/** The two tabs of the sheet: a KernelSU-style capsule with the active half lit. */
@Composable
private fun SegmentedTabs(selected: Int, labels: List<String>, enabled: Boolean, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.38f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f), shape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).clip(shape)
                    .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent)
                    .border(1.dp, if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else Color.Transparent, shape)
                    .clickable(enabled = enabled) { onSelect(i) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- 刷入

@Composable
private fun FlashTab(model: RecoveryFlashModel, pick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Button(
            onClick = pick,
            enabled = !model.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.netvm_flash_pick))
        }
        model.sourceName?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (model.parts.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.netvm_flash_parts, model.parts.size), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                TextButton(enabled = !model.busy, onClick = model::selectAll) { Text(stringResource(R.string.netvm_flash_select_all)) }
                TextButton(enabled = !model.busy, onClick = model::clearSelection) { Text(stringResource(R.string.netvm_flash_clear)) }
            }
            Spacer(Modifier.height(4.dp))
            for ((i, part) in model.parts.withIndex()) {
                PartitionRow(part, i in model.selected, !model.busy) { model.toggle(i) }
                Spacer(Modifier.height(6.dp))
            }
        }
        if (model.busy && model.step > 0) {
            Spacer(Modifier.height(8.dp))
            StepRow(model.step)
            Spacer(Modifier.height(8.dp))
            if (model.progress >= 0f) LinearProgressIndicator(progress = { model.progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            if (model.stepLine.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(model.stepLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        model.message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (model.outcomes.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            for (o in model.outcomes) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.28f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("${o.name} · ${sizeText(o.bytes)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("SHA-256 ${o.sha256.take(16)}…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(o.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = model::flash,
            enabled = !model.busy && model.selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.SystemUpdateAlt, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.netvm_flash_confirm))
        }
    }
}

@Composable
private fun PartitionRow(part: PartitionExtractor.Part, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.28f))
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(part.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("${part.label} · ${sizeText(part.size)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (part.needsSource) {
                Text(stringResource(R.string.netvm_flash_needs_source), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary)
            }
        }
        GlassPill(part.kind.name)
    }
}

/** 提取 → 块写入 → 生效: the step the flash is in is lit, the ones before it are done. */
@Composable
private fun StepRow(current: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in 1..3) {
            GlassPill(
                text = stringResource(when (n) {
                    1 -> R.string.netvm_flash_step_extract
                    2 -> R.string.netvm_flash_step_write
                    else -> R.string.netvm_flash_step_apply
                }),
                modifier = Modifier.weight(1f),
                tint = if (n <= current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------- 管理

@Composable
private fun ManageTab(model: RecoveryFlashModel, onSettings: (VmSettings) -> Unit) {
    var confirmRollback by remember { mutableStateOf(false) }
    var confirmDisable by remember { mutableStateOf(false) }
    val info = model.info

    Column(Modifier.fillMaxWidth()) {
        if (info == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            return@Column
        }
        if (info.running) {
            Text(stringResource(R.string.netvm_flash_running), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
        }
        GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Inventory, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.netvm_flash_current), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled = !model.busy, onClick = model::refresh) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.netvm_flash_refresh))
                    }
                }
                Spacer(Modifier.height(6.dp))
                InfoLine(stringResource(R.string.netvm_flash_system), info.system.ifEmpty { stringResource(R.string.netvm_flash_unknown) })
                InfoLine(stringResource(R.string.netvm_flash_magisk), info.magisk ?: stringResource(R.string.netvm_flash_magisk_none))
                InfoLine(stringResource(R.string.netvm_flash_root), info.rootMethod.name)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.netvm_flash_patches), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for ((label, on) in info.patches) {
                    InfoLine(stringResource(label), stringResource(if (on) R.string.netvm_flash_on else R.string.netvm_flash_off))
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.netvm_flash_images), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    info.images.joinToString(", ").ifEmpty { stringResource(R.string.netvm_flash_images_none) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.netvm_flash_rescue), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (info.rollbacks.isEmpty()) stringResource(R.string.netvm_flash_rollback_hint_none)
                    else stringResource(R.string.netvm_flash_rollback_hint, info.rollbacks.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { confirmRollback = true },
                    enabled = !model.busy && !info.running && info.rollbacks.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.netvm_flash_rollback))
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { confirmDisable = true },
                    enabled = !model.busy,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.netvm_flash_disable))
                }
                Text(stringResource(R.string.netvm_flash_disable_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        model.message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (confirmRollback) {
        AlertDialog(
            onDismissRequest = { confirmRollback = false },
            title = { Text(stringResource(R.string.netvm_flash_rollback)) },
            text = { Text(stringResource(R.string.netvm_flash_rollback_confirm)) },
            dismissButton = { TextButton(onClick = { confirmRollback = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = { confirmRollback = false; model.rollback() }) { Text(stringResource(R.string.netvm_flash_rollback)) } },
        )
    }
    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text(stringResource(R.string.netvm_flash_disable)) },
            text = { Text(stringResource(R.string.netvm_flash_disable_confirm)) },
            dismissButton = { TextButton(onClick = { confirmDisable = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = { confirmDisable = false; model.disablePatchesAndMagisk(onSettings) }) { Text(stringResource(R.string.netvm_flash_disable)) } },
        )
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private fun sizeText(bytes: Long): String = when {
    bytes < 0 -> "?"
    bytes >= 1L shl 30 -> String.format("%.2f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "${bytes / (1L shl 20)} MB"
    else -> "$bytes B"
}

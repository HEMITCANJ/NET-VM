/* NETVM addition, 2026-12-12: ROM Market placeholder + offline archive inspector (README and preview detection). GPL-3.0. */
package app.aemu.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aemu.AppPrefs
import app.aemu.R
import app.aemu.catalog.RomArchive
import app.aemu.catalog.RomArchiveInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** One link the release will fill in later (`assets/rom-market.json`). */
private data class MarketLink(val name: String, val android: String, val tag: String, val url: String, val note: String)

class RomMarketActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppPrefs.wrap(base))
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { AemuTheme { NetVmBackdrop(Modifier.fillMaxSize()) { MarketScreen(::finish) } } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MarketScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<MarketLink>>(emptyList()) }
    var inspecting by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<RomArchiveInfo?>(null) }
    var archive by remember { mutableStateOf<File?>(null) }
    var previews by remember { mutableStateOf<List<File>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf<Pair<String, File>?>(null) }

    LaunchedEffect(Unit) { entries = withContext(Dispatchers.IO) { loadMarketLinks(ctx) } }

    val pick = rememberSingleFilePicker { uri ->
        if (uri != null) {
            inspecting = true
            info = null
            previews = emptyList()
            message = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = localCopy(ctx, uri, copied) ?: error(ctx.getString(R.string.netvm_market_need_file))
                        // only the app's own copies are remembered (and cleaned up); a file: URI is the user's file
                        if (uri.scheme != "file") copied = uri.toString() to file
                        val inspected = RomArchive.inspect(file)
                        val out = File(ctx.cacheDir, "rom-previews").apply { deleteRecursively(); mkdirs() }
                        val extracted = inspected.previewEntries.mapNotNull { entry ->
                            RomArchive.extractPreview(file, entry, out)
                        }
                        Triple(file, inspected, extracted)
                    }
                }
                inspecting = false
                result.onSuccess { (file, inspected, extracted) ->
                    archive = file
                    info = inspected
                    previews = extracted
                    if (inspected.entryCount == 0) message = ctx.getString(R.string.netvm_market_not_zip)
                }.onFailure { message = it.message ?: ctx.getString(R.string.netvm_market_not_zip) }
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.netvm_market_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                MarketHero(
                    onCatalog = { ctx.startActivity(Intent(ctx, RomCatalogActivity::class.java)) },
                )
            }
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                                    .background(Brush.linearGradient(listOf(NetVmGreen, NetVmBlue))),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.netvm_market_inspect_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(stringResource(R.string.netvm_market_inspect_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(enabled = !inspecting, onClick = { pick.launch(arrayOf("*/*")) }) {
                                if (inspecting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                else Icon(Icons.Rounded.UploadFile, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(if (inspecting) R.string.netvm_market_inspecting else R.string.netvm_market_choose))
                            }
                            archive?.let { file ->
                                TextButton(onClick = {
                                    ctx.startActivity(Intent(ctx, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        .putExtra(EXTRA_IMPORT, file.absolutePath)
                                        .putExtra(EXTRA_IMPORT_DELETE, file.parentFile == ctx.cacheDir))
                                }) { Text(stringResource(R.string.netvm_market_add_library)) }
                            }
                        }
                        message?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            info?.let { inspected ->
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
                        Column {
                            Text(
                                inspected.title ?: archive?.name ?: stringResource(R.string.netvm_market_archive),
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                stringResource(R.string.netvm_market_archive_stats, inspected.entryCount),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            inspected.readme?.let { text ->
                                Spacer(Modifier.height(12.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Article, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(inspected.readmeName ?: "README", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                GlassSurface(cornerRadius = 16.dp, alpha = 0.06f, contentPadding = PaddingValues(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                                    )
                                }
                            }
                            if (previews.isNotEmpty()) {
                                Spacer(Modifier.height(14.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Photo, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.netvm_market_previews, previews.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (file in previews) {
                                        PreviewThumb(file)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    Text(stringResource(R.string.netvm_market_links), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    GlassPill(stringResource(if (entries.isEmpty()) R.string.netvm_market_soon else R.string.netvm_market_count, entries.size))
                }
            }
            if (entries.isEmpty()) {
                item { MarketEmpty() }
            } else {
                // a store shelf: two tiles per row, an odd last one keeps its place on the left
                items(entries.chunked(2)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        for (link in row) {
                            MarketTile(link, Modifier.weight(1f)) { if (link.url.startsWith("http")) openBrowser(ctx, link.url) }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            item {
                TextButton(onClick = { ctx.startActivity(Intent(ctx, RomCatalogActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Storefront, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.netvm_market_catalog))
                }
            }
        }
    }
}

/** One ROM of the shelf: its icon tile, name, Android version and tag, a short note and the download action. */
@Composable
private fun MarketTile(link: MarketLink, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    GlassCard(modifier = modifier, cornerRadius = 20.dp, contentPadding = PaddingValues(14.dp), onClick = onOpen) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier.size(52.dp).clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(NetVmGreen, NetVmBlue, NetVmViolet))),
                contentAlignment = Alignment.Center,
            ) {
                Text(link.name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
            }
            Spacer(Modifier.height(10.dp))
            Text(link.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val meta = listOf(link.android, link.tag).filter { it.isNotBlank() }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (link.note.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(link.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Download, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.netvm_market_download), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.weight(1f))
                Icon(Icons.Rounded.OpenInNew, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Nothing in rom-market.json yet: the shelf is shown with empty places, so it reads as a store that is still stocking up. */
@Composable
private fun MarketEmpty() {
    Column(Modifier.fillMaxWidth()) {
        GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Storefront, null, tint = MaterialTheme.colorScheme.primary) }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.netvm_market_none), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.netvm_market_none_sub), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(2) { PlaceholderTile(Modifier.weight(1f)) }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(2) { PlaceholderTile(Modifier.weight(1f)) }
        }
    }
}

/** An empty place on the shelf: the shape of a ROM tile, nothing in it. */
@Composable
private fun PlaceholderTile(modifier: Modifier = Modifier) {
    GlassCard(modifier = modifier, cornerRadius = 20.dp, alpha = 0.04f, contentPadding = PaddingValues(14.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)))
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.30f)))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.6f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.22f)))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.8f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.18f)))
        }
    }
}

@Composable
private fun MarketHero(onCatalog: () -> Unit) {
    GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(NetVmGreen, NetVmBlue, NetVmViolet))),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Storefront, null, tint = Color.White) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.netvm_market_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.netvm_market_tagline), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                GlassPill(stringResource(R.string.netvm_market_soon))
            }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.netvm_market_hero_sub), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(14.dp))
            Button(onClick = onCatalog) {
                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.netvm_market_catalog))
            }
        }
    }
}

@Composable
private fun PreviewThumb(file: File) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    // decoded at the size it is drawn at: a 4K screenshot shown in a 150 dp box would otherwise cost tens of megabytes
    val target = with(density) { 150.dp.roundToPx() }
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, file.path, target) {
        value = withContext(Dispatchers.IO) { decodeScaled(file, target) }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bmp.asImageBitmap(),
            contentDescription = file.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 150.dp, height = 210.dp).clip(RoundedCornerShape(16.dp)),
        )
    } else {
        Box(
            Modifier.size(width = 150.dp, height = 210.dp).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
    }
}

/** The image at [file], downsampled so that its shorter side is still at least [target] pixels; null when it is no image. */
private fun decodeScaled(file: File, target: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
    return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Reads the placeholder manifest; an absent or broken file just means "no links yet". */
private fun loadMarketLinks(ctx: Context): List<MarketLink> = runCatching {
    val text = ctx.assets.open("rom-market.json").bufferedReader().use { it.readText() }
    val array = JSONObject(text).optJSONArray("entries") ?: return emptyList()
    (0 until array.length()).mapNotNull { i ->
        val o = array.optJSONObject(i) ?: return@mapNotNull null
        val url = o.optString("url").trim()
        MarketLink(
            name = o.optString("name").trim().ifEmpty { url.substringAfterLast('/') },
            android = o.optString("android").trim(),
            tag = o.optString("tag").trim(),
            url = url,
            note = o.optString("note").trim(),
        ).takeIf { it.url.isNotEmpty() }
    }
}.getOrDefault(emptyList())

/**
 * A real file for ZipFile: the picked file itself, or a copy of a content:// document in the cache. [cached] is the
 * (uri, file) pair of the previous copy: the same document is not copied twice, a different one replaces it. Throws when
 * the cache cannot hold the archive.
 */
private fun localCopy(ctx: Context, uri: Uri, cached: Pair<String, File>?): File? {
    if (uri.scheme == "file") return uri.path?.let(::File)?.takeIf { it.isFile && it.canRead() }
    val key = uri.toString()
    if (cached != null && cached.first == key && cached.second.length() > 0) return cached.second
    cached?.second?.delete()
    val (displayName, size) = documentInfo(ctx, uri)
    val name = displayName?.map { if (it.isLetterOrDigit() || it in "._-") it else '_' }?.joinToString("")?.takeIf { it.isNotBlank() } ?: "rom.zip"
    val out = File(ctx.cacheDir, "inspect-$name")
    if (size > 0) {
        val free = ctx.cacheDir.usableSpace
        if (free < size + CACHE_HEADROOM) error(ctx.getString(R.string.netvm_market_no_space, size / (1024 * 1024), free / (1024 * 1024)))
    }
    val input = ctx.contentResolver.openInputStream(uri) ?: return null
    input.use { source -> out.outputStream().use { sink -> source.copyTo(sink, 256 * 1024) } }
    return out.takeIf { it.length() > 0 }
}

/** Room left in the cache next to a copy, so that inspecting it (the extracted previews) does not run out of space. */
private const val CACHE_HEADROOM = 64L * 1024 * 1024

/** The provider's name and size for a content:// document; (null, 0) when it does not say. */
private fun documentInfo(ctx: Context, uri: Uri): Pair<String?, Long> = runCatching {
    ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        val name = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) }
        val size = c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getLong(it) } ?: 0L
        name to size
    }
}.getOrNull() ?: (null to 0L)

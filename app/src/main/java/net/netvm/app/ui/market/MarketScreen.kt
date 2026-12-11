package net.netvm.app.ui.market

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.netvm.app.core.market.RomDetail
import net.netvm.app.core.market.RomEntry
import net.netvm.app.core.market.RomMarket
import net.netvm.app.core.market.TextFetcher
import net.netvm.app.ui.components.GlassSurface
import net.netvm.app.ui.theme.GlassStyle
import net.netvm.app.ui.theme.NetVmPalette
import java.net.HttpURLConnection
import java.net.URL

/** What the market screen shows. */
sealed interface MarketUiState {
    data object Loading : MarketUiState

    data class Loaded(
        val entries: List<RomEntry>,
        /** Per-ROM detail, filled in as each page is fetched. */
        val details: Map<String, RomDetail> = emptyMap(),
        val message: String? = null,
    ) : MarketUiState

    data class Failed(val message: String) : MarketUiState
}

/** Plain-HTTP text fetcher; the market only ever reads README files. */
class UrlTextFetcher : TextFetcher {
    override suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${connection.responseCode}")
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * ROM market.
 *
 * The catalog is a **placeholder** in this release — the download links are added as they become
 * available — but the parts that make a market page useful are real: for every listed ROM the
 * README is fetched, its introduction parsed, and preview images auto-detected from markdown,
 * HTML `<img>` tags and relative paths alike.
 */
class MarketViewModel : ViewModel() {

    private val _state = MutableStateFlow<MarketUiState>(MarketUiState.Loading)
    val state: StateFlow<MarketUiState> = _state.asStateFlow()

    private val market = RomMarket(fetcher = UrlTextFetcher(), entries = emptyList())

    init {
        refresh()
    }

    /** Re-reads the catalog. Kept public so a future release can refresh it from a feed. */
    fun refresh() {
        viewModelScope.launch {
            _state.value = MarketUiState.Loading
            val entries = market.catalog()
            if (entries.isEmpty()) {
                _state.value = MarketUiState.Loaded(
                    entries = emptyList(),
                    message = "The ROM market opens once the download links are published. " +
                        "Every ROM here will show its README and preview images automatically.",
                )
                return@launch
            }
            _state.value = MarketUiState.Loaded(entries = entries)
            entries.forEach { entry -> loadDetail(entry) }
        }
    }

    private suspend fun loadDetail(entry: RomEntry) {
        val detail = runCatching { market.detail(entry) }.getOrNull() ?: return
        val current = _state.value as? MarketUiState.Loaded ?: return
        _state.value = current.copy(details = current.details + (entry.id to detail))
    }
}

fun marketViewModelFactory(): ViewModelProvider.Factory =
    object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MarketViewModel() as T
    }

@Composable
fun MarketScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MarketViewModel = viewModel(factory = marketViewModelFactory()),
) {
    val state by viewModel.state.collectAsState()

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
                text = "ROM market",
                style = MaterialTheme.typography.headlineSmall,
                color = NetVmPalette.TextPrimary,
            )
        }

        when (val s = state) {
            MarketUiState.Loading -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "Loading the market…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.TextSecondary,
                )
            }

            is MarketUiState.Failed -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = s.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.Danger,
                    textAlign = TextAlign.Center,
                )
            }

            is MarketUiState.Loaded -> if (s.entries.isEmpty()) {
                Placeholder(message = s.message)
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 20.dp,
                        vertical = 8.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(s.entries, key = { it.id }) { entry ->
                        RomCard(entry = entry, detail = s.details[entry.id])
                    }
                }
            }
        }
    }
}

@Composable
private fun Placeholder(message: String?) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Coming soon",
            style = MaterialTheme.typography.headlineSmall,
            color = NetVmPalette.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = message ?: "No ROMs listed yet.",
            style = MaterialTheme.typography.bodyMedium,
            color = NetVmPalette.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RomCard(entry: RomEntry, detail: RomDetail?) {
    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleMedium,
                color = NetVmPalette.TextPrimary,
            )
            val subtitle = listOfNotNull(
                entry.version,
                entry.androidVersion?.let { "Android $it" },
                entry.author,
            ).joinToString(" · ").ifBlank { entry.id }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = NetVmPalette.TextTertiary,
            )

            detail?.readme?.let { readme ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = readme.markdown.lineSequence()
                        .first { it.isNotBlank() && !it.startsWith("#") }
                        .take(240),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NetVmPalette.TextSecondary,
                )
            }

            val previews = detail?.previewImages.orEmpty()
            if (previews.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    previews.take(3).forEach { url ->
                        AsyncImage(
                            model = url,
                            contentDescription = detail?.readme?.previews
                                ?.firstOrNull { it.url == url }?.altText ?: "preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(96.dp)
                                .height(64.dp),
                        )
                    }
                }
            }

            detail?.warnings?.forEach { warning ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = warning,
                    style = MaterialTheme.typography.labelSmall,
                    color = NetVmPalette.Warning,
                )
            }
        }
    }
}

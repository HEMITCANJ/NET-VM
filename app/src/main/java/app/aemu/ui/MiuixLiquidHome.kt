/* NETVM addition, 2026-12-12: the Miuix (KernelSU-style) + liquid glass home skeleton: aurora backdrop, top bar, two glass groups. Static UI for review; wiring comes next. GPL-3.0; see LICENSE. */
package app.aemu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The home screen: the aurora backdrop, the top bar and two glass groups - the machines, then the actions.
 *
 * Static for now: the texts are literals and nothing is wired, until the screen is connected to the library and the
 * strings move into the resources.
 */
@Composable
internal fun MiuixLiquidHome() {
    NetVmBackdrop(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("NETVM", fontWeight = FontWeight.Bold) },
                    navigationIcon = { GlassIcon(Icons.Rounded.Menu, "菜单") },
                    actions = { GlassIcon(Icons.Rounded.Settings, "设置") },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
            },
        ) { pad ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GroupCaption("我的虚拟机")
                GlassGroup {
                    MiuixRow(
                        icon = Icons.Rounded.PhoneAndroid,
                        tint = MaterialTheme.colorScheme.primary,
                        title = "LineageOS 9",
                        subtitle = "Android 9 · 共享内核",
                        showDivider = false,
                    )
                    MiuixRow(
                        icon = Icons.Rounded.PhoneAndroid,
                        tint = MaterialTheme.colorScheme.primary,
                        title = "AOSP 17",
                        subtitle = "Android 17 · AEMU 虚拟硬件",
                    )
                }
                Spacer(Modifier.height(6.dp))
                GroupCaption("功能")
                GlassGroup {
                    MiuixRow(
                        icon = Icons.Rounded.Storefront,
                        tint = NetVmBlue,
                        title = "ROM 市场",
                        subtitle = "浏览并下载适配的 ROM 包",
                        showDivider = false,
                    )
                    MiuixRow(
                        icon = Icons.Rounded.HealthAndSafety,
                        tint = NetVmGreen,
                        title = "Recovery 刷入",
                        subtitle = "刷入 TWRP / OrangeFox 并直接启动",
                    )
                    MiuixRow(
                        icon = Icons.Rounded.SystemUpdateAlt,
                        tint = NetVmViolet,
                        title = "导入分区",
                        subtitle = "从 zip / payload.bin 里挑分区写入虚拟机",
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** An icon of the top bar on its own round piece of glass. */
@Composable
private fun GlassIcon(icon: ImageVector, contentDescription: String) {
    GlassSurface(
        modifier = Modifier.size(38.dp),
        cornerRadius = 19.dp,
        alpha = 0.12f,
        borderAlpha = 0.26f,
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp).align(Alignment.Center),
        )
    }
}

/** A [KsuGroup] on liquid glass: the group keeps the hairlines and the rows, the glass adds the frosted fill, the rim and the shadow. */
@Composable
private fun GlassGroup(content: @Composable ColumnScope.() -> Unit) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        alpha = 0.10f,
        borderAlpha = 0.22f,
    ) {
        KsuGroup(content = content)
    }
}

/**
 * One row of a group: a tinted icon tile, the title with its grey subtitle, and an arrow on the right.
 *
 * [KsuListItem] has no leading slot, so the whole row is its content: the hairline and the padding come from
 * [KsuListItem], the icon tile is drawn here.
 */
@Composable
private fun MiuixRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    showDivider: Boolean = true,
) {
    KsuListItem(title = null, description = null, showDivider = showDivider, trailing = {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Rounded.ChevronRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    })
}

/** The small label above a group, the way KernelSU's settings pages name their sections. */
@Composable
private fun GroupCaption(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp),
    )
}

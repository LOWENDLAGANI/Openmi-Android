package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.WhatsNewCatalog
import com.minetallest.openmi.data.WhatsNewCategory
import com.minetallest.openmi.data.WhatsNewItem
import com.minetallest.openmi.data.WhatsNewRelease

@Composable
fun WhatsNewSheet(
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val close = LocalSheetClose.current
    val release = remember { WhatsNewCatalog.releaseForVersion(BuildConfig.VERSION_NAME) }
    val earlier = remember { WhatsNewCatalog.earlierReleases(BuildConfig.VERSION_NAME) }
    var showEarlier by remember { mutableStateOf(false) }

    // Hero Header
    val (heroBg, heroFg) = tonal(cs.primary)
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = heroBg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .background(heroFg.copy(alpha = 0.16f), MaterialShapes.SoftBurst.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Sym.NewReleases,
                    contentDescription = null,
                    tint = heroFg,
                    modifier = Modifier.size(26.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "What's New",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = heroFg,
                    )
                    Surface(
                        shape = CircleShape,
                        color = heroFg.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = "v${release.version}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = heroFg,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = release.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = heroFg.copy(alpha = 0.92f),
                )
                if (release.subtitle.isNotBlank()) {
                    Text(
                        text = release.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = heroFg.copy(alpha = 0.78f),
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    // Current Release Highlights
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        release.items.forEach { item ->
            WhatsNewItemCard(item = item)
        }
    }

    // Optional Earlier Releases accordion
    if (earlier.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .springClick(RoundedCornerShape(20.dp)) { showEarlier = !showEarlier },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Sym.History,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Earlier releases (${earlier.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (showEarlier) Sym.ExpandLess else Sym.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                )
            }
        }

        AnimatedVisibility(
            visible = showEarlier,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                earlier.forEach { past ->
                    EarlierReleaseCard(release = past)
                }
            }
        }
    }

    Spacer(Modifier.height(18.dp))

    CtaButton(
        text = "Got it",
        icon = Sym.Check,
        onClick = { close() },
    )
    Spacer(Modifier.height(8.dp))
    CtaButton(
        text = "Full Changelog on GitHub",
        icon = Sym.OpenInNew,
        tonal = true,
        onClick = {
            onOpenUrl("https://github.com/${BuildConfig.GITHUB_REPO}/releases")
            close()
        },
    )
}

@Composable
private fun WhatsNewItemCard(item: WhatsNewItem) {
    val cs = MaterialTheme.colorScheme
    val accent = whatsNewAccent(item.category, cs)
    val (tileBg, tileFg) = tonal(accent)

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(tileBg, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = whatsNewIcon(item.iconKey),
                    contentDescription = null,
                    tint = tileFg,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = CircleShape,
                        color = tileBg,
                    ) {
                        Text(
                            text = item.category.label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tileFg,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EarlierReleaseCard(release: WhatsNewRelease) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = cs.secondaryContainer,
                ) {
                    Text(
                        text = "v${release.version}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = release.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                )
            }
            release.items.forEach { item ->
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(cs.primary),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurface,
                        )
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun whatsNewAccent(category: WhatsNewCategory, cs: ColorScheme): Color = when (category) {
    WhatsNewCategory.NEW -> cs.primary
    WhatsNewCategory.IMPROVED -> Safe
    WhatsNewCategory.FIXED -> cs.tertiary
}

private fun whatsNewIcon(key: String): ImageVector = when (key) {
    "key" -> Sym.Key
    "layers" -> Sym.Layers
    "agent" -> Sym.SmartToy
    "tune" -> Sym.Tune
    "remote" -> Sym.Computer
    "upload" -> Sym.Upload
    "bug" -> Sym.BugReport
    "shield" -> Sym.Shield
    "update" -> Sym.SystemUpdate
    "bolt" -> Sym.Bolt
    "terminal" -> Sym.Terminal
    "compact" -> Sym.Compress
    else -> Sym.AutoAwesome
}

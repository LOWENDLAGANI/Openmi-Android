package com.minetallest.openmi.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Sym.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.weight(1f))
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ==================== Appearance (Orion-Store Expressive) ====================
            SectionTitle("Appearance", subtitle = "Material 3 Expressive themes, palettes & motion")

            // Theme Mode segmented row
            val themes = listOf("system" to "Auto", "light" to "Light", "dusk" to "Dusk", "dark" to "Dark", "oled" to "OLED")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                themes.forEachIndexed { idx, (id, label) ->
                    val active = (id == "oled" && s.isOled) || (id != "oled" && !s.isOled && s.theme == id)
                    Surface(
                        onClick = {
                            vm.updateSettings {
                                if (id == "oled") it.copy(theme = "dark", isOled = true)
                                else it.copy(theme = id, isOled = false)
                            }
                        },
                        shape = rowShape(idx, themes.size),
                        color = if (active) cs.primaryContainer else cs.surfaceContainerHigh,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }

            // Horizontal 14 Tuned Orion Palettes + Custom Palettes + Palette Maker
            val allPalettes = remember(s.customPalettes) {
                PALETTES + s.customPalettes.map { customScheme(it) }
            }
            val effectiveTheme = if (s.isOled) "oled" else if (s.theme == "system") "dark" else s.theme

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Palette Maker shortcut card
                Surface(
                    onClick = { vm.showPaletteMaker = true },
                    shape = RoundedCornerShape(18.dp),
                    color = cs.secondaryContainer,
                ) {
                    Column(
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Sym.Add, null, tint = cs.onSecondaryContainer)
                        Text("Maker", style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer)
                    }
                }

                allPalettes.forEach { pal ->
                    val preview = pal.scheme(effectiveTheme)
                    val selected = !s.materialYouEnabled && s.palette == pal.id
                    Surface(
                        onClick = { vm.updateSettings { it.copy(palette = pal.id, materialYouEnabled = false) } },
                        shape = RoundedCornerShape(18.dp),
                        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, cs.primary) else null,
                    ) {
                        Column(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(16.dp).clip(CircleShape).background(preview.primary))
                                Box(Modifier.size(16.dp).clip(CircleShape).background(preview.tertiary))
                            }
                            Text(
                                pal.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
                                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                            )
                        }
                    }
                }
            }

            Column {
                val count = if (Build.VERSION.SDK_INT >= 31) 4 else 3
                var idx = 0
                if (Build.VERSION.SDK_INT >= 31) {
                    SettingRow(
                        i = idx++, n = count,
                        icon = Sym.Palette, iconColor = cs.primary,
                        title = "Material You (Dynamic Color)",
                        subtitle = "Follow wallpaper colors on Android 12+",
                        trailing = {
                            Switch(
                                checked = s.materialYouEnabled,
                                onCheckedChange = { on -> vm.updateSettings { it.copy(materialYouEnabled = on) } },
                            )
                        },
                    )
                }
                SettingRow(
                    i = idx++, n = count,
                    icon = Sym.FontDownload, iconColor = cs.tertiary,
                    title = "App Font",
                    subtitle = OPENMI_FONTS.firstOrNull { it.first == s.appFont }?.second ?: "System Default",
                    onClick = {
                        val currIdx = OPENMI_FONTS.indexOfFirst { it.first == s.appFont }.coerceAtLeast(0)
                        val next = OPENMI_FONTS[(currIdx + 1) % OPENMI_FONTS.size]
                        vm.updateSettings { it.copy(appFont = next.first) }
                        vm.showToast("Font: ${next.second}")
                    },
                )
                SettingRow(
                    i = idx++, n = count,
                    icon = Sym.ViewAgenda, iconColor = cs.secondary,
                    title = "Navigation Dock Style",
                    subtitle = when (s.navDock) {
                        "labels" -> "Floating Dock with Labels"
                        "bar" -> "Classic Bottom Bar"
                        else -> "Expressive Floating Pill"
                    },
                    onClick = {
                        val next = when (s.navDock) {
                            "pill" -> "labels"
                            "labels" -> "bar"
                            else -> "pill"
                        }
                        vm.updateSettings { it.copy(navDock = next) }
                    },
                )
                SettingRow(
                    i = idx, n = count,
                    icon = Sym.MotionPhotosOff, iconColor = Caution,
                    title = "Disable Animations",
                    subtitle = "Swap expressive springs for instant transitions",
                    trailing = {
                        Switch(
                            checked = s.disableAnimations,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(disableAnimations = on) } },
                        )
                    },
                )
            }

            // ==================== Embedded Termux ====================
            SectionTitle("Embedded Termux", subtitle = "Package com.minetallest.openmi")
            Column {
                SettingRow(
                    i = 0, n = 3,
                    icon = Sym.Bolt, iconColor = Safe,
                    title = "Keep CPU Awake (WakeLock)",
                    subtitle = "Prevent Android from sleeping long builds & servers",
                    trailing = {
                        Switch(
                            checked = s.terminalKeepAwake,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(terminalKeepAwake = on) } },
                        )
                    },
                )
                SettingRow(
                    i = 1, n = 3,
                    icon = Sym.Download, iconColor = cs.primary,
                    title = "Install / Update Termux Bootstrap",
                    subtitle = "Arch: ${vm.paths.termuxArch} · ${if (vm.paths.isBootstrapInstalled) "Installed" else "Not installed"}",
                    onClick = { vm.installBootstrap() },
                )
                SettingRow(
                    i = 2, n = 3,
                    icon = Sym.RestartAlt, iconColor = cs.error,
                    title = "Reset Termux Prefix",
                    subtitle = "Wipes \$PREFIX (/usr) while keeping \$HOME/projects",
                    onClick = { vm.resetBootstrap() },
                )
            }

            // ==================== AI & Account ====================
            SectionTitle("AI & Account")
            Column {
                SettingRow(
                    i = 0, n = 3,
                    icon = Sym.Key, iconColor = cs.tertiary,
                    title = "Custom & BYOK AI Providers",
                    subtitle = "${vm.userProviders.size} saved provider(s)",
                    onClick = { vm.showByokSheet = true },
                )
                SettingRow(
                    i = 1, n = 3,
                    icon = Sym.AccountBalanceWallet, iconColor = Safe,
                    title = "Tokens & SociaBuzz Bundles",
                    subtitle = "Plan: ${vm.credits.plan.uppercase()} · Manage bundles",
                    onClick = { vm.overlay = OverlayScreen.PLANS },
                )
                SettingRow(
                    i = 2, n = 3,
                    icon = Sym.Person, iconColor = cs.error,
                    title = "Sign Out",
                    subtitle = session.email.ifBlank { session.userId },
                    onClick = { vm.signOut() },
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

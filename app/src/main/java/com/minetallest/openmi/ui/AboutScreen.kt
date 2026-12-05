package com.minetallest.openmi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.formatTokens

@Composable
fun AboutScreen(
    vm: MainViewModel,
    bottomPadding: Dp,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val session by vm.session.collectAsState()
    var tapCount by remember { mutableIntStateOf(0) }
    var showPassphraseDialog by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = bottomPadding + 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Orion-Style Expressive Hero Card (tap 5x to open Admin Passphrase unlock if needed)
        Surface(
            onClick = {
                tapCount++
                if (tapCount >= 5) {
                    tapCount = 0
                    if (vm.hasAdminAccess) {
                        vm.loadAdminAll()
                        vm.overlay = OverlayScreen.ADMIN
                    } else {
                        showPassphraseDialog = true
                    }
                }
            },
            shape = RoundedCornerShape(28.dp),
            color = cs.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MorphBlob(
                    shapes = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst, MaterialShapes.Flower),
                    index = tapCount,
                    size = 82.dp,
                    color = cs.surface.copy(alpha = 0.25f),
                ) {
                    Icon(Sym.Terminal, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(38.dp))
                }
                Text("Openmi", style = MaterialTheme.typography.headlineLargeEmphasized, color = cs.onPrimaryContainer)
                Text(
                    "v${BuildConfig.VERSION_NAME} · ${BuildConfig.APPLICATION_ID} · ${vm.paths.termuxArch}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                )
                Surface(shape = CircleShape, color = cs.surface.copy(alpha = 0.22f)) {
                    Text(
                        "Material 3 Expressive · Embedded Termux · GPL-3.0",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }

        // ==================== Admin Panel inside About Screen ====================
        if (vm.hasAdminAccess) {
            Surface(
                onClick = {
                    vm.loadAdminAll()
                    vm.overlay = OverlayScreen.ADMIN
                },
                shape = RoundedCornerShape(24.dp),
                color = cs.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    TonalIcon(Sym.AdminPanelSettings, cs.tertiary, size = 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text("Admin Panel", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onTertiaryContainer)
                        Text(
                            "Users, manual token grants, plans, AI providers & announcements",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onTertiaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Icon(Sym.ChevronRight, null, tint = cs.onTertiaryContainer)
                }
            }
        }

        // Account & Quick Navigation
        SectionTitle("Account & Controls")
        Column {
            val totalRows = if (vm.hasAdminAccess) 3 else 4
            var idx = 0
            SettingRow(
                i = idx++, n = totalRows,
                icon = Sym.AccountBalanceWallet, iconColor = Safe,
                title = "Tokens & SociaBuzz Bundles",
                subtitle = "${formatTokens(vm.credits.totalAvailableUnits)} available · Plan: ${vm.credits.plan.uppercase()}",
                onClick = { vm.overlay = OverlayScreen.PLANS },
            )
            SettingRow(
                i = idx++, n = totalRows,
                icon = Sym.Settings, iconColor = cs.primary,
                title = "Appearance & Terminal Settings",
                subtitle = "14 Orion palettes, Palette Maker, OLED, fonts & Termux",
                onClick = { vm.overlay = OverlayScreen.SETTINGS },
            )
            SettingRow(
                i = idx++, n = totalRows,
                icon = Sym.Person, iconColor = cs.secondary,
                title = session.email.ifBlank { "Signed-in Account" },
                subtitle = "Connected to Openmi Cloud (${vm.api.baseUrl.removePrefix("https://")})",
                onClick = { vm.refreshAccountData() },
            )
            if (!vm.hasAdminAccess) {
                SettingRow(
                    i = idx, n = totalRows,
                    icon = Sym.AdminPanelSettings, iconColor = cs.tertiary,
                    title = "Admin Portal",
                    subtitle = "Unlock with administrator account or operator passphrase",
                    onClick = { showPassphraseDialog = true },
                )
            }
        }

        // Open Source Credits & Licenses (GPL-3.0)
        SectionTitle("Open Source & Credits", subtitle = "Openmi is licensed under GNU GPL-3.0")
        Column {
            SettingRow(
                i = 0, n = 3,
                icon = Sym.Palette, iconColor = cs.primary,
                title = "Orion-Store Design System",
                subtitle = "Material 3 Expressive themes, palettes, motion & symbols by RookieEnough (GPL-3.0)",
                onClick = { onLaunchCustomTab("https://github.com/RookieEnough/Orion-Store") },
            )
            SettingRow(
                i = 1, n = 3,
                icon = Sym.Terminal, iconColor = Safe,
                title = "Termux Terminal Emulator",
                subtitle = "Embedded PTY terminal-emulator & terminal-view by Termux (GPL-3.0)",
                onClick = { onLaunchCustomTab("https://github.com/termux/termux-app") },
            )
            SettingRow(
                i = 2, n = 3,
                icon = Sym.BrandGitHub, iconColor = cs.secondary,
                title = "Openmi Source Code",
                subtitle = "github.com/LOWENDLAGANI/Openmi-Android",
                onClick = { onLaunchCustomTab("https://github.com/LOWENDLAGANI/Openmi-Android") },
            )
        }
    }

    if (showPassphraseDialog) {
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPassphraseDialog = false },
            icon = { Icon(Sym.AdminPanelSettings, null) },
            title = { Text("Admin Access") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter your Openmi operator ADMIN_PASSPHRASE (or sign in with an admin account).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("Admin Passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPassphraseDialog = false
                        vm.unlockAdminWithPassphrase(pass)
                        vm.overlay = OverlayScreen.ADMIN
                    },
                    enabled = pass.isNotBlank(),
                ) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { showPassphraseDialog = false }) { Text("Cancel") }
            },
        )
    }
}

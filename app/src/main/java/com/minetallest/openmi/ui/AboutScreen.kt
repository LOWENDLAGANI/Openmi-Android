package com.minetallest.openmi.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.formatTokens
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AboutScreen(
    vm: MainViewModel,
    bottomPadding: Dp,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val session by vm.session.collectAsState()
    var flipped by remember { mutableStateOf(false) }
    var tapCount by remember { mutableIntStateOf(0) }
    var showPassphraseDialog by remember { mutableStateOf(false) }

    LaunchedEffect(flipped) {
        if (flipped) {
            delay(5000)
            flipped = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp, bottom = bottomPadding + 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Orion-Store 3D Flippable Hero Coin with spinning SoftBurst halo + orbiting tonal badges
        Column(
            Modifier.fillMaxWidth().reveal(0),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            OpenmiHeroCoin(
                flipped = flipped,
                hasAdmin = vm.hasAdminAccess,
                onTap = {
                    if (flipped) {
                        vm.haptic(H.MEDIUM)
                        if (vm.hasAdminAccess) {
                            vm.loadAdminAll()
                            vm.overlay = OverlayScreen.ADMIN
                        } else {
                            tapCount++
                            if (tapCount >= 2) {
                                tapCount = 0
                                showPassphraseDialog = true
                            } else {
                                vm.showToast("Tap once more on the back to unlock Admin Portal")
                            }
                        }
                    } else {
                        vm.haptic(H.LIGHT)
                        flipped = true
                    }
                },
            )
            Text("Openmi", style = MaterialTheme.typography.displaySmallEmphasized, color = cs.onSurface)
            Text(
                if (flipped) "Tap again for Admin Portal" else "Tap the coin to flip it",
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
            )
            Text(
                "v${BuildConfig.VERSION_NAME} · ${BuildConfig.APPLICATION_ID} · ${vm.paths.termuxArch}",
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        // Animated Token & Plan Hero Card (Orion Fuel-the-Code style)
        val c = vm.credits
        val (bg, fg) = tonal(cs.primary)
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { shown = true }
        val targetFrac = if (c.passQuotaTotal > 0) {
            (c.passQuotaRemaining.toFloat() / c.passQuotaTotal.toFloat()).coerceIn(0f, 1f)
        } else {
            (c.quotaWallet.toFloat() / 1_000_000f).coerceIn(0.08f, 1f)
        }
        val prog by animateFloatAsState(
            targetValue = if (!shown) 0f else targetFrac,
            animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
            label = "quota_prog",
        )
        Column(
            Modifier
                .fillMaxWidth()
                .reveal(1)
                .springClick(RoundedCornerShape(28.dp)) { vm.overlay = OverlayScreen.PLANS }
                .background(bg)
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).background(fg.copy(alpha = 0.14f), MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.AccountBalanceWallet, null, tint = fg)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(formatTokens(c.totalAvailableUnits) + " tokens", style = MaterialTheme.typography.titleLargeEmphasized, color = fg)
                    Text("Plan: ${c.plan.uppercase()} · Tap to manage bundles", style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = 0.85f))
                }
                Icon(Sym.ChevronRight, null, tint = fg)
            }
            LinearWavyProgressIndicator(
                progress = { prog },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                color = fg,
                trackColor = fg.copy(alpha = 0.2f),
            )
        }

        // Admin Portal Quick Banner when unlocked
        if (vm.hasAdminAccess) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .reveal(2)
                    .springClick(RoundedCornerShape(26.dp)) {
                        vm.loadAdminAll()
                        vm.overlay = OverlayScreen.ADMIN
                    }
                    .background(cs.tertiaryContainer)
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(46.dp).background(cs.onTertiaryContainer.copy(alpha = 0.14f), MaterialShapes.Cookie6Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.AdminPanelSettings, null, tint = cs.onTertiaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text("Admin Panel", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onTertiaryContainer)
                    Text(
                        "Users, token grants, plans, AI providers & announcements",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onTertiaryContainer.copy(alpha = 0.85f),
                    )
                }
                Icon(Sym.ChevronRight, null, tint = cs.onTertiaryContainer)
            }
        }

        // Orion-Style Morphing Shape Tiles for Open Source & Links
        Column(Modifier.fillMaxWidth().reveal(2)) {
            SectionTitle("Open Source & Links", subtitle = "Press any tile to feel its shape morph")
            val links = listOf(
                Triple(Sym.BrandGitHub, "Openmi", Color(0xFF6366F1)) to "https://github.com/LOWENDLAGANI/Openmi-Android",
                Triple(Sym.Palette, "Orion", Color(0xFFA855F7)) to "https://github.com/RookieEnough/Orion-Store",
                Triple(Sym.Terminal, "Termux", Safe) to "https://github.com/termux/termux-app",
                Triple(Sym.Public, "Cloud", Color(0xFF06B6D4)) to "https://www.openmi.space",
            )
            val tileShapes = remember {
                listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Pentagon)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                links.forEachIndexed { i, (spec, url) ->
                    val (tBg, tFg) = tonal(spec.third)
                    val src = remember { MutableInteractionSource() }
                    val pressed by src.collectIsPressedAsState()
                    val morph = remember(i) { Morph(tileShapes[i], MaterialShapes.Circle) }
                    val p by animateFloatAsState(if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tile_m")
                    Column(
                        Modifier
                            .springClick(RoundedCornerShape(28.dp), src = src) { onLaunchCustomTab(url) }
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(64.dp).clip(MorphShape(morph, p)).background(tBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(spec.first, spec.second, Modifier.size(28.dp), tint = tFg)
                        }
                        Text(spec.second, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // Account & Controls
        Column(Modifier.fillMaxWidth().reveal(3)) {
            SectionTitle("Account & Controls")
            val totalRows = if (vm.hasAdminAccess) 3 else 4
            var idx = 0
            SettingRow(
                i = idx++, n = totalRows,
                icon = Sym.Settings, iconColor = cs.primary,
                title = "Appearance & Terminal Settings",
                subtitle = "14 Orion palettes, Palette Maker, 5 docks, fonts & Termux",
                onClick = { vm.overlay = OverlayScreen.SETTINGS },
            )
            SettingRow(
                i = idx++, n = totalRows,
                icon = Sym.AccountBalanceWallet, iconColor = Safe,
                title = "Tokens & SociaBuzz Bundles",
                subtitle = "${formatTokens(vm.credits.totalAvailableUnits)} available · Plan: ${vm.credits.plan.uppercase()}",
                onClick = { vm.overlay = OverlayScreen.PLANS },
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
    }

    if (showPassphraseDialog) {
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPassphraseDialog = false },
            icon = {
                MorphBlob(listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny), 0, 56.dp, cs.tertiaryContainer) {
                    Icon(Sym.AdminPanelSettings, null, Modifier.size(26.dp), tint = cs.onTertiaryContainer)
                }
            },
            title = { Text("Admin Access", style = MaterialTheme.typography.headlineSmallEmphasized) },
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
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.haptic(H.SUCCESS)
                        showPassphraseDialog = false
                        vm.unlockAdminWithPassphrase(pass)
                        vm.overlay = OverlayScreen.ADMIN
                    },
                    enabled = pass.isNotBlank(),
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { showPassphraseDialog = false }) { Text("Cancel") }
            },
        )
    }
}

/** Orion-Store DevCoin-inspired 3D flippable Cookie12Sided coin with spinning SoftBurst halo and orbiting badges. */
@Composable
private fun OpenmiHeroCoin(
    flipped: Boolean,
    hasAdmin: Boolean,
    onTap: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val still = LocalSettings.current.disableAnimations
    val rot by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
        label = "coin_flip",
    )
    val spin = if (still) {
        0f
    } else {
        rememberInfiniteTransition(label = "coin_halo").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(30_000, easing = LinearEasing)),
            label = "halo_spin",
        ).value
    }
    val burstShape = MaterialShapes.SoftBurst.toShape()
    val coinShape = MaterialShapes.Cookie12Sided.toShape()
    val orbiting = listOf(
        Sym.AutoAwesome to Color(0xFFEC4899),
        Sym.Terminal to Safe,
        Sym.Palette to Color(0xFFA855F7),
    )

    Box(Modifier.size(260.dp, 200.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(176.dp)
                .graphicsLayer { rotationZ = spin }
                .background(cs.primary.copy(alpha = 0.24f), burstShape),
        )
        orbiting.forEachIndexed { i, (ic, accent) ->
            val (bg, fg) = tonal(accent)
            Box(
                Modifier
                    .size(38.dp)
                    .graphicsLayer {
                        val a = Math.toRadians((spin * 2f + i * 120f).toDouble())
                        translationX = (cos(a) * 110.dp.toPx()).toFloat()
                        translationY = (sin(a) * 68.dp.toPx()).toFloat()
                        val z = sin(a).toFloat()
                        scaleX = 0.85f + 0.2f * z
                        scaleY = scaleX
                        alpha = 0.72f + 0.28f * z
                    }
                    .clip(CircleShape)
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(ic, null, Modifier.size(20.dp), tint = fg)
            }
        }

        Box(
            Modifier
                .size(128.dp)
                .graphicsLayer {
                    rotationY = if (rot > 90f) rot - 180f else rot
                    cameraDistance = 12 * density
                    shadowElevation = 16.dp.toPx() * abs(cos(Math.toRadians(rot.toDouble()))).toFloat()
                    shape = CircleShape
                }
                .springClick(coinShape, onClick = onTap),
            contentAlignment = Alignment.Center,
        ) {
            if (rot <= 90f) {
                Box(Modifier.fillMaxSize().background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Sym.Terminal, "Openmi", Modifier.size(54.dp), tint = cs.onPrimaryContainer)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().background(cs.tertiaryContainer),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Sym.AdminPanelSettings, null, Modifier.size(36.dp), tint = cs.onTertiaryContainer)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (hasAdmin) "Admin\nPanel" else "GPL-3.0\nM3E",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

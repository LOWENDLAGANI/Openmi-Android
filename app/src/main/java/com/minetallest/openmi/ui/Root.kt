package com.minetallest.openmi.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.AI_PROVIDER_PRESETS
import com.minetallest.openmi.data.formatTokens

private data class NavDest(
    val tab: MainTab,
    val label: String,
    val icon: ImageVector,
    val activeIcon: ImageVector,
)

private val MAIN_DESTS = listOf(
    NavDest(MainTab.CHAT, "Chat", Sym.AutoAwesome, Sym.AutoAwesome),
    NavDest(MainTab.TERMINAL, "Terminal", Sym.Terminal, Sym.Terminal),
    NavDest(MainTab.WORKSPACE, "Files", Sym.Folder, Sym.FolderFilled),
    NavDest(MainTab.ABOUT, "About", Sym.Info, Sym.InfoFilled),
)

@Composable
fun OpenmiRoot(
    vm: MainViewModel,
    onLaunchCustomTab: (String) -> Unit,
) {
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val activity = LocalActivity.current
    val winWidthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }

    CompositionLocalProvider(
        LocalSettings provides s,
        LocalWidthClass provides widthClassOf(winWidthDp),
    ) {
        OpenmiTheme(s) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Box(Modifier.fillMaxSize()) {
                    BackHandler {
                        if (!vm.back()) activity?.finish()
                    }

                    AnimatedContent(
                        targetState = session.isSignedIn,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "auth_gate",
                    ) { signedIn ->
                        if (!signedIn) {
                            AuthScreen(vm = vm, onLaunchCustomTab = onLaunchCustomTab)
                        } else {
                            MainShell(vm = vm, onLaunchCustomTab = onLaunchCustomTab)
                        }
                    }

                    // Bottom Sheets
                    if (vm.showPaletteMaker) {
                        PaletteMakerSheet(
                            onSave = { vm.saveCustomPalette(it) },
                            onDismiss = { vm.showPaletteMaker = false },
                        )
                    }
                    if (vm.showHistorySheet) {
                        HistorySheet(vm = vm, onDismiss = { vm.showHistorySheet = false })
                    }
                    if (vm.showModelSheet) {
                        ModelPickerSheet(vm = vm, onDismiss = { vm.showModelSheet = false })
                    }
                    if (vm.showByokSheet) {
                        ByokProvidersSheet(vm = vm, onDismiss = { vm.showByokSheet = false })
                    }

                    SnackbarHost(
                        hostState = vm.snackbar,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                    ) { data -> OpenmiSnackbar(data) }
                }
            }
        }
    }
}

@Composable
private fun MainShell(
    vm: MainViewModel,
    onLaunchCustomTab: (String) -> Unit,
) {
    val wide = LocalWidthClass.current.wide
    val s = LocalSettings.current

    LaunchedEffect(vm.currentTab) { vm.navShown = true }

    val hideOnScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (vm.currentTab != MainTab.CHAT && vm.currentTab != MainTab.TERMINAL) {
                    if (available.y < -8f) vm.navShown = false
                    else if (available.y > 8f) vm.navShown = true
                }
                return Offset.Zero
            }
        }
    }

    AnimatedContent(
        targetState = vm.overlay,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "overlay",
    ) { overlay ->
        when (overlay) {
            OverlayScreen.SETTINGS -> SettingsScreen(vm = vm, onBack = { vm.overlay = OverlayScreen.NONE })
            OverlayScreen.PLANS -> PlansScreen(
                vm = vm,
                onBack = { vm.overlay = OverlayScreen.NONE },
                onLaunchCustomTab = onLaunchCustomTab,
            )
            OverlayScreen.ADMIN -> AdminScreen(vm = vm, onBack = { vm.overlay = OverlayScreen.NONE })
            OverlayScreen.NONE -> {
                Row(Modifier.fillMaxSize()) {
                    if (wide) {
                        NavigationRail(
                            containerColor = if (s.isOled) Color.Black else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxHeight(),
                        ) {
                            Spacer(Modifier.height(16.dp))
                            MAIN_DESTS.forEach { d ->
                                val selected = vm.currentTab == d.tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { vm.currentTab = d.tab },
                                    icon = { Icon(if (selected) d.activeIcon else d.icon, d.label) },
                                    label = { Text(d.label) },
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            NavigationRailItem(
                                selected = false,
                                onClick = { vm.overlay = OverlayScreen.PLANS },
                                icon = { Icon(Sym.AccountBalanceWallet, "Plans") },
                                label = { Text("Tokens") },
                            )
                            NavigationRailItem(
                                selected = false,
                                onClick = { vm.overlay = OverlayScreen.SETTINGS },
                                icon = { Icon(Sym.Settings, "Settings") },
                                label = { Text("Settings") },
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    Box(Modifier.weight(1f).fillMaxHeight().nestedScroll(hideOnScroll)) {
                        val bottomDockReserve = if (!wide && vm.currentTab != MainTab.CHAT && vm.currentTab != MainTab.TERMINAL) 92.dp else 0.dp
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (vm.currentTab) {
                                    MainTab.CHAT -> ChatScreen(vm = vm)
                                    MainTab.TERMINAL -> TerminalScreen(vm = vm)
                                    MainTab.WORKSPACE -> WorkspaceScreen(vm = vm, bottomPadding = bottomDockReserve)
                                    MainTab.ABOUT -> AboutScreen(
                                        vm = vm,
                                        bottomPadding = bottomDockReserve,
                                        onLaunchCustomTab = onLaunchCustomTab,
                                    )
                                }
                            }
                            // For Chat & Terminal, dock sits cleanly below composer/extra-keys without overlapping input
                            if (!wide && (vm.currentTab == MainTab.CHAT || vm.currentTab == MainTab.TERMINAL)) {
                                CompactBottomDock(
                                    current = vm.currentTab,
                                    onSelect = { vm.currentTab = it },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        // Orion Floating Expressive Pill Dock on Workspace & About screens
                        if (!wide && vm.currentTab != MainTab.CHAT && vm.currentTab != MainTab.TERMINAL) {
                            OrionFloatingDock(
                                current = vm.currentTab,
                                shown = vm.navShown,
                                dockStyle = s.navDock,
                                isOled = s.isOled,
                                onSelect = { vm.currentTab = it },
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Orion-Store style Floating Expressive Pill Dock with smooth hide-on-scroll. */
@Composable
private fun OrionFloatingDock(
    current: MainTab,
    shown: Boolean,
    dockStyle: String,
    isOled: Boolean,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val drop by animateFloatAsState(
        targetValue = if (shown) 0f else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "dock_drop",
    )
    val density = LocalDensity.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val slideModifier = Modifier.graphicsLayer {
        translationY = drop * (size.height + navBottomPx + 32.dp.toPx())
    }

    if (dockStyle == "bar") {
        NavigationBar(
            modifier = modifier.then(slideModifier),
            containerColor = if (isOled) Color.Black else cs.surfaceContainer,
        ) {
            MAIN_DESTS.forEach { d ->
                val selected = current == d.tab
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(d.tab) },
                    icon = { Icon(if (selected) d.activeIcon else d.icon, d.label) },
                    label = { Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        return
    }

    val shape = if (dockStyle == "labels") RoundedCornerShape(28.dp) else Pill
    val bg = if (isOled) Color.Black else cs.surfaceContainerHigh.copy(alpha = 0.96f)
    val border = if (isOled) BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)) else null

    Surface(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = 12.dp)
            .then(slideModifier)
            .shadow(if (isOled) 0.dp else 8.dp, shape),
        shape = shape,
        color = bg,
        border = border,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MAIN_DESTS.forEach { d ->
                val selected = current == d.tab
                val pillBg = if (selected) cs.primaryContainer else Color.Transparent
                val fg = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant
                Row(
                    Modifier
                        .clip(Pill)
                        .background(pillBg)
                        .springClick(Pill) { onSelect(d.tab) }
                        .padding(horizontal = if (selected || dockStyle == "labels") 16.dp else 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(if (selected) d.activeIcon else d.icon, d.label, tint = fg, modifier = Modifier.size(22.dp))
                    if (selected || dockStyle == "labels") {
                        Text(
                            d.label,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = fg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Compact non-overlapping dock for Chat & Terminal so keyboards and composers stay crisp. */
@Composable
private fun CompactBottomDock(
    current: MainTab,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val isOled = LocalSettings.current.isOled
    Surface(
        modifier = modifier,
        color = if (isOled) Color.Black else cs.surfaceContainerLow,
        tonalElevation = 2.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MAIN_DESTS.forEach { d ->
                val selected = current == d.tab
                val fg = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant
                Row(
                    Modifier
                        .clip(Pill)
                        .background(if (selected) cs.primaryContainer else Color.Transparent)
                        .springClick(Pill) { onSelect(d.tab) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(if (selected) d.activeIcon else d.icon, d.label, tint = fg, modifier = Modifier.size(20.dp))
                    if (selected) {
                        Text(d.label, style = MaterialTheme.typography.labelMediumEmphasized, color = fg)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val convs by vm.conversations.collectAsState()
    val close = LocalSheetClose.current
    SheetTitle("Conversations", Sym.History, "${convs.size} saved on device")
    Spacer(Modifier.height(12.dp))
    CtaButton(
        text = "New Conversation",
        icon = Sym.Add,
        tonal = true,
        onClick = {
            vm.createNewConversation()
            close()
        },
    )
    Spacer(Modifier.height(12.dp))
    if (convs.isEmpty()) {
        EmptyState(Sym.Chat, "No conversations yet")
    } else {
        convs.forEachIndexed { idx, conv ->
            val selected = conv.id == vm.activeConversationId
            GroupItem(idx, convs.size, selected = selected, onClick = {
                vm.selectConversation(conv.id)
                close()
            }) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            conv.title.ifBlank { "New Chat" },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${conv.messages.size} messages · ${conv.modelId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.deleteConversation(conv.id) }) {
                        Icon(Sym.DeleteOutline, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val s = LocalSettings.current
    val close = LocalSheetClose.current
    SheetTitle("Select AI Model", Sym.Psychology, "Served securely via Openmi backend")
    Spacer(Modifier.height(12.dp))
    vm.models.forEachIndexed { idx, m ->
        val selected = s.selectedModel == m.id
        GroupItem(idx, vm.models.size, selected = selected, onClick = {
            vm.updateSettings { it.copy(selectedModel = m.id) }
            close()
        }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TonalIcon(
                    if (m.isByok) Sym.Key else if (m.paidOnly) Sym.Diamond else Sym.AutoAwesome,
                    if (m.paidOnly) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(m.shownName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.paidOnly) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                                Text("PRO", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        if (m.isByok) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                                Text("BYOK", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                    Text(
                        "${m.id} · ${m.tokenMultiplier}x · ${formatTokens(m.contextWindow.toLong())} ctx",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (selected) Icon(Sym.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedButton(
        onClick = {
            close()
            vm.showByokSheet = true
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Icon(Sym.Key, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Manage Custom / BYOK Providers")
    }
}

@Composable
private fun ByokProvidersSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    var name by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf("openrouter") }
    var baseUrl by remember { mutableStateOf("https://openrouter.ai/api/v1") }
    var apiKey by remember { mutableStateOf("") }
    var modelsCsv by remember { mutableStateOf("openai/gpt-4o-mini") }

    SheetTitle("Custom & BYOK Providers", Sym.Key, "Add OpenRouter, Gemini, OpenAI, Anthropic, or custom endpoints")
    Spacer(Modifier.height(12.dp))

    if (vm.userProviders.isNotEmpty()) {
        vm.userProviders.forEachIndexed { idx, p ->
            GroupItem(idx, vm.userProviders.size) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text("${p.baseUrl} · ${p.apiKeyHint}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.removeUserByokProvider(p.id) }) {
                        Icon(Sym.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }

    Text("Preset", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AI_PROVIDER_PRESETS.forEach { (label, url) ->
            val key = label.lowercase().substringBefore(' ')
            FilterChip(
                selected = baseUrl == url && url.isNotBlank(),
                onClick = {
                    preset = key
                    if (url.isNotBlank()) baseUrl = url
                    if (name.isBlank()) name = label.substringBefore(" (")
                },
                label = { Text(label.substringBefore(" (")) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Provider Name") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL (OpenAI-compatible /v1)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key (encrypted server-side)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = modelsCsv, onValueChange = { modelsCsv = it }, label = { Text("Models (comma-separated)") }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(14.dp))
    CtaButton(
        text = "Save Provider",
        icon = Sym.Save,
        enabled = name.isNotBlank() && baseUrl.isNotBlank() && apiKey.isNotBlank(),
        onClick = {
            vm.addUserByokProvider(name.trim(), preset, baseUrl.trim(), apiKey.trim(), modelsCsv)
            close()
        },
    )
}

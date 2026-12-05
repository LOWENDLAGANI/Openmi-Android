package com.minetallest.openmi.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.AI_PROVIDER_PRESETS
import com.minetallest.openmi.data.formatTokens
import kotlinx.coroutines.launch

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

private val DOCK_SHAPES = listOf(
    MaterialShapes.Cookie9Sided,
    MaterialShapes.Clover4Leaf,
    MaterialShapes.Sunny,
    MaterialShapes.Flower,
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
        LocalVm provides vm,
        LocalSettings provides s,
        LocalWidthClass provides widthClassOf(winWidthDp),
    ) {
        OpenmiTheme(s) {
            ThemeRevealHost {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    SharedTransitionLayout {
                        Box(Modifier.fillMaxSize()) {
                            BackHandler {
                                if (!vm.back()) activity?.finish()
                            }

                            val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                            val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                            val needsLinuxSetup = session.isSignedIn &&
                                ((!s.linuxSetupCompleted && !vm.paths.isBootstrapInstalled) || vm.showLinuxSetup)
                            val rootStage = when {
                                !session.isSignedIn -> 0
                                needsLinuxSetup -> 1
                                else -> 2
                            }
                            AnimatedContent(
                                targetState = rootStage,
                                transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.96f)) togetherWith fadeOut(fast) },
                                label = "auth_gate",
                            ) { stage ->
                                when (stage) {
                                    0 -> AuthScreen(vm = vm, onLaunchCustomTab = onLaunchCustomTab)
                                    1 -> LinuxSetupScreen(
                                        vm = vm,
                                        canDismiss = s.linuxSetupCompleted || vm.paths.isBootstrapInstalled,
                                    )
                                    else -> MainShell(vm = vm, onLaunchCustomTab = onLaunchCustomTab)
                                }
                            }

                            // Expressive Modal Bottom Sheets
                            if (vm.showPaletteMaker) {
                                PaletteMakerSheet(
                                    onSave = { vm.saveCustomPalette(it); vm.haptic(H.SUCCESS) },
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
                                    .padding(horizontal = 16.dp, vertical = 24.dp),
                            ) { data -> OpenmiSnackbar(data) }
                        }
                    }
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
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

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

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !wide && vm.currentTab == MainTab.CHAT && vm.overlay == OverlayScreen.NONE,
        drawerContent = {
            OpenmiNavDrawer(
                vm = vm,
                onClose = { scope.launch { drawerState.close() } },
            )
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                if (wide) {
                    NavigationRail(
                        containerColor = if (s.isOled) Color.Black else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        Spacer(Modifier.height(16.dp))
                        MAIN_DESTS.forEach { d ->
                            val selected = vm.currentTab == d.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { vm.haptic(H.SELECTION); vm.currentTab = d.tab },
                                icon = { NavIcon(d, selected) },
                                label = { Text(d.label, maxLines = 1) },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        NavigationRailItem(
                            selected = false,
                            onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.PLANS },
                            icon = { Icon(Sym.AccountBalanceWallet, "Plans") },
                            label = { Text("Tokens") },
                        )
                        NavigationRailItem(
                            selected = false,
                            onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.SETTINGS },
                            icon = { Icon(Sym.Settings, "Settings") },
                            label = { Text("Settings") },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }

                Box(Modifier.weight(1f).fillMaxHeight().nestedScroll(hideOnScroll)) {
                    val isTerminalTab = vm.currentTab == MainTab.TERMINAL
                    val showFloatingDock = !wide && vm.currentTab != MainTab.CHAT && !isTerminalTab
                    val bottomDockReserve = if (showFloatingDock) 96.dp else 0.dp
                    val saved = rememberSaveableStateHolder()
                    val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                    val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            AnimatedContent(
                                targetState = vm.currentTab,
                                modifier = Modifier.fillMaxSize(),
                                transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.98f)) togetherWith fadeOut(fast) },
                                label = "tab_content",
                            ) { tab ->
                                saved.SaveableStateProvider(tab.name) {
                                    when (tab) {
                                        MainTab.CHAT -> ChatScreen(
                                            vm = vm,
                                            onOpenMenu = { scope.launch { drawerState.open() } },
                                        )
                                        MainTab.TERMINAL -> TerminalScreen(vm = vm)
                                        MainTab.WORKSPACE -> WorkspaceScreen(vm = vm, bottomPadding = bottomDockReserve)
                                        MainTab.ABOUT -> AboutScreen(
                                            vm = vm,
                                            bottomPadding = bottomDockReserve,
                                            onLaunchCustomTab = onLaunchCustomTab,
                                        )
                                    }
                                }
                            }
                        }

                        // On Terminal, keep the dock below keys and tuck away when the keyboard opens.
                        // Chat uses a clean full-height layout without a bottom nav dock.
                        AnimatedVisibility(
                            visible = !wide && isTerminalTab && !imeVisible,
                            enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(fast),
                            exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(fast),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF0A0B0F)),
                                contentAlignment = Alignment.Center,
                            ) {
                                OpenmiFloatingDock(
                                    current = vm.currentTab,
                                    shown = true,
                                    dockStyle = s.navDock,
                                    isOled = s.isOled,
                                    onSelect = {
                                        vm.haptic(H.SELECTION)
                                        vm.currentTab = it
                                    },
                                    inline = true,
                                )
                            }
                        }
                    }

                    // Floating Expressive Dock hovering over Workspace & About with hide-on-scroll
                    if (showFloatingDock) {
                        OpenmiFloatingDock(
                            current = vm.currentTab,
                            shown = vm.navShown,
                            dockStyle = s.navDock,
                            isOled = s.isOled,
                            onSelect = {
                                vm.haptic(H.SELECTION)
                                vm.currentTab = it
                            },
                            inline = false,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }

        // Directional Overlay Screens (Settings slides from right, Plans & Admin rise from bottom)
        val spOffset = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val fx = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.SETTINGS,
            enter = slideInHorizontally(spOffset) { it / 3 } + fadeIn(fx),
            exit = slideOutHorizontally(spOffset) { it / 3 } + fadeOut(fx),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                SettingsScreen(vm = vm, onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE })
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.PLANS,
            enter = slideInVertically(spOffset) { it / 5 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 5 } + fadeOut(fx),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                PlansScreen(
                    vm = vm,
                    onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                    onLaunchCustomTab = onLaunchCustomTab,
                )
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.ADMIN,
            enter = slideInVertically(spOffset) { it / 5 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 5 } + fadeOut(fx),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                AdminScreen(vm = vm, onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE })
            }
        }
        }
    }
}

@Composable
private fun OpenmiNavDrawer(
    vm: MainViewModel,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val s = LocalSettings.current
    val convs by vm.conversations.collectAsState()

    ModalDrawerSheet(
        modifier = Modifier.widthIn(max = 300.dp),
        drawerContainerColor = if (s.isOled) Color.Black else cs.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Openmi",
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = {
                        vm.haptic(H.LIGHT)
                        onClose()
                        vm.overlay = OverlayScreen.PLANS
                    },
                    shape = Pill,
                    color = cs.primaryContainer,
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Sym.Bolt, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(14.dp))
                        Text(
                            formatTokens(vm.credits.totalAvailableUnits),
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            color = cs.onPrimaryContainer,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            CtaButton(
                text = "New Chat",
                icon = Sym.Add,
                tonal = true,
                onClick = {
                    vm.createNewConversation()
                    vm.currentTab = MainTab.CHAT
                    onClose()
                },
            )

            Spacer(Modifier.height(14.dp))

            val quickLinks = listOf(
                Triple(Sym.Terminal, "Terminal") { vm.currentTab = MainTab.TERMINAL },
                Triple(Sym.Folder, "Files") { vm.currentTab = MainTab.WORKSPACE },
                Triple(Sym.Settings, "Settings") { vm.overlay = OverlayScreen.SETTINGS },
                Triple(Sym.Info, "About") { vm.currentTab = MainTab.ABOUT },
            )
            quickLinks.forEach { (icon, label, action) ->
                NavigationDrawerItem(
                    label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                    selected = false,
                    onClick = {
                        vm.haptic(H.SELECTION)
                        onClose()
                        action()
                    },
                    icon = { Icon(icon, null, Modifier.size(20.dp)) },
                    modifier = Modifier.height(44.dp),
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = cs.outlineVariant.copy(alpha = 0.4f))

            Text(
                "Chats",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(convs, key = { it.id }) { conv ->
                    val selected = conv.id == vm.activeConversationId
                    Surface(
                        onClick = {
                            vm.haptic(H.SELECTION)
                            vm.selectConversation(conv.id)
                            vm.currentTab = MainTab.CHAT
                            onClose()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) cs.secondaryContainer else Color.Transparent,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                conv.title.ifBlank { "New Chat" },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) cs.onSecondaryContainer else cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { vm.haptic(H.LIGHT); vm.deleteConversation(conv.id) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    Sym.DeleteOutline,
                                    "Delete",
                                    tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Spring-popping nav icon (0.7 -> 1.0 fastSpatialSpec on select). */
@Composable
private fun NavIcon(dest: NavDest, on: Boolean) {
    val calm = LocalSettings.current.disableAnimations
    val k = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(on, calm) {
        if (on && !calm) {
            k.snapTo(0.7f)
            k.animateTo(1f, spec)
        }
    }
    Icon(
        if (on) dest.activeIcon else dest.icon,
        contentDescription = dest.label,
        modifier = Modifier.graphicsLayer { scaleX = k.value; scaleY = k.value },
    )
}

/**
 * Openmi Floating Expressive Dock supporting all 5 styles:
 * - "pill": Floating pill with expanding label & animated tonal indicator
 * - "labels": Rounded 28dp floating dock with pill icon indicator + emphasized label
 * - "shapes": Each tab morphs from Circle into its signature MaterialShapes polygon (Cookie9, Clover4, Sunny, Flower)
 * - "vibrant": M3E HorizontalFloatingToolbar with press-morphing FilledIconToggleButtons
 * - "bar": Classic full-width Material 3 NavigationBar
 */
@Composable
private fun OpenmiFloatingDock(
    current: MainTab,
    shown: Boolean,
    dockStyle: String,
    isOled: Boolean,
    onSelect: (MainTab) -> Unit,
    inline: Boolean,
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
    val slideModifier = if (inline) {
        Modifier
    } else {
        Modifier.graphicsLayer { translationY = drop * (size.height + navBottomPx + 32.dp.toPx()) }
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
                    icon = { NavIcon(d, selected) },
                    label = { Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        return
    }

    val edgePad = Modifier
        .navigationBarsPadding()
        .padding(top = if (inline) 6.dp else 0.dp, bottom = if (inline) 8.dp else 12.dp)

    if (dockStyle == "vibrant") {
        Box(modifier.then(edgePad).then(slideModifier)) {
            HorizontalFloatingToolbar(
                expanded = true,
                colors = if (isOled) {
                    FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = Color.Black)
                } else {
                    FloatingToolbarDefaults.standardFloatingToolbarColors()
                },
            ) {
                MAIN_DESTS.forEach { d ->
                    val on = current == d.tab
                    FilledIconToggleButton(
                        checked = on,
                        onCheckedChange = { onSelect(d.tab) },
                        modifier = Modifier.size(52.dp),
                        shapes = IconButtonDefaults.toggleableShapes(),
                        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color.Transparent),
                    ) {
                        NavIcon(d, on)
                    }
                }
            }
        }
        return
    }

    val shape = if (dockStyle == "labels") RoundedCornerShape(28.dp) else Pill
    val bg = if (isOled) Color.Black else cs.surfaceContainerHigh.copy(alpha = 0.96f)
    val border = if (isOled) BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)) else null
    val fxColor = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val spSize = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()

    Surface(
        modifier = modifier
            .then(edgePad)
            .then(slideModifier)
            .shadow(if (isOled) 0.dp else 8.dp, shape),
        shape = shape,
        color = bg,
        border = border,
    ) {
        Row(
            Modifier.padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (dockStyle == "pill") 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MAIN_DESTS.forEachIndexed { idx, d ->
                val on = current == d.tab
                val pillBg by animateColorAsState(if (on) cs.secondaryContainer else Color.Transparent, fxColor, label = "dock_bg")
                val fg by animateColorAsState(if (on) cs.onSecondaryContainer else cs.onSurfaceVariant, fxColor, label = "dock_fg")
                val src = remember(d.tab) { MutableInteractionSource() }
                val ind = ripple()
                val tap = Modifier.selectable(
                    selected = on,
                    interactionSource = src,
                    indication = null,
                    role = Role.Tab,
                    onClick = { onSelect(d.tab) },
                )

                when (dockStyle) {
                    "labels" -> Column(
                        Modifier.then(tap).padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(56.dp, 32.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.matchParentSize().clip(Pill).background(pillBg).indication(src, ind))
                            CompositionLocalProvider(LocalContentColor provides fg) { NavIcon(d, on) }
                        }
                        Text(
                            d.label,
                            Modifier.padding(top = 4.dp),
                            style = if (on) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
                            color = if (on) cs.onSurface else cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }

                    "shapes" -> MorphBlob(
                        shapes = listOf(MaterialShapes.Circle, DOCK_SHAPES[idx % DOCK_SHAPES.size]),
                        index = if (on) 1 else 0,
                        size = 52.dp,
                        color = pillBg,
                        modifier = Modifier.then(tap),
                        surfaceModifier = Modifier.indication(src, ind),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides fg) { NavIcon(d, on) }
                    }

                    else -> Box(Modifier.height(52.dp).then(tap), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().clip(Pill).background(pillBg).indication(src, ind))
                        Row(
                            Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalContentColor provides fg) { NavIcon(d, on) }
                            AnimatedVisibility(
                                visible = on,
                                enter = expandHorizontally(spSize) + fadeIn(),
                                exit = shrinkHorizontally(spSize) + fadeOut(),
                            ) {
                                Text(
                                    d.label,
                                    Modifier.padding(start = 8.dp),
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
    }
}

@Composable
private fun HistorySheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val convs by vm.conversations.collectAsState()
    val close = LocalSheetClose.current
    SheetTitle("Chats", Sym.History)
    Spacer(Modifier.height(12.dp))
    CtaButton(
        text = "New Chat",
        icon = Sym.Add,
        tonal = true,
        onClick = {
            vm.createNewConversation()
            close()
        },
    )
    Spacer(Modifier.height(12.dp))
    if (convs.isEmpty()) {
        EmptyState(Sym.Chat, "No chats yet")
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
                            "${conv.messages.size} msgs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.haptic(H.LIGHT); vm.deleteConversation(conv.id) }) {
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
    SheetTitle("Models", Sym.AutoAwesome)
    Spacer(Modifier.height(12.dp))
    vm.models.forEachIndexed { idx, m ->
        val selected = s.selectedModel == m.id
        GroupItem(idx, vm.models.size, selected = selected, onClick = {
            vm.updateSettings { it.copy(selectedModel = m.id) }
            vm.haptic(H.SUCCESS)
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
                        "${m.tokenMultiplier}x · ${formatTokens(m.contextWindow.toLong())}",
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
    CtaButton(
        text = "BYOK Providers",
        icon = Sym.Key,
        tonal = true,
        onClick = {
            close()
            vm.showByokSheet = true
        },
    )
}

@Composable
private fun ByokProvidersSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    var name by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf("openrouter") }
    var baseUrl by remember { mutableStateOf("https://openrouter.ai/api/v1") }
    var apiKey by remember { mutableStateOf("") }
    var modelsCsv by remember { mutableStateOf("openai/gpt-4o-mini") }

    SheetTitle("Providers", Sym.Key)
    Spacer(Modifier.height(12.dp))

    if (vm.userProviders.isNotEmpty()) {
        vm.userProviders.forEachIndexed { idx, p ->
            GroupItem(idx, vm.userProviders.size) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text("${p.baseUrl} · ${p.apiKeyHint}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.haptic(H.LIGHT); vm.removeUserByokProvider(p.id) }) {
                        Icon(Sym.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AI_PROVIDER_PRESETS.forEach { (label, url) ->
            val key = label.lowercase().substringBefore(' ')
            Choice(
                on = baseUrl == url && url.isNotBlank(),
                label = label.substringBefore(" ("),
            ) {
                preset = key
                if (url.isNotBlank()) baseUrl = url
                if (name.isBlank()) name = label.substringBefore(" (")
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key") }, singleLine = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = modelsCsv, onValueChange = { modelsCsv = it }, label = { Text("Models") }, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(14.dp))
    CtaButton(
        text = "Save",
        icon = Sym.Save,
        enabled = name.isNotBlank() && baseUrl.isNotBlank() && apiKey.isNotBlank(),
        onClick = {
            vm.addUserByokProvider(name.trim(), preset, baseUrl.trim(), apiKey.trim(), modelsCsv)
            vm.haptic(H.SUCCESS)
            close()
        },
    )
}

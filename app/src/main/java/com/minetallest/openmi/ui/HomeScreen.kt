package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.formatTokens
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.update.UpdateState
import java.io.File

private enum class HomeFilter(val label: String, val icon: ImageVector) {
    HOME("Home", Sym.HomeFilled),
    CHATS("Chats", Sym.Chat),
    PROJECTS("Projects", Sym.FolderFilled),
    LINUX("Linux", Sym.Terminal),
    MODELS("Models", Sym.AutoAwesome),
    TOKENS("Tokens", Sym.Bolt),
}

@Composable
fun HomeScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val convs by vm.conversations.collectAsState()
    val updateState by vm.updateState.collectAsState()
    val bootstrapState by vm.bootstrapState.collectAsState()
    val svc by vm.terminalService.collectAsState()
    val sessions by (svc?.sessions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsState()

    var activeFilter by remember { mutableStateOf(HomeFilter.HOME) }

    val projectEntries = remember(s.activeWorkspacePath, vm.workspaceRefreshTick) {
        val dir = vm.paths.projectsDir.apply { mkdirs() }
        dir.listFiles().orEmpty()
            .sortedWith(compareBy<File>({ !it.isDirectory }, { -it.lastModified() }))
    }

    val activeNotices = remember(vm.announcements, s.dismissedAnnouncementIds) {
        vm.announcements.filter { it.isActive && it.id !in s.dismissedAnnouncementIds }
    }

    val linuxLabel = when {
        vm.paths.isLinuxRootfsInstalled -> vm.paths.installedDistroId.ifBlank { "Linux" }.replaceFirstChar { it.uppercase() }
        bootstrapState is BootstrapState.Ready -> "Termux"
        else -> "Android sh"
    }

    val hasUpdateBadge = updateState is UpdateState.Available ||
        updateState is UpdateState.ReadyToInstall ||
        updateState is UpdateState.Downloading

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomPadding + 20.dp),
    ) {
        // ==================== Row 1: Google Expressive Top Search Pill & Quick Circles ====================
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Search Pill with Cookie9Sided Brand Emblem
            Surface(
                onClick = { vm.haptic(H.SELECTION); vm.showSearchSheet = true },
                shape = Pill,
                color = cs.surfaceContainerHigh,
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Row(
                    Modifier.fillMaxSize().padding(start = 6.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .background(cs.primary, MaterialShapes.Cookie9Sided.toShape()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.AutoAwesome, "Openmi", tint = cs.onPrimary, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        "Search Openmi…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (vm.paths.isLinuxRootfsInstalled) Sym.VerifiedUser else Sym.Shield,
                        contentDescription = null,
                        tint = if (vm.paths.isLinuxRootfsInstalled) Safe else cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Update / Install Circle Button with Live Badge
            Box {
                Surface(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        if (hasUpdateBadge) vm.showUpdateSheet = true else vm.checkForUpdates(manual = true)
                    },
                    shape = CircleShape,
                    color = cs.secondaryContainer,
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (updateState is UpdateState.Checking) {
                            LoadingIndicator(Modifier.size(22.dp), color = cs.onSecondaryContainer)
                        } else {
                            Icon(
                                Sym.InstallMobile,
                                "Updates",
                                tint = cs.onSecondaryContainer,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                }
                if (hasUpdateBadge) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(cs.error),
                    )
                }
            }

            // Tokens / Plans Quick Circle Button
            Box {
                Surface(
                    onClick = { vm.haptic(H.SELECTION); vm.overlay = OverlayScreen.PLANS },
                    shape = CircleShape,
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Sym.Bolt,
                            "Tokens & Plans",
                            tint = cs.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            // Account Avatar Circle
            Surface(
                onClick = { vm.haptic(H.SELECTION); vm.showAccountSheet = true },
                shape = CircleShape,
                color = cs.tertiaryContainer,
                modifier = Modifier.size(46.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val initial = (session.displayName.ifBlank { session.email }.firstOrNull() ?: 'O').uppercaseChar()
                    Text(
                        initial.toString(),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = cs.onTertiaryContainer,
                    )
                }
            }
        }

        // ==================== Row 2: Circular Actions | Expressive Filter Pills ====================
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Circular Quick Action: New Chat
            Surface(
                onClick = {
                    vm.haptic(H.MEDIUM)
                    vm.createNewConversation()
                    vm.currentTab = MainTab.CHAT
                },
                shape = CircleShape,
                color = cs.secondaryContainer,
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Sym.Add, "New Chat", tint = cs.onSecondaryContainer, modifier = Modifier.size(20.dp))
                }
            }

            // Circular Quick Action: Open Terminal
            Surface(
                onClick = { vm.haptic(H.SELECTION); vm.currentTab = MainTab.TERMINAL },
                shape = CircleShape,
                color = cs.secondaryContainer,
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Sym.Terminal, "Terminal", tint = cs.onSecondaryContainer, modifier = Modifier.size(19.dp))
                }
            }

            // Subtle vertical divider (matches reference screenshot)
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(24.dp)
                    .background(cs.outlineVariant.copy(alpha = 0.6f)),
            )

            // Filter Pills
            HomeFilter.entries.forEach { filter ->
                val selected = activeFilter == filter
                val bg by animateColorAsState(
                    if (selected) cs.primary else cs.surfaceContainerHigh,
                    MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "chip_bg",
                )
                val fg by animateColorAsState(
                    if (selected) cs.onPrimary else cs.onSurface,
                    MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "chip_fg",
                )
                Surface(
                    onClick = { vm.haptic(H.SELECTION); activeFilter = filter },
                    shape = Pill,
                    color = bg,
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (selected) {
                            Icon(filter.icon, null, tint = fg, modifier = Modifier.size(17.dp))
                        }
                        Text(
                            filter.label,
                            style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            color = fg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // ==================== Meta Count Strip ====================
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${convs.size} chats · ${projectEntries.size} items · $linuxLabel",
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                Modifier
                    .springClick(Pill) {
                        vm.createNewConversation()
                        vm.currentTab = MainTab.CHAT
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(Sym.AddCircleOutline, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                Text(
                    "New chat",
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = cs.primary,
                )
            }
        }

        // ==================== Live Update Pill Card (Matches "24 updates · Update all" card) ====================
        UpdateBannerCard(
            state = updateState,
            onDownload = { vm.downloadUpdate(it) },
            onInstall = { android.installApk(it) },
            onOpenDetails = { vm.showUpdateSheet = true },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        // ==================== Admin Announcement Strip ====================
        AnimatedVisibility(activeNotices.isNotEmpty()) {
            activeNotices.firstOrNull()?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Sym.Campaign, null, tint = cs.onSecondaryContainer, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(notice.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), color = cs.onSecondaryContainer)
                            if (notice.body.isNotBlank()) {
                                Text(notice.body, style = MaterialTheme.typography.bodySmall, color = cs.onSecondaryContainer.copy(alpha = 0.85f), maxLines = 2)
                            }
                        }
                        IconButton(onClick = { vm.haptic(H.LIGHT); vm.dismissAnnouncement(notice.id) }) {
                            Icon(Sym.Close, "Dismiss", tint = cs.onSecondaryContainer, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // ==================== Filter-Driven Main Content ====================
        val fastFx = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = activeFilter,
            transitionSpec = { fadeIn(fastFx) togetherWith fadeOut(fastFx) },
            label = "home_filter_body",
        ) { filter ->
            when (filter) {
                HomeFilter.HOME -> HomeOverviewBody(
                    vm = vm,
                    android = android,
                    convs = convs,
                    projectEntries = projectEntries,
                    linuxLabel = linuxLabel,
                    sessionCount = sessions.size,
                )
                HomeFilter.CHATS -> HomeChatsSection(vm = vm, convs = convs)
                HomeFilter.PROJECTS -> HomeProjectsSection(vm = vm, android = android, entries = projectEntries)
                HomeFilter.LINUX -> HomeLinuxSection(vm = vm, linuxLabel = linuxLabel, sessionCount = sessions.size)
                HomeFilter.MODELS -> HomeModelsSection(vm = vm)
                HomeFilter.TOKENS -> HomeTokensSection(vm = vm)
            }
        }
    }
}

@Composable
private fun HomeOverviewBody(
    vm: MainViewModel,
    android: AndroidBridge,
    convs: List<com.minetallest.openmi.data.ChatConversation>,
    projectEntries: List<File>,
    linuxLabel: String,
    sessionCount: Int,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val pagerState = rememberPagerState(pageCount = { 3 })
    val activeConv = convs.firstOrNull { it.id == vm.activeConversationId } ?: convs.firstOrNull()
    val activeModel = vm.models.firstOrNull { it.id == s.selectedModel }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // ==================== Hero Pager Carousel (Matches Ivy Wallet Hero Card) ====================
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = 16.dp),
                pageSpacing = 12.dp,
                modifier = Modifier.fillMaxWidth(),
            ) { page ->
                when (page) {
                    0 -> HeroFeatureCard(
                        containerColor = tonal(Safe).first,
                        contentColor = tonal(Safe).second,
                        badgeIcon = Sym.AutoAwesome,
                        title = activeConv?.title?.takeIf { it.isNotBlank() && activeConv.messages.isNotEmpty() }
                            ?: "Openmi Coding Agent",
                        subtitle = "${activeModel?.shownName ?: s.selectedModel} · ${activeConv?.messages?.size ?: 0} messages",
                        previewTitle = "Workspace: ${vm.activeWorkspaceDir().name}",
                        previewLine1 = "$ openmi run",
                        previewLine2 = "Auto-tools active",
                        onClick = { vm.currentTab = MainTab.CHAT },
                    )
                    1 -> HeroFeatureCard(
                        containerColor = cs.primaryContainer,
                        contentColor = cs.onPrimaryContainer,
                        badgeIcon = Sym.Terminal,
                        title = "On-Device $linuxLabel",
                        subtitle = "${vm.paths.termuxArch} · $sessionCount active shell${if (sessionCount == 1) "" else "s"}",
                        previewTitle = if (vm.paths.isLinuxRootfsInstalled) "PRoot Ready" else "Quick Setup",
                        previewLine1 = "bash · git · python3",
                        previewLine2 = "node · npm · rg",
                        onClick = {
                            if (vm.paths.isLinuxRootfsInstalled) vm.currentTab = MainTab.TERMINAL
                            else vm.openLinuxSetup()
                        },
                    )
                    else -> HeroFeatureCard(
                        containerColor = cs.tertiaryContainer,
                        contentColor = cs.onTertiaryContainer,
                        badgeIcon = Sym.AccountBalanceWallet,
                        title = "${formatTokens(vm.credits.totalAvailableUnits)} Tokens",
                        subtitle = "Plan: ${vm.credits.plan.uppercase()} · FIFO Bundle Wallet",
                        previewTitle = "Starter + Bundles",
                        previewLine1 = "Free: ${formatTokens(vm.credits.quotaWallet)}",
                        previewLine2 = "Coins: ${vm.credits.walletCredit}",
                        onClick = { vm.overlay = OverlayScreen.PLANS },
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Animated Pill Dot Indicators
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { i ->
                    val active = pagerState.currentPage == i
                    val w by animateDpAsState(if (active) 24.dp else 7.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "dot_w")
                    Box(
                        Modifier
                            .size(width = w, height = 7.dp)
                            .clip(Pill)
                            .background(if (active) cs.primary else cs.outlineVariant.copy(alpha = 0.55f)),
                    )
                }
            }
        }

        // ==================== Compact Status Pill Strip (Matches Updates Pill Card) ====================
        Surface(
            onClick = { vm.haptic(H.SELECTION); vm.overlay = OverlayScreen.PLANS },
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Overlapping mini badges like the screenshot
                Box(Modifier.width(54.dp).height(34.dp), contentAlignment = Alignment.CenterStart) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(cs.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.AutoAwesome, null, tint = cs.onPrimary, modifier = Modifier.size(16.dp))
                    }
                    Box(
                        Modifier
                            .offset(x = 20.dp)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(cs.tertiary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.Bolt, null, tint = cs.onTertiary, modifier = Modifier.size(16.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "${formatTokens(vm.credits.totalAvailableUnits)} tokens ready",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${vm.models.size} models · ${vm.userProviders.size} BYOK · v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    onClick = { vm.haptic(H.SELECTION); vm.showModelSheet = true },
                    shape = Pill,
                    color = cs.secondaryContainer,
                ) {
                    Text(
                        "Models",
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = cs.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // ==================== "Recommended For You" Scalloped Medallion Cards ====================
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Recommended For You",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                color = cs.onSurface,
                modifier = Modifier.padding(horizontal = 18.dp),
            )

            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MedallionCard(
                    accent = Color(0xFF0EA5E9),
                    icon = Sym.AutoAwesome,
                    title = "Build an App",
                    subtitle = "AI Coding · Auto-Run",
                    onClick = {
                        vm.createNewConversation()
                        vm.openPromptInChat("Help me scaffold a clean project in my workspace and run it.")
                    },
                )
                MedallionCard(
                    accent = Color(0xFF6366F1),
                    icon = Sym.Terminal,
                    title = "Linux Shell",
                    subtitle = "$linuxLabel · PRoot PTY",
                    onClick = { vm.currentTab = MainTab.TERMINAL },
                )
                MedallionCard(
                    accent = Color(0xFFEC4899),
                    icon = Sym.Backup,
                    title = "Backup ZIP",
                    subtitle = "Save Workspace Safely",
                    onClick = { android.pickZipToExport(vm.activeWorkspaceDir()) },
                )
                MedallionCard(
                    accent = Safe,
                    icon = Sym.Key,
                    title = "BYOK Keys",
                    subtitle = "${vm.userProviders.size} Custom Providers",
                    onClick = { vm.showByokSheet = true },
                )
                if (vm.hasAdminAccess) {
                    MedallionCard(
                        accent = Caution,
                        icon = Sym.AdminPanelSettings,
                        title = "Admin Panel",
                        subtitle = "Users · Plans · Notices",
                        onClick = {
                            vm.loadAdminAll()
                            vm.overlay = OverlayScreen.ADMIN
                        },
                    )
                }
            }
        }

        // ==================== Recent Chats (Visible, Never Hidden in a Drawer) ====================
        Column(Modifier.padding(horizontal = 16.dp)) {
            SectionTitle(
                "Recent Chats",
                action = {
                    TextButton(onClick = { vm.haptic(H.SELECTION); vm.showHistorySheet = true }) {
                        Text("See all")
                    }
                },
            )
            val recent = convs.take(4)
            recent.forEachIndexed { idx, conv ->
                val isSelected = conv.id == vm.activeConversationId
                GroupItem(
                    i = idx,
                    n = recent.size,
                    selected = isSelected,
                    onClick = {
                        vm.selectConversation(conv.id)
                        vm.currentTab = MainTab.CHAT
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TonalIcon(Sym.Chat, if (isSelected) cs.primary else cs.secondary, size = 38.dp)
                        Spacer(Modifier.width(12.dp))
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
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                    }
                }
            }
        }

        // ==================== Recent Workspace Projects ====================
        if (projectEntries.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                SectionTitle(
                    "Workspace",
                    subtitle = vm.activeWorkspaceDir().absolutePath.replace(vm.paths.homeDir.absolutePath, "~"),
                    action = {
                        TextButton(onClick = { vm.haptic(H.SELECTION); vm.currentTab = MainTab.WORKSPACE }) {
                            Text("Browse")
                        }
                    },
                )
                val shown = projectEntries.take(4)
                shown.forEachIndexed { idx, file ->
                    GroupItem(
                        i = idx,
                        n = shown.size,
                        onClick = {
                            if (file.isDirectory) vm.setWorkspaceDir(file)
                            vm.currentTab = MainTab.WORKSPACE
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TonalIcon(
                                if (file.isDirectory) Sym.FolderFilled else Sym.Code,
                                if (file.isDirectory) cs.primary else cs.tertiary,
                                size = 38.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (file.isDirectory) "${file.list()?.size ?: 0} items" else "${file.length()} bytes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroFeatureCard(
    containerColor: Color,
    contentColor: Color,
    badgeIcon: ImageVector,
    title: String,
    subtitle: String,
    previewTitle: String,
    previewLine1: String,
    previewLine2: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(176.dp)
            .springClick(RoundedCornerShape(28.dp), onClick = onClick)
            .background(containerColor)
            .padding(18.dp),
    ) {
        // Tilted mini device preview on the right (echoes the reference hero visual)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
            shadowElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(136.dp)
                .height(132.dp)
                .graphicsLayer {
                    rotationZ = 6f
                    translationX = 8.dp.toPx()
                    translationY = 14.dp.toPx()
                },
        ) {
            Column(
                Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    previewTitle,
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            previewLine1,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            previewLine2,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Left app icon tile + title/subtitle
        Column(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.62f),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(badgeIcon, null, tint = contentColor, modifier = Modifier.size(26.dp))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Pastel tonal card with Cookie12Sided scalloped icon medallion (exact match to screenshot bottom cards). */
@Composable
private fun MedallionCard(
    accent: Color,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val (bg, fg) = tonal(accent)
    Column(
        Modifier
            .width(164.dp)
            .height(210.dp)
            .springClick(RoundedCornerShape(28.dp), onClick = onClick)
            .background(bg)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            Modifier
                .size(110.dp)
                .background(fg.copy(alpha = 0.14f), MaterialShapes.Cookie12Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
        Column(Modifier.fillMaxWidth()) {
            Text(
                title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = fg.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun UpdateBannerCard(
    state: UpdateState,
    onDownload: (com.minetallest.openmi.update.AppReleaseInfo) -> Unit,
    onInstall: (File) -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    when (state) {
        is UpdateState.Available -> {
            Surface(
                onClick = onOpenDetails,
                shape = RoundedCornerShape(28.dp),
                color = cs.primaryContainer,
                modifier = modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(42.dp).background(cs.primary, MaterialShapes.Cookie9Sided.toShape()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.SystemUpdate, null, tint = cs.onPrimary, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Update ${state.release.versionTag}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = cs.onPrimaryContainer,
                        )
                        Text(
                            state.release.notes.lineSequence().firstOrNull()?.take(60) ?: "New Openmi release available",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = { onDownload(state.release) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Update")
                    }
                }
            }
        }
        is UpdateState.Downloading -> {
            Surface(
                onClick = onOpenDetails,
                shape = RoundedCornerShape(28.dp),
                color = cs.surfaceContainerHigh,
                modifier = modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.Downloading, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Downloading ${state.release.versionTag}… ${(state.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    LinearWavyProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        is UpdateState.ReadyToInstall -> {
            Surface(
                onClick = { onInstall(state.apkFile) },
                shape = RoundedCornerShape(28.dp),
                color = tonal(Safe).first,
                modifier = modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(42.dp).background(Safe, MaterialShapes.Cookie9Sided.toShape()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.DownloadDone, null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Openmi ${state.release.versionTag} ready",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = tonal(Safe).second,
                        )
                        Text(
                            "Downloaded & verified · Tap to install",
                            style = MaterialTheme.typography.bodySmall,
                            color = tonal(Safe).second.copy(alpha = 0.85f),
                        )
                    }
                    Button(
                        onClick = { onInstall(state.apkFile) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Install")
                    }
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun HomeChatsSection(
    vm: MainViewModel,
    convs: List<com.minetallest.openmi.data.ChatConversation>,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CtaButton(
            text = "Start New AI Chat",
            icon = Sym.Add,
            tonal = true,
            onClick = {
                vm.createNewConversation()
                vm.currentTab = MainTab.CHAT
            },
        )
        if (convs.isEmpty()) {
            EmptyState(Sym.Chat, "No chats yet", "Tap above to start coding with Openmi.")
        } else {
            Column {
                convs.forEachIndexed { idx, conv ->
                    val selected = conv.id == vm.activeConversationId
                    GroupItem(
                        i = idx,
                        n = convs.size,
                        selected = selected,
                        onClick = {
                            vm.selectConversation(conv.id)
                            vm.currentTab = MainTab.CHAT
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TonalIcon(Sym.Chat, if (selected) cs.primary else cs.secondary, size = 38.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(conv.title.ifBlank { "New Chat" }, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${conv.messages.size} messages · ${conv.modelId}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            IconButton(onClick = { vm.haptic(H.LIGHT); vm.deleteConversation(conv.id) }) {
                                Icon(Sym.DeleteOutline, "Delete", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeProjectsSection(
    vm: MainViewModel,
    android: AndroidBridge,
    entries: List<File>,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { vm.haptic(H.SELECTION); android.pickFilesToImport(vm.activeWorkspaceDir()) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Sym.FileUpload, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import")
            }
            FilledTonalButton(
                onClick = { vm.haptic(H.SELECTION); android.pickZipToExport(vm.activeWorkspaceDir()) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Sym.Backup, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Backup ZIP")
            }
        }
        if (entries.isEmpty()) {
            EmptyState(Sym.FolderOpen, "No workspace items yet", "Open Files to create a project folder or import files from Android.")
        } else {
            Column {
                entries.forEachIndexed { idx, file ->
                    GroupItem(
                        i = idx,
                        n = entries.size,
                        onClick = {
                            if (file.isDirectory) vm.setWorkspaceDir(file)
                            vm.currentTab = MainTab.WORKSPACE
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TonalIcon(if (file.isDirectory) Sym.FolderFilled else Sym.Code, if (file.isDirectory) cs.primary else cs.tertiary, size = 38.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (file.isDirectory) "${file.list()?.size ?: 0} items" else "${file.length()} bytes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeLinuxSection(
    vm: MainViewModel,
    linuxLabel: String,
    sessionCount: Int,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingRow(
            i = 0, n = 2,
            icon = Sym.Terminal, iconColor = Safe,
            title = "Open $linuxLabel Terminal",
            subtitle = "$sessionCount active shell session(s) · Arch: ${vm.paths.termuxArch}",
            onClick = { vm.currentTab = MainTab.TERMINAL },
        )
        SettingRow(
            i = 1, n = 2,
            icon = Sym.Download, iconColor = cs.primary,
            title = "Set Up / Switch Linux Distro",
            subtitle = if (vm.paths.isLinuxRootfsInstalled) "Installed: $linuxLabel (PRoot)" else "Install Alpine (~3.5 MB) or Ubuntu (~28 MB)",
            onClick = { vm.openLinuxSetup() },
        )
    }
}

@Composable
private fun HomeModelsSection(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            vm.models.forEachIndexed { idx, m ->
                val selected = s.selectedModel == m.id
                GroupItem(
                    i = idx,
                    n = vm.models.size,
                    selected = selected,
                    onClick = {
                        vm.updateSettings { it.copy(selectedModel = m.id) }
                        vm.haptic(H.SUCCESS)
                        vm.showToast("Model: ${m.shownName}")
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TonalIcon(
                            if (m.isByok) Sym.Key else if (m.paidOnly) Sym.Diamond else Sym.AutoAwesome,
                            if (m.paidOnly) cs.tertiary else cs.primary,
                            size = 38.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.shownName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${m.tokenMultiplier}x · ${formatTokens(m.contextWindow.toLong())} ctx", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        if (selected) Icon(Sym.CheckCircle, null, tint = cs.primary)
                    }
                }
            }
        }
        CtaButton(
            text = "Manage BYOK Providers",
            icon = Sym.Key,
            tonal = true,
            onClick = { vm.showByokSheet = true },
        )
    }
}

@Composable
private fun HomeTokensSection(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val c = vm.credits
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = cs.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Available Balance", style = MaterialTheme.typography.labelLarge, color = cs.onPrimaryContainer.copy(alpha = 0.8f))
                Text(formatTokens(c.totalAvailableUnits) + " tokens", style = MaterialTheme.typography.displaySmallEmphasized, color = cs.onPrimaryContainer)
                Text(
                    "Plan: ${c.plan.uppercase()} · Non-expiring wallet: ${formatTokens(c.quotaWallet)} · ${c.walletCredit} Coins",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                )
            }
        }
        CtaButton(
            text = "Open Tokens & SociaBuzz Bundles",
            icon = Sym.AccountBalanceWallet,
            onClick = { vm.overlay = OverlayScreen.PLANS },
        )
    }
}

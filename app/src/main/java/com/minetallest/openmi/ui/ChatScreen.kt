package com.minetallest.openmi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.data.Announcement
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.data.formatTokenBalance
import com.minetallest.openmi.data.formatTokens
import com.minetallest.openmi.data.normalizeReasoningEffort
import com.minetallest.openmi.data.reasoningEffortOption
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val WAITING_LINES = listOf(
    "Thinking…",
    "Running…",
    "Editing…",
)

private data class StarterPrompt(
    val icon: ImageVector,
    val label: String,
    val prompt: String,
)

private val STARTER_PROMPTS = listOf(
    StarterPrompt(
        icon = Sym.Code,
        label = "Explain this workspace",
        prompt = "Inspect my current workspace directory and summarize the project structure and key files.",
    ),
    StarterPrompt(
        icon = Sym.Terminal,
        label = "Check Linux tools",
        prompt = "Run a quick check of the on-device Linux environment, available compilers/runtimes, and disk space.",
    ),
    StarterPrompt(
        icon = Sym.RocketLaunch,
        label = "Start a new project",
        prompt = "Help me scaffold a clean starter project in this workspace. Suggest 3 quick options.",
    ),
)

@Composable
fun ChatScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val convs by vm.conversations.collectAsState()
    val activeConv = remember(convs, vm.activeConversationId) {
        convs.firstOrNull { it.id == vm.activeConversationId } ?: convs.firstOrNull()
    }
    val messages = activeConv?.messages.orEmpty()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var input by rememberSaveable { mutableStateOf("") }
    var showComposerTools by remember { mutableStateOf(false) }
    val seenIds = remember(activeConv?.id) { mutableSetOf<String>() }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    // Consume shared text / "Ask Openmi" / quick prompt drafts
    LaunchedEffect(vm.pendingChatDraft) {
        if (vm.pendingChatDraft.isNotBlank()) {
            input = if (input.isBlank()) vm.pendingChatDraft else "$input\n${vm.pendingChatDraft}"
            vm.pendingChatDraft = ""
        }
    }

    val activeNotices = remember(vm.announcements, s.dismissedAnnouncementIds) {
        vm.announcements.filter { it.isActive && it.id !in s.dismissedAnnouncementIds }
    }

    val isNearBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    // Smoothly animate on new message; follow streaming chunks without restarting spring animation per token
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && isNearBottom) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }
    LaunchedEffect(messages.lastOrNull()?.content?.length, messages.lastOrNull()?.tools?.size) {
        if (messages.isNotEmpty() && isNearBottom && vm.isAgentRunning) {
            runCatching { listState.scrollToItem(messages.lastIndex) }
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || vm.isAgentRunning) return
        vm.haptic(H.LIGHT)
        showComposerTools = false
        input = ""
        vm.sendMessage(clean)
    }

    val activeModel = remember(vm.models, s.selectedModel) {
        vm.models.firstOrNull { it.id == s.selectedModel }
    }
    val activeModelLabel = activeModel?.shownName ?: s.selectedModel

    val greetingName = remember(session.displayName, session.email) {
        session.displayName.trim().substringBefore(' ').ifBlank {
            session.email.substringBefore('@').trim().replaceFirstChar { it.uppercase() }
        }
    }
    val avatarInitial = remember(greetingName) {
        greetingName.firstOrNull()?.uppercase() ?: ""
    }

    // Soft Material 3 ambient bottom wash on empty chat (respects OLED pure black)
    val glowAlpha by animateFloatAsState(
        targetValue = if (messages.isEmpty() && !s.isOled) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "ambient_glow",
    )

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = Color.Black.copy(alpha = 0.36f),
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = if (s.isOled) Color.Black else cs.surfaceContainerLow,
                drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                modifier = Modifier.widthIn(max = 296.dp),
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    // Minimal Sidebar Header
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .springClick(MaterialShapes.Cookie9Sided.toShape()) { vm.onLogoTap() }
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(OpenmiLogoVector, "Openmi", tint = cs.onPrimaryContainer, modifier = Modifier.size(19.dp))
                        }
                        Text(
                            "Openmi",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = cs.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier
                                .size(36.dp)
                                .springClick(CircleShape) {
                                    scope.launch { drawerState.close() }
                                    vm.showSearchSheet = true
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.Search, "Search", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // New Chat Pill Button
                    Surface(
                        onClick = {
                            vm.haptic(H.LIGHT)
                            vm.createNewConversation()
                            scope.launch { drawerState.close() }
                        },
                        shape = Pill,
                        color = cs.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Sym.EditNote, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(19.dp))
                            Text(
                                "New chat",
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                color = cs.onPrimaryContainer,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Text(
                        "Chats",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )

                    // Smooth Conversation List
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(convs, key = { it.id }) { conv ->
                            val selected = conv.id == activeConv?.id
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .springClick(Pill) {
                                        vm.selectConversation(conv.id)
                                        scope.launch { drawerState.close() }
                                    }
                                    .background(if (selected) cs.secondaryContainer else Color.Transparent, Pill)
                                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    conv.title.ifBlank { "New chat" },
                                    style = if (selected) MaterialTheme.typography.bodyMediumEmphasized else MaterialTheme.typography.bodyMedium,
                                    color = if (selected) cs.onSecondaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (convs.size > 1) {
                                    Box(
                                        Modifier
                                            .size(30.dp)
                                            .springClick(CircleShape) { vm.deleteConversation(conv.id) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Sym.Close,
                                            "Delete",
                                            tint = (if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant).copy(alpha = 0.7f),
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Minimal Sidebar Footer
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val activeProjectLabel = remember(s.activeWorkspacePath, s.savedProjects) {
                            vm.activeProjectName(s)
                        }
                        Surface(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                scope.launch { drawerState.close() }
                                vm.currentTab = MainTab.WORKSPACE
                            },
                            shape = Pill,
                            color = cs.primaryContainer.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Sym.CheckCircle, "Selected project", tint = cs.primary, modifier = Modifier.size(15.dp))
                                Text(
                                    activeProjectLabel,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Surface(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                scope.launch { drawerState.close() }
                                vm.overlay = OverlayScreen.PLANS
                            },
                            shape = Pill,
                            color = cs.surfaceContainerHigh,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Sym.Bolt, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                                Text(
                                    formatTokenBalance(vm.credits.totalAvailableUnits),
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            if (glowAlpha > 0.01f) {
                val light = cs.isLight
                val glowTop = Color.Transparent
                val glowMid = cs.primaryContainer.copy(alpha = (if (light) 0.24f else 0.12f) * glowAlpha)
                val glowBot = cs.tertiaryContainer.copy(alpha = (if (light) 0.36f else 0.16f) * glowAlpha)
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to glowTop,
                                0.48f to glowTop,
                                0.78f to glowMid,
                                1.0f to glowBot,
                            ),
                        ),
                )
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = bottomPadding),
            ) {
                // Gemini-inspired Minimalist Material 3 Top Bar
                Row(
                    Modifier
                        .fillMaxWidth()
                        .readableWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Two-line menu icon -> Smooth Sidebar
                    Box(
                        Modifier
                            .size(40.dp)
                            .springClick(CircleShape) { scope.launch { drawerState.open() } },
                        contentAlignment = Alignment.Center,
                    ) {
                        TwoLineMenuIcon(tint = cs.onSurface)
                    }

                    // Inline Brand + Model selector (or Active Chat Title + Model subtitle)
                    Row(
                        Modifier
                            .weight(1f)
                            .springClick(Pill) { vm.showModelSheet = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (messages.isEmpty()) {
                            Text(
                                text = "Openmi",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 20.sp,
                                ),
                                color = cs.onSurface,
                                maxLines = 1,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = activeModelLabel,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Normal,
                                    fontSize = 18.sp,
                                ),
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                Sym.ExpandMore,
                                contentDescription = "Model",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Column(Modifier.weight(1f, fill = false)) {
                                Text(
                                    text = activeConv?.title?.takeIf { it.isNotBlank() } ?: "Openmi",
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = activeModelLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        Sym.ExpandMore,
                                        contentDescription = "Model",
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }

                    // New Chat button
                    Box(
                        Modifier
                            .size(40.dp)
                            .springClick(CircleShape) { vm.createNewConversation() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Sym.EditNote,
                            contentDescription = "New Chat",
                            tint = cs.onSurface,
                            modifier = Modifier.size(23.dp),
                        )
                    }

                    // Notifications Inbox button with live unread badge
                    Box(
                        Modifier
                            .size(38.dp)
                            .springClick(CircleShape) {
                                vm.haptic(H.LIGHT)
                                vm.showNotificationsSheet = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (vm.unreadNotificationsCount > 0) Sym.NotificationsFilled else Sym.Notifications,
                            contentDescription = "Notifications",
                            tint = if (vm.unreadNotificationsCount > 0) cs.primary else cs.onSurface,
                            modifier = Modifier.size(21.dp),
                        )
                        if (vm.unreadNotificationsCount > 0) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 5.dp, end = 5.dp)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(cs.error),
                            )
                        }
                    }

                    // Account Avatar button with live status dot
                    Box(
                        Modifier
                            .size(36.dp)
                            .springClick(CircleShape) { vm.showAccountSheet = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (avatarInitial.isNotBlank()) {
                                Text(
                                    avatarInitial,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = cs.onPrimaryContainer,
                                )
                            } else {
                                Icon(Sym.Person, "Account", tint = cs.onPrimaryContainer, modifier = Modifier.size(18.dp))
                            }
                        }
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(cs.surface)
                                .padding(1.5.dp)
                                .clip(CircleShape)
                                .background(if (vm.isAgentRunning) cs.tertiary else Safe),
                        )
                    }
                }

                // Admin announcements banner
                AnimatedVisibility(activeNotices.isNotEmpty()) {
                    activeNotices.firstOrNull()?.let { notice ->
                        AnnouncementBanner(
                            notice = notice,
                            onDismiss = { vm.haptic(H.LIGHT); vm.dismissAnnouncement(notice.id) },
                        )
                    }
                }

                // Compact checklist strip when AI uses todo_write
                AnimatedVisibility(vm.activeTodos.isNotEmpty()) {
                    val done = vm.activeTodos.count { it.status == "completed" }
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().readableWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Sym.TaskAlt, null, tint = Safe, modifier = Modifier.size(15.dp))
                            Text(
                                "$done/${vm.activeTodos.size}",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                            )
                            vm.activeTodos.firstOrNull { it.status == "in_progress" }?.let { active ->
                                Text(
                                    active.content,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                // Center Canvas: Gemini-Inspired Hero Empty State or Smooth Message Feed
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) {
                        ChatEmptyHero(
                            greetingName = greetingName,
                            isRefreshing = vm.isRefreshingAccount,
                            onLogoTap = { vm.onLogoTap() },
                            onSelectPrompt = { prompt -> send(prompt) },
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().readableWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(messages, key = { it.id }) { msg ->
                                MessageEntrance(
                                    id = msg.id,
                                    isUser = msg.role == "user",
                                    seenIds = seenIds,
                                ) {
                                    ChatMessageBubble(
                                        msg = msg,
                                        onRunInTerminal = { code ->
                                            vm.haptic(H.MEDIUM)
                                            vm.terminalService.value?.ensureDefaultSession()?.write("$code\n")
                                            vm.currentTab = MainTab.TERMINAL
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Floating Scroll-to-Bottom Pill when scrolled up
                    androidx.compose.animation.AnimatedVisibility(
                        visible = messages.isNotEmpty() && !isNearBottom,
                        enter = fadeIn() + scaleIn(initialScale = 0.85f),
                        exit = fadeOut() + scaleOut(targetScale = 0.85f),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                    ) {
                        SmallFloatingActionButton(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                scope.launch {
                                    if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
                                }
                            },
                            shape = CircleShape,
                            containerColor = cs.secondaryContainer,
                            contentColor = cs.onSecondaryContainer,
                        ) {
                            Icon(Sym.ArrowDownward, "Latest", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Bottom Area: Expandable Tools + Floating Pill Composer
                Column(
                    Modifier
                        .readableWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Quick-Actions Tray toggled by '+' in the composer
                    AnimatedVisibility(
                        visible = showComposerTools,
                        enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                        exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ComposerQuickChip(
                                icon = Sym.FileUpload,
                                label = "Import",
                                onClick = {
                                    showComposerTools = false
                                    android.pickFilesToImport(vm.activeWorkspaceDir())
                                },
                            )
                            ComposerQuickChip(
                                icon = Sym.Key,
                                label = "BYOK",
                                onClick = {
                                    showComposerTools = false
                                    vm.showByokSheet = true
                                },
                            )
                            ComposerQuickChip(
                                icon = Sym.Search,
                                label = "Search",
                                onClick = {
                                    showComposerTools = false
                                    vm.showSearchSheet = true
                                },
                            )
                            ComposerQuickChip(
                                icon = Sym.AutoAwesome,
                                label = "Model",
                                onClick = {
                                    showComposerTools = false
                                    vm.showModelSheet = true
                                },
                            )
                            ComposerQuickChip(
                                icon = Sym.Psychology,
                                label = "Effort",
                                onClick = {
                                    showComposerTools = false
                                    vm.showEffortSheet = true
                                },
                            )
                        }
                    }

                    // Compact context pills above the composer (Workspace + Effort + Tokens)
                    Row(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val pillBg = if (s.isOled) {
                            cs.surfaceContainerHigh
                        } else if (cs.isLight) {
                            cs.surfaceContainerLowest.copy(alpha = 0.88f)
                        } else {
                            cs.surfaceContainerHigh.copy(alpha = 0.88f)
                        }

                        val composerProjectLabel = remember(s.activeWorkspacePath, s.savedProjects) {
                            vm.activeProjectName(s)
                        }
                        Surface(
                            onClick = { vm.haptic(H.SELECTION); vm.currentTab = MainTab.WORKSPACE },
                            shape = Pill,
                            color = cs.primaryContainer.copy(alpha = if (s.isOled) 0.35f else 0.72f),
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(Sym.CheckCircle, "Selected project", tint = cs.primary, modifier = Modifier.size(14.dp))
                                Text(
                                    composerProjectLabel,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 136.dp),
                                )
                            }
                        }

                        val effortOpt = remember(s.reasoningEffort) { reasoningEffortOption(s.reasoningEffort) }
                        val customEffort = normalizeReasoningEffort(s.reasoningEffort) != "auto"
                        Surface(
                            onClick = { vm.haptic(H.SELECTION); vm.showEffortSheet = true },
                            shape = Pill,
                            color = if (customEffort) {
                                cs.tertiaryContainer.copy(alpha = if (s.isOled) 0.42f else 0.82f)
                            } else {
                                pillBg
                            },
                            border = if (customEffort) BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.5f)) else null,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    Sym.Psychology,
                                    contentDescription = "Reasoning effort",
                                    tint = if (customEffort) cs.onTertiaryContainer else cs.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    if (customEffort) effortOpt.shortLabel else "Auto",
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = if (customEffort) cs.onTertiaryContainer else cs.onSurface,
                                    maxLines = 1,
                                )
                            }
                        }

                        Surface(
                            onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.PLANS },
                            shape = Pill,
                            color = pillBg,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Sym.Bolt, null, tint = cs.primary, modifier = Modifier.size(14.dp))
                                Text(
                                    formatTokenBalance(vm.credits.totalAvailableUnits),
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onSurface,
                                )
                            }
                        }
                    }

                    // Gemini-inspired Floating Pill Input Bar
                    val busy = vm.isAgentRunning
                    val plusRotation by animateFloatAsState(
                        targetValue = if (showComposerTools) 45f else 0f,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "plus_rot",
                    )
                    val composerBg = when {
                        s.isOled -> Color.Black
                        cs.isLight -> cs.surfaceContainerLowest
                        else -> cs.surfaceContainerHigh
                    }
                    val composerBorder = when {
                        s.isOled -> BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f))
                        cs.isLight -> BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.25f))
                        else -> BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.20f))
                    }

                    Surface(
                        shape = RoundedCornerShape(30.dp),
                        color = composerBg,
                        shadowElevation = if (s.isOled) 0.dp else 6.dp,
                        border = composerBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // '+' Quick actions toggle button
                            Box(
                                Modifier
                                    .size(42.dp)
                                    .springClick(CircleShape) { showComposerTools = !showComposerTools },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Sym.Add,
                                    contentDescription = "Tools",
                                    tint = if (showComposerTools) cs.primary else cs.onSurface,
                                    modifier = Modifier
                                        .size(24.dp)
                                        .graphicsLayer { rotationZ = plusRotation },
                                )
                            }

                            // Text input field
                            BasicTextField(
                                value = input,
                                onValueChange = { input = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 28.dp)
                                    .padding(vertical = 6.dp, horizontal = 2.dp),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                                cursorBrush = SolidColor(cs.primary),
                                maxLines = 5,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = ImeAction.Send,
                                ),
                                keyboardActions = KeyboardActions(onSend = { send(input) }),
                                decorationBox = { field ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (input.isEmpty()) {
                                            Text(
                                                "Ask Openmi",
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = cs.onSurfaceVariant.copy(alpha = 0.78f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        field()
                                    }
                                },
                            )

                            // Quick file import button when idle
                            AnimatedVisibility(
                                visible = input.isBlank() && !busy,
                                enter = fadeIn() + expandHorizontally(),
                                exit = fadeOut() + shrinkHorizontally(),
                            ) {
                                Box(
                                    Modifier
                                        .size(38.dp)
                                        .springClick(CircleShape) {
                                            android.pickFilesToImport(vm.activeWorkspaceDir())
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Sym.FileUpload,
                                        contentDescription = "Import",
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            // Primary circular Send / Stop pill button
                            val canSend = busy || input.isNotBlank()
                            Surface(
                                onClick = {
                                    if (busy) {
                                        vm.haptic(H.LIGHT)
                                        vm.stopAgent()
                                    } else if (input.isNotBlank()) {
                                        send(input)
                                    }
                                },
                                enabled = canSend,
                                shape = CircleShape,
                                color = when {
                                    busy -> cs.tertiaryContainer
                                    input.isNotBlank() -> cs.primary
                                    else -> cs.primaryContainer.copy(alpha = 0.72f)
                                },
                                modifier = Modifier.size(42.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    AnimatedContent(busy, label = "send_stop") { running ->
                                        if (running) {
                                            Box(
                                                Modifier
                                                    .size(13.dp)
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .background(cs.onTertiaryContainer),
                                            )
                                        } else {
                                            Icon(
                                                Sym.ArrowUpward,
                                                contentDescription = "Send",
                                                tint = if (input.isNotBlank()) cs.onPrimary else cs.onPrimaryContainer,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Minimalist two-line menu icon matching Gemini's airy header. */
@Composable
private fun TwoLineMenuIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        val stroke = 2.dp.toPx()
        val padX = size.width * 0.14f
        val topY = size.height * 0.36f
        val botY = size.height * 0.64f
        drawLine(
            color = tint,
            start = Offset(padX, topY),
            end = Offset(size.width - padX, topY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(padX, botY),
            end = Offset(size.width - padX, botY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun ComposerQuickChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = Pill,
        color = cs.surfaceContainerHigh,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, tint = cs.primary, modifier = Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelMediumEmphasized, color = cs.onSurface)
        }
    }
}

@Composable
private fun AnnouncementBanner(notice: Announcement, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (notice.severity) {
        "critical" -> cs.errorContainer to cs.onErrorContainer
        "warning" -> cs.tertiaryContainer to cs.onTertiaryContainer
        else -> cs.secondaryContainer to cs.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = bg,
        modifier = Modifier.fillMaxWidth().readableWidth().padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Sym.Campaign, null, tint = fg, modifier = Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(notice.title, style = MaterialTheme.typography.labelLargeEmphasized, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (notice.body.isNotBlank()) {
                    Text(notice.body, style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.88f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Sym.Close, "Dismiss", tint = fg, modifier = Modifier.size(15.dp))
            }
        }
    }
}

/** Gemini-inspired centered sparkle hero, personalized greeting, and minimal starter suggestions. */
@Composable
private fun ChatEmptyHero(
    greetingName: String,
    isRefreshing: Boolean,
    onLogoTap: () -> Unit,
    onSelectPrompt: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sparkleBrush = remember(cs.primary, cs.tertiary, cs.secondary) {
        Brush.linearGradient(
            colors = listOf(cs.primary, cs.tertiary, cs.secondary),
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.weight(0.9f, fill = false))

        // Theme-adaptive gradient sparkle emblem (10 taps triggers hidden admin)
        Box(
            Modifier
                .size(52.dp)
                .reveal(0)
                .springClick(CircleShape) { onLogoTap() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = OpenmiLogoVector,
                contentDescription = "Openmi",
                tint = cs.primary,
                modifier = Modifier
                    .size(44.dp)
                    .graphicsLayer(alpha = 0.99f)
                    .drawWithContent {
                        drawContent()
                        drawRect(brush = sparkleBrush, blendMode = BlendMode.SrcAtop)
                    },
            )
        }

        Spacer(Modifier.height(14.dp))

        val greetingText = when {
            isRefreshing -> "Syncing…"
            greetingName.isNotBlank() -> "Your move,\n$greetingName!"
            else -> "Your move!"
        }
        Text(
            text = greetingText,
            style = MaterialTheme.typography.headlineLargeEmphasized.copy(
                lineHeight = 40.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = cs.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.reveal(1),
        )

        Spacer(Modifier.height(40.dp))

        // Clean borderless suggestion rows (Gemini style)
        Column(
            Modifier.fillMaxWidth().widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            STARTER_PROMPTS.forEachIndexed { idx, item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .reveal(idx + 2)
                        .springClick(RoundedCornerShape(16.dp)) { onSelectPrompt(item.prompt) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Spacer(Modifier.weight(0.5f, fill = false))
    }
}

/** Spring-up entrance for new chat bubbles (plays once per message ID). */
@Composable
private fun MessageEntrance(
    id: String,
    isUser: Boolean,
    seenIds: MutableSet<String>,
    content: @Composable () -> Unit,
) {
    val calm = LocalSettings.current.disableAnimations
    val alreadyShown = id in seenIds || calm
    val k = remember(id) { Animatable(if (alreadyShown) 1f else 0f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(id) {
        if (!alreadyShown) {
            seenIds.add(id)
            k.animateTo(1f, spec)
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = k.value.coerceIn(0f, 1f)
                translationY = (1f - k.value) * 32.dp.toPx()
                val s = 0.92f + 0.08f * k.value
                scaleX = s
                scaleY = s
                transformOrigin = TransformOrigin(if (isUser) 1f else 0f, 1f)
            },
    ) {
        content()
    }
}

@Composable
private fun WaitingIndicator() = Row(verticalAlignment = Alignment.CenterVertically) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1400)
            step++
        }
    }
    LoadingIndicator(Modifier.size(24.dp))
    AnimatedContent(
        targetState = WAITING_LINES[step % WAITING_LINES.size],
        transitionSpec = {
            (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut())
        },
        label = "waiting_line",
    ) { line ->
        Text(
            line,
            Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChatMessageBubble(
    msg: ChatMessage,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    val clipboard = LocalClipboardManager.current
    val fontScale = LocalFontScale.current
    val isUser = msg.role == "user"

    if (isUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .padding(start = 48.dp)
                    .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                    .background(cs.primaryContainer)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            ) {
                SelectionContainer {
                    Text(
                        msg.content,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = (15.5f * fontScale).sp,
                            lineHeight = (22.5f * fontScale).sp,
                        ),
                        color = cs.onPrimaryContainer,
                    )
                }
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Compact Gemini-style assistant header row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(26.dp)
                        .background(cs.secondaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OpenmiLogoVector, null, Modifier.size(15.dp), tint = cs.onSecondaryContainer)
                }
                Text(
                    text = "Openmi",
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = cs.onSurfaceVariant,
                )
            }

            // Collapsible reasoning block (full width)
            if (msg.thinking.isNotBlank()) {
                var expanded by remember(msg.id) { mutableStateOf(false) }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .springClick(RoundedCornerShape(14.dp)) { expanded = !expanded }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Thinking",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                                null,
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        AnimatedVisibility(expanded) {
                            SelectionContainer {
                                Text(
                                    msg.thinking.trim(),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        lineHeight = (19f * fontScale).sp,
                                    ),
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Compact, collapsed-by-default Tool & Command rows (full width)
            msg.tools.forEach { tool ->
                ToolRunCard(tool)
            }

            // Full-width editorial Markdown response or WaitingIndicator
            if (msg.content.isNotBlank() || (msg.isStreaming && msg.tools.isEmpty())) {
                if (msg.content.isBlank()) {
                    Box(Modifier.padding(vertical = 4.dp)) {
                        WaitingIndicator()
                    }
                } else {
                    RichMarkdownContent(
                        content = msg.content,
                        onRunInTerminal = onRunInTerminal,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
            }

            // Subtle copy action bar for completed responses
            if (!msg.isStreaming && msg.content.isNotBlank()) {
                var copied by remember(msg.id) { mutableStateOf(false) }
                LaunchedEffect(copied) {
                    if (copied) {
                        delay(1600)
                        copied = false
                    }
                }
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .springClick(Pill) {
                                vm?.haptic(H.SELECTION)
                                clipboard.setText(AnnotatedString(msg.content))
                                copied = true
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            if (copied) Sym.Check else Sym.ContentCopy,
                            contentDescription = "Copy response",
                            tint = if (copied) Safe else cs.onSurfaceVariant.copy(alpha = 0.8f),
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (copied) "Copied" else "Copy",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (copied) Safe else cs.onSurfaceVariant.copy(alpha = 0.8f),
                        )
                    }
                }
            }

            msg.error?.let { err ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Sym.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(16.dp))
                        Text(err, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer)
                    }
                }
            }
        }
    }
}

/** Compact, collapsed-by-default tool / command pill that expands only when tapped. */
@Composable
private fun ToolRunCard(tool: ToolExecutionItem) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember(tool.callId) { mutableStateOf(false) }

    // Live elapsed timer for running device commands
    var elapsedSec by remember(tool.callId) { mutableIntStateOf(0) }
    LaunchedEffect(tool.callId, tool.isRunning) {
        if (tool.isRunning && tool.toolName == "run_command") {
            elapsedSec = 0
            while (true) {
                delay(1000)
                elapsedSec++
            }
        }
    }

    val statusColor = when {
        tool.timedOut -> Caution
        tool.isRunning -> if (tool.timeoutSec > 0 && elapsedSec >= (tool.timeoutSec * 3) / 4) Caution else cs.primary
        tool.exitCode == null || tool.exitCode == 0 -> Safe
        else -> cs.error
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .springClick(RoundedCornerShape(14.dp)) { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (tool.isRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.8.dp,
                            color = statusColor,
                        )
                    } else {
                        Icon(
                            when {
                                tool.timedOut -> Sym.Timer
                                tool.toolName == "run_command" -> Sym.Terminal
                                tool.toolName == "spawn_agent" -> Sym.TravelExplore
                                else -> Sym.Build
                            },
                            null,
                            tint = statusColor,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }

                Text(
                    text = tool.inputPreview.ifBlank { tool.summary },
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = if (tool.toolName == "run_command") FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                val badgeText = when {
                    tool.isRunning && tool.toolName == "run_command" && tool.timeoutSec > 0 -> "${elapsedSec}s/${tool.timeoutSec}s"
                    tool.isRunning && tool.toolName == "spawn_agent" ->
                        "${tool.progressLog.lines().count { it.isNotBlank() }} steps"
                    tool.isRunning -> "…"
                    tool.timedOut -> "timeout"
                    tool.exitCode != null && tool.exitCode != 0 -> "exit ${tool.exitCode}"
                    else -> "ok"
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )

                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (tool.isRunning) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = statusColor,
                    trackColor = statusColor.copy(alpha = 0.14f),
                )
            }

            AnimatedVisibility(expanded) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (tool.inputPreview.isNotBlank()) {
                        Text(
                            tool.inputPreview,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            ),
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (tool.progressLog.isNotBlank()) {
                        var logOpen by remember(tool.callId) { mutableStateOf(tool.isRunning) }
                        val steps = tool.progressLog.lines().count { it.isNotBlank() }
                        Text(
                            (if (logOpen) "▾ " else "▸ ") + "Progress log ($steps steps)",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.primary,
                            modifier = Modifier.springClick(RoundedCornerShape(6.dp)) { logOpen = !logOpen },
                        )
                        if (logOpen) {
                            Text(
                                tool.progressLog.trimEnd(),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                ),
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                    if (tool.output.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = cs.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    tool.output.take(4000),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                    ),
                                    color = cs.onSurface.copy(alpha = 0.9f),
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(8.dp),
                                )
                            }
                        }
                    }
                    if (tool.subRequests > 0) {
                        Text(
                            "${tool.subRequests} request${if (tool.subRequests == 1) "" else "s"} billed",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

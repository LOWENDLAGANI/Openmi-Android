package com.minetallest.openmi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.minetallest.openmi.data.Announcement
import com.minetallest.openmi.data.CHAT_MODE_CHAT
import com.minetallest.openmi.data.CHAT_MODE_CODE
import com.minetallest.openmi.data.COMPANION_VIBES
import com.minetallest.openmi.data.ChatAttachment
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.DEFAULT_COMPANION_VIBE
import com.minetallest.openmi.data.QueueWaitInfo
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.data.formatFileSize
import com.minetallest.openmi.data.formatTokenBalance
import com.minetallest.openmi.data.formatTokens
import com.minetallest.openmi.data.isVisionModel
import com.minetallest.openmi.data.normalizeChatMode
import com.minetallest.openmi.data.normalizeCompanionName
import com.minetallest.openmi.data.normalizeReasoningEffort
import com.minetallest.openmi.data.reasoningEffortOption
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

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

private val CHAT_STARTER_PROMPTS = listOf(
    StarterPrompt(
        icon = Sym.AutoAwesome,
        label = "Summarize this",
        prompt = "Summarize the text or notes I'm about to share into clear, bite-sized key points.",
    ),
    StarterPrompt(
        icon = Sym.EditNote,
        label = "Draft a reply",
        prompt = "Help me draft a natural, thoughtful reply. Ask me who I'm replying to and the vibe I want.",
    ),
    StarterPrompt(
        icon = Sym.Forum,
        label = "Ask anything",
        prompt = "Hey! I've got a quick question—ready to chat?",
    ),
)

@Composable
fun ChatScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp = 0.dp,
) {
    val activeRemotePc by vm.remoteController.activeComputer.collectAsState()
    if (activeRemotePc != null) {
        RemoteChatContent(vm = vm, android = android, bottomPadding = bottomPadding)
        return
    }
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val activeMode = normalizeChatMode(s.activeChatMode)
    val isChatMode = activeMode == CHAT_MODE_CHAT
    val companionName = normalizeCompanionName(s.companionName)
    val needsCompanionSetup = isChatMode && (!s.hasCompletedCompanionSetup || companionName.isBlank())
    val session by vm.session.collectAsState()
    val allConvs by vm.conversations.collectAsState()
    val convs = remember(allConvs, activeMode) {
        allConvs.filter { normalizeChatMode(it.mode) == activeMode }
    }
    val swarmSession by vm.agentController.swarmController.session.collectAsState()
    val liveState by vm.agentController.liveViewController.state.collectAsState()
    val savedSkills by vm.skills.collectAsState()
    val turnSnaps by vm.turnSnapshots.collectAsState()
    val activeConv = remember(convs, vm.activeConversationId) {
        convs.firstOrNull { it.id == vm.activeConversationId } ?: convs.firstOrNull()
    }
    val messages = activeConv?.messages.orEmpty()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var input by rememberSaveable { mutableStateOf("") }
    var showComposerSheet by remember { mutableStateOf(false) }
    var previewImagePath by remember { mutableStateOf<String?>(null) }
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

    val density = LocalDensity.current
    val bottomThresholdPx = remember(density) { with(density) { 32.dp.roundToPx() } }
    val itemSpacingPx = remember(density) { with(density) { 18.dp.roundToPx() } }

    // True when the user is at (or within 32dp of) the true pixel bottom of the chat list.
    val isAtBottom by remember(bottomThresholdPx) {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0 || !listState.canScrollForward) {
                true
            } else {
                val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                val viewportBottom = info.viewportEndOffset - info.afterContentPadding
                when {
                    lastVisible.index >= total - 1 -> {
                        (lastVisible.offset + lastVisible.size - viewportBottom) <= bottomThresholdPx
                    }
                    lastVisible.index == total - 2 -> {
                        // Last message is visible; the 1dp bottom anchor sits just below it
                        (lastVisible.offset + lastVisible.size - viewportBottom) <= bottomThresholdPx
                    }
                    else -> false
                }
            }
        }
    }

    // Tracks whether auto-scroll should keep following incoming AI responses.
    // Disabled immediately when the user scrolls up; re-enabled once they return to the bottom,
    // tap the scroll-to-bottom button, or send a message.
    var stickToBottom by remember { mutableStateOf(true) }

    val chatNestedScroll = remember(listState, bottomThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y > 0f && listState.canScrollBackward) {
                        // Finger dragging down -> scrolling UP toward older messages
                        stickToBottom = false
                    } else if (available.y < 0f && isAtBottom) {
                        // Finger dragging up at the bottom -> re-stick to bottom
                        stickToBottom = true
                    }
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(listState, activeConv?.id) {
        snapshotFlow { listState.isScrollInProgress to isAtBottom }
            .collect { (scrolling, atBottom) ->
                if (!scrolling && atBottom) {
                    stickToBottom = true
                }
            }
    }

    // Reset auto-scroll and jump to bottom when switching conversations
    LaunchedEffect(activeConv?.id) {
        stickToBottom = true
        if (messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(messages.size) }
        }
    }

    // Single post-layout pin-to-bottom observer: whenever content grows (new message, streaming
    // text, thinking, tools, or IME resize) while pinned, scroll forward by the exact pixel
    // overhang using scrollBy so we never reset firstVisibleItemIndex or snap upward.
    LaunchedEffect(listState, activeConv?.id, itemSpacingPx) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            val viewportBottom = info.viewportEndOffset - info.afterContentPadding
            val canForward = listState.canScrollForward
            val userScrolling = listState.isScrollInProgress
            val shouldStick = stickToBottom
            if (!shouldStick || userScrolling || total == 0 || !canForward || lastVisible == null) {
                0
            } else if (lastVisible.index >= total - 1) {
                ((lastVisible.offset + lastVisible.size) - viewportBottom).coerceAtLeast(0)
            } else if (lastVisible.index == total - 2) {
                ((lastVisible.offset + lastVisible.size + itemSpacingPx) - viewportBottom).coerceAtLeast(1)
            } else {
                // Far above the bottom (e.g., sent a message while scrolled up) -> signal jump
                -total
            }
        }.collect { delta ->
            if (!stickToBottom || listState.isScrollInProgress) return@collect
            if (delta > 0) {
                runCatching { listState.scrollBy(delta.toFloat()) }
            } else if (delta < 0) {
                val targetIndex = (-delta - 1).coerceAtLeast(0)
                runCatching { listState.scrollToItem(targetIndex) }
            }
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        val hasAttachments = vm.pendingChatAttachments.isNotEmpty()
        if ((clean.isEmpty() && !hasAttachments) || vm.isAgentRunning) return
        if (vm.pendingChatAttachments.any { it.isImage } && !vm.isActiveModelVisionCapable()) {
            vm.sendMessage(clean)
            return
        }
        val sent = vm.sendMessage(clean)
        if (sent || vm.pendingDataConsentModel != null) {
            vm.haptic(H.LIGHT)
            showComposerSheet = false
            input = ""
            stickToBottom = true
        }
    }

    val activeModel = remember(
        vm.models,
        vm.chatModels,
        activeMode,
        s.selectedModel,
        s.selectedModelKey,
        s.selectedChatModel,
        s.selectedChatModelKey,
        vm.credits.isPaid,
        vm.credits.isUltra,
    ) {
        vm.activeModelInfo()
    }
    val activeModelLabel = activeModel?.shownName.orEmpty()
    val activeModelVisionCapable = remember(activeModel, activeMode, s.selectedModel, s.selectedChatModel) {
        val fallbackId = if (isChatMode) s.selectedChatModel.ifBlank { s.selectedModel } else s.selectedModel
        activeModel?.isVisionCapable ?: isVisionModel(fallbackId)
    }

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

                    // Mode Switcher (Chat vs Code) inside Sidebar
                    ChatCodeModeSwitcher(
                        isChatMode = isChatMode,
                        onSelectMode = { targetMode ->
                            vm.haptic(H.SELECTION)
                            vm.setChatMode(targetMode)
                        },
                        fillWidth = true,
                    )

                    Spacer(Modifier.height(8.dp))

                    // Device Target Switcher (This Phone / Paired PC) inside Sidebar
                    Surface(
                        onClick = {
                            vm.haptic(H.SELECTION)
                            scope.launch { drawerState.close() }
                            vm.showRemoteSheet = true
                        },
                        shape = Pill,
                        color = cs.surfaceContainerHigh,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Sym.Smartphone,
                                contentDescription = "Device target",
                                tint = cs.primary,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                "This Phone",
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "PC",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Icon(
                                Sym.ExpandMore,
                                contentDescription = "Switch device",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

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
                        if (isChatMode) {
                            if (companionName.isNotBlank()) "$companionName Chats" else "Chats"
                        } else {
                            "Code Sessions"
                        },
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

                    // Free Token Refill shortcut (Starter / non-paying users only)
                    if (!vm.credits.isPaid && !vm.credits.isUltra && !vm.credits.hasPaid) {
                        Surface(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                scope.launch { drawerState.close() }
                                vm.awaitingCheckoutReturn = true
                                vm.trackAnalytics("quota_action", feature = "refill_click")
                                android.openUrl("https://www.openmi.space/refill?from=android")
                            },
                            shape = Pill,
                            color = cs.tertiaryContainer.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Sym.Bolt, null, tint = cs.tertiary, modifier = Modifier.size(16.dp))
                                Text(
                                    "Free Refill (+100K)",
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onTertiaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "Max 1M/day",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onTertiaryContainer.copy(alpha = 0.78f),
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }

                    // Minimal Sidebar Footer
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!isChatMode) {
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
                        }
                        Surface(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                scope.launch { drawerState.close() }
                                vm.overlay = OverlayScreen.PLANS
                            },
                            shape = Pill,
                            color = cs.surfaceContainerHigh,
                            modifier = if (isChatMode) Modifier.fillMaxWidth() else Modifier,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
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
                    // Two-line menu icon -> Smooth Sidebar (holds Chat/Code switcher + Phone/PC target)
                    Box(
                        Modifier
                            .size(40.dp)
                            .springClick(CircleShape) { scope.launch { drawerState.open() } },
                        contentAlignment = Alignment.Center,
                    ) {
                        TwoLineMenuIcon(tint = cs.onSurface)
                    }

                    // Clean, uncluttered title (Brand / Companion name / active chat title)
                    Row(
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val headerTitle = when {
                            isChatMode -> companionName.ifBlank { "Chat" }
                            messages.isEmpty() -> "Openmi"
                            else -> activeConv?.title?.takeIf { it.isNotBlank() } ?: "Openmi"
                        }
                        Text(
                            text = headerTitle,
                            style = if (messages.isEmpty() || isChatMode) {
                                MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 20.sp,
                                )
                            } else {
                                MaterialTheme.typography.titleMediumEmphasized
                            },
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // Coding-only active status badges (Browser / Swarm when running)
                    if (!isChatMode) {
                        val browserState by vm.browserController.state.collectAsState()
                        if (s.browserEnabled && (browserState.isActive || browserState.url.isNotBlank())) {
                            Surface(
                                onClick = { vm.openBrowserSheet() },
                                shape = Pill,
                                color = if (browserState.userTakeOver) cs.primaryContainer else cs.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (browserState.isLoading || browserState.userTakeOver) cs.primary.copy(alpha = 0.5f) else cs.outlineVariant.copy(alpha = 0.4f),
                                ),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Sym.Public,
                                        contentDescription = "AI Browser",
                                        tint = if (browserState.userTakeOver) cs.onPrimaryContainer else cs.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    if (browserState.consoleErrorCount > 0) {
                                        Text(
                                            "${browserState.consoleErrorCount}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = cs.error,
                                        )
                                    }
                                }
                            }
                        }

                        if (swarmSession.hasContent) {
                            Surface(
                                onClick = {
                                    vm.haptic(H.LIGHT)
                                    vm.showSwarmSheet = true
                                },
                                shape = Pill,
                                color = if (swarmSession.isActive) cs.primaryContainer else cs.surfaceContainerHigh,
                                border = BorderStroke(1.dp, if (swarmSession.isActive) cs.primary.copy(alpha = 0.5f) else cs.outlineVariant.copy(alpha = 0.4f)),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Sym.Hive,
                                        contentDescription = "Swarm Board",
                                        tint = if (swarmSession.isActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        "${swarmSession.members.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (swarmSession.isActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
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
                AnimatedVisibility(activeNotices.isNotEmpty() && !needsCompanionSetup) {
                    activeNotices.firstOrNull()?.let { notice ->
                        AnnouncementBanner(
                            notice = notice,
                            onDismiss = { vm.haptic(H.LIGHT); vm.dismissAnnouncement(notice.id) },
                        )
                    }
                }

                // Live AI Browser status strip (Code mode only)
                val liveBrowserState by vm.browserController.state.collectAsState()
                AnimatedVisibility(!isChatMode && s.browserEnabled && (liveBrowserState.isActive || liveBrowserState.url.isNotBlank())) {
                    BrowserLiveBanner(
                        state = liveBrowserState,
                        onClick = { vm.openBrowserSheet() },
                        modifier = Modifier.readableWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }

                // Compact checklist strip when AI uses todo_write (Code mode only)
                AnimatedVisibility(!isChatMode && vm.activeTodos.isNotEmpty()) {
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

                // First-time Chat Mode companion setup flow
                if (needsCompanionSetup) {
                    CompanionSetupScreen(
                        initialName = s.companionName,
                        initialVibe = s.companionVibe,
                        onComplete = { chosenName, chosenVibe ->
                            vm.haptic(H.SUCCESS)
                            vm.completeCompanionSetup(chosenName, chosenVibe)
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                } else {
                // Center Canvas: Gemini-Inspired Hero Empty State or Smooth Message Feed
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (messages.isEmpty()) {
                        ChatEmptyHero(
                            greetingName = greetingName,
                            isChatMode = isChatMode,
                            companionName = companionName,
                            isRefreshing = vm.isRefreshingAccount,
                            onLogoTap = { vm.onLogoTap() },
                            onSelectPrompt = { prompt -> send(prompt) },
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .readableWidth()
                                .nestedScroll(chatNestedScroll),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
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
                                        assistantName = if (isChatMode && companionName.isNotBlank()) companionName else "Openmi",
                                        hideThinking = isChatMode,
                                        onPreviewImage = { path -> previewImagePath = path },
                                        onRunInTerminal = { code ->
                                            vm.haptic(H.MEDIUM)
                                            vm.terminalService.value?.ensureDefaultSession()?.write("$code\n")
                                            vm.currentTab = MainTab.TERMINAL
                                        },
                                    )
                                }
                            }
                            item(key = "__chat_bottom_anchor__") {
                                Spacer(Modifier.height(1.dp))
                            }
                        }
                    }

                    // Floating Scroll-to-Bottom Pill when scrolled up
                    val showScrollToBottom = messages.isNotEmpty() && !isAtBottom && !(stickToBottom && vm.isAgentRunning)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showScrollToBottom,
                        enter = fadeIn() + scaleIn(initialScale = 0.85f),
                        exit = fadeOut() + scaleOut(targetScale = 0.85f),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                    ) {
                        SmallFloatingActionButton(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                stickToBottom = true
                                scope.launch {
                                    if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size)
                                }
                            },
                            shape = CircleShape,
                            containerColor = cs.secondaryContainer,
                            contentColor = cs.onSecondaryContainer,
                        ) {
                            Icon(Sym.ArrowDownward, "Scroll to bottom", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Bottom Area: Context Pills + Gemini/ChatGPT-Style Floating Pill Composer
                Column(
                    Modifier
                        .readableWidth()
                        .padding(horizontal = 14.dp)
                        .padding(bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Subtle sign when context was compacted automatically (no user prompt)
                    val autoCompactMsg = vm.autoCompactNotice
                    AnimatedVisibility(
                        visible = autoCompactMsg != null,
                        enter = fadeIn() + expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                        exit = fadeOut() + shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                    ) {
                        Surface(
                            shape = Pill,
                            color = cs.secondaryContainer.copy(alpha = if (s.isOled) 0.55f else 0.92f),
                            border = BorderStroke(1.dp, cs.secondary.copy(alpha = 0.35f)),
                            modifier = Modifier.padding(bottom = 6.dp),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Sym.Compress, null, tint = cs.onSecondaryContainer, modifier = Modifier.size(14.dp))
                                Text(
                                    autoCompactMsg.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // Compact context pills above the composer (Code Mode only: Workspace + Model + Effort + Tokens)
                    if (!isChatMode) {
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

                            Surface(
                                onClick = { vm.haptic(H.SELECTION); vm.showModelSheet = true },
                                shape = Pill,
                                color = pillBg,
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        activeModelLabel.ifBlank { "Select model" },
                                        style = MaterialTheme.typography.labelMediumEmphasized,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 120.dp),
                                    )
                                    Icon(
                                        Sym.ExpandMore,
                                        contentDescription = "Model",
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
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
                                modifier = Modifier.openmiSharedBounds("token_wallet_hero"),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Sym.Bolt, null, tint = cs.primary, modifier = Modifier.size(14.dp))
                                    RollingNumberText(
                                        text = formatTokenBalance(vm.credits.totalAvailableUnits),
                                        style = MaterialTheme.typography.labelMediumEmphasized,
                                        color = cs.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    // Gemini / ChatGPT-inspired Floating Pill Input Bar with staged attachments
                    val busy = vm.isAgentRunning
                    val staged = vm.pendingChatAttachments
                    val hasStagedImages = staged.any { it.isImage }
                    val visionMismatch = hasStagedImages && !activeModelVisionCapable
                    val plusRotation by animateFloatAsState(
                        targetValue = if (showComposerSheet) 45f else 0f,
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
                        shape = RoundedCornerShape(28.dp),
                        color = composerBg,
                        shadowElevation = if (s.isOled) 0.dp else 6.dp,
                        border = composerBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec()),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            // Staged image & file attachment preview strip
                            AnimatedVisibility(
                                visible = staged.isNotEmpty() || vm.isPreparingAttachment,
                                enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                                exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    staged.forEach { att ->
                                        StagedAttachmentChip(
                                            att = att,
                                            onPreview = { if (att.isImage && att.localPath.isNotBlank()) previewImagePath = att.localPath },
                                            onRemove = { vm.removePendingChatAttachment(att.id) },
                                        )
                                    }
                                    if (vm.isPreparingAttachment) {
                                        Surface(
                                            shape = RoundedCornerShape(16.dp),
                                            color = cs.surfaceContainerHighest,
                                            modifier = Modifier.size(64.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(22.dp),
                                                    strokeWidth = 2.dp,
                                                    color = cs.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Inline warning when staged images don't match the current text-only model
                            AnimatedVisibility(
                                visible = visionMismatch,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut(),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = cs.errorContainer.copy(alpha = 0.85f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Sym.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(16.dp))
                                        Text(
                                            if (isChatMode) {
                                                "Pictures aren't supported right now"
                                            } else {
                                                "${activeModelLabel.ifBlank { "Selected model" }} doesn't support pictures"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onErrorContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (!isChatMode) {
                                            Surface(
                                                onClick = { vm.haptic(H.SELECTION); vm.showModelSheet = true },
                                                shape = Pill,
                                                color = cs.error,
                                            ) {
                                                Text(
                                                    "Switch",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onError,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (!isChatMode && swarmSession.hasContent) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp, end = 10.dp, top = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (swarmSession.hasContent) {
                                        Surface(
                                            onClick = {
                                                vm.haptic(H.LIGHT)
                                                vm.showSwarmSheet = true
                                            },
                                            shape = Pill,
                                            color = cs.secondaryContainer.copy(alpha = 0.7f),
                                        ) {
                                            Row(
                                                Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(Sym.Forum, null, tint = cs.onSecondaryContainer, modifier = Modifier.size(13.dp))
                                                Text(
                                                    "Board (${swarmSession.board.size})",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSecondaryContainer,
                                                )
                                            }
                                        }
                                    }

                                    val activeSafetyMode = com.minetallest.openmi.agent.SafetyMode.fromWire(s.safetyMode, s.autoApproveCommands)
                                    Surface(
                                        onClick = { vm.haptic(H.LIGHT); vm.togglePlanMode() },
                                        shape = Pill,
                                        color = if (s.planMode) cs.tertiaryContainer else cs.surfaceContainerHighest.copy(alpha = 0.7f),
                                    ) {
                                        Text(
                                            text = if (s.planMode) "Plan (Read-only)" else activeSafetyMode.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (s.planMode) cs.onTertiaryContainer else cs.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        )
                                    }
                                    if (s.planMode) {
                                        Surface(
                                            onClick = {
                                                vm.haptic(H.SELECTION)
                                                vm.togglePlanMode(false)
                                            },
                                            shape = Pill,
                                            color = cs.primaryContainer,
                                        ) {
                                            Text(
                                                text = "Approve & Edit",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            val slashSuggestions = remember(input, savedSkills, isChatMode) {
                                if (isChatMode) emptyList() else SlashCommands.filterSuggestions(input, savedSkills)
                            }
                            if (slashSuggestions.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = cs.surfaceContainerHigh,
                                    tonalElevation = 2.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Column(Modifier.padding(vertical = 4.dp)) {
                                        slashSuggestions.take(7).forEach { sug ->
                                            Surface(
                                                onClick = {
                                                    vm.haptic(H.LIGHT)
                                                    if (sug.isSkill) {
                                                        input = "${sug.command} "
                                                    } else {
                                                        input = ""
                                                        vm.sendMessage(sug.command)
                                                    }
                                                },
                                                color = Color.Transparent,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    Text(
                                                        sug.command,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = if (sug.isSkill) cs.tertiary else cs.primary,
                                                    )
                                                    Text(
                                                        sug.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = cs.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (vm.showDiffDialog) {
                                val diffs = remember(vm.showDiffDialog) { vm.checkpointManager.diffForTurn() }
                                AlertDialog(
                                    onDismissRequest = { vm.showDiffDialog = false },
                                    title = { Text("Changed Files (${diffs.size})") },
                                    text = {
                                        if (diffs.isEmpty()) {
                                            Text("No file edits recorded in the current session yet.")
                                        } else {
                                            Column(
                                                Modifier.verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                diffs.forEach { d ->
                                                    Surface(
                                                        shape = RoundedCornerShape(12.dp),
                                                        color = cs.surfaceContainerHigh,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    ) {
                                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                            Row(
                                                                Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                Text(
                                                                    "${d.relativePath} (${d.changeType})",
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    fontFamily = FontFamily.Monospace,
                                                                    modifier = Modifier.weight(1f),
                                                                )
                                                                TextButton(
                                                                    onClick = {
                                                                        vm.checkpointManager.undoFile(d.absolutePath)
                                                                        vm.showToast("Restored ${d.relativePath} byte-for-byte.")
                                                                        vm.showDiffDialog = false
                                                                    },
                                                                ) { Text("Undo") }
                                                            }
                                                            Text(
                                                                d.diffPreview,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                fontFamily = FontFamily.Monospace,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        if (diffs.isNotEmpty()) {
                                            Button(
                                                onClick = {
                                                    val n = vm.checkpointManager.undoTurn()
                                                    vm.showToast("Undid $n file(s) from turn.")
                                                    vm.showDiffDialog = false
                                                },
                                            ) { Text("Undo Whole Turn") }
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { vm.showDiffDialog = false }) { Text("Close") }
                                    },
                                )
                            }

                            if (vm.showRewindDialog) {
                                AlertDialog(
                                    onDismissRequest = { vm.showRewindDialog = false },
                                    title = { Text("Rewind Chat & Files") },
                                    text = {
                                        if (turnSnaps.isEmpty()) {
                                            Text("No turns recorded yet to rewind.")
                                        } else {
                                            Column(
                                                Modifier.verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                turnSnaps.asReversed().forEach { snap ->
                                                    Surface(
                                                        shape = RoundedCornerShape(12.dp),
                                                        color = cs.surfaceContainerHigh,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    ) {
                                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            Text(
                                                                "Turn #${snap.turnNumber}: ${snap.promptPreview.ifBlank { "(prompt)" }}",
                                                                style = MaterialTheme.typography.labelLarge,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                TextButton(onClick = {
                                                                    vm.rewindToTurn(snap.turnNumber, restoreChat = true, restoreFiles = false)
                                                                    vm.showRewindDialog = false
                                                                }) { Text("Chat only") }
                                                                TextButton(onClick = {
                                                                    vm.rewindToTurn(snap.turnNumber, restoreChat = false, restoreFiles = true)
                                                                    vm.showRewindDialog = false
                                                                }) { Text("Files only") }
                                                                Button(onClick = {
                                                                    vm.rewindToTurn(snap.turnNumber, restoreChat = true, restoreFiles = true)
                                                                    vm.showRewindDialog = false
                                                                }) { Text("Both") }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(onClick = { vm.showRewindDialog = false }) { Text("Close") }
                                    },
                                )
                            }

                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                // Gemini / ChatGPT-style '+' attachment & tools selector button
                                Surface(
                                    onClick = {
                                        vm.haptic(H.LIGHT)
                                        showComposerSheet = true
                                    },
                                    shape = CircleShape,
                                    color = if (showComposerSheet || staged.isNotEmpty()) {
                                        cs.primaryContainer
                                    } else {
                                        cs.surfaceContainerHighest.copy(alpha = 0.78f)
                                    },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Sym.Add,
                                            contentDescription = "Attach & tools",
                                            tint = if (showComposerSheet || staged.isNotEmpty()) cs.onPrimaryContainer else cs.onSurface,
                                            modifier = Modifier
                                                .size(22.dp)
                                                .graphicsLayer { rotationZ = plusRotation },
                                        )
                                    }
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
                                                    when {
                                                        staged.isNotEmpty() -> "Add a message…"
                                                        isChatMode -> "Ask $companionName…"
                                                        else -> if (vm.activeModelInfo()?.mainAgentOnly == true) "Ask Openmi…" else "Ask Openmi or /swarm…"
                                                    },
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

                                // Primary morphing Send / Stop pill button (Circle <-> Squircle)
                                val hasPayload = input.isNotBlank() || staged.isNotEmpty()
                                val canSend = busy || (hasPayload && !vm.isPreparingAttachment)
                                val sendCorner by animateDpAsState(
                                    targetValue = if (busy) 12.dp else 20.dp,
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    label = "send_corner",
                                )
                                val sendColor by animateColorAsState(
                                    targetValue = when {
                                        busy -> cs.tertiaryContainer
                                        hasPayload -> cs.primary
                                        else -> cs.primaryContainer.copy(alpha = 0.72f)
                                    },
                                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                    label = "send_color",
                                )
                                val sendScale by animateFloatAsState(
                                    targetValue = if (canSend) 1f else 0.92f,
                                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    label = "send_scale",
                                )
                                Surface(
                                    onClick = {
                                        if (busy) {
                                            vm.haptic(H.LIGHT)
                                            vm.stopAgent()
                                        } else if (hasPayload) {
                                            send(input)
                                        }
                                    },
                                    enabled = canSend,
                                    shape = RoundedCornerShape(sendCorner),
                                    color = sendColor,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .graphicsLayer { scaleX = sendScale; scaleY = sendScale },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        val sendIconSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
                                        val sendIconEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                        AnimatedContent(
                                            targetState = busy,
                                            transitionSpec = {
                                                (scaleIn(sendIconSpatial, 0.7f) + fadeIn(sendIconEffects)) togetherWith
                                                    (scaleOut(sendIconSpatial, 0.7f) + fadeOut(sendIconEffects))
                                            },
                                            label = "send_stop",
                                        ) { running ->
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
                                                    tint = if (hasPayload) cs.onPrimary else cs.onPrimaryContainer,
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
    }

    if (showComposerSheet) {
        ComposerAttachmentSheet(
            vm = vm,
            android = android,
            isChatMode = isChatMode,
            activeModelLabel = activeModelLabel,
            activeModelVisionCapable = activeModelVisionCapable,
            onDismiss = { showComposerSheet = false },
        )
    }

    previewImagePath?.let { path ->
        ImageLightboxDialog(
            imagePath = path,
            onDismiss = { previewImagePath = null },
        )
    }
}

/** Gemini & ChatGPT-inspired '+' attachment & tools selector sheet. */
@Composable
private fun ComposerAttachmentSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    isChatMode: Boolean,
    activeModelLabel: String,
    activeModelVisionCapable: Boolean,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val s = LocalSettings.current
    val close = LocalSheetClose.current
    val effortOpt = remember(s.reasoningEffort) { reasoningEffortOption(s.reasoningEffort) }
    val projectName = remember(s.activeWorkspacePath, s.savedProjects) { vm.activeProjectName(s) }

    // Top row: 3 signature Gemini/ChatGPT media & file tiles (Camera, Photos, Files)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SelectorMediaTile(
            icon = Sym.PhotoCamera,
            title = "Camera",
            subtitle = if (activeModelVisionCapable) "Take photo" else if (isChatMode) "Unavailable" else "Vision only",
            enabled = activeModelVisionCapable,
            modifier = Modifier.weight(1f),
            onClick = {
                if (!activeModelVisionCapable) {
                    vm.haptic(H.WARNING)
                    if (isChatMode) {
                        vm.showToast("Pictures aren't supported right now")
                        close()
                    } else {
                        vm.showToast("$activeModelLabel doesn't support images — pick a Vision model")
                        close()
                        vm.showModelSheet = true
                    }
                } else {
                    vm.haptic(H.LIGHT)
                    close()
                    android.captureChatPhoto()
                }
            },
        )
        SelectorMediaTile(
            icon = Sym.Image,
            title = "Photos",
            subtitle = if (activeModelVisionCapable) "Gallery" else if (isChatMode) "Unavailable" else "Vision only",
            enabled = activeModelVisionCapable,
            modifier = Modifier.weight(1f),
            onClick = {
                if (!activeModelVisionCapable) {
                    vm.haptic(H.WARNING)
                    if (isChatMode) {
                        vm.showToast("Pictures aren't supported right now")
                        close()
                    } else {
                        vm.showToast("$activeModelLabel doesn't support images — pick a Vision model")
                        close()
                        vm.showModelSheet = true
                    }
                } else {
                    vm.haptic(H.LIGHT)
                    close()
                    android.pickChatImages()
                }
            },
        )
        SelectorMediaTile(
            icon = Sym.Upload,
            title = "Files",
            subtitle = if (isChatMode) "Documents" else "Code & docs",
            enabled = true,
            modifier = Modifier.weight(1f),
            onClick = {
                vm.haptic(H.LIGHT)
                close()
                android.pickChatFiles()
            },
        )
    }

    if (!activeModelVisionCapable && !isChatMode) {
        Spacer(Modifier.height(10.dp))
        Surface(
            onClick = {
                vm.haptic(H.SELECTION)
                close()
                vm.showModelSheet = true
            },
            shape = RoundedCornerShape(16.dp),
            color = cs.tertiaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Sym.Image, null, tint = cs.onTertiaryContainer, modifier = Modifier.size(16.dp))
                Text(
                    "${activeModelLabel.ifBlank { "Selected model" }} is text-only. Tap to switch to a vision model for pictures.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onTertiaryContainer,
                    modifier = Modifier.weight(1f),
                )
                Icon(Sym.ChevronRight, null, tint = cs.onTertiaryContainer, modifier = Modifier.size(16.dp))
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    // Grouped chat tools & actions list
    data class SheetToolAction(
        val icon: ImageVector,
        val title: String,
        val subtitle: String,
        val onClick: () -> Unit,
    )
    val actions = buildList {
        if (!isChatMode) {
            add(
                SheetToolAction(
                    icon = Sym.FolderOpen,
                    title = "Import to workspace",
                    subtitle = "Copy files into $projectName",
                    onClick = {
                        close()
                        android.pickFilesToImport(vm.activeWorkspaceDir())
                    },
                ),
            )
            add(
                SheetToolAction(
                    icon = Sym.AutoAwesome,
                    title = "Model",
                    subtitle = if (activeModelLabel.isNotBlank()) {
                        "$activeModelLabel · ${if (activeModelVisionCapable) "Vision supported" else "Text only"}"
                    } else {
                        ""
                    },
                    onClick = {
                        close()
                        vm.showModelSheet = true
                    },
                ),
            )
            add(
                SheetToolAction(
                    icon = Sym.Psychology,
                    title = "Reasoning effort",
                    subtitle = effortOpt.label,
                    onClick = {
                        close()
                        vm.showEffortSheet = true
                    },
                ),
            )
            add(
                SheetToolAction(
                    icon = Sym.Key,
                    title = "BYOK providers",
                    subtitle = "Custom API keys & models",
                    onClick = {
                        close()
                        vm.showByokSheet = true
                    },
                ),
            )
        }
        add(
            SheetToolAction(
                icon = Sym.Search,
                title = "Search chats",
                subtitle = "Find messages across conversations",
                onClick = {
                    close()
                    vm.showSearchSheet = true
                },
            ),
        )
    }

    actions.forEachIndexed { idx, action ->
        GroupItem(idx, actions.size, onClick = action.onClick) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TonalIcon(action.icon, cs.primary)
                Column(Modifier.weight(1f)) {
                    Text(
                        action.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        action.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
        if (idx < actions.lastIndex) Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun SelectorMediaTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = if (enabled) cs.surfaceContainerHigh else cs.surfaceContainerHigh.copy(alpha = 0.55f),
        modifier = modifier,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (enabled) cs.primaryContainer else cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = title,
                    tint = if (enabled) cs.onPrimaryContainer else cs.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = if (enabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) cs.onSurfaceVariant else cs.error.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StagedAttachmentChip(
    att: ChatAttachment,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (att.isImage) {
        Box(Modifier.size(64.dp)) {
            Surface(
                onClick = onPreview,
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxSize(),
            ) {
                AsyncImage(
                    model = File(att.localPath),
                    contentDescription = att.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Surface(
                onClick = onRemove,
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(20.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Sym.Close, "Remove", tint = Color.White, modifier = Modifier.size(12.dp))
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cs.surfaceContainerHighest,
            modifier = Modifier.height(64.dp).widthIn(min = 136.dp, max = 210.dp),
        ) {
            Row(
                Modifier.padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (att.textPreview.isNotBlank()) Sym.Code else Sym.Folder,
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        att.displayName,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        formatFileSize(att.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Box(
                    Modifier
                        .size(24.dp)
                        .springClick(CircleShape) { onRemove() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.Close, "Remove", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun ImageLightboxDialog(
    imagePath: String,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .springClick(RoundedCornerShape(0.dp)) { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = File(imagePath),
                contentDescription = "Attached image preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            )
            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Sym.Close, "Close", tint = Color.White, modifier = Modifier.size(20.dp))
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

/** Compact Material 3 segmented pill for toggling between Chat and Code modes. */
@Composable
private fun ChatCodeModeSwitcher(
    isChatMode: Boolean,
    onSelectMode: (String) -> Unit,
    fillWidth: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val s = LocalSettings.current
    val containerColor = if (s.isOled) cs.surfaceContainerHigh else cs.surfaceContainerHighest.copy(alpha = 0.72f)
    Surface(
        shape = Pill,
        color = containerColor,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
    ) {
        Row(
            Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            listOf(
                CHAT_MODE_CHAT to "Chat",
                CHAT_MODE_CODE to "Code",
            ).forEach { (modeId, label) ->
                val selected = (modeId == CHAT_MODE_CHAT) == isChatMode
                val bg by animateColorAsState(
                    targetValue = if (selected) cs.primaryContainer else Color.Transparent,
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "mode_bg_$modeId",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "mode_fg_$modeId",
                )
                Surface(
                    onClick = { onSelectMode(modeId) },
                    shape = Pill,
                    color = bg,
                    modifier = if (fillWidth) Modifier.weight(1f) else Modifier,
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                            color = fg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Minimalist 1-screen setup shown the first time the user enters Personal Chat Mode. */
@Composable
private fun CompanionSetupScreen(
    initialName: String,
    initialVibe: String,
    onComplete: (name: String, vibe: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var name by rememberSaveable { mutableStateOf(normalizeCompanionName(initialName)) }
    var vibe by rememberSaveable { mutableStateOf(initialVibe.ifBlank { DEFAULT_COMPANION_VIBE }) }
    val canContinue = name.trim().isNotBlank()
    val sparkleBrush = remember(cs.primary, cs.tertiary, cs.secondary) {
        Brush.linearGradient(listOf(cs.primary, cs.tertiary, cs.secondary))
    }

    Column(
        modifier = modifier
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.weight(0.6f, fill = false))

        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(cs.primaryContainer.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = OpenmiLogoVector,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier
                    .size(34.dp)
                    .graphicsLayer(alpha = 0.99f)
                    .drawWithContent {
                        drawContent()
                        drawRect(brush = sparkleBrush, blendMode = BlendMode.SrcAtop)
                    },
            )
        }

        Spacer(Modifier.height(18.dp))

        Text(
            text = "Give your assistant a name",
            style = MaterialTheme.typography.headlineMediumEmphasized,
            color = cs.onSurface,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = "Choose a name for your assistant to continue. You can tweak its vibe and instructions anytime in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )

        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 40) name = it },
            label = { Text("Assistant name") },
            placeholder = { Text("Enter a name…") },
            supportingText = if (!canContinue) {
                { Text("Required to continue") }
            } else {
                null
            },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (canContinue) onComplete(name.trim(), vibe) }),
            modifier = Modifier.fillMaxWidth().widthIn(max = 380.dp),
        )

        Spacer(Modifier.height(20.dp))

        Text(
            text = "Pick a vibe",
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = cs.onSurfaceVariant,
        )

        Spacer(Modifier.height(10.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            COMPANION_VIBES.forEach { option ->
                Choice(
                    on = vibe.equals(option, ignoreCase = true),
                    label = option,
                ) {
                    vibe = option
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        Button(
            onClick = { if (canContinue) onComplete(name.trim(), vibe) },
            enabled = canContinue,
            shape = Pill,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp)
                .height(50.dp),
        ) {
            Text(
                "Continue",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
        }

        Spacer(Modifier.weight(0.6f, fill = false))
    }
}

/** Gemini-inspired centered sparkle hero, personalized greeting, and minimal starter suggestions. */
@Composable
private fun ChatEmptyHero(
    greetingName: String,
    isChatMode: Boolean,
    companionName: String,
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
    val prompts = if (isChatMode) CHAT_STARTER_PROMPTS else STARTER_PROMPTS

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
                contentDescription = if (isChatMode) companionName else "Openmi",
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
            isChatMode && greetingName.isNotBlank() -> "Hey $greetingName,\nI'm $companionName."
            isChatMode -> "Hey! I'm $companionName."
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
            prompts.forEachIndexed { idx, item ->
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
    assistantName: String = "Openmi",
    hideThinking: Boolean = false,
    onPreviewImage: (String) -> Unit,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    val clipboard = LocalClipboardManager.current
    val fontScale = LocalFontScale.current
    val isUser = msg.role == "user"

    // Compaction summaries render as a subtle inline sign instead of a full assistant bubble.
    if (!isUser && (msg.compactedMessageCount > 0 || msg.content.startsWith("[Compacted summary of"))) {
        CompactionSummaryCard(msg)
        return
    }

    if (isUser) {
        val imageAtts = remember(msg.attachments) { msg.attachments.filter { it.isImage } }
        val fileAtts = remember(msg.attachments) { msg.attachments.filterNot { it.isImage } }

        Column(
            Modifier.fillMaxWidth().padding(start = 48.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (imageAtts.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    imageAtts.forEach { att ->
                        Surface(
                            onClick = { if (att.localPath.isNotBlank()) onPreviewImage(att.localPath) },
                            shape = RoundedCornerShape(18.dp),
                            color = cs.surfaceContainerHigh,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.size(if (imageAtts.size == 1) 180.dp else 124.dp),
                        ) {
                            AsyncImage(
                                model = File(att.localPath),
                                contentDescription = att.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            if (fileAtts.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                ) {
                    fileAtts.forEach { att ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cs.surfaceContainerHigh,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    if (att.textPreview.isNotBlank()) Sym.Code else Sym.Folder,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    att.displayName,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp),
                                )
                                Text(
                                    formatFileSize(att.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (msg.content.isNotBlank()) {
                Box(
                    Modifier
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
                    text = assistantName,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = cs.onSurfaceVariant,
                )
            }

            if (msg.contextNote.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.secondaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, cs.secondary.copy(alpha = 0.35f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Sym.Compress, null, tint = cs.onSecondaryContainer, modifier = Modifier.size(13.dp))
                        Text(
                            text = msg.contextNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSecondaryContainer,
                        )
                    }
                }
            }

            val activeQueueWait = msg.queueWait
            if (activeQueueWait != null) {
                val planName = vm?.credits?.plan.orEmpty()
                val isFreePlan = planName.isBlank() || planName.equals("free", ignoreCase = true)
                QueueWaitCard(
                    info = activeQueueWait,
                    isFreePlan = isFreePlan,
                    onUpgrade = {
                        vm?.haptic(H.LIGHT)
                        vm?.trackAnalytics("quota_action", feature = "upgrade_click", props = mapOf("source" to "queue_wait"))
                        vm?.overlay = OverlayScreen.PLANS
                    },
                )
            } else if (msg.queueNote.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.primaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
                ) {
                    Text(
                        text = "⏳ ${msg.queueNote}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            if (msg.failoverNote.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.tertiaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.35f)),
                ) {
                    Text(
                        text = "⚡ ${msg.failoverNote}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            // Chronological flow: thinking blocks, tool calls, and text interleaved in exact order
            if (msg.segments.isNotEmpty()) {
                val toolById = remember(msg.tools) { msg.tools.associateBy { it.callId } }
                val renderedToolIds = remember(msg.segments) {
                    msg.segments.mapNotNullTo(mutableSetOf()) {
                        if (it.kind == ChatMessage.SEGMENT_TOOL) it.toolCallId else null
                    }
                }
                msg.segments.forEachIndexed { idx, seg ->
                    val segKey = "${msg.id}:${seg.id.ifBlank { idx.toString() }}"
                    when (seg.kind) {
                        ChatMessage.SEGMENT_THINKING -> {
                            if (!hideThinking && seg.text.isNotBlank()) {
                                ThinkingCard(
                                    segmentKey = segKey,
                                    thinking = seg.text,
                                    fontScale = fontScale,
                                )
                            }
                        }
                        ChatMessage.SEGMENT_TOOL -> {
                            toolById[seg.toolCallId]?.let { tool ->
                                ToolRunCard(tool)
                            }
                        }
                        ChatMessage.SEGMENT_TEXT -> {
                            if (seg.text.isNotBlank()) {
                                RichMarkdownContent(
                                    content = seg.text.trim(),
                                    onRunInTerminal = onRunInTerminal,
                                    modifier = Modifier.padding(horizontal = 2.dp),
                                )
                            }
                        }
                    }
                }
                // Defensive fallback for any tool not referenced in segments
                msg.tools.forEach { tool ->
                    if (tool.callId !in renderedToolIds) {
                        ToolRunCard(tool)
                    }
                }
                if (msg.isStreaming && msg.tools.none { it.isRunning } && msg.segments.lastOrNull()?.kind == ChatMessage.SEGMENT_TOOL) {
                    Box(Modifier.padding(vertical = 4.dp)) {
                        WaitingIndicator()
                    }
                }
            } else {
                // Legacy fallback for messages saved before inline segments existed
                if (!hideThinking && msg.thinking.isNotBlank()) {
                    ThinkingCard(
                        segmentKey = msg.id,
                        thinking = msg.thinking,
                        fontScale = fontScale,
                    )
                }

                msg.tools.forEach { tool ->
                    ToolRunCard(tool)
                }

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
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        ErrorReportAction(err, "chat response")
                    }
                }
            }
        }
    }
}

/**
 * Subtle expandable sign left in the chat where older messages were automatically compacted.
 * Keeps the summary out of the normal assistant bubble flow.
 */
@Composable
private fun CompactionSummaryCard(msg: ChatMessage) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember(msg.id) { mutableStateOf(false) }
    val count = msg.compactedMessageCount
    val saved = msg.compactedTokensSaved
    val subtitle = buildString {
        if (count > 0) append("$count earlier messages summarized") else append("Earlier messages summarized")
        if (saved > 0) append(" · ~${formatTokens(saved.toLong())} tokens saved")
    }
    val summaryBody = msg.content.substringAfter("\n\n", "").trim().ifBlank { msg.content.trim() }
    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainerHigh.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(Sym.Compress, null, tint = cs.primary, modifier = Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (msg.autoCompacted) "Context auto-compacted" else "Context compacted",
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onSurface,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    contentDescription = if (expanded) "Hide summary" else "Show summary",
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                Text(
                    text = summaryBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** Collapsible inline reasoning block tied to a specific point in the chat flow. */
@Composable
private fun ThinkingCard(
    segmentKey: String,
    thinking: String,
    fontScale: Float,
) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember(segmentKey) { mutableStateOf(false) }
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
                        thinking.trim(),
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
                                tool.toolName == "web_search" -> Sym.Search
                                tool.toolName == "web_fetch" -> Sym.TravelExplore
                                tool.toolName == "mcp__openmi__browser" || tool.toolName == "browser" -> Sym.Public
                                tool.toolName == "ask_user" -> Sym.HelpOutline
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
                    tool.isRunning && tool.toolName == "web_search" -> "searching"
                    tool.isRunning && tool.toolName == "web_fetch" -> "fetching"
                    tool.isRunning && (tool.toolName == "mcp__openmi__browser" || tool.toolName == "browser") -> "browsing"
                    tool.isRunning && tool.toolName == "ask_user" -> "waiting"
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

private const val QUEUE_UPGRADE_PROMPT_THRESHOLD_SEC = 10L

private fun formatQueueDuration(totalSeconds: Long): String {
    val secs = totalSeconds.coerceAtLeast(0L)
    val mins = secs / 60L
    val rem = secs % 60L
    return when {
        mins > 0L && rem > 0L -> "${mins}m ${rem}s"
        mins > 0L -> "${mins}m"
        else -> "${rem}s"
    }
}

@Composable
private fun QueueWaitCard(
    info: QueueWaitInfo,
    isFreePlan: Boolean,
    onUpgrade: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var nowMs by remember(info.startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(info.startedAtMs, info.nextRetryAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000L)
        }
    }

    val remainingSec = ((info.nextRetryAtMs - nowMs) + 500L).coerceAtLeast(0L) / 1000L
    val elapsedSec = ((nowMs - info.startedAtMs).coerceAtLeast(0L)) / 1000L
    val showUpgradePrompt = isFreePlan && elapsedSec >= QUEUE_UPGRADE_PROMPT_THRESHOLD_SEC

    val posBadge = if (info.isEstimatedPosition) "Est. #${info.position}" else "#${info.position}"
    val reasonText = info.reason.ifBlank { "In queue" }
    val countdownText = if (remainingSec > 0L) {
        "Next retry in ${formatQueueDuration(remainingSec)}"
    } else {
        "Connecting to provider…"
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = cs.primary,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "In Queue",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onPrimaryContainer,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = cs.primary.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = posBadge,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (info.attempt > 1) {
                            Text(
                                text = "· Try #${info.attempt}",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimaryContainer.copy(alpha = 0.72f),
                            )
                        }
                    }
                    Text(
                        text = buildString {
                            append(reasonText)
                            append(" · ")
                            append(countdownText)
                            if (elapsedSec >= 5L) {
                                append(" · Waited ")
                                append(formatQueueDuration(elapsedSec))
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }

            AnimatedVisibility(
                visible = showUpgradePrompt,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.surface.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Sym.Bolt,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            Text(
                                text = "Waiting on Free tier queue",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onSurface,
                            )
                            Text(
                                text = "Upgrade for priority queue & faster models.",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = onUpgrade,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text(
                                text = "Upgrade",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
    }
}


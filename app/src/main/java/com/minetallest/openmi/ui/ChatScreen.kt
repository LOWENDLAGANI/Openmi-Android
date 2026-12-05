package com.minetallest.openmi.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.data.Announcement
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.data.formatTokens
import kotlinx.coroutines.delay
import java.io.File

private val WAITING_LINES = listOf(
    "Thinking…",
    "Running…",
    "Editing…",
)

@Composable
fun ChatScreen(
    vm: MainViewModel,
    onOpenMenu: () -> Unit = { vm.showHistorySheet = true },
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val convs by vm.conversations.collectAsState()
    val activeConv = remember(convs, vm.activeConversationId) {
        convs.firstOrNull { it.id == vm.activeConversationId } ?: convs.firstOrNull()
    }
    val messages = activeConv?.messages.orEmpty()
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    var showQuickTools by remember { mutableStateOf(false) }
    var showPlusMenu by remember { mutableStateOf(false) }
    val seenIds = remember(activeConv?.id) { mutableSetOf<String>() }

    val activeNotices = remember(vm.announcements, s.dismissedAnnouncementIds) {
        vm.announcements.filter { it.isActive && it.id !in s.dismissedAnnouncementIds }
    }

    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length, messages.lastOrNull()?.tools?.size) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || vm.isAgentRunning) return
        vm.haptic(H.LIGHT)
        input = ""
        vm.sendMessage(clean)
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Minimal Top Bar: Menu + Title | Status/Credits Pill + New Chat
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = { vm.haptic(H.SELECTION); onOpenMenu() },
                modifier = Modifier.size(40.dp),
            ) {
                MenuGlyph(tint = cs.onSurface)
            }

            Text(
                text = activeConv?.title?.takeIf { it.isNotBlank() && messages.isNotEmpty() } ?: "New Chat",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                ),
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            // Compact status / balance pill
            Surface(
                onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.PLANS },
                shape = Pill,
                color = cs.surfaceContainerHigh.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.3f)),
            ) {
                Row(
                    Modifier.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (vm.isAgentRunning) cs.tertiary else cs.primary),
                    )
                    Icon(Sym.Bolt, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    Text(
                        formatTokens(vm.credits.totalAvailableUnits),
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onSurface,
                    )
                    Icon(Sym.ArrowDropDown, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }

            IconButton(
                onClick = { vm.haptic(H.LIGHT); vm.createNewConversation() },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Sym.EditNote, "New Chat", tint = cs.onSurface, modifier = Modifier.size(22.dp))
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Sym.TaskAlt, null, tint = Safe, modifier = Modifier.size(16.dp))
                    Text(
                        "Tasks $done/${vm.activeTodos.size}",
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        modifier = Modifier.weight(1f),
                    )
                    vm.activeTodos.firstOrNull { it.status == "in_progress" }?.let { active ->
                        Text(
                            active.content,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 170.dp),
                        )
                    }
                }
            }
        }

        // Center Canvas: Minimal Empty State or Message Feed + Floating Quick-Tools Button
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                ChatEmptyHero(isRefreshing = vm.isRefreshingAccount)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().readableWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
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

            // Floating right-edge quick-tools circle button
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 10.dp, end = 14.dp),
            ) {
                Surface(
                    onClick = { vm.haptic(H.SELECTION); showQuickTools = true },
                    shape = CircleShape,
                    color = cs.surfaceContainerHigh.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                    shadowElevation = 2.dp,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Sym.GridView, "Tools", tint = cs.primary, modifier = Modifier.size(20.dp))
                    }
                }

                DropdownMenu(
                    expanded = showQuickTools,
                    onDismissRequest = { showQuickTools = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Files") },
                        leadingIcon = { Icon(Sym.Folder, null, Modifier.size(18.dp)) },
                        onClick = { showQuickTools = false; vm.currentTab = MainTab.WORKSPACE },
                    )
                    DropdownMenuItem(
                        text = { Text("Terminal") },
                        leadingIcon = { Icon(Sym.Terminal, null, Modifier.size(18.dp)) },
                        onClick = { showQuickTools = false; vm.currentTab = MainTab.TERMINAL },
                    )
                    DropdownMenuItem(
                        text = { Text("History") },
                        leadingIcon = { Icon(Sym.History, null, Modifier.size(18.dp)) },
                        onClick = { showQuickTools = false; vm.showHistorySheet = true },
                    )
                    DropdownMenuItem(
                        text = { Text("Plans") },
                        leadingIcon = { Icon(Sym.Bolt, null, Modifier.size(18.dp)) },
                        onClick = { showQuickTools = false; vm.overlay = OverlayScreen.PLANS },
                    )
                    DropdownMenuItem(
                        text = { Text("Settings") },
                        leadingIcon = { Icon(Sym.Settings, null, Modifier.size(18.dp)) },
                        onClick = { showQuickTools = false; vm.overlay = OverlayScreen.SETTINGS },
                    )
                }
            }
        }

        // Bottom Area: Compact Action Row + Unified Rounded Composer Card
        Column(
            Modifier
                .readableWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 10.dp),
        ) {
            // Subtle workspace indicator on left, Files & Run pills on right
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier
                        .springClick(Pill) { vm.currentTab = MainTab.WORKSPACE }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Sym.FolderOpen, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                    Text(
                        File(vm.activeWorkspaceDir().absolutePath).name,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.weight(1f))

                Surface(
                    onClick = { vm.haptic(H.SELECTION); vm.currentTab = MainTab.WORKSPACE },
                    shape = Pill,
                    color = cs.surfaceContainerHigh.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.28f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Sym.Visibility, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                        Text("Files", style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
                    }
                }

                Surface(
                    onClick = { vm.haptic(H.SELECTION); vm.currentTab = MainTab.TERMINAL },
                    shape = Pill,
                    color = cs.surfaceContainerHigh.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.28f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Sym.Terminal, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                        Text("Run", style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
                    }
                }
            }

            // Unified Composer Card
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.34f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                ) {
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 28.dp)
                            .padding(horizontal = 2.dp),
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
                                        "Ask Openmi…",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                field()
                            }
                        },
                    )

                    Spacer(Modifier.height(12.dp))

                    val activeModel = vm.models.firstOrNull { it.id == s.selectedModel }
                    val busy = vm.isAgentRunning

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Left '+' quick action button
                        Box {
                            Surface(
                                onClick = { vm.haptic(H.SELECTION); showPlusMenu = true },
                                shape = CircleShape,
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Sym.Add, "Actions", tint = cs.onSurface, modifier = Modifier.size(19.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = showPlusMenu,
                                onDismissRequest = { showPlusMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("New Chat") },
                                    leadingIcon = { Icon(Sym.Add, null, Modifier.size(18.dp)) },
                                    onClick = { showPlusMenu = false; vm.createNewConversation() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Workspace") },
                                    leadingIcon = { Icon(Sym.FolderOpen, null, Modifier.size(18.dp)) },
                                    onClick = { showPlusMenu = false; vm.currentTab = MainTab.WORKSPACE },
                                )
                                DropdownMenuItem(
                                    text = { Text("BYOK Keys") },
                                    leadingIcon = { Icon(Sym.Key, null, Modifier.size(18.dp)) },
                                    onClick = { showPlusMenu = false; vm.showByokSheet = true },
                                )
                            }
                        }

                        // Model selector pill inside the composer
                        Surface(
                            onClick = { vm.haptic(H.SELECTION); vm.showModelSheet = true },
                            shape = Pill,
                            color = cs.surfaceContainerHigh,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.25f)),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Sym.AutoAwesome, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                                Text(
                                    activeModel?.shownName ?: s.selectedModel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 148.dp),
                                )
                                Icon(Sym.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // Settings quick button
                        Surface(
                            onClick = { vm.haptic(H.SELECTION); vm.overlay = OverlayScreen.SETTINGS },
                            shape = CircleShape,
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Sym.Tune, "Settings", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }

                        // Primary Send / Stop button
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
                                else -> cs.surfaceContainerHighest
                            },
                            modifier = Modifier.size(40.dp),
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
                                            "Send",
                                            tint = if (input.isNotBlank()) cs.onPrimary else cs.onSurfaceVariant,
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

@Composable
private fun MenuGlyph(tint: androidx.compose.ui.graphics.Color) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        repeat(3) {
            Box(
                Modifier
                    .width(20.dp)
                    .height(2.dp)
                    .clip(CircleShape)
                    .background(tint),
            )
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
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

/** Clean, centered, minimalistic empty state matching the reference layout. */
@Composable
private fun ChatEmptyHero(isRefreshing: Boolean) {
    val cs = MaterialTheme.colorScheme

    Column(
        Modifier
            .fillMaxSize()
            .readableWidth()
            .padding(horizontal = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(cs.primaryContainer.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Sym.SmartToy,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = if (isRefreshing) "Checking account…" else "Openmi",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = cs.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isRefreshing) "You can start typing below." else "Code, run, and build.",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant.copy(alpha = 0.82f),
            textAlign = TextAlign.Center,
        )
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
    LoadingIndicator(Modifier.size(28.dp))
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
    val isUser = msg.role == "user"

    if (isUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .padding(start = 48.dp)
                    .clip(RoundedCornerShape(24.dp, 24.dp, 6.dp, 24.dp))
                    .background(cs.primaryContainer)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                SelectionContainer {
                    Text(
                        msg.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onPrimaryContainer,
                    )
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 2.dp)
                    .size(32.dp)
                    .background(cs.secondaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Sym.AutoAwesome, null, Modifier.size(18.dp), tint = cs.onSecondaryContainer)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Collapsible reasoning block
                if (msg.thinking.isNotBlank()) {
                    var expanded by remember { mutableStateOf(false) }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .springClick(RoundedCornerShape(18.dp)) { expanded = !expanded }
                            .background(cs.surfaceContainer)
                            .animateContentSize()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Reasoning",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                                null,
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        AnimatedVisibility(expanded) {
                            Text(
                                msg.thinking.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }

                // Live Auto-Run Tool & Terminal Command Cards
                msg.tools.forEach { tool ->
                    ToolRunCard(tool)
                }

                // Assistant response or WaitingIndicator
                if (msg.content.isNotBlank() || (msg.isStreaming && msg.tools.isEmpty())) {
                    Box(
                        Modifier
                            .padding(end = 12.dp)
                            .clip(RoundedCornerShape(6.dp, 24.dp, 24.dp, 24.dp))
                            .background(cs.surfaceContainerHigh)
                            .animateContentSize()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        if (msg.content.isBlank()) {
                            WaitingIndicator()
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                RichMarkdownContent(msg.content, onRunInTerminal = onRunInTerminal)
                            }
                        }
                    }
                }

                msg.error?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = cs.errorContainer,
                        modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Sym.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(18.dp))
                            Text(err, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolRunCard(tool: ToolExecutionItem) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember(tool.callId) { mutableStateOf(tool.toolName == "run_command" || tool.isRunning) }
    val statusColor = when {
        tool.isRunning -> cs.primary
        tool.exitCode == null || tool.exitCode == 0 -> Safe
        else -> cs.error
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth().padding(end = 12.dp).animateContentSize(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .springClick(RoundedCornerShape(14.dp)) { expanded = !expanded }
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .background(statusColor.copy(alpha = 0.14f), MaterialShapes.Cookie6Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (tool.isRunning) {
                        LoadingIndicator(Modifier.size(20.dp), color = statusColor)
                    } else {
                        Icon(
                            if (tool.toolName == "run_command") Sym.Terminal else Sym.Build,
                            null,
                            tint = statusColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(tool.summary, style = MaterialTheme.typography.labelLargeEmphasized, color = cs.onSurface)
                    if (tool.inputPreview.isNotBlank()) {
                        Text(
                            tool.inputPreview,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurfaceVariant,
                            maxLines = if (expanded) 4 else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!tool.isRunning) {
                    Surface(shape = Pill, color = statusColor.copy(alpha = 0.16f)) {
                        Text(
                            if (tool.exitCode != null) "exit ${tool.exitCode}" else "done",
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (tool.isRunning) {
                Spacer(Modifier.height(8.dp))
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            AnimatedVisibility(expanded && tool.output.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cs.surfaceContainerLowest,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    SelectionContainer {
                        Text(
                            tool.output.take(4000),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            ),
                            color = cs.onSurface.copy(alpha = 0.9f),
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                        )
                    }
                }
            }
        }
    }
}

private sealed interface MdBlock {
    data class TextBlock(val text: String) : MdBlock
    data class CodeBlock(val lang: String, val code: String) : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val result = mutableListOf<MdBlock>()
    val regex = Regex("```([a-zA-Z0-9_+.-]*)\\n([\\s\\S]*?)```")
    var lastEnd = 0
    for (m in regex.findAll(raw)) {
        if (m.range.first > lastEnd) {
            val before = raw.substring(lastEnd, m.range.first).trim()
            if (before.isNotEmpty()) result += MdBlock.TextBlock(before)
        }
        result += MdBlock.CodeBlock(m.groupValues[1].trim(), m.groupValues[2].trimEnd())
        lastEnd = m.range.last + 1
    }
    if (lastEnd < raw.length) {
        val tail = raw.substring(lastEnd).trim()
        if (tail.isNotEmpty()) result += MdBlock.TextBlock(tail)
    }
    return result
}

@Composable
private fun RichMarkdownContent(
    content: String,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    val clipboard = LocalClipboardManager.current
    val blocks = remember(content) { parseMarkdownBlocks(content) }

    blocks.forEach { block ->
        when (block) {
            is MdBlock.TextBlock -> {
                SelectionContainer {
                    Text(block.text, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                }
            }
            is MdBlock.CodeBlock -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerLowest,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceContainer)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                block.lang.ifBlank { "code" },
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (block.lang in listOf("sh", "bash", "shell", "zsh", "")) {
                                TextButton(
                                    onClick = { onRunInTerminal(block.code) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(28.dp),
                                ) {
                                    Icon(Sym.PlayArrow, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Run", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            TextButton(
                                onClick = {
                                    vm?.haptic(H.SELECTION)
                                    clipboard.setText(AnnotatedString(block.code))
                                    vm?.showToast("Copied to clipboard")
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp),
                            ) {
                                Icon(Sym.ContentCopy, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        SelectionContainer {
                            Text(
                                block.code,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                ),
                                color = cs.onSurface,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

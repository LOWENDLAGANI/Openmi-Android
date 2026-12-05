package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.data.Announcement
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.data.formatTokens
import java.io.File

@Composable
fun ChatScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val convs by vm.conversations.collectAsState()
    val activeConv = remember(convs, vm.activeConversationId) {
        convs.firstOrNull { it.id == vm.activeConversationId } ?: convs.firstOrNull()
    }
    val messages = activeConv?.messages.orEmpty()
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }

    val activeNotices = remember(vm.announcements, s.dismissedAnnouncementIds) {
        vm.announcements.filter { it.isActive && it.id !in s.dismissedAnnouncementIds }
    }

    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length, messages.lastOrNull()?.tools?.size) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        // Orion Expressive Header Bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Model selector pill
            val activeModel = vm.models.firstOrNull { it.id == s.selectedModel }
            Surface(
                onClick = { vm.showModelSheet = true },
                shape = CircleShape,
                color = cs.surfaceContainerHigh,
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Sym.AutoAwesome, null, tint = cs.primary, modifier = Modifier.size(17.dp))
                    Text(
                        activeModel?.shownName ?: s.selectedModel,
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 130.dp),
                    )
                    Icon(Sym.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }

            Spacer(Modifier.weight(1f))

            // Token balance pill -> opens Plans & Top-Up
            Surface(
                onClick = { vm.overlay = OverlayScreen.PLANS },
                shape = CircleShape,
                color = cs.primaryContainer,
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Sym.Bolt, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(15.dp))
                    Text(
                        formatTokens(vm.credits.totalAvailableUnits),
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onPrimaryContainer,
                    )
                }
            }

            FilledTonalIconButton(
                onClick = { vm.showHistorySheet = true },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.History, "History", modifier = Modifier.size(18.dp))
            }

            FilledTonalIconButton(
                onClick = { vm.createNewConversation() },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.Add, "New Chat", modifier = Modifier.size(18.dp))
            }

            FilledTonalIconButton(
                onClick = { vm.overlay = OverlayScreen.SETTINGS },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.Settings, "Settings", modifier = Modifier.size(18.dp))
            }
        }

        // Admin announcements banner
        if (activeNotices.isNotEmpty()) {
            AnnouncementBanner(
                notice = activeNotices.first(),
                onDismiss = { vm.dismissAnnouncement(activeNotices.first().id) },
            )
        }

        // Live checklist banner when AI uses todo_write
        if (vm.activeTodos.isNotEmpty()) {
            val done = vm.activeTodos.count { it.status == "completed" }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Sym.TaskAlt, null, tint = Safe, modifier = Modifier.size(18.dp))
                    Text(
                        "Tasks: $done/${vm.activeTodos.size} completed",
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
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                    }
                }
            }
        }

        // Chat Feed or Empty Welcome
        if (messages.isEmpty()) {
            ChatEmptyHero(
                vm = vm,
                onPrompt = { vm.sendMessage(it) },
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    ChatMessageBubble(
                        msg = msg,
                        onRunInTerminal = { code ->
                            vm.terminalService.value?.ensureDefaultSession()?.write("$code\n")
                            vm.currentTab = MainTab.TERMINAL
                        },
                    )
                }
            }
        }

        // Expressive Composer Dock
        Surface(
            color = cs.surfaceContainerLow,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                // Active workspace & auto-run status strip
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Sym.FolderOpen, null, tint = cs.primary, modifier = Modifier.size(14.dp))
                    Text(
                        File(vm.activeWorkspaceDir().absolutePath).name,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.weight(1f))
                    Surface(shape = CircleShape, color = cs.secondaryContainer.copy(alpha = 0.7f)) {
                        Text(
                            "Auto-Run Termux",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text("Ask Openmi to code, build, or run anything…") },
                        maxLines = 5,
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = cs.surfaceContainerHigh,
                            unfocusedContainerColor = cs.surfaceContainerHigh,
                            focusedBorderColor = cs.primary,
                            unfocusedBorderColor = Color.Transparent,
                        ),
                        modifier = Modifier.weight(1f),
                    )

                    if (vm.isAgentRunning) {
                        FilledIconButton(
                            onClick = { vm.stopAgent() },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = cs.errorContainer,
                                contentColor = cs.onErrorContainer,
                            ),
                            modifier = Modifier.size(52.dp),
                        ) {
                            Icon(Sym.Close, "Stop")
                        }
                    } else {
                        FilledIconButton(
                            onClick = {
                                val text = input.trim()
                                if (text.isNotEmpty()) {
                                    input = ""
                                    vm.sendMessage(text)
                                }
                            },
                            enabled = input.isNotBlank(),
                            modifier = Modifier.size(52.dp),
                        ) {
                            Icon(Sym.ArrowUpward, "Send")
                        }
                    }
                }
            }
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
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Sym.Campaign, null, tint = fg, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(notice.title, style = MaterialTheme.typography.labelLargeEmphasized, color = fg)
                if (notice.body.isNotBlank()) {
                    Text(notice.body, style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.9f))
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Sym.Close, "Dismiss", tint = fg, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ChatEmptyHero(
    vm: MainViewModel,
    onPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val prompts = remember {
        listOf(
            "Build a fast web app" to "Create a clean modern HTML/CSS/JS portfolio page in a new folder and test it locally.",
            "Check Linux tools" to "Run uname -a, check installed Python/Node/Git versions, and list my workspace files.",
            "Write a Python script" to "Write a Python CLI script that monitors disk and memory usage in color and run it.",
            "Debug & fix code" to "Inspect the current workspace directory and summarize all projects and files.",
        )
    }

    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MorphBlob(
            shapes = listOf(MaterialShapes.SoftBurst, MaterialShapes.Cookie9Sided),
            index = 0,
            size = 76.dp,
            color = cs.primaryContainer,
        ) {
            Icon(Sym.AutoAwesome, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text("What are we building?", style = MaterialTheme.typography.headlineSmallEmphasized, color = cs.onSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            "Openmi writes code, runs Termux commands automatically, and builds apps right on your phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))

        prompts.forEachIndexed { idx, (title, prompt) ->
            GroupItem(idx, prompts.size, onClick = { onPrompt(prompt) }) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Sym.RocketLaunch, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text(prompt, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    msg: ChatMessage,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isUser = msg.role == "user"

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (isUser) {
            Surface(
                shape = RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp),
                color = cs.primaryContainer,
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                SelectionContainer {
                    Text(
                        msg.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Optional collapsible thinking block
                if (msg.thinking.isNotBlank()) {
                    var expanded by remember { mutableStateOf(false) }
                    Surface(
                        onClick = { expanded = !expanded },
                        shape = RoundedCornerShape(16.dp),
                        color = cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Reasoning", style = MaterialTheme.typography.labelMediumEmphasized, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                                Icon(if (expanded) Sym.ExpandLess else Sym.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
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
                }

                // Live Auto-Run Tool & Terminal Command Cards
                msg.tools.forEach { tool ->
                    ToolRunCard(tool)
                }

                // Assistant text + code blocks
                if (msg.content.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp),
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            RichMarkdownContent(msg.content, onRunInTerminal = onRunInTerminal)
                        }
                    }
                }

                if (msg.isStreaming && msg.content.isBlank() && msg.tools.isEmpty()) {
                    Row(
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LoadingIndicator(Modifier.size(22.dp))
                        Text("Openmi is thinking…", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    }
                }

                msg.error?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cs.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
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
        shape = RoundedCornerShape(18.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    if (tool.toolName == "run_command") Sym.Terminal else Sym.Build,
                    null,
                    tint = statusColor,
                    modifier = Modifier.size(18.dp),
                )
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
                if (tool.isRunning) {
                    LoadingIndicator(Modifier.size(20.dp), color = statusColor)
                } else {
                    Surface(shape = CircleShape, color = statusColor.copy(alpha = 0.16f)) {
                        Text(
                            if (tool.exitCode != null) "exit ${tool.exitCode}" else "done",
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Icon(if (expanded) Sym.ExpandLess else Sym.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }

            if (tool.isRunning) {
                Spacer(Modifier.height(6.dp))
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            AnimatedVisibility(expanded && tool.output.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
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
    val clipboard = LocalClipboardManager.current
    val blocks = remember(content) { parseMarkdownBlocks(content) }

    blocks.forEach { block ->
        when (block) {
            is MdBlock.TextBlock -> {
                SelectionContainer {
                    Text(block.text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                }
            }
            is MdBlock.CodeBlock -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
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
                                onClick = { clipboard.setText(AnnotatedString(block.code)) },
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

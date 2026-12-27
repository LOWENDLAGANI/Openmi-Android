package com.minetallest.openmi.ui

import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.remote.RemoteChatMessage
import com.minetallest.openmi.remote.RemoteConnectionState
import com.minetallest.openmi.remote.RemoteMessagePart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Remote PC Chat view rendered seamlessly inside the Chat tab whenever a paired computer is active.
 */
@Composable
fun RemoteChatContent(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val activePc by vm.remoteController.activeComputer.collectAsState()
    val connState by vm.remoteController.connectionState.collectAsState()
    val sessions by vm.remoteController.sessions.collectAsState()
    val activeSessionId by vm.remoteController.activeSessionId.collectAsState()
    val messages by vm.remoteController.messages.collectAsState()
    val isLoadingMessages by vm.remoteController.isLoadingMessages.collectAsState()
    val isBusy by vm.remoteController.isSessionBusy.collectAsState()
    val models by vm.remoteController.models.collectAsState()
    val agents by vm.remoteController.agents.collectAsState()
    val commands by vm.remoteController.commands.collectAsState()
    val pendingPerms by vm.remoteController.pendingPermissions.collectAsState()
    val pendingForms by vm.remoteController.pendingForms.collectAsState()

    val activeSession = remember(sessions, activeSessionId) {
        sessions.firstOrNull { it.id == activeSessionId }
    }

    var input by rememberSaveable { mutableStateOf("") }
    var showSessionsSheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showAgentSheet by remember { mutableStateOf(false) }
    var isSending by remember { mutableStateOf(false) }

    // Consume shared draft or command injected from RemotePcControlsSheet / WorkspaceScreen
    LaunchedEffect(vm.pendingChatDraft) {
        if (vm.pendingChatDraft.isNotBlank()) {
            input = if (input.isBlank()) vm.pendingChatDraft else "$input\n${vm.pendingChatDraft}"
            vm.pendingChatDraft = ""
        }
    }

    // Auto-scroll to latest message on new items or streaming updates
    val streamSig = remember(messages) {
        val last = messages.lastOrNull()
        "${messages.size}:${last?.id}:${last?.parts?.size}:${last?.parts?.sumOf { p ->
            when (p) {
                is RemoteMessagePart.Text -> p.text.length
                is RemoteMessagePart.Reasoning -> p.text.length
                is RemoteMessagePart.ToolCall -> p.status.length + p.outputSummary.length
            }
        } ?: 0}"
    }
    LaunchedEffect(streamSig) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }

    val matchingCommands = remember(input, commands) {
        if (!input.startsWith("/") || input.contains(' ') || input.contains('\n')) {
            emptyList()
        } else {
            val q = input.removePrefix("/").lowercase()
            commands.filter { q.isEmpty() || it.name.lowercase().contains(q) }.take(6)
        }
    }

    fun sendNow() {
        val text = input.trim()
        val staged = vm.pendingChatAttachments
        if (text.isEmpty() && staged.isEmpty()) return
        if (isSending) return
        scope.launch {
            isSending = true
            val encodedAttachments = withContext(Dispatchers.IO) {
                staged.mapNotNull { att ->
                    val file = File(att.localPath)
                    if (!file.exists()) return@mapNotNull null
                    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@mapNotNull null
                    if (bytes.size > 15 * 1024 * 1024) return@mapNotNull null
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    att.displayName to "data:${att.mimeType};base64,$b64"
                }
            }
            val prevInput = input
            input = ""
            vm.clearPendingChatAttachments()
            vm.remoteController.sendPrompt(text, encodedAttachments)
                .onFailure { err ->
                    input = prevInput
                    vm.haptic(H.ERROR)
                    vm.showErrorToast(err.message ?: "Failed to send prompt to PC", "remote_send")
                }
            isSending = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = bottomPadding),
    ) {
        // Unified Top Bar with Target Switcher, Session Picker & PC Controls
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RemoteTargetPill(vm = vm)

            Surface(
                onClick = {
                    vm.haptic(H.SELECTION)
                    showSessionsSheet = true
                },
                shape = RoundedCornerShape(999.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Sym.History, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                    Text(
                        activeSession?.displayTitle ?: "Sessions",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Sym.ExpandMore, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                }
            }

            IconButton(
                onClick = {
                    vm.haptic(H.LIGHT)
                    scope.launch {
                        vm.remoteController.createNewSession()
                            .onSuccess { vm.showToast("New PC session") }
                            .onFailure { vm.showErrorToast(it.message ?: "Failed to create session", "remote_session") }
                    }
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.EditNote, "New PC Session", tint = cs.onSurface)
            }

            IconButton(
                onClick = {
                    vm.haptic(H.LIGHT)
                    vm.showRemoteControlsSheet = true
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.Tune, "PC Controls", tint = cs.onSurface)
            }
        }

        RemoteStatusBanner(vm = vm)

        // Pending attention banner if permissions or questions are waiting
        if (pendingPerms.isNotEmpty() || pendingForms.isNotEmpty()) {
            Surface(
                color = cs.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Sym.Shield, null, tint = cs.onErrorContainer, modifier = Modifier.size(16.dp))
                    Text(
                        "${pendingPerms.size + pendingForms.size} pending prompt(s) waiting on ${activePc?.name ?: "PC"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Message List
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                isLoadingMessages && messages.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                messages.isEmpty() -> {
                    Column(
                        Modifier
                            .align(Alignment.Center)
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.DesktopWindows, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(28.dp))
                        }
                        Text(
                            "Controlling ${activePc?.name ?: "Computer"}",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        Text(
                            "Send any prompt, run slash commands, approve tools, or switch to Shell & Files tabs to control your PC directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(messages, key = { it.id }) { msg ->
                            RemoteMessageCard(
                                message = msg,
                                onRunInTerminal = { code ->
                                    vm.haptic(H.LIGHT)
                                    vm.currentTab = MainTab.TERMINAL
                                    vm.showToast("Switched to PC Shell")
                                },
                            )
                        }
                        if (isBusy) {
                            item(key = "remote_busy_indicator") {
                                Row(
                                    Modifier.padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Text(
                                        "${activePc?.name ?: "PC"} is working…",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Slash Command Autocomplete Strip
        AnimatedVisibility(visible = matchingCommands.isNotEmpty()) {
            Surface(
                color = cs.surfaceContainerHigh,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            ) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    matchingCommands.forEach { cmd ->
                        Surface(
                            onClick = { input = "/${cmd.name} " },
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "/${cmd.name}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = cs.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    cmd.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Model / Agent / Attachment Chips above Composer
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { vm.haptic(H.SELECTION); showModelSheet = true },
                label = {
                    Text(
                        activeSession?.model?.id ?: models.firstOrNull()?.name ?: "Model",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(Sym.AutoAwesome, null, Modifier.size(15.dp)) },
            )
            AssistChip(
                onClick = { vm.haptic(H.SELECTION); showAgentSheet = true },
                label = {
                    Text(activeSession?.agent ?: agents.firstOrNull()?.name ?: "Agent", maxLines = 1)
                },
                leadingIcon = { Icon(Sym.SmartToy, null, Modifier.size(15.dp)) },
            )
            if (vm.pendingChatAttachments.isNotEmpty()) {
                AssistChip(
                    onClick = { vm.clearPendingChatAttachments() },
                    label = { Text("${vm.pendingChatAttachments.size} file(s) · Tap to clear") },
                    leadingIcon = { Icon(Sym.Close, null, Modifier.size(14.dp)) },
                )
            }
        }

        // Composer Bar
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceContainerHigh,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Row(
                Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = {
                        vm.haptic(H.LIGHT)
                        android.pickChatImages()
                    },
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(Sym.Add, "Attach", tint = cs.onSurfaceVariant)
                }

                Box(
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                ) {
                    if (input.isEmpty()) {
                        Text(
                            "Message ${activePc?.name ?: "PC"} or type /command…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (isBusy) {
                    FilledIconButton(
                        onClick = {
                            vm.haptic(H.WARNING)
                            scope.launch {
                                vm.remoteController.interruptActiveSession()
                                    .onFailure { vm.showErrorToast(it.message ?: "Could not stop", "remote_stop") }
                            }
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = cs.error),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(Sym.Close, "Stop PC Agent", tint = cs.onError, modifier = Modifier.size(18.dp))
                    }
                } else {
                    FilledIconButton(
                        onClick = { sendNow() },
                        enabled = !isSending && connState == RemoteConnectionState.CONNECTED && (input.isNotBlank() || vm.pendingChatAttachments.isNotEmpty()),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(Sym.ArrowUpward, "Send to PC", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    if (showSessionsSheet) {
        RemoteSessionsSheet(
            vm = vm,
            onDismiss = { showSessionsSheet = false },
        )
    }

    if (showModelSheet) {
        RemoteModelPickerSheet(
            vm = vm,
            onDismiss = { showModelSheet = false },
        )
    }

    if (showAgentSheet) {
        RemoteAgentPickerSheet(
            vm = vm,
            onDismiss = { showAgentSheet = false },
        )
    }
}

@Composable
private fun RemoteMessageCard(
    message: RemoteChatMessage,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    when (message.type) {
        "user" -> {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    color = cs.primaryContainer,
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    Text(
                        message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
        "assistant" -> {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                message.parts.forEach { part ->
                    when (part) {
                        is RemoteMessagePart.Reasoning -> {
                            if (part.text.isNotBlank()) {
                                var expanded by remember(message.id, part.ordinal) { mutableStateOf(false) }
                                Surface(
                                    onClick = { expanded = !expanded },
                                    shape = RoundedCornerShape(14.dp),
                                    color = cs.surfaceContainerHigh.copy(alpha = 0.7f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(15.dp))
                                            Text(
                                                if (expanded) "Thinking" else "Thinking (${part.text.length} chars)",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = cs.onSurfaceVariant,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Icon(if (expanded) Sym.ExpandLess else Sym.ExpandMore, null, Modifier.size(16.dp))
                                        }
                                        if (expanded) {
                                            Text(
                                                part.text,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is RemoteMessagePart.ToolCall -> {
                            var expanded by remember(message.id, part.id) { mutableStateOf(false) }
                            val isRunning = part.status == "running" || part.status == "streaming"
                            val isErr = part.status == "error"
                            Surface(
                                onClick = { expanded = !expanded },
                                shape = RoundedCornerShape(14.dp),
                                color = if (isErr) cs.errorContainer.copy(alpha = 0.6f) else cs.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (isErr) cs.error.copy(alpha = 0.4f) else cs.outlineVariant.copy(alpha = 0.4f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        when {
                                            isRunning -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                            isErr -> Icon(Sym.ErrorOutline, null, tint = cs.error, modifier = Modifier.size(15.dp))
                                            else -> Icon(Sym.CheckCircle, null, tint = Safe, modifier = Modifier.size(15.dp))
                                        }
                                        Text(
                                            part.name,
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (part.inputSummary.isNotBlank()) {
                                            Text(
                                                part.inputSummary,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        } else {
                                            Spacer(Modifier.weight(1f))
                                        }
                                        Icon(if (expanded) Sym.ExpandLess else Sym.ExpandMore, null, Modifier.size(15.dp))
                                    }
                                    if (expanded) {
                                        if (part.inputSummary.isNotBlank()) {
                                            Text(
                                                "Input: ${part.inputSummary}",
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                        val body = part.errorMessage ?: part.outputSummary
                                        if (body.isNotBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = cs.surfaceContainerHighest,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    body.take(2000),
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = if (isErr) cs.error else cs.onSurface,
                                                    modifier = Modifier.padding(8.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        is RemoteMessagePart.Text -> {
                            if (part.text.isNotBlank()) {
                                RichMarkdownContent(
                                    content = part.text,
                                    onRunInTerminal = onRunInTerminal,
                                )
                            }
                        }
                    }
                }
                if (!message.error.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = cs.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            message.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                if (message.model != null || message.costUsd != null) {
                    val meta = buildList {
                        message.agent?.let { add(it) }
                        message.model?.id?.let { add(it) }
                        message.costUsd?.takeIf { it > 0.0 }?.let { add(String.format(Locale.US, "$%.4f", it)) }
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                }
            }
        }
        "shell" -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "$ ${message.shellCommand.orEmpty()}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = cs.primary,
                    )
                    if (!message.shellOutput.isNullOrBlank()) {
                        Text(
                            message.shellOutput.take(2000),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurface,
                        )
                    }
                }
            }
        }
        else -> {
            if (message.text.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.surfaceContainerHigh.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        message.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteSessionsSheet(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val sessions by vm.remoteController.sessions.collectAsState()
    val activeId by vm.remoteController.activeSessionId.collectAsState()

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cs.surfaceContainerLow) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("PC Sessions", style = MaterialTheme.typography.titleLargeEmphasized)
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            vm.remoteController.createNewSession()
                            onDismiss()
                        }
                    },
                ) {
                    Icon(Sym.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New")
                }
            }
            if (sessions.isEmpty()) {
                Text("No sessions yet on this computer.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            } else {
                LazyColumn(
                    Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(sessions, key = { it.id }) { sess ->
                        val selected = sess.id == activeId
                        Surface(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                vm.remoteController.selectSession(sess.id)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        sess.displayTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        buildString {
                                            if (sess.isBusy) append("Running · ")
                                            append(sess.directory.ifBlank { sess.id })
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch { vm.remoteController.deleteSession(sess.id) }
                                    },
                                ) {
                                    Icon(Sym.DeleteOutline, "Delete", tint = cs.error, modifier = Modifier.size(18.dp))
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
private fun RemoteModelPickerSheet(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val models by vm.remoteController.models.collectAsState()
    var search by remember { mutableStateOf("") }
    val filtered = remember(models, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) models else models.filter {
            it.name.lowercase().contains(q) || it.id.lowercase().contains(q) || it.providerId.lowercase().contains(q)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cs.surfaceContainerLow) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("PC Models", style = MaterialTheme.typography.titleLargeEmphasized)
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Filter models…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
            LazyColumn(
                Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { "${it.providerId}/${it.id}" }) { m ->
                    Surface(
                        onClick = {
                            vm.haptic(H.SELECTION)
                            scope.launch {
                                vm.remoteController.switchSessionModel(m)
                                    .onSuccess { vm.showToast("PC model: ${m.name}") }
                                    .onFailure { vm.showErrorToast(it.message ?: "Failed", "remote_model") }
                                onDismiss()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(m.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("${m.providerId}/${m.id}", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteAgentPickerSheet(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val agents by vm.remoteController.agents.collectAsState()

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cs.surfaceContainerLow) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("PC Agents", style = MaterialTheme.typography.titleLargeEmphasized)
            agents.forEach { agent ->
                Surface(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        scope.launch {
                            vm.remoteController.switchSessionAgent(agent.id)
                                .onSuccess { vm.showToast("PC agent: ${agent.name}") }
                                .onFailure { vm.showErrorToast(it.message ?: "Failed", "remote_agent") }
                            onDismiss()
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(agent.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        if (agent.description.isNotBlank()) {
                            Text(agent.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

package com.minetallest.openmi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Interactive remote terminal connected to the paired computer's Openmi CLI PTY via WebSocket.
 */
@Composable
fun RemoteTerminalContent(
    vm: MainViewModel,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val scope = rememberCoroutineScope()

    val ptys by vm.remoteController.ptys.collectAsState()
    val activePc by vm.remoteController.activeComputer.collectAsState()
    var selectedPtyId by remember { mutableStateOf<String?>(null) }
    var terminalBuffer by remember { mutableStateOf("") }
    var wsStatus by remember { mutableStateOf("Disconnected") }
    var wsRef by remember { mutableStateOf<WebSocket?>(null) }
    var commandLine by remember { mutableStateOf("") }
    var creatingPty by remember { mutableStateOf(false) }

    val scrollState = rememberScrollState()

    // Select first running PTY automatically if available
    LaunchedEffect(ptys) {
        if (selectedPtyId == null || ptys.none { it.id == selectedPtyId }) {
            selectedPtyId = ptys.firstOrNull { it.status == "running" }?.id ?: ptys.firstOrNull()?.id
        }
    }

    // Open WebSocket for the active PC PTY
    DisposableEffect(selectedPtyId, activePc?.activeUrl) {
        val ptyId = selectedPtyId
        terminalBuffer = ""
        if (ptyId == null) {
            wsStatus = "No active PC shell"
            onDispose {}
        } else {
            wsStatus = "Connecting…"
            val sb = StringBuilder()
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            val ws = vm.remoteController.openPtyWebSocket(
                ptyId = ptyId,
                cursor = null,
                listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        mainHandler.post { wsStatus = "Connected" }
                        vm.remoteController.resizePtyAsync(ptyId, cols = 100, rows = 32)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val snapshot = synchronized(sb) {
                            appendTerminalChunk(sb, text)
                            sb.toString()
                        }
                        mainHandler.post { terminalBuffer = snapshot }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        // PtyProtocol sends 0x00 + JSON { cursor } control frames; skip control frames from display.
                        if (bytes.size > 0 && bytes[0] == 0.toByte()) return
                        val decoded = bytes.utf8()
                        val snapshot = synchronized(sb) {
                            appendTerminalChunk(sb, decoded)
                            sb.toString()
                        }
                        mainHandler.post { terminalBuffer = snapshot }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        val msg = if (reason.isNotBlank()) "Closed: $reason" else "Closed ($code)"
                        mainHandler.post { wsStatus = msg }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val msg = "Disconnected: ${t.message ?: "error"}"
                        mainHandler.post { wsStatus = msg }
                    }
                },
            )
            wsRef = ws
            onDispose {
                runCatching { ws?.close(1000, "switch") }
                wsRef = null
            }
        }
    }

    LaunchedEffect(terminalBuffer.length) {
        runCatching { scrollState.animateScrollTo(scrollState.maxValue) }
    }

    fun sendRaw(data: String) {
        val ws = wsRef
        if (ws == null) {
            vm.showToast("Terminal not connected")
            return
        }
        ws.send(data)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0B0F))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = bottomPadding),
    ) {
        // Header with Target Switcher + PC PTY tabs + New PC Shell
        Surface(color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RemoteTargetPill(vm = vm)

                Row(
                    Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ptys.forEachIndexed { idx, pty ->
                        val selected = pty.id == selectedPtyId
                        val bg = if (selected) cs.primaryContainer else cs.surfaceContainerHigh
                        val fg = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant
                        Row(
                            Modifier
                                .springClick(Pill) { selectedPtyId = pty.id }
                                .background(bg)
                                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Sym.Terminal, null, tint = fg, modifier = Modifier.size(13.dp))
                            Text(
                                pty.title.ifBlank { "PC ${idx + 1}" },
                                style = MaterialTheme.typography.labelMedium,
                                color = fg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(
                                onClick = {
                                    vm.haptic(H.LIGHT)
                                    scope.launch {
                                        vm.remoteController.removePty(pty.id)
                                    }
                                },
                                modifier = Modifier.size(18.dp),
                            ) {
                                Icon(Sym.Close, "Kill PTY", tint = fg, modifier = Modifier.size(13.dp))
                            }
                        }
                    }

                    FilledTonalIconButton(
                        onClick = {
                            if (creatingPty) return@FilledTonalIconButton
                            vm.haptic(H.LIGHT)
                            scope.launch {
                                creatingPty = true
                                vm.remoteController.createPty("Shell ${ptys.size + 1}")
                                    .onSuccess { created -> selectedPtyId = created.id }
                                    .onFailure { vm.showErrorToast(it.message ?: "Failed to create PC shell", "remote_pty") }
                                creatingPty = false
                            }
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        if (creatingPty) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Sym.Add, "New PC Shell", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        RemoteStatusBanner(vm = vm)

        // Terminal Output Viewport
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0A0B0F)),
        ) {
            if (selectedPtyId == null) {
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Sym.Terminal, null, tint = Color(0xFF8BE9FD), modifier = Modifier.size(40.dp))
                    Text(
                        "Remote Shell on ${activePc?.name ?: "PC"}",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Text(
                        "Open an interactive terminal running directly on your computer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFA0A8B8),
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                creatingPty = true
                                vm.remoteController.createPty("PC Shell")
                                    .onSuccess { created -> selectedPtyId = created.id }
                                    .onFailure { vm.showErrorToast(it.message ?: "Failed", "remote_pty") }
                                creatingPty = false
                            }
                        },
                        enabled = !creatingPty,
                    ) {
                        Icon(Sym.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start PC Terminal")
                    }
                }
            } else {
                SelectionContainer {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = terminalBuffer.ifEmpty { "[$wsStatus]" },
                            color = Color(0xFFE6EDF3),
                            fontFamily = FontFamily.Monospace,
                            fontSize = s.terminalFontSizeSp.coerceIn(10, 20).sp,
                            lineHeight = (s.terminalFontSizeSp.coerceIn(10, 20) + 4).sp,
                        )
                    }
                }
            }
        }

        // Quick Control Keys Strip
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF14161D))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val keys = listOf(
                "Ctrl+C" to "\u0003",
                "Ctrl+D" to "\u0004",
                "Ctrl+L" to "\u000c",
                "Ctrl+Z" to "\u001a",
                "Tab" to "\t",
                "Esc" to "\u001b",
                "↑" to "\u001b[A",
                "↓" to "\u001b[B",
                "←" to "\u001b[D",
                "→" to "\u001b[C",
                "Enter" to "\r",
            )
            keys.forEach { (label, seq) ->
                Surface(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        sendRaw(seq)
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF222633),
                ) {
                    Text(
                        label,
                        color = Color(0xFFE6EDF3),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Interactive Command Input Bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF111319))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "$",
                color = Color(0xFF50FA7B),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            )
            Box(Modifier.weight(1f)) {
                if (commandLine.isEmpty()) {
                    Text(
                        "Type command for ${activePc?.name ?: "PC"}…",
                        color = Color(0xFF6E7681),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                BasicTextField(
                    value = commandLine,
                    onValueChange = { commandLine = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = Color(0xFFE6EDF3),
                        fontFamily = FontFamily.Monospace,
                    ),
                    cursorBrush = SolidColor(Color(0xFF50FA7B)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            sendRaw(commandLine + "\r")
                            commandLine = ""
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            FilledTonalIconButton(
                onClick = {
                    sendRaw(commandLine + "\r")
                    commandLine = ""
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Sym.ArrowUpward, "Run on PC", modifier = Modifier.size(16.dp))
            }
        }
    }
}

private val ANSI_CSI_REGEX = Regex("""\u001B\[[0-?]*[ -/]*[@-~]""")
private val ANSI_OSC_REGEX = Regex("""\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")
private val ANSI_SINGLE_REGEX = Regex("""\u001B[@-Z\\-_]""")

private fun appendTerminalChunk(sb: StringBuilder, rawChunk: String) {
    val cleaned = rawChunk
        .replace(ANSI_OSC_REGEX, "")
        .replace(ANSI_CSI_REGEX, "")
        .replace(ANSI_SINGLE_REGEX, "")
        .replace("\r\n", "\n")
    for (ch in cleaned) {
        when (ch) {
            '\u0008' -> if (sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
            '\r' -> {
                val lastNl = sb.lastIndexOf('\n')
                sb.setLength(if (lastNl >= 0) lastNl + 1 else 0)
            }
            else -> if (ch == '\n' || ch == '\t' || ch.code >= 0x20) sb.append(ch)
        }
    }
    if (sb.length > 60_000) {
        sb.delete(0, sb.length - 45_000)
    }
}

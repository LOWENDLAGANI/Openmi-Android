package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.remote.PairedComputer
import com.minetallest.openmi.remote.RemoteConnectionState
import kotlinx.coroutines.launch

/**
 * Compact expressive target switcher pill placed in Chat, Shell, and Files top bars.
 * Shows "This Phone" when running locally, or the paired PC name with live status dot.
 */
@Composable
fun RemoteTargetPill(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val activePc by vm.remoteController.activeComputer.collectAsState()
    val connState by vm.remoteController.connectionState.collectAsState()
    val pendingPerms by vm.remoteController.pendingPermissions.collectAsState()
    val pendingForms by vm.remoteController.pendingForms.collectAsState()
    val attentionCount = pendingPerms.size + pendingForms.size

    val statusDotColor = when {
        activePc == null -> cs.onSurfaceVariant.copy(alpha = 0.55f)
        connState == RemoteConnectionState.CONNECTED -> Safe
        connState == RemoteConnectionState.CONNECTING || connState == RemoteConnectionState.RECONNECTING -> Caution
        else -> cs.error
    }

    val containerColor = if (activePc != null) cs.primaryContainer else cs.surfaceContainerHigh
    val contentColor = if (activePc != null) cs.onPrimaryContainer else cs.onSurface

    Surface(
        onClick = {
            vm.haptic(H.SELECTION)
            vm.showRemoteSheet = true
        },
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = if (activePc != null) BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)) else null,
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (activePc != null) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusDotColor),
                )
            }
            Icon(
                if (activePc != null) Sym.DesktopWindows else Sym.Smartphone,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
            Text(
                activePc?.name ?: "Phone",
                style = MaterialTheme.typography.labelMediumEmphasized,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp),
            )
            if (attentionCount > 0) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(cs.error)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        attentionCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onError,
                    )
                }
            } else {
                Icon(
                    Sym.ExpandMore,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * Slim status strip shown below the header while controlling a paired computer.
 */
@Composable
fun RemoteStatusBanner(
    vm: MainViewModel,
    onOpenControls: () -> Unit = { vm.showRemoteControlsSheet = true },
) {
    val cs = MaterialTheme.colorScheme
    val activePc by vm.remoteController.activeComputer.collectAsState()
    val connState by vm.remoteController.connectionState.collectAsState()
    val connError by vm.remoteController.connectionError.collectAsState()
    val activeDir by vm.remoteController.activeDirectory.collectAsState()
    val pc = activePc ?: return

    val (bg, fg, statusLabel) = when (connState) {
        RemoteConnectionState.CONNECTED -> Triple(
            cs.secondaryContainer.copy(alpha = 0.7f),
            cs.onSecondaryContainer,
            activeDir.ifBlank { pc.displayUrl },
        )
        RemoteConnectionState.CONNECTING -> Triple(
            cs.tertiaryContainer,
            cs.onTertiaryContainer,
            "Connecting to ${pc.name}…",
        )
        RemoteConnectionState.RECONNECTING -> Triple(
            cs.tertiaryContainer,
            cs.onTertiaryContainer,
            "Reconnecting to ${pc.name}…",
        )
        RemoteConnectionState.ERROR -> Triple(
            cs.errorContainer,
            cs.onErrorContainer,
            connError ?: "Authentication or connection error",
        )
        RemoteConnectionState.DISCONNECTED -> Triple(
            cs.surfaceContainerHigh,
            cs.onSurfaceVariant,
            "Disconnected",
        )
    }

    Surface(
        color = bg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Sym.DesktopWindows, null, tint = fg, modifier = Modifier.size(15.dp))
            Text(
                statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (connState == RemoteConnectionState.ERROR || connState == RemoteConnectionState.RECONNECTING) {
                TextButton(
                    onClick = { vm.haptic(H.LIGHT); vm.remoteController.reconnectNow() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp),
                ) {
                    Text("Retry", style = MaterialTheme.typography.labelSmall, color = fg)
                }
            }
            TextButton(
                onClick = { vm.haptic(H.LIGHT); onOpenControls() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(26.dp),
            ) {
                Text("PC", style = MaterialTheme.typography.labelSmall, color = fg)
            }
            TextButton(
                onClick = { vm.haptic(H.LIGHT); vm.remoteController.disconnectToLocal() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(26.dp),
            ) {
                Text("Phone", style = MaterialTheme.typography.labelSmall, color = fg)
            }
        }
    }
}

/**
 * Full Remote Computers manager & pairing bottom sheet:
 * - Switch between This Phone and any saved computer
 * - Scan QR code (`openmi pair` or TUI `/pair`)
 * - Paste pairing link / QR JSON or enter static Tailscale/Cloudflare URL + code/password
 * - Edit saved computer URLs (e.g. add static Tailscale URL for persistent auto-reconnect)
 */
@Composable
fun RemoteComputersSheet(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val computers by vm.remoteController.pairedComputers.collectAsState()
    val activePc by vm.remoteController.activeComputer.collectAsState()
    val connState by vm.remoteController.connectionState.collectAsState()
    val connError by vm.remoteController.connectionError.collectAsState()

    var showScanner by remember { mutableStateOf(false) }
    var pairLinkInput by remember { mutableStateOf("") }
    var showManualSection by remember { mutableStateOf(false) }
    var manualUrl by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }
    var manualPassword by remember { mutableStateOf("") }
    var manualName by remember { mutableStateOf("") }
    var showSetupGuide by remember { mutableStateOf(computers.isEmpty()) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var editingComputer by remember { mutableStateOf<PairedComputer?>(null) }

    // Auto-fill from `openmi://pair?...` deep link
    LaunchedEffect(vm.pendingPairDeepLink) {
        val deepLink = vm.pendingPairDeepLink
        if (!deepLink.isNullOrBlank()) {
            pairLinkInput = deepLink
            vm.pendingPairDeepLink = null
            pairingBusy = true
            pairingError = null
            vm.remoteController.pairComputer(rawQrOrLink = deepLink)
                .onSuccess { pc ->
                    vm.haptic(H.SUCCESS)
                    vm.showToast("Paired with ${pc.name}")
                    pairLinkInput = ""
                    onDismiss()
                }
                .onFailure { err ->
                    vm.haptic(H.ERROR)
                    pairingError = err.message ?: "Pairing failed"
                }
            pairingBusy = false
        }
    }

    fun submitPairing(rawInput: String = pairLinkInput) {
        scope.launch {
            pairingBusy = true
            pairingError = null
            vm.remoteController.pairComputer(
                rawQrOrLink = rawInput,
                manualUrl = manualUrl,
                manualCode = manualCode,
                manualPassword = manualPassword,
                customName = manualName,
            ).onSuccess { pc ->
                vm.haptic(H.SUCCESS)
                vm.showToast("Connected to ${pc.name}")
                pairLinkInput = ""
                manualUrl = ""
                manualCode = ""
                manualPassword = ""
                manualName = ""
                onDismiss()
            }.onFailure { err ->
                vm.haptic(H.ERROR)
                pairingError = err.message ?: "Could not pair with computer"
            }
            pairingBusy = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Remote Control", style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(
                        "Direct peer-to-peer control of Openmi CLI · Zero cloud quota",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        vm.haptic(H.LIGHT)
                        showScanner = true
                    },
                    enabled = !pairingBusy,
                ) {
                    Icon(Sym.QrCode2, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan QR")
                }
            }

            // Target selector: This Phone
            Surface(
                onClick = {
                    vm.haptic(H.SELECTION)
                    vm.remoteController.disconnectToLocal()
                    onDismiss()
                },
                shape = RoundedCornerShape(18.dp),
                color = if (activePc == null) cs.primaryContainer else cs.surfaceContainerHigh,
                border = if (activePc == null) BorderStroke(1.5.dp, cs.primary) else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (activePc == null) cs.primary else cs.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Sym.Smartphone,
                            null,
                            tint = if (activePc == null) cs.onPrimary else cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "This Phone (Local)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activePc == null) cs.onPrimaryContainer else cs.onSurface,
                        )
                        Text(
                            "On-device Termux Linux & local agent",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (activePc == null) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                        )
                    }
                    if (activePc == null) {
                        Icon(Sym.CheckCircle, "Active", tint = cs.primary, modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Saved Paired Computers
            if (computers.isNotEmpty()) {
                Text(
                    "Paired Computers",
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    computers.forEach { pc ->
                        val isActive = activePc?.id == pc.id
                        val statusText = when {
                            !isActive -> pc.displayUrl
                            connState == RemoteConnectionState.CONNECTED -> "Connected · ${pc.displayUrl}"
                            connState == RemoteConnectionState.CONNECTING -> "Connecting…"
                            connState == RemoteConnectionState.RECONNECTING -> "Reconnecting…"
                            connState == RemoteConnectionState.ERROR -> connError ?: "Auth/connection error"
                            else -> pc.displayUrl
                        }
                        val dotColor = when {
                            !isActive -> cs.onSurfaceVariant.copy(alpha = 0.4f)
                            connState == RemoteConnectionState.CONNECTED -> Safe
                            connState == RemoteConnectionState.ERROR -> cs.error
                            else -> Caution
                        }

                        Surface(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                vm.remoteController.connectToComputer(pc.id)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(18.dp),
                            color = if (isActive) cs.secondaryContainer else cs.surfaceContainerHigh,
                            border = if (isActive) BorderStroke(1.5.dp, cs.primary) else null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(if (isActive) cs.primary else cs.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Sym.DesktopWindows,
                                        null,
                                        tint = if (isActive) cs.onPrimary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                                        Text(
                                            pc.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (pc.serverVersion.isNotBlank()) {
                                            Text(
                                                "v${pc.serverVersion}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Text(
                                        statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isActive && connState == RemoteConnectionState.ERROR) cs.error else cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { editingComputer = pc }) {
                                    Icon(Sym.Edit, "Edit URLs", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = {
                                        vm.haptic(H.WARNING)
                                        vm.remoteController.removeComputer(pc.id)
                                    },
                                ) {
                                    Icon(Sym.DeleteOutline, "Forget", tint = cs.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Pair New Computer
            Text(
                "Pair a Computer",
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
            )

            OutlinedTextField(
                value = pairLinkInput,
                onValueChange = { pairLinkInput = it; pairingError = null },
                label = { Text("Pairing link or QR payload") },
                placeholder = { Text("https://.../auth/connect/...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    TextButton(
                        onClick = {
                            val pasted = clipboard.getText()?.text?.trim().orEmpty()
                            if (pasted.isNotEmpty()) {
                                pairLinkInput = pasted
                                pairingError = null
                            }
                        },
                    ) {
                        Text("Paste")
                    }
                },
            )

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { submitPairing() },
                    enabled = !pairingBusy && (pairLinkInput.isNotBlank() || manualUrl.isNotBlank()),
                    modifier = Modifier.weight(1f),
                ) {
                    if (pairingBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = cs.onPrimary)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (pairingBusy) "Pairing…" else "Pair & Connect")
                }
                OutlinedButton(
                    onClick = { showManualSection = !showManualSection },
                ) {
                    Text(if (showManualSection) "Hide Manual" else "Static URL")
                }
            }

            AnimatedVisibility(visible = showManualSection) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "Static URL (Tailscale, Cloudflare Tunnel, or LAN)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedTextField(
                            value = manualUrl,
                            onValueChange = { manualUrl = it; pairingError = null },
                            label = { Text("Server URL") },
                            placeholder = { Text("https://my-pc.tailnet.ts.net:49374") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = manualCode,
                            onValueChange = { manualCode = it; pairingError = null },
                            label = { Text("One-time pairing code (from `openmi pair`)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = manualPassword,
                            onValueChange = { manualPassword = it; pairingError = null },
                            label = { Text("Or server password (`openmi service get password`)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = manualName,
                            onValueChange = { manualName = it },
                            label = { Text("Computer name (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (pairingError != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Sym.ErrorOutline, null, tint = cs.onErrorContainer, modifier = Modifier.size(18.dp))
                        Text(
                            pairingError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                        )
                    }
                }
            }

            // Collapsible PC CLI Setup Cheat Sheet
            Surface(
                onClick = { showSetupGuide = !showSetupGuide },
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Sym.Terminal, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                            Text(
                                "Computer CLI Setup Commands",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Icon(
                            if (showSetupGuide) Sym.ExpandLess else Sym.ExpandMore,
                            null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    AnimatedVisibility(visible = showSetupGuide) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CliCommandTip(
                                title = "1. Auto-start on PC boot",
                                command = "openmi service install",
                                onCopy = {
                                    clipboard.setText(AnnotatedString(it))
                                    vm.showToast("Copied command")
                                },
                            )
                            CliCommandTip(
                                title = "2a. Static URL (Tailscale / Cloudflare)",
                                command = "openmi service set url https://your-pc.tailnet.ts.net:49374",
                                onCopy = {
                                    clipboard.setText(AnnotatedString(it))
                                    vm.showToast("Copied command")
                                },
                            )
                            CliCommandTip(
                                title = "2b. Or pair over same Wi-Fi (LAN)",
                                command = "openmi service set hostname 0.0.0.0 && openmi pair",
                                onCopy = {
                                    clipboard.setText(AnnotatedString(it))
                                    vm.showToast("Copied command")
                                },
                            )
                            CliCommandTip(
                                title = "2c. Or pair over internet (encrypted tunnel)",
                                command = "openmi pair --remote",
                                onCopy = {
                                    clipboard.setText(AnnotatedString(it))
                                    vm.showToast("Copied command")
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showScanner) {
        QrScannerDialog(
            onScanned = { scannedText ->
                showScanner = false
                pairLinkInput = scannedText
                submitPairing(scannedText)
            },
            onDismiss = { showScanner = false },
        )
    }

    editingComputer?.let { target ->
        EditPairedComputerDialog(
            computer = target,
            onSave = { name, urls ->
                vm.remoteController.updateComputerMetadata(target.id, name, urls)
                editingComputer = null
                vm.showToast("Updated ${name.ifBlank { target.name }}")
            },
            onDismiss = { editingComputer = null },
        )
    }
}

@Composable
private fun CliCommandTip(
    title: String,
    command: String,
    onCopy: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        Surface(
            onClick = { onCopy(command) },
            shape = RoundedCornerShape(10.dp),
            color = cs.surfaceContainerHighest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    command,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(Sym.ContentCopy, "Copy", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun EditPairedComputerDialog(
    computer: PairedComputer,
    onSave: (name: String, urls: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(computer.id) { mutableStateOf(computer.name) }
    var urlsText by remember(computer.id) { mutableStateOf(computer.urls.joinToString("\n")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Paired Computer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = urlsText,
                    onValueChange = { urlsText = it },
                    label = { Text("Server URLs (one per line, tried in order)") },
                    supportingText = { Text("Put your static Tailscale or Cloudflare URL first for auto-reconnect.") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val list = urlsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (list.isNotEmpty()) onSave(name, list)
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

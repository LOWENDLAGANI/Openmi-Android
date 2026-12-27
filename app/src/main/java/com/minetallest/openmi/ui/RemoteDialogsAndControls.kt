package com.minetallest.openmi.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.remote.RemoteFormInfo
import com.minetallest.openmi.remote.RemotePermissionRequest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Global dialog for approving or denying a permission request raised by the connected PC's Openmi CLI.
 */
@Composable
fun RemotePermissionDialog(
    pcName: String,
    request: RemotePermissionRequest,
    onReply: (decision: String, message: String?) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var denyReason by remember(request.id) { mutableStateOf("") }
    var showDenyReason by remember(request.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Sym.Shield, null, tint = cs.primary) },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Permission Request", style = MaterialTheme.typography.titleLarge)
                Text(
                    "From $pcName · ${request.action}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!request.message.isNullOrBlank()) {
                    Text(request.message, style = MaterialTheme.typography.bodyMedium)
                }
                if (request.resources.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            request.resources.take(8).forEach { res ->
                                Text(
                                    res,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = cs.onSurface,
                                )
                            }
                        }
                    }
                }
                if (!request.metadataSummary.isNullOrBlank()) {
                    Text(
                        request.metadataSummary,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                    )
                }
                if (showDenyReason) {
                    OutlinedTextField(
                        value = denyReason,
                        onValueChange = { denyReason = it },
                        label = { Text("Reason (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = { onReply("always", null) }) {
                    Text("Always")
                }
                Button(onClick = { onReply("once", null) }) {
                    Text("Allow Once")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (!showDenyReason) {
                        showDenyReason = true
                    } else {
                        onReply("reject", denyReason.trim().ifBlank { null })
                    }
                },
            ) {
                Text(if (showDenyReason) "Confirm Deny" else "Deny", color = cs.error)
            }
        },
    )
}

/**
 * Global dialog for answering an interactive agent Form / Question raised by the connected PC.
 */
@Composable
fun RemoteFormDialog(
    pcName: String,
    form: RemoteFormInfo,
    onOpenUrl: (String) -> Unit,
    onSubmit: (kotlinx.serialization.json.JsonObject) -> Unit,
    onCancel: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val stringAnswers = remember(form.id) {
        mutableStateMapOf<String, String>().apply {
            form.fields.forEach { f ->
                val def = f.defaultValue
                if (def != null) put(f.key, def)
            }
        }
    }
    val boolAnswers = remember(form.id) {
        mutableStateMapOf<String, Boolean>().apply {
            form.fields.filter { it.type == "boolean" }.forEach { f ->
                put(f.key, f.defaultBool ?: false)
            }
        }
    }
    val multiAnswers = remember(form.id) {
        mutableStateMapOf<String, Set<String>>().apply {
            form.fields.filter { it.type == "multiselect" }.forEach { f ->
                put(f.key, f.defaultList.toSet())
            }
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        icon = { Icon(Sym.SmartToy, null, tint = cs.primary) },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(form.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Question from $pcName",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                form.fields.forEach { field ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!field.title.isNullOrBlank()) {
                            Text(
                                field.title + if (field.required) " *" else "",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (!field.description.isNullOrBlank()) {
                            Text(
                                field.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        when (field.type) {
                            "boolean" -> {
                                val checked = boolAnswers[field.key] == true
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(if (checked) "Yes" else "No", style = MaterialTheme.typography.bodyMedium)
                                    Switch(
                                        checked = checked,
                                        onCheckedChange = { boolAnswers[field.key] = it },
                                    )
                                }
                            }
                            "multiselect" -> {
                                val selected = multiAnswers[field.key].orEmpty()
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    field.options.forEach { opt ->
                                        val isSelected = opt.value in selected
                                        Surface(
                                            onClick = {
                                                val next = if (isSelected) selected - opt.value else selected + opt.value
                                                multiAnswers[field.key] = next
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                                            border = if (isSelected) BorderStroke(1.dp, cs.primary) else null,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Checkbox(
                                                    checked = isSelected,
                                                    onCheckedChange = {
                                                        val next = if (isSelected) selected - opt.value else selected + opt.value
                                                        multiAnswers[field.key] = next
                                                    },
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    Text(opt.label, style = MaterialTheme.typography.bodyMedium)
                                                    if (!opt.description.isNullOrBlank()) {
                                                        Text(opt.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            "external" -> {
                                field.externalUrl?.let { url ->
                                    FilledTonalButton(onClick = { onOpenUrl(url) }) {
                                        Icon(Sym.Public, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Open Link")
                                    }
                                }
                            }
                            "number", "integer" -> {
                                OutlinedTextField(
                                    value = stringAnswers[field.key].orEmpty(),
                                    onValueChange = { stringAnswers[field.key] = it },
                                    placeholder = { Text(field.placeholder ?: "Enter number") },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = if (field.type == "integer") KeyboardType.Number else KeyboardType.Decimal,
                                    ),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            else -> {
                                if (field.options.isNotEmpty()) {
                                    val chosen = stringAnswers[field.key].orEmpty()
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        field.options.forEach { opt ->
                                            val isSelected = chosen == opt.value
                                            Surface(
                                                onClick = { stringAnswers[field.key] = opt.value },
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                                                border = if (isSelected) BorderStroke(1.dp, cs.primary) else null,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Column(Modifier.padding(10.dp)) {
                                                    Text(opt.label, style = MaterialTheme.typography.bodyMedium, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal)
                                                    if (!opt.description.isNullOrBlank()) {
                                                        Text(opt.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (field.options.isEmpty() || field.allowCustom) {
                                    OutlinedTextField(
                                        value = stringAnswers[field.key].orEmpty(),
                                        onValueChange = { stringAnswers[field.key] = it },
                                        placeholder = { Text(field.placeholder ?: "Type your answer…") },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val answer = buildJsonObject {
                        form.fields.forEach { f ->
                            when (f.type) {
                                "boolean" -> put(f.key, JsonPrimitive(boolAnswers[f.key] == true))
                                "multiselect" -> put(
                                    f.key,
                                    JsonArray(multiAnswers[f.key].orEmpty().map { JsonPrimitive(it) }),
                                )
                                "integer" -> {
                                    val n = stringAnswers[f.key]?.trim()?.toLongOrNull()
                                    if (n != null) put(f.key, JsonPrimitive(n))
                                }
                                "number" -> {
                                    val n = stringAnswers[f.key]?.trim()?.toDoubleOrNull()
                                    if (n != null) put(f.key, JsonPrimitive(n))
                                }
                                "external" -> Unit
                                else -> {
                                    val s = stringAnswers[f.key]?.trim().orEmpty()
                                    if (s.isNotEmpty() || f.required) put(f.key, JsonPrimitive(s))
                                }
                            }
                        }
                    }
                    onSubmit(answer)
                },
            ) {
                Text("Submit")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Remote PC Controls Sheet: switch PC project/directory, toggle PC MCP servers,
 * inspect PC skills & slash commands, and inspect/reconnect the CLI server.
 */
@Composable
fun RemotePcControlsSheet(
    vm: MainViewModel,
    onRunCommandInChat: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val activePc by vm.remoteController.activeComputer.collectAsState()
    val serverInfo by vm.remoteController.serverInfo.collectAsState()
    val activeDir by vm.remoteController.activeDirectory.collectAsState()
    val projects by vm.remoteController.projects.collectAsState()
    val mcpServers by vm.remoteController.mcpServers.collectAsState()
    val skills by vm.remoteController.skills.collectAsState()
    val commands by vm.remoteController.commands.collectAsState()

    var customDirInput by remember(activeDir) { mutableStateOf(activeDir) }
    var busyMcp by remember { mutableStateOf<String?>(null) }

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
                    Text(
                        activePc?.name ?: "PC Controls",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                    Text(
                        buildString {
                            append(activePc?.displayUrl.orEmpty())
                            if (!serverInfo?.version.isNullOrBlank()) append(" · v${serverInfo?.version}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        vm.haptic(H.LIGHT)
                        vm.remoteController.refreshAllAsync()
                        vm.showToast("Refreshing PC state…")
                    },
                ) {
                    Icon(Sym.Refresh, "Refresh")
                }
            }

            // Working Directory / Projects on PC
            Text("PC Workspace Directory", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = customDirInput,
                    onValueChange = { customDirInput = it },
                    placeholder = { Text("/path/to/project") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                )
                FilledTonalButton(
                    onClick = {
                        val trimmed = customDirInput.trim()
                        if (trimmed.isNotEmpty()) {
                            vm.haptic(H.SELECTION)
                            vm.remoteController.switchDirectory(trimmed)
                            vm.showToast("Switched PC folder")
                        }
                    },
                ) {
                    Text("Open")
                }
            }

            if (projects.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    projects.take(10).forEach { proj ->
                        val selected = proj.canonical == activeDir
                        Surface(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                vm.remoteController.switchDirectory(proj.canonical)
                                customDirInput = proj.canonical
                                vm.showToast("Switched to ${proj.displayName}")
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Sym.Folder, null, tint = if (selected) cs.primary else cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(proj.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(proj.canonical, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (selected) {
                                    Icon(Sym.CheckCircle, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            // PC MCP Servers
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
            Text("PC MCP Servers (${mcpServers.size})", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            if (mcpServers.isEmpty()) {
                Text("No MCP servers configured on this PC directory.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    mcpServers.forEach { mcp ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(if (mcp.isConnected) Safe else cs.onSurfaceVariant.copy(alpha = 0.4f)),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(mcp.title ?: mcp.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        mcp.error ?: mcp.status,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (mcp.error != null) cs.error else cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = mcp.isConnected,
                                    enabled = busyMcp != mcp.name,
                                    onCheckedChange = {
                                        scope.launch {
                                            busyMcp = mcp.name
                                            vm.remoteController.toggleMcpServer(mcp)
                                                .onFailure { vm.showErrorToast(it.message ?: "MCP toggle failed", "remote_mcp") }
                                            busyMcp = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // PC Slash Commands
            if (commands.isNotEmpty()) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                Text("PC Slash Commands (${commands.size})", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    commands.take(12).forEach { cmd ->
                        Surface(
                            onClick = {
                                vm.haptic(H.LIGHT)
                                onRunCommandInChat("/${cmd.name} ")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "/${cmd.name}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                )
                                Text(
                                    cmd.description,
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

            // PC Skills
            if (skills.isNotEmpty()) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                Text("PC Skills (${skills.size})", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    skills.take(15).forEach { sk ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Text(sk.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                if (sk.description.isNotBlank()) {
                                    Text(sk.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

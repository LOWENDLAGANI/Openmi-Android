package com.minetallest.openmi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File

@Composable
fun WorkspaceScreen(
    vm: MainViewModel,
    bottomPadding: Dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    var currentDir by remember(s.activeWorkspacePath) { mutableStateOf(vm.activeWorkspaceDir()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var editingFile by remember { mutableStateOf<File?>(null) }

    val entries = remember(currentDir, refreshTick) {
        currentDir.mkdirs()
        currentDir.listFiles().orEmpty()
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // Orion Expressive Top Header
        Row(
            Modifier
                .fillMaxWidth()
                .readableWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(cs.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Sym.FolderFilled, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("Workspace", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    currentDir.absolutePath.replace(vm.paths.homeDir.absolutePath, "~"),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(
                onClick = { vm.haptic(H.SELECTION); showNewFolderDialog = true },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(Sym.Add, "New Folder")
            }
            FilledTonalIconButton(
                onClick = { vm.haptic(H.LIGHT); refreshTick++ },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(Sym.Refresh, "Refresh")
            }
        }

        // Expressive Quick Action Pills
        Row(
            Modifier
                .fillMaxWidth()
                .readableWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val isHomeRoot = currentDir.canonicalPath == vm.paths.homeDir.canonicalPath
            if (!isHomeRoot && currentDir.parentFile != null) {
                Choice(on = false, label = "Up", icon = Sym.ArrowBack) {
                    currentDir = currentDir.parentFile!!
                }
            }
            Choice(on = true, label = "Use in AI Chat", icon = Sym.AutoAwesome) {
                vm.setWorkspaceDir(currentDir)
                vm.currentTab = MainTab.CHAT
            }
            Choice(on = false, label = "Open Terminal", icon = Sym.Terminal) {
                vm.terminalService.value?.createSession(cwd = currentDir.absolutePath)
                vm.currentTab = MainTab.TERMINAL
            }
        }

        if (entries.isEmpty()) {
            EmptyState(
                icon = Sym.FolderOpen,
                title = "Empty Workspace",
                body = "Ask Openmi in Chat to scaffold a project, or create a new folder here.",
                modifier = Modifier.weight(1f),
                action = {
                    FilledTonalButton(
                        onClick = { vm.haptic(H.SELECTION); showNewFolderDialog = true },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Icon(Sym.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New Project Folder")
                    }
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().readableWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding + 20.dp),
            ) {
                itemsIndexed(entries, key = { _, f -> f.absolutePath }) { idx, file ->
                    GroupItem(
                        i = idx,
                        n = entries.size,
                        modifier = Modifier.reveal(idx),
                        onClick = {
                            if (file.isDirectory) {
                                currentDir = file
                            } else if (file.length() < 512 * 1024) {
                                editingFile = file
                            } else {
                                vm.showToast("File too large to preview (${file.length() / 1024} KB)")
                            }
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val (bg, fg) = tonal(if (file.isDirectory) cs.primary else cs.tertiary)
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .background(bg, MaterialShapes.Cookie6Sided.toShape()),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (file.isDirectory) Sym.FolderFilled else Sym.Code,
                                    null,
                                    Modifier.size(20.dp),
                                    tint = fg,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (file.isDirectory) "${file.list()?.size ?: 0} items" else "${file.length()} bytes",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            if (file.isDirectory) {
                                val isActive = s.activeWorkspacePath == file.absolutePath
                                Row(
                                    Modifier
                                        .springClick(Pill) { vm.setWorkspaceDir(file) }
                                        .background(if (isActive) cs.primaryContainer else cs.surfaceContainer)
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        if (isActive) "Active" else "Set Root",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    )
                                }
                            } else {
                                Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            icon = {
                MorphBlob(listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny), 0, 56.dp, cs.primaryContainer) {
                    Icon(Sym.FolderFilled, null, Modifier.size(26.dp), tint = cs.onPrimaryContainer)
                }
            },
            title = { Text("New Project Folder", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.haptic(H.SUCCESS)
                        val clean = folderName.trim().replace("/", "_")
                        if (clean.isNotEmpty()) {
                            val dir = File(currentDir, clean).apply { mkdirs() }
                            vm.setWorkspaceDir(dir)
                            currentDir = dir
                            refreshTick++
                        }
                        showNewFolderDialog = false
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            },
        )
    }

    editingFile?.let { file ->
        FileEditorSheet(
            file = file,
            onSaved = {
                vm.haptic(H.SUCCESS)
                vm.showToast("Saved ${file.name}")
                refreshTick++
            },
            onDelete = {
                vm.haptic(H.WARNING)
                file.delete()
                vm.showToast("Deleted ${file.name}")
                refreshTick++
            },
            onDismiss = { editingFile = null },
        )
    }
}

@Composable
private fun FileEditorSheet(
    file: File,
    onSaved: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    var text by remember(file) { mutableStateOf(runCatching { file.readText() }.getOrDefault("")) }
    SheetTitle(file.name, Sym.EditNote, "${file.length()} bytes")
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        minLines = 10,
        maxLines = 22,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                onDelete()
                close()
            },
            shapes = ButtonDefaults.shapesFor(56.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.height(56.dp),
        ) {
            Icon(Sym.DeleteOutline, null, Modifier.size(18.dp))
        }
        CtaButton(
            text = "Save File",
            icon = Sym.Save,
            modifier = Modifier.weight(1f),
            onClick = {
                runCatching { file.writeText(text) }
                onSaved()
                close()
            },
        )
    }
}

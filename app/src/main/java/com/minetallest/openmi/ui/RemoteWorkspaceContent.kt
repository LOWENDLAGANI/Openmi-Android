package com.minetallest.openmi.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.minetallest.openmi.remote.RemoteFileEntry
import kotlinx.coroutines.launch

/**
 * Remote PC Files & Git Browser rendered seamlessly inside the Files tab when connected to a paired computer.
 */
@Composable
fun RemoteWorkspaceContent(
    vm: MainViewModel,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    val activeDir by vm.remoteController.activeDirectory.collectAsState()
    val subPath by vm.remoteController.currentSubPath.collectAsState()
    val files by vm.remoteController.files.collectAsState()
    val isLoadingFiles by vm.remoteController.isLoadingFiles.collectAsState()
    val vcsInfo by vm.remoteController.vcsInfo.collectAsState()
    val vcsStatus by vm.remoteController.vcsStatus.collectAsState()
    val vcsDiff by vm.remoteController.vcsDiff.collectAsState()

    var activeSection by remember { mutableIntStateOf(0) } // 0 = Files, 1 = Git
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<RemoteFileEntry>?>(null) }
    var searching by remember { mutableStateOf(false) }

    var editingPath by remember { mutableStateOf<String?>(null) }
    var editingContent by remember { mutableStateOf("") }
    var loadingFile by remember { mutableStateOf(false) }
    var savingFile by remember { mutableStateOf(false) }
    var loadingDiff by remember { mutableStateOf(false) }

    val shownFiles = remember(files, searchResults) {
        (searchResults ?: files).sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(bottom = bottomPadding),
    ) {
        // Header with Target Switcher + Mode Toggle (Files / Git) + PC Controls
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RemoteTargetPill(vm = vm)

            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SegmentedButton(
                    selected = activeSection == 0,
                    onClick = { activeSection = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) {
                    Text("Files", maxLines = 1)
                }
                SegmentedButton(
                    selected = activeSection == 1,
                    onClick = {
                        activeSection = 1
                        scope.launch {
                            loadingDiff = true
                            vm.remoteController.refreshVcs(includeDiff = true)
                            vm.remoteController.loadVcsDiff("working")
                            loadingDiff = false
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) {
                    Text(
                        if (vcsStatus.isNotEmpty()) "Git (${vcsStatus.size})" else "Git",
                        maxLines = 1,
                    )
                }
            }

            IconButton(
                onClick = {
                    vm.haptic(H.LIGHT)
                    if (activeSection == 0) {
                        vm.remoteController.browseFiles(subPath)
                    } else {
                        scope.launch {
                            loadingDiff = true
                            vm.remoteController.refreshVcs(includeDiff = true)
                            vm.remoteController.loadVcsDiff("working")
                            loadingDiff = false
                        }
                    }
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Sym.Refresh, "Refresh")
            }
        }

        RemoteStatusBanner(vm = vm)

        if (activeSection == 0) {
            // Search & Breadcrumb Navigation
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { q ->
                        searchQuery = q
                        if (q.isBlank()) {
                            searchResults = null
                        }
                    },
                    placeholder = { Text("Search PC files…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            Row {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            searching = true
                                            vm.remoteController.findFiles(searchQuery.trim())
                                                .onSuccess { searchResults = it }
                                                .onFailure { vm.showErrorToast(it.message ?: "Search failed", "remote_find") }
                                            searching = false
                                        }
                                    },
                                ) {
                                    Text(if (searching) "…" else "Find")
                                }
                                IconButton(onClick = { searchQuery = ""; searchResults = null }) {
                                    Icon(Sym.Close, "Clear", Modifier.size(18.dp))
                                }
                            }
                        }
                    },
                )

                // Breadcrumbs
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AssistChip(
                        onClick = {
                            searchResults = null
                            vm.remoteController.browseFiles("")
                        },
                        label = {
                            Text(
                                activeDir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { "Root" },
                                maxLines = 1,
                            )
                        },
                        leadingIcon = { Icon(Sym.Folder, null, Modifier.size(14.dp)) },
                    )
                    if (subPath.isNotBlank()) {
                        val segments = subPath.split('/').filter { it.isNotBlank() }
                        segments.forEachIndexed { idx, seg ->
                            Text("/", color = cs.onSurfaceVariant)
                            val target = segments.take(idx + 1).joinToString("/")
                            AssistChip(
                                onClick = {
                                    searchResults = null
                                    vm.remoteController.browseFiles(target)
                                },
                                label = { Text(seg, maxLines = 1) },
                            )
                        }
                    }
                }
            }

            // File List
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (isLoadingFiles && shownFiles.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (shownFiles.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No files in this directory.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (subPath.isNotBlank() && searchResults == null) {
                            item(key = "parent_dir") {
                                Surface(
                                    onClick = {
                                        val parent = subPath.substringBeforeLast('/', "")
                                        vm.remoteController.browseFiles(parent)
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = cs.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(Sym.ArrowBack, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                                        Text("..", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                        items(shownFiles, key = { "${it.type}:${it.path}" }) { entry ->
                            Surface(
                                onClick = {
                                    vm.haptic(H.LIGHT)
                                    if (entry.isDirectory) {
                                        searchResults = null
                                        vm.remoteController.browseFiles(entry.path)
                                    } else {
                                        scope.launch {
                                            loadingFile = true
                                            editingPath = entry.path
                                            editingContent = ""
                                            vm.remoteController.readFile(entry.path)
                                                .onSuccess { editingContent = it }
                                                .onFailure { err ->
                                                    editingPath = null
                                                    vm.showErrorToast(err.message ?: "Failed to read file", "remote_read")
                                                }
                                            loadingFile = false
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        if (entry.isDirectory) Sym.Folder else Sym.Code,
                                        null,
                                        tint = if (entry.isDirectory) cs.primary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            if (searchResults != null) entry.path else entry.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (!entry.isDirectory) {
                                        IconButton(
                                            onClick = {
                                                vm.haptic(H.SELECTION)
                                                vm.pendingChatDraft = "Inspect `${entry.path}`: "
                                                vm.currentTab = MainTab.CHAT
                                            },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(Sym.AutoAwesome, "Ask PC Agent", tint = cs.primary, modifier = Modifier.size(16.dp))
                                        }
                                    } else {
                                        Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Git Status & Diff Panel
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Sym.AccountTree, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                vcsInfo?.currentBranch ?: "No Git repository",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "${vcsStatus.size} uncommitted change(s) on PC",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        if (loadingDiff) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }
                }

                if (vcsDiff.isEmpty() && vcsStatus.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Working tree is clean.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val diffMap = vcsDiff.associateBy { it.file }
                        val rows = if (vcsDiff.isNotEmpty()) vcsDiff.map { it.file to Triple(it.status, it.additions, it.deletions) }
                        else vcsStatus.map { it.file to Triple(it.status, it.additions, it.deletions) }

                        items(rows, key = { it.first }) { (file, meta) ->
                            val (status, adds, dels) = meta
                            val patch = diffMap[file]?.patch.orEmpty()
                            var expanded by remember(file) { mutableStateOf(false) }
                            val badgeColor = when (status) {
                                "added" -> Safe
                                "deleted" -> cs.error
                                else -> Caution
                            }
                            Surface(
                                onClick = { expanded = !expanded },
                                shape = RoundedCornerShape(14.dp),
                                color = cs.surfaceContainerHigh,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            status.first().uppercase(),
                                            color = badgeColor,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            file,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (adds > 0) {
                                            Text("+$adds", color = Safe, style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (dels > 0) {
                                            Text("-$dels", color = cs.error, style = MaterialTheme.typography.labelSmall)
                                        }
                                        Icon(if (expanded) Sym.ExpandLess else Sym.ExpandMore, null, Modifier.size(16.dp))
                                    }
                                    if (expanded && patch.isNotBlank()) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = Color(0xFF0E1117),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Column(
                                                Modifier
                                                    .horizontalScroll(rememberScrollState())
                                                    .padding(8.dp),
                                            ) {
                                                patch.lines().take(200).forEach { line ->
                                                    val lineColor = when {
                                                        line.startsWith("+") && !line.startsWith("+++") -> Color(0xFF4ADE80)
                                                        line.startsWith("-") && !line.startsWith("---") -> Color(0xFFF87171)
                                                        line.startsWith("@@") -> Color(0xFF60A5FA)
                                                        else -> Color(0xFFD1D5DB)
                                                    }
                                                    Text(
                                                        line,
                                                        color = lineColor,
                                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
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

    // Remote File Viewer / Editor Dialog
    editingPath?.let { path ->
        Dialog(
            onDismissRequest = { editingPath = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                Modifier.fillMaxSize(),
                color = cs.surface,
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(onClick = { editingPath = null }) {
                            Icon(Sym.Close, "Close")
                        }
                        Text(
                            path,
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    savingFile = true
                                    vm.remoteController.writeFile(path, editingContent)
                                        .onSuccess {
                                            vm.haptic(H.SUCCESS)
                                            vm.showToast("Saved $path on PC")
                                            editingPath = null
                                        }
                                        .onFailure { err ->
                                            vm.haptic(H.ERROR)
                                            vm.showErrorToast(err.message ?: "Save failed", "remote_write")
                                        }
                                    savingFile = false
                                }
                            },
                            enabled = !loadingFile && !savingFile,
                        ) {
                            Icon(Sym.Save, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (savingFile) "Saving…" else "Save")
                        }
                    }
                    HorizontalDivider()
                    if (loadingFile) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        OutlinedTextField(
                            value = editingContent,
                            onValueChange = { editingContent = it },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(12.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }
}

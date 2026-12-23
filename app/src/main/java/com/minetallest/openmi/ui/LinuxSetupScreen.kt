package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.termux.LinuxDistro

/**
 * First-time onboarding screen asking the user to download an official Linux rootfs
 * (Alpine 3.21 or Ubuntu 24.04 LTS) to run on-device via PRoot.
 * Eliminates custom Termux bootstrap compilation and gives the AI agent real `apk`/`apt`.
 */
@Composable
fun LinuxSetupScreen(
    vm: MainViewModel,
    canDismiss: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val state by vm.bootstrapState.collectAsState()
    var selectedDistro by remember { mutableStateOf(LinuxDistro.ALPINE) }
    var installDevPack by remember { mutableStateOf(true) }
    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }

    val isBusy = state is BootstrapState.Downloading ||
        state is BootstrapState.Extracting ||
        state is BootstrapState.Configuring

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = cs.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (canDismiss && !isBusy) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { vm.showLinuxSetup = false }) {
                        Icon(Sym.Close, contentDescription = "Close")
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            // Hero header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(cs.primaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Sym.Terminal,
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Set Up On-Device Linux",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                    )
                    Text(
                        "Official Linux (${vm.paths.termuxArch}) running unrooted via PRoot",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(OpenmiLogoVector, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        Text(
                            "Full AI Coding Environment",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Text(
                        "Downloads an official upstream Linux rootfs directly to your phone. No custom Termux builds needed — both you and the AI can install Python, Node.js, Git, Ripgrep, or any package anytime with apk or apt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            // Distro Picker
            Text(
                "Choose Linux Distribution",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurfaceVariant,
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LinuxDistro.entries.forEach { distro ->
                    val selected = selectedDistro == distro
                    Surface(
                        onClick = {
                            if (!isBusy) {
                                selectedDistro = distro
                                vm.haptic(H.SELECTION)
                            }
                        },
                        shape = RoundedCornerShape(22.dp),
                        color = if (selected) cs.primaryContainer.copy(alpha = 0.45f) else cs.surfaceContainer,
                        border = BorderStroke(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = if (!isBusy) {
                                    {
                                        selectedDistro = distro
                                        vm.haptic(H.SELECTION)
                                    }
                                } else null,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        distro.displayName,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) cs.primary else cs.surfaceContainerHighest,
                                    ) {
                                        Text(
                                            distro.sizeBadge,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    distro.tagline,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // AI Dev Pack Toggle
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Sym.Build, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Auto-install AI Dev Pack",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            "bash, git, curl, jq, python3, nodejs, npm, ripgrep, zip, unzip",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = installDevPack,
                        onCheckedChange = { if (!isBusy) installDevPack = it },
                        enabled = !isBusy,
                    )
                }
            }

            // Optional Custom Rootfs URL
            TextButton(
                onClick = { if (!isBusy) showCustomUrl = !showCustomUrl },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Text(if (showCustomUrl) "Hide custom rootfs URL" else "Advanced: Use custom .tar.gz rootfs URL")
            }

            AnimatedVisibility(visible = showCustomUrl) {
                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    enabled = !isBusy,
                    singleLine = true,
                    label = { Text("Custom Linux rootfs .tar.gz URL") },
                    placeholder = { Text("https://dl-cdn.alpinelinux.org/.../rootfs.tar.gz") },
                    supportingText = {
                        Text("HTTPS only from trusted mirror hosts (Alpine, Ubuntu, LinuxContainers, GitHub), max 250 MB.")
                    },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Live Progress / Error Card
            when (val st = state) {
                is BootstrapState.Downloading -> {
                    SetupProgressCard(
                        title = "Downloading ${selectedDistro.displayName}…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Extracting -> {
                    SetupProgressCard(
                        title = "Unpacking Linux Rootfs…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Configuring -> {
                    SetupProgressCard(
                        title = "Installing Packages & Configuring…",
                        subtitle = st.message,
                        progress = null,
                    )
                }
                is BootstrapState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = cs.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                st.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer,
                                modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                            )
                            ErrorReportAction(st.message, "Linux setup")
                        }
                    }
                }
                else -> Unit
            }

            Spacer(Modifier.height(4.dp))

            // Primary CTA + Skip
            Button(
                onClick = {
                    vm.haptic(H.MEDIUM)
                    vm.installLinux(
                        distro = selectedDistro,
                        customUrl = customUrl.takeIf { showCustomUrl && it.isNotBlank() },
                        installDevPack = installDevPack,
                    )
                },
                enabled = !isBusy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Sym.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isBusy) "Setting up Linux…" else "Download & Set Up ${selectedDistro.displayName}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }

            OutlinedButton(
                onClick = {
                    vm.haptic(H.LIGHT)
                    vm.skipLinuxSetup()
                },
                enabled = !isBusy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) {
                Text("Skip for now (use Android sh)")
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SetupProgressCard(
    title: String,
    subtitle: String,
    progress: Float?,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
                maxLines = 2,
            )
            if (progress != null) {
                LinearWavyProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

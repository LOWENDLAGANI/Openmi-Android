package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.*

private enum class AdminSection(val label: String) {
    OVERVIEW("Dashboard"),
    USERS("Users"),
    PLANS("Plans"),
    AI("AI & Models"),
    NOTICES("Notices"),
}

@Composable
fun AdminScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var section by rememberSaveable { mutableStateOf(AdminSection.OVERVIEW) }

    LaunchedEffect(Unit) { vm.loadAdminAll() }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Expressive Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Sym.ArrowBack, "Back")
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Admin Panel", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text("Supabase live control · Openmi Cloud", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
            FilledTonalIconButton(
                onClick = { vm.haptic(H.LIGHT); vm.loadAdminAll() },
                shapes = IconButtonDefaults.shapes(),
            ) {
                if (vm.adminBusy) LoadingIndicator(Modifier.size(22.dp))
                else Icon(Sym.Refresh, "Refresh")
            }
        }

        // Deploy guidance card if `mobile-admin` Edge Function isn't deployed yet
        if (vm.adminBackendMissing) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.errorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Deploy mobile-admin Edge Function", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = cs.onErrorContainer)
                    Text(
                        "Run `supabase db push` and `supabase functions deploy mobile-admin` from this repo against your Openmi Supabase project to enable live admin controls.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                    )
                }
            }
        }

        // Expressive Orion Choice Pills
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdminSection.entries.forEach { tab ->
                Choice(on = section == tab, label = tab.label) { section = tab }
            }
        }

        val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = section,
            modifier = Modifier.weight(1f).readableWidth(),
            transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.98f)) togetherWith fadeOut(fast) },
            label = "admin_section",
        ) { activeSection ->
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (activeSection) {
                    AdminSection.OVERVIEW -> AdminOverviewTab(vm)
                    AdminSection.USERS -> AdminUsersTab(vm)
                    AdminSection.PLANS -> AdminPlansTab(vm)
                    AdminSection.AI -> AdminAiTab(vm)
                    AdminSection.NOTICES -> AdminNoticesTab(vm)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AdminOverviewTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val stats = vm.adminDashboard ?: AdminDashboardStats()

    // 2x2 Expressive Metric Grid
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AdminMetricCard("Total Users", "${stats.totalUsers}", Sym.Group, cs.primary, Modifier.weight(1f))
        AdminMetricCard("Active Subs", "${stats.activePaidUsers + stats.activeUltraUsers}", Sym.Diamond, Safe, Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AdminMetricCard("Tokens Used", formatTokens(stats.totalTokensUsed), Sym.Bolt, cs.tertiary, Modifier.weight(1f))
        AdminMetricCard("Revenue (MYR)", "RM ${"%.2f".format(stats.totalRevenueMyr)}", Sym.Payments, Caution, Modifier.weight(1f))
    }

    SectionTitle("Recent SociaBuzz & Manual Payments", subtitle = "${stats.pendingPayments} pending review")
    if (stats.recentPayments.isEmpty()) {
        EmptyState(Sym.Payments, "No recent payments")
    } else {
        Column {
            stats.recentPayments.forEachIndexed { idx, p ->
                GroupItem(idx, stats.recentPayments.size) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${p.userEmail.ifBlank { p.userId.take(8) }} · ${p.planId}",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "RM ${"%.2f".format(p.amountMyr)} · ${p.source.ifBlank { "manual" }} · ${p.intentCode.ifBlank { p.reference }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            val badge = when (p.status) {
                                "approved" -> Safe
                                "rejected" -> cs.error
                                else -> Caution
                            }
                            Surface(shape = CircleShape, color = badge.copy(alpha = 0.16f)) {
                                Text(p.status.uppercase(), style = MaterialTheme.typography.labelSmall, color = badge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                        if (p.status == "pending") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { vm.adminDecidePayment(p.id, true) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("Approve & Grant") }
                                OutlinedButton(
                                    onClick = { vm.adminDecidePayment(p.id, false) },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                                ) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminMetricCard(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TonalIcon(icon, tint, size = 36.dp)
            Text(value, style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AdminUsersTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var search by rememberSaveable { mutableStateOf("") }
    var selectedUser by remember { mutableStateOf<AdminUserRow?>(null) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search email or user ID…") },
            leadingIcon = { Icon(Sym.Search, null) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(
            onClick = { vm.searchAdminUsers(search) },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.height(52.dp),
        ) { Text("Find") }
    }

    if (vm.adminUsers.isEmpty()) {
        EmptyState(Sym.Group, "No users loaded", "Tap Find or Refresh to load users from Supabase.")
    } else {
        Column {
            vm.adminUsers.forEachIndexed { idx, u ->
                GroupItem(idx, vm.adminUsers.size, onClick = { selectedUser = u }) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TonalIcon(
                            if (u.isBanned) Sym.Block else Sym.Person,
                            if (u.isBanned) cs.error else cs.primary,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(u.email.ifBlank { u.id.take(12) }, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (u.isBanned) {
                                    Surface(shape = CircleShape, color = cs.errorContainer) {
                                        Text("BANNED", style = MaterialTheme.typography.labelSmall, color = cs.onErrorContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            Text(
                                "${u.plan.uppercase()} · Pass ${formatTokens(u.passQuotaRemaining)} · Wallet ${formatTokens(u.quotaWallet)} · Used ${formatTokens(u.totalTokensUsed)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }

    selectedUser?.let { u ->
        AdminUserManageSheet(
            user = u,
            vm = vm,
            onDismiss = { selectedUser = null },
        )
    }
}

@Composable
private fun AdminUserManageSheet(
    user: AdminUserRow,
    vm: MainViewModel,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    val cs = MaterialTheme.colorScheme
    var customUnits by remember { mutableStateOf("5000000") }
    var customDays by remember { mutableStateOf("30") }
    var note by remember { mutableStateOf("Manual admin grant") }

    SheetTitle(user.email.ifBlank { user.id }, Sym.Person, "Plan: ${user.plan.uppercase()} · Used: ${formatTokens(user.totalTokensUsed)}")
    Spacer(Modifier.height(12.dp))

    // Quick Manual Token Wallet Adjustments
    Text("Grant / Remove Non-Expiring Tokens", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("+1M" to 1_000_000L, "+5M" to 5_000_000L, "+10M" to 10_000_000L, "-1M" to -1_000_000L).forEach { (label, delta) ->
            FilledTonalButton(
                onClick = {
                    vm.adminGrantTokens(user.id, delta, note)
                    close()
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f),
            ) { Text(label, maxLines = 1) }
        }
    }

    Spacer(Modifier.height(14.dp))
    Text("Grant / Revoke 30-Day Subscription Bundle", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = customUnits,
            onValueChange = { customUnits = it.filter { c -> c.isDigit() } },
            label = { Text("Bundle Tokens") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = customDays,
            onValueChange = { customDays = it.filter { c -> c.isDigit() } },
            label = { Text("Days") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.width(96.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = note,
        onValueChange = { note = it },
        label = { Text("Audit Note") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                vm.adminGrantSubscriptionPass(
                    user.id,
                    "paid",
                    customDays.toIntOrNull() ?: 30,
                    customUnits.toLongOrNull() ?: 5_000_000L,
                    note,
                )
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Grant Paid Bundle") }
        FilledTonalButton(
            onClick = {
                vm.adminGrantSubscriptionPass(
                    user.id,
                    "ultra",
                    customDays.toIntOrNull() ?: 30,
                    customUnits.toLongOrNull() ?: 10_000_000L,
                    note,
                )
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Grant Ultra") }
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                vm.adminGrantSubscriptionPass(user.id, "revoke", 0, 0, "Revoked by admin")
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Revoke Pass") }
        OutlinedButton(
            onClick = {
                vm.adminToggleBan(user)
                close()
            },
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (user.isBanned) Safe else cs.error),
            modifier = Modifier.weight(1f),
        ) { Text(if (user.isBanned) "Unban User" else "Ban User") }
    }
}

@Composable
private fun AdminPlansTab(vm: MainViewModel) {
    val base = vm.adminAppSettings ?: AdminAppSettings()
    var starterQuota by remember(base) { mutableStateOf(base.freeStarterQuota.toString()) }
    var pass15Quota by remember(base) { mutableStateOf(base.pass15Quota.toString()) }
    var pass30Quota by remember(base) { mutableStateOf(base.pass30Quota.toString()) }
    var ultra30Quota by remember(base) { mutableStateOf(base.ultra30Quota.toString()) }
    var pass15Cost by remember(base) { mutableStateOf(base.pass15CoinCost.toString()) }
    var pass30Cost by remember(base) { mutableStateOf(base.pass30CoinCost.toString()) }
    var ultra30Cost by remember(base) { mutableStateOf(base.ultra30CoinCost.toString()) }
    var paymentLink by remember(base) { mutableStateOf(base.paymentLink) }
    var topupPaused by remember(base) { mutableStateOf(base.topupPaused) }
    var freeSteps by remember(base) { mutableStateOf(base.freeMaxSteps.toString()) }
    var paidSteps by remember(base) { mutableStateOf(base.paidMaxSteps.toString()) }

    SectionTitle("Token Quotas & SociaBuzz Plans", subtitle = "Edit free starter amount (1M), 30-day bundle tokens (5M/10M/15M), prices & checkout link")

    OutlinedTextField(value = starterQuota, onValueChange = { starterQuota = it.filter(Char::isDigit) }, label = { Text("One-Time Free Starter Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = pass30Quota, onValueChange = { pass30Quota = it.filter(Char::isDigit) }, label = { Text("30d Pass Tokens (5M)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = pass30Cost, onValueChange = { pass30Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = ultra30Quota, onValueChange = { ultra30Quota = it.filter(Char::isDigit) }, label = { Text("Ultra 30d Tokens (10M/15M)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = ultra30Cost, onValueChange = { ultra30Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = pass15Quota, onValueChange = { pass15Quota = it.filter(Char::isDigit) }, label = { Text("15d Pass Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = pass15Cost, onValueChange = { pass15Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    OutlinedTextField(value = paymentLink, onValueChange = { paymentLink = it }, label = { Text("SociaBuzz Checkout URL") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = freeSteps, onValueChange = { freeSteps = it.filter(Char::isDigit) }, label = { Text("Free Max Tool Steps") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = paidSteps, onValueChange = { paidSteps = it.filter(Char::isDigit) }, label = { Text("Paid Max Tool Steps") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
    }
    SettingRow(
        i = 0, n = 1,
        icon = Sym.Warning, iconColor = Caution,
        title = "Pause Checkout / Top-Ups",
        subtitle = "Temporarily disable SociaBuzz checkout in the app",
        trailing = { Switch(checked = topupPaused, onCheckedChange = { topupPaused = it }) },
    )

    CtaButton(
        text = "Save Plans & Limits",
        icon = Sym.Save,
        loading = vm.adminBusy,
        onClick = {
            vm.adminSaveAppSettings(
                base.copy(
                    freeStarterQuota = starterQuota.toLongOrNull() ?: base.freeStarterQuota,
                    pass15Quota = pass15Quota.toLongOrNull() ?: base.pass15Quota,
                    pass30Quota = pass30Quota.toLongOrNull() ?: base.pass30Quota,
                    ultra30Quota = ultra30Quota.toLongOrNull() ?: base.ultra30Quota,
                    pass15CoinCost = pass15Cost.toIntOrNull() ?: base.pass15CoinCost,
                    pass30CoinCost = pass30Cost.toIntOrNull() ?: base.pass30CoinCost,
                    ultra30CoinCost = ultra30Cost.toIntOrNull() ?: base.ultra30CoinCost,
                    paymentLink = paymentLink.trim(),
                    topupPaused = topupPaused,
                    freeMaxSteps = freeSteps.toIntOrNull() ?: base.freeMaxSteps,
                    paidMaxSteps = paidSteps.toIntOrNull() ?: base.paidMaxSteps,
                ),
                newGlobalApiKey = null,
            )
        },
    )
}

@Composable
private fun AdminAiTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val base = vm.adminAppSettings ?: AdminAppSettings()
    var aiEnabled by remember(base) { mutableStateOf(base.aiEnabled) }
    var baseUrl by remember(base) { mutableStateOf(base.llmBaseUrl) }
    var newApiKey by remember(base) { mutableStateOf("") }
    var defaultModel by remember(base) { mutableStateOf(base.llmDefaultModel) }
    var systemPrompt by remember(base) { mutableStateOf(base.systemPrompt) }
    var modelsList by remember(base) { mutableStateOf(base.models) }
    var showAddModelSheet by remember { mutableStateOf(false) }

    SectionTitle("Global AI Provider & System Prompt", subtitle = "Supports OpenRouter, OpenAI, Gemini, Anthropic & Custom OpenAI-compatible endpoints")

    SettingRow(
        i = 0, n = 1,
        icon = Sym.AutoAwesome, iconColor = if (aiEnabled) Safe else cs.error,
        title = "AI Service Enabled",
        subtitle = if (aiEnabled) "Users can chat and run commands" else "AI paused globally (maintenance)",
        trailing = { Switch(checked = aiEnabled, onCheckedChange = { aiEnabled = it }) },
    )

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AI_PROVIDER_PRESETS.forEach { (label, url) ->
            FilterChip(
                selected = url.isNotBlank() && baseUrl == url,
                onClick = { if (url.isNotBlank()) baseUrl = url },
                label = { Text(label.substringBefore(" (")) },
            )
        }
    }

    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Global LLM Base URL") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = newApiKey,
        onValueChange = { newApiKey = it },
        label = { Text("Global API Key (current: ${base.llmApiKeyHint.ifBlank { "not set" }})") },
        placeholder = { Text("Leave blank to keep existing key") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(value = defaultModel, onValueChange = { defaultModel = it }, label = { Text("Default Model ID") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = systemPrompt,
        onValueChange = { systemPrompt = it },
        label = { Text("Custom System Prompt Override (optional)") },
        minLines = 3,
        maxLines = 6,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    SectionTitle(
        "Model Catalog (${modelsList.size})",
        subtitle = "Each model can optionally use its own custom provider base URL & API key",
        action = {
            FilledTonalButton(onClick = { showAddModelSheet = true }, shape = CircleShape) {
                Icon(Sym.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add Model")
            }
        },
    )

    Column {
        modelsList.forEachIndexed { idx, m ->
            GroupItem(idx, modelsList.size) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.label.ifBlank { m.id }, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text(
                            "${m.id} · ${m.tokenMultiplier}x · ${if (m.paidOnly) "Paid" else "Free+Paid"}${if (m.baseUrl.isNotBlank()) " · Custom URL" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { modelsList = modelsList.filterIndexed { i, _ -> i != idx } }) {
                        Icon(Sym.DeleteOutline, "Remove", tint = cs.error)
                    }
                }
            }
        }
    }

    CtaButton(
        text = "Save AI & Provider Config",
        icon = Sym.Save,
        loading = vm.adminBusy,
        onClick = {
            vm.adminSaveAppSettings(
                base.copy(
                    aiEnabled = aiEnabled,
                    llmBaseUrl = baseUrl.trim(),
                    llmDefaultModel = defaultModel.trim(),
                    systemPrompt = systemPrompt.trim(),
                    models = modelsList,
                ),
                newGlobalApiKey = newApiKey.trim().takeIf { it.isNotBlank() },
            )
            newApiKey = ""
        },
    )

    if (showAddModelSheet) {
        OpenmiSheet(onDismiss = { showAddModelSheet = false }) {
            val close = LocalSheetClose.current
            var id by remember { mutableStateOf("") }
            var label by remember { mutableStateOf("") }
            var modelBaseUrl by remember { mutableStateOf("") }
            var modelKey by remember { mutableStateOf("") }
            var multiplier by remember { mutableStateOf("1.0") }
            var ctxWin by remember { mutableStateOf("128000") }
            var paidOnly by remember { mutableStateOf(false) }

            SheetTitle("Add Model / Custom Provider", Sym.Psychology, "Route a model to OpenRouter, Gemini, OpenAI, Anthropic, or any custom endpoint")
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = id, onValueChange = { id = it }, label = { Text("Model ID (e.g. google/gemini-2.5-pro)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Display Label") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = modelBaseUrl, onValueChange = { modelBaseUrl = it }, label = { Text("Custom Base URL (blank = global)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = modelKey, onValueChange = { modelKey = it }, label = { Text("Custom API Key (blank = global)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = multiplier, onValueChange = { multiplier = it }, label = { Text("Token Multiplier") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
                OutlinedTextField(value = ctxWin, onValueChange = { ctxWin = it.filter(Char::isDigit) }, label = { Text("Context Window") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Paid Bundle Only", modifier = Modifier.weight(1f))
                Switch(checked = paidOnly, onCheckedChange = { paidOnly = it })
            }
            Spacer(Modifier.height(12.dp))
            CtaButton(
                text = "Add to Catalog",
                icon = Sym.Add,
                enabled = id.isNotBlank(),
                onClick = {
                    modelsList = modelsList + AdminModelEntry(
                        id = id.trim(),
                        label = label.trim().ifBlank { id.trim() },
                        baseUrl = modelBaseUrl.trim(),
                        apiKey = modelKey.trim(),
                        contextWindow = ctxWin.toIntOrNull() ?: 128_000,
                        tokenMultiplier = multiplier.toDoubleOrNull() ?: 1.0,
                        paidOnly = paidOnly,
                    )
                    close()
                },
            )
        }
    }
}

@Composable
private fun AdminNoticesTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var severity by remember { mutableStateOf("info") }

    SectionTitle("Push Announcement / Notice", subtitle = "Shown live as an expressive banner inside every user's Chat screen")

    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Headline") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Message body") }, minLines = 2, maxLines = 4, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("info" to "Info", "warning" to "Warning", "critical" to "Critical").forEach { (id, lbl) ->
            FilterChip(selected = severity == id, onClick = { severity = id }, label = { Text(lbl) })
        }
    }

    CtaButton(
        text = "Publish Announcement",
        icon = Sym.Campaign,
        enabled = title.isNotBlank(),
        onClick = {
            vm.adminPublishAnnouncement(null, title.trim(), body.trim(), severity, true)
            title = ""
            body = ""
        },
    )

    if (vm.adminAnnouncements.isNotEmpty()) {
        SectionTitle("Active & Saved Notices")
        Column {
            vm.adminAnnouncements.forEachIndexed { idx, a ->
                GroupItem(idx, vm.adminAnnouncements.size) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                            if (a.body.isNotBlank()) {
                                Text(a.body, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Switch(
                            checked = a.isActive,
                            onCheckedChange = { on -> vm.adminPublishAnnouncement(a.id, a.title, a.body, a.severity, on) },
                        )
                        IconButton(onClick = { vm.adminDeleteAnnouncement(a.id) }) {
                            Icon(Sym.DeleteOutline, "Delete", tint = cs.error)
                        }
                    }
                }
            }
        }
    }
}

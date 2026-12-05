package com.minetallest.openmi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.PaymentIntentInfo
import com.minetallest.openmi.data.PlanInfo
import com.minetallest.openmi.data.formatTokens

@Composable
fun PlansScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val c = vm.credits
    val ov = vm.paymentsOverview
    val clipboard = LocalClipboardManager.current

    var checkoutSheet by remember { mutableStateOf<Pair<PaymentIntentInfo, String>?>(null) }

    LaunchedEffect(Unit) { vm.refreshAccountData() }

    val plans = ov.plans.ifEmpty {
        listOf(
            PlanInfo("pass-30", "30-day Bundle", 29.0, 30, c.pass30Quota, c.pass30CoinCost),
            PlanInfo("ultra-30", "Ultra 30-day Bundle", 89.0, 30, c.ultra30Quota, c.ultra30CoinCost),
            PlanInfo("pass-15", "15-day Bundle", 14.99, 15, c.pass15Quota, c.pass15CoinCost),
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Sym.ArrowBack, "Back") }
            Text("Tokens & Bundles", style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.weight(1f))
            IconButton(onClick = { vm.refreshAccountData() }) {
                if (vm.isRefreshingAccount) LoadingIndicator(Modifier.size(22.dp))
                else Icon(Sym.Refresh, "Refresh")
            }
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Expressive Wallet Balance Hero Card
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = cs.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.AccountBalanceWallet, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Available Tokens", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer, modifier = Modifier.weight(1f))
                        Surface(shape = CircleShape, color = cs.surface.copy(alpha = 0.25f)) {
                            Text(
                                c.plan.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Text(
                        formatTokens(c.totalAvailableUnits),
                        style = MaterialTheme.typography.displayMediumEmphasized,
                        color = cs.onPrimaryContainer,
                    )

                    if (c.passQuotaTotal > 0) {
                        val frac = (c.passQuotaRemaining.toFloat() / c.passQuotaTotal.toFloat()).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    "Active 30-day Bundle: ${formatTokens(c.passQuotaRemaining)} / ${formatTokens(c.passQuotaTotal)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onPrimaryContainer.copy(alpha = 0.9f),
                                )
                                (c.ultraUntil ?: c.paidUntil)?.take(10)?.let { exp ->
                                    Text("Exp $exp", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.8f))
                                }
                            }
                            LinearWavyProgressIndicator(
                                progress = { frac },
                                color = cs.onPrimaryContainer,
                                trackColor = cs.onPrimaryContainer.copy(alpha = 0.25f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    HorizontalDivider(color = cs.onPrimaryContainer.copy(alpha = 0.2f))

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("Free / Non-Expiring Wallet", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.78f))
                            Text(formatTokens(c.quotaWallet), style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Reward Coins", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.78f))
                            Text("${c.walletCredit} Coins", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer)
                        }
                    }

                    Text(
                        "FIFO Order: Expiring 30-day bundle tokens are always spent first; your 1M starter & non-expiring wallet tokens are saved for last.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }

            // SociaBuzz Token Bundles
            SectionTitle(
                "30-Day Token Bundles",
                subtitle = "Pay via SociaBuzz (auto-credited via webhook) or request manual top-up",
            )

            plans.forEachIndexed { idx, plan ->
                GroupItem(idx, plans.size) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TonalIcon(
                                if (plan.id == "ultra-30") Sym.Diamond else Sym.Bolt,
                                if (plan.id == "ultra-30") cs.tertiary else cs.primary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(plan.name, style = MaterialTheme.typography.titleMediumEmphasized)
                                Text(
                                    "${formatTokens(plan.bundleUnits)} tokens · Expires in ${plan.days} days",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Text(
                                "RM ${"%.2f".format(plan.priceMyr)}",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = cs.primary,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    vm.createSociaBuzzIntent(plan.id) { intent, payLink ->
                                        checkoutSheet = intent to payLink
                                    }
                                },
                                enabled = !ov.topupPaused,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Sym.Payments, null, Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pay via SociaBuzz")
                            }

                            if (c.walletCredit >= plan.coinCost) {
                                FilledTonalButton(
                                    onClick = { vm.convertCoinsToPass(plan.id) },
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("${plan.coinCost} Coins")
                                }
                            }
                        }
                    }
                }
            }

            // Recent Payment Requests
            if (ov.requests.isNotEmpty()) {
                SectionTitle("Recent Payments")
                ov.requests.forEachIndexed { idx, req ->
                    GroupItem(idx, ov.requests.size) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${req.planId} · RM ${"%.2f".format(req.amountMyr)}", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                                Text(
                                    "${req.intentCode ?: req.reference} · ${req.createdAt.take(10)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            val badgeColor = when (req.status) {
                                "approved" -> Safe
                                "rejected" -> cs.error
                                else -> Caution
                            }
                            Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.16f)) {
                                Text(
                                    req.status.uppercase(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = badgeColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    checkoutSheet?.let { (intent, payLink) ->
        OpenmiSheet(onDismiss = { checkoutSheet = null }) {
            val close = LocalSheetClose.current
            SheetTitle("SociaBuzz Checkout", Sym.Payments, "Auto-credited instantly when payment completes")
            Spacer(Modifier.height(14.dp))
            Text(
                "1. Copy your unique payment code below.\n2. Open SociaBuzz and paste the code into the message/note box.\n3. Complete payment — your tokens stack automatically via webhook!",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.secondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        intent.code.ifBlank { "OM-CODE" },
                        style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                        color = cs.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = {
                        clipboard.setText(AnnotatedString(intent.code))
                        vm.showToast("Copied ${intent.code}")
                    }) {
                        Icon(Sym.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy")
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            CtaButton(
                text = "Open SociaBuzz Checkout",
                icon = Sym.OpenInNew,
                onClick = {
                    clipboard.setText(AnnotatedString(intent.code))
                    onLaunchCustomTab(payLink)
                },
            )
            Spacer(Modifier.height(8.dp))
            CtaButton(
                text = "I've Paid — Refresh Balance",
                icon = Sym.Refresh,
                tonal = true,
                onClick = {
                    vm.refreshAccountData()
                    close()
                },
            )
        }
    }
}

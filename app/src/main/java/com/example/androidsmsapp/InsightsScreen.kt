package com.example.androidsmsapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun InsightsScreen(
    syncState: SyncUiState,
    timeframe: InsightsTimeframe,
    insightsState: InsightsUiState,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    bottomBar: @Composable () -> Unit = {},
    onTimeframeSelected: (InsightsTimeframe) -> Unit,
    onRescan: () -> Unit,
    onTxnTypeClick: (String) -> Unit,
    onRailClick: (String) -> Unit,
    onMerchantClick: (String) -> Unit,
    onTraiCategoryClick: (String) -> Unit,
    onSenderClick: (String) -> Unit,
    onToggleMuteSender: (String, Boolean) -> Unit,
    onRecurringClick: (String) -> Unit,
    onExportCsv: () -> Unit = {},
    onCleanExpiredOtps: () -> Unit = {},
    onCleanMutedPromos: () -> Unit = {}
) {
    var pendingCleanupAction by remember { mutableStateOf<CleanupConfirmationType?>(null) }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Insights") },
                actions = {
                    if (syncState.isInitialSyncDone && !syncState.isSyncing) {
                        IconButton(onClick = onExportCsv) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = "Export CSV"
                            )
                        }
                        IconButton(onClick = onRescan) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Rescan messages"
                            )
                        }
                    }
                }
            )
        },
        bottomBar = bottomBar
    ) { padding ->
        if (!syncState.isInitialSyncDone) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                FirstTimeSyncSetupCard(
                    syncState = syncState,
                    onStartScan = onRescan
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (syncState.isSyncing) {
                    item(key = "rescan_progress") {
                        SyncProgressBanner(syncState)
                    }
                }

                item(key = "timeframe_chips") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        InsightsTimeframe.entries.forEach { option ->
                            FilterChip(
                                selected = timeframe == option,
                                onClick = { onTimeframeSelected(option) },
                                label = { Text(option.label) }
                            )
                        }
                    }
                }

                if (insightsState.isLoading) {
                    item(key = "loading_indicator") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                item(key = "spend_overview") {
                    SpendOverviewCard(
                        spend = insightsState.spendOverview,
                        onDebitClick = { onTxnTypeClick("DEBIT") },
                        onCreditClick = { onTxnTypeClick("CREDIT") },
                        onRailClick = onRailClick,
                        onMerchantClick = onMerchantClick
                    )
                }

                item(key = "inbox_hygiene") {
                    InboxHygieneCard(
                        hygiene = insightsState.inboxHygiene,
                        cleanupSummary = insightsState.cleanupSummary,
                        onTraiCategoryClick = onTraiCategoryClick,
                        onSenderClick = onSenderClick,
                        onToggleMuteSender = onToggleMuteSender,
                        onRequestCleanExpiredOtps = {
                            pendingCleanupAction = CleanupConfirmationType.EXPIRED_OTPS
                        },
                        onRequestCleanMutedPromos = {
                            pendingCleanupAction = CleanupConfirmationType.MUTED_PROMOS
                        }
                    )
                }

                item(key = "recurring_bills") {
                    RecurringBillsCard(
                        items = insightsState.recurringAndBills,
                        onItemClick = onRecurringClick
                    )
                }
            }
        }

        if (pendingCleanupAction != null) {
            val action = pendingCleanupAction!!
            val count = if (action == CleanupConfirmationType.EXPIRED_OTPS) {
                insightsState.cleanupSummary.expiredOtpCount
            } else {
                insightsState.cleanupSummary.mutedPromoCount
            }
            val title = if (action == CleanupConfirmationType.EXPIRED_OTPS) {
                "Delete Expired OTPs"
            } else {
                "Delete Muted Promos"
            }
            val message = if (action == CleanupConfirmationType.EXPIRED_OTPS) {
                "Delete $count OTP ${if (count == 1) "message" else "messages"} older than 24 hours? This removes them from your SMS inbox."
            } else {
                "Delete $count promotional ${if (count == 1) "message" else "messages"} from muted senders?"
            }
            val previews = if (action == CleanupConfirmationType.EXPIRED_OTPS) {
                insightsState.cleanupSummary.expiredOtpPreviews
            } else {
                emptyList()
            }
            AlertDialog(
                onDismissRequest = { pendingCleanupAction = null },
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(message)
                        if (previews.isNotEmpty()) {
                            Divider()
                            previews.take(3).forEach { preview ->
                                Text(
                                    text = "• $preview",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        pendingCleanupAction = null
                        if (action == CleanupConfirmationType.EXPIRED_OTPS) {
                            onCleanExpiredOtps()
                        } else {
                            onCleanMutedPromos()
                        }
                    }) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingCleanupAction = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

private enum class CleanupConfirmationType {
    EXPIRED_OTPS,
    MUTED_PROMOS
}

@Composable
private fun FirstTimeSyncSetupCard(
    syncState: SyncUiState,
    onStartScan: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "On-Device SMS Insights",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Private & offline local analysis",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "All analysis runs 100% locally on your device. No SMS data is ever uploaded or shared.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))

            if (syncState.isSyncing) {
                SyncProgressBanner(syncState)
            } else {
                Button(
                    onClick = onStartScan,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Scan Messages Locally")
                }
            }
        }
    }
}

@Composable
private fun SyncProgressBanner(syncState: SyncUiState) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (syncState.total > 0) {
            LinearProgressIndicator(
                progress = (syncState.scanned.toFloat() / syncState.total.toFloat()).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(modifier = Modifier.height(8.dp))
        val progressLabel = when {
            syncState.total > 0 -> "Scanning ${syncState.scanned} / ${syncState.total} messages..."
            syncState.scanned > 0 -> "Scanning ${syncState.scanned} messages..."
            else -> "Preparing local index..."
        }
        Text(
            text = progressLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SpendOverviewCard(
    spend: SpendOverview,
    onDebitClick: () -> Unit,
    onCreditClick: () -> Unit,
    onRailClick: (String) -> Unit,
    onMerchantClick: (String) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Spend Overview",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = spend.totalDebitPaise > 0, onClick = onDebitClick)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Total Spent",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SmsIndexRepository.formatPaiseToInr(spend.totalDebitPaise),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        val prevDebit = spend.previousPeriodDebitPaise
                        if (prevDebit != null) {
                            val trendText = formatTrendLabel(spend.totalDebitPaise, prevDebit)
                            if (trendText != null) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = trendText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (spend.totalDebitPaise > prevDebit) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                )
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = spend.totalCreditPaise > 0, onClick = onCreditClick)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Credits & Refunds",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SmsIndexRepository.formatPaiseToInr(spend.totalCreditPaise),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (spend.byRail.isEmpty() && spend.topMerchants.isEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "No transactions detected in this period.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                if (spend.byRail.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "By Payment Rail",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val maxRailPaise = spend.totalDebitPaise.coerceAtLeast(1L)
                    spend.byRail.forEach { rail ->
                        val ratio = (rail.totalPaise.toFloat() / maxRailPaise.toFloat()).coerceIn(0.05f, 1f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onRailClick(rail.paymentRail) }
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatRailLabel(rail.paymentRail),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${rail.count} txns · ${SmsIndexRepository.formatPaiseToInr(rail.totalPaise)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = ratio,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }

                if (spend.topMerchants.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Top Merchants",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    spend.topMerchants.forEachIndexed { idx, merchant ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onMerchantClick(merchant.merchant) }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${idx + 1}.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = merchant.merchant,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${merchant.count} ${if (merchant.count == 1) "transaction" else "transactions"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = SmsIndexRepository.formatPaiseToInr(merchant.totalPaise),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InboxHygieneCard(
    hygiene: InboxHygiene,
    cleanupSummary: HygieneCleanupSummary,
    onTraiCategoryClick: (String) -> Unit,
    onSenderClick: (String) -> Unit,
    onToggleMuteSender: (String, Boolean) -> Unit,
    onRequestCleanExpiredOtps: () -> Unit,
    onRequestCleanMutedPromos: () -> Unit
) {
    val totalCategorized = hygiene.promoCount + hygiene.transactionalCount + hygiene.serviceCount + hygiene.govtCount
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Inbox Hygiene",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(10.dp))

            if (totalCategorized == 0 &&
                hygiene.topSpammers.isEmpty() &&
                cleanupSummary.expiredOtpCount == 0 &&
                cleanupSummary.mutedPromoCount == 0
            ) {
                Text(
                    text = "No TRAI-categorized promotional or service messages in this period.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                if (totalCategorized > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                    ) {
                        if (hygiene.promoCount > 0) {
                            Box(
                                modifier = Modifier
                                    .weight(hygiene.promoCount.toFloat())
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                        if (hygiene.serviceCount > 0) {
                            Box(
                                modifier = Modifier
                                    .weight(hygiene.serviceCount.toFloat())
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                        if (hygiene.transactionalCount > 0) {
                            Box(
                                modifier = Modifier
                                    .weight(hygiene.transactionalCount.toFloat())
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.tertiary)
                            )
                        }
                        if (hygiene.govtCount > 0) {
                            Box(
                                modifier = Modifier
                                    .weight(hygiene.govtCount.toFloat())
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.secondary)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HygienePill(
                        label = "Promos (-P)",
                        count = hygiene.promoCount,
                        dotColor = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                        onClick = { onTraiCategoryClick("P") }
                    )
                    HygienePill(
                        label = "Txn (-T)",
                        count = hygiene.transactionalCount,
                        dotColor = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                        onClick = { onTraiCategoryClick("T") }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HygienePill(
                        label = "Service (-S)",
                        count = hygiene.serviceCount,
                        dotColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                        onClick = { onTraiCategoryClick("S") }
                    )
                    HygienePill(
                        label = "Govt (-G)",
                        count = hygiene.govtCount,
                        dotColor = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                        onClick = { onTraiCategoryClick("G") }
                    )
                }

                if (hygiene.topSpammers.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Top Spammers",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    hygiene.topSpammers.forEach { spammer ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSenderClick(spammer.sender) }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = spammer.sender,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${spammer.messageCount} promo ${if (spammer.messageCount == 1) "message" else "messages"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (spammer.isMuted) {
                                FilledTonalButton(
                                    onClick = { onToggleMuteSender(spammer.sender, true) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Muted")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onToggleMuteSender(spammer.sender, false) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("Mute")
                                }
                            }
                        }
                    }
                }

                if (cleanupSummary.expiredOtpCount > 0 || cleanupSummary.mutedPromoCount > 0) {
                    Spacer(modifier = Modifier.height(12.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (cleanupSummary.expiredOtpCount > 0) {
                            OutlinedButton(onClick = onRequestCleanExpiredOtps) {
                                Text("Clean ${cleanupSummary.expiredOtpCount} expired OTPs")
                            }
                        }
                        if (cleanupSummary.mutedPromoCount > 0) {
                            OutlinedButton(onClick = onRequestCleanMutedPromos) {
                                Text("Delete ${cleanupSummary.mutedPromoCount} muted promos")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HygienePill(
    label: String,
    count: Int,
    dotColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = count > 0, onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun RecurringBillsCard(
    items: List<RecurringBillItem>,
    onItemClick: (String) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Recurring & Bills",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(10.dp))

            if (items.isEmpty()) {
                Text(
                    text = "No recurring mandates, EMIs, or card bills detected yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                items.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onItemClick(item.title) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val detail = buildString {
                                append(if (item.isBillReminder) "Bill due" else "Recurring")
                                if (!item.dueDate.isNullOrBlank()) {
                                    append(" · Due ${item.dueDate}")
                                }
                                if (item.count > 1) {
                                    append(" · ${item.count}x")
                                }
                            }
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.isBillReminder) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (item.amountPaise != null) {
                            Text(
                                text = SmsIndexRepository.formatPaiseToInr(item.amountPaise),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsDrillDownScreen(
    drillDown: InsightsDrillDown,
    onBack: () -> Unit,
    onOpenMessageThread: (Long, String) -> Unit
) {
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = drillDown.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!drillDown.subtitle.isNullOrBlank()) {
                            Text(
                                text = drillDown.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        when {
            drillDown.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            drillDown.hits.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.Email,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "No matching messages",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(drillDown.hits, key = { it.id }) { hit ->
                        IndexedMessageHitCard(
                            hit = hit,
                            displaySender = getCachedContactName(hit.sender) ?: hit.sender,
                            useHighlightSnippet = false,
                            onClick = { onOpenMessageThread(hit.threadId, hit.sender) }
                        )
                    }
                }
            }
        }
    }
}

private fun formatTrendLabel(currentDebitPaise: Long, previousDebitPaise: Long): String? {
    if (previousDebitPaise <= 0L) {
        return if (currentDebitPaise > 0L) "No spend in prev period" else null
    }
    val pct = (((currentDebitPaise - previousDebitPaise).toDouble() / previousDebitPaise.toDouble()) * 100.0)
        .let { kotlin.math.round(it).toInt() }
    return when {
        pct > 0 -> "+$pct% vs prev"
        pct < 0 -> "$pct% vs prev"
        else -> "0% vs prev"
    }
}

private fun formatRailLabel(rail: String): String = when (rail) {
    "UPI" -> "UPI"
    "CC" -> "Credit Card"
    "DC" -> "Debit Card"
    "NETBANKING" -> "Bank Transfer"
    else -> "Other"
}

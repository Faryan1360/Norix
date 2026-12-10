package com.example.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.SubscriptionSourceEntity
import com.example.data.local.VpnConfigEntity
import com.example.domain.SubscriptionFetcher
import com.example.domain.ValidationResult
import com.example.ui.components.QrScannerDialog
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SkySecondary
import com.example.ui.util.QrCodeUtils
import com.example.ui.viewmodel.ConfigsUiState

@Composable
fun ConfigsScreen(
    uiState: ConfigsUiState,
    selectedConfigId: Long?,
    updatingSourceIds: Set<Long> = emptySet(),
    onFetchAllSources: () -> Unit,
    onRefreshSource: (SubscriptionSourceEntity) -> Unit,
    onToggleSource: (SubscriptionSourceEntity) -> Unit,
    onDeleteSource: (SubscriptionSourceEntity) -> Unit,
    onTestAllLatency: () -> Unit,
    onTestAllRealUrlTests: () -> Unit = {},
    onTestSingleLatency: (VpnConfigEntity) -> Unit,
    onSelectConfig: (VpnConfigEntity) -> Unit,
    onToggleFavorite: (VpnConfigEntity) -> Unit,
    onDeleteConfig: (VpnConfigEntity) -> Unit,
    onSetProtocolFilter: (String) -> Unit,
    onToggleFavoritesOnly: () -> Unit,
    onValidatePreview: (String) -> ValidationResult,
    onImportManual: (String, String) -> Unit,
    onDismissBanner: () -> Unit,
    onOpenSubscriptions: () -> Unit,
    isGeneratingWarp: Boolean = false,
    onGenerateFreeWarp: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var pendingQrInput by remember { mutableStateOf("") }
    var inspectedConfig by remember { mutableStateOf<VpnConfigEntity?>(null) }
    var sourcesExpanded by remember { mutableStateOf(false) }
    var userToggledSources by remember { mutableStateOf(false) }
    val effectiveSourcesExpanded = if (userToggledSources) {
        sourcesExpanded
    } else {
        uiState.totalConfigsCount == 0
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(12.dp))

            // Clean, balanced Header (Add Config uses standard M3 FAB below)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.title_configs),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onOpenSubscriptions,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("open_subscriptions_button")
                ) {
                    Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.home_subscriptions),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Single unified scrollable list for Actions, Sources, Filters, and Server Cards
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("configs_lazy_column"),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Action Bar: Fetch, Ping All, Real URL-Test & Scan QR
                item(key = "actions_bar") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = onFetchAllSources,
                                enabled = !uiState.isFetching,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("fetch_all_sources_button")
                            ) {
                                if (uiState.isFetching) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_fetch_sources),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            OutlinedButton(
                                onClick = onTestAllLatency,
                                enabled = !uiState.isTestingLatency && !uiState.isRealUrlTesting && uiState.configs.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("test_all_latency_button")
                            ) {
                                if (uiState.isTestingLatency) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.NetworkPing, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_test_all),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onTestAllRealUrlTests,
                                enabled = !uiState.isRealUrlTesting && !uiState.isTestingLatency && uiState.configs.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("real_url_test_button")
                            ) {
                                if (uiState.isRealUrlTesting) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_real_url_test),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            OutlinedButton(
                                onClick = { showQrScanner = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("configs_qr_scan_button")
                            ) {
                                Icon(Icons.Filled.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.action_scan_qr),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Status Banner
                if (uiState.statusBanner != null) {
                    item(key = "status_banner") {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uiState.statusBanner,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onDismissBanner) {
                                    Text(stringResource(R.string.action_close))
                                }
                            }
                        }
                    }
                }

                // Collapsible Subscription Sources Card
                item(key = "sources_card") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable {
                                        sourcesExpanded = !effectiveSourcesExpanded
                                        userToggledSources = true
                                    }
                                    .padding(vertical = 4.dp)
                                    .testTag("toggle_sources_panel"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.RssFeed,
                                        contentDescription = null,
                                        tint = SkySecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "${stringResource(R.string.label_subscription_sources)} (${uiState.sources.count { it.isEnabled }})",
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = if (effectiveSourcesExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = null
                                )
                            }

                            AnimatedVisibility(visible = effectiveSourcesExpanded) {
                                Column(
                                    modifier = Modifier.padding(top = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    uiState.sources.forEach { source ->
                                        SubscriptionSourceRow(
                                            source = source,
                                            isUpdating = updatingSourceIds.contains(source.id),
                                            onToggle = { onToggleSource(source) },
                                            onRefresh = { onRefreshSource(source) },
                                            onDelete = { onDeleteSource(source) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Protocol Filters
                item(key = "protocol_filters") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val protocols = listOf(
                            "ALL" to stringResource(R.string.filter_all),
                            "VLESS" to "VLESS",
                            "HYSTERIA2" to "Hysteria2",
                            "TUIC" to "TUIC",
                            "TROJAN" to "Trojan",
                            "VMESS" to "VMess",
                            "WIREGUARD" to "WARP / WG",
                            "SHADOWSOCKS" to "SS",
                            "SINGBOX_JSON" to "sing-box"
                        )
                        FilterChip(
                            selected = uiState.favoritesOnly,
                            onClick = onToggleFavoritesOnly,
                            label = { Text(stringResource(R.string.filter_starred)) },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Star,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.testTag("filter_favorites_chip")
                        )
                        protocols.forEach { (key, label) ->
                            FilterChip(
                                selected = uiState.selectedProtocolFilter == key,
                                onClick = { onSetProtocolFilter(key) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("filter_proto_${key.lowercase()}")
                            )
                        }
                    }
                }

                // Server List or Empty State
                if (uiState.configs.isEmpty()) {
                    item(key = "empty_state") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp, horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (uiState.isFetching) {
                                    CircularProgressIndicator(modifier = Modifier.size(44.dp))
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        text = stringResource(R.string.configs_fetching_title),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.configs_fetching_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else if (uiState.totalConfigsCount > 0) {
                                    Icon(
                                        imageVector = Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = AmberTertiary,
                                        modifier = Modifier.size(48.dp)
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = stringResource(R.string.configs_filter_empty_title),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.configs_filter_empty_total, uiState.totalConfigsCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (uiState.selectedProtocolFilter == "WIREGUARD") {
                                            Button(
                                                onClick = onGenerateFreeWarp,
                                                enabled = !isGeneratingWarp,
                                                modifier = Modifier.testTag("empty_generate_warp_button")
                                            ) {
                                                if (isGeneratingWarp) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp
                                                    )
                                                } else {
                                                    Text(stringResource(R.string.action_generate_warp))
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    onSetProtocolFilter("ALL")
                                                    if (uiState.favoritesOnly) onToggleFavoritesOnly()
                                                },
                                                modifier = Modifier.testTag("clear_filters_button")
                                            ) {
                                                Text(stringResource(R.string.action_clear_filters))
                                            }
                                        } else {
                                            Button(
                                                onClick = {
                                                    onSetProtocolFilter("ALL")
                                                    if (uiState.favoritesOnly) onToggleFavoritesOnly()
                                                },
                                                modifier = Modifier.testTag("clear_filters_button")
                                            ) {
                                                Text(stringResource(R.string.action_clear_filters))
                                            }
                                        }
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.CloudDownload,
                                        contentDescription = null,
                                        tint = SkySecondary.copy(alpha = 0.7f),
                                        modifier = Modifier.size(56.dp)
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = stringResource(R.string.empty_configs_title),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.empty_configs_body),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = onFetchAllSources,
                                            modifier = Modifier.testTag("empty_fetch_button")
                                        ) {
                                            Text(stringResource(R.string.action_fetch_sources))
                                        }
                                        OutlinedButton(
                                            onClick = { showAddDialog = true },
                                            modifier = Modifier.testTag("empty_add_manual_button")
                                        ) {
                                            Text(stringResource(R.string.action_add_manual))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(
                        items = uiState.configs,
                        key = { it.id },
                        contentType = { "vpn_config_card" }
                    ) { config ->
                        ConfigItemCard(
                            config = config,
                            isSelected = config.id == selectedConfigId,
                            onSelect = { onSelectConfig(config) },
                            onPing = { onTestSingleLatency(config) },
                            onToggleFavorite = { onToggleFavorite(config) },
                            onInspect = { inspectedConfig = config },
                            onDelete = { onDeleteConfig(config) }
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showAddDialog = true },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("add_config_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.action_add_config)
            )
        }
    }

    if (showAddDialog) {
        AddConfigDialog(
            initialRawText = pendingQrInput,
            onDismiss = {
                showAddDialog = false
                pendingQrInput = ""
            },
            onOpenQrScanner = {
                showAddDialog = false
                showQrScanner = true
            },
            onValidatePreview = onValidatePreview,
            onConfirm = { input, name ->
                onImportManual(input, name)
                showAddDialog = false
                pendingQrInput = ""
            }
        )
    }

    if (showQrScanner) {
        QrScannerDialog(
            onDismiss = { showQrScanner = false },
            onResult = { scanned ->
                showQrScanner = false
                pendingQrInput = scanned
                showAddDialog = true
            }
        )
    }

    inspectedConfig?.let { cfg ->
        InspectConfigDialog(
            config = cfg,
            onDismiss = { inspectedConfig = null }
        )
    }
}

@Composable
private fun SubscriptionSourceRow(
    source: SubscriptionSourceEntity,
    isUpdating: Boolean,
    onToggle: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (source.lastError != null) {
                        stringResource(R.string.label_error_prefix, source.lastError)
                    } else {
                        stringResource(R.string.source_config_count, source.configCount, source.description)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (source.lastError != null) CoralError else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isUpdating) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.source_refresh_desc), tint = SkySecondary)
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.source_delete_desc), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(
                checked = source.isEnabled,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

@Composable
private fun ConfigItemCard(
    config: VpnConfigEntity,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onPing: () -> Unit,
    onToggleFavorite: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.toast_config_copied)
    val borderColor = if (isSelected) EmeraldPrimary else MaterialTheme.colorScheme.outlineVariant

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                EmeraldPrimary.copy(alpha = 0.08f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onSelect)
            .testTag("config_card_${config.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = stringResource(R.string.label_selected),
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = config.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    config.latencyMs?.let { ping ->
                        Surface(
                            color = when {
                                ping < 180 -> EmeraldPrimary.copy(alpha = 0.16f)
                                ping < 400 -> AmberTertiary.copy(alpha = 0.16f)
                                else -> CoralError.copy(alpha = 0.16f)
                            },
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "${ping}ms",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = when {
                                    ping < 180 -> EmeraldPrimary
                                    ping < 400 -> AmberTertiary
                                    else -> CoralError
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = SkySecondary.copy(alpha = 0.12f),
                        border = BorderStroke(0.75.dp, SkySecondary.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                clipboard.setText(AnnotatedString(config.rawUri))
                                Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                            }
                            .testTag("copy_config_button_${config.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy),
                            tint = SkySecondary,
                            modifier = Modifier
                                .padding(6.dp)
                                .size(14.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = config.protocol,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "${config.security} / ${config.transport}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = stringResource(R.string.label_verified),
                    tint = EmeraldPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${config.serverHost}:${config.serverPort}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPing) {
                        Icon(
                            Icons.Filled.NetworkPing,
                            contentDescription = stringResource(R.string.action_ping),
                            tint = SkySecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onToggleFavorite) {
                        Icon(
                            imageVector = if (config.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription = stringResource(R.string.config_favorite_desc),
                            tint = if (config.isFavorite) AmberTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onInspect) {
                        Icon(
                            Icons.Filled.Code,
                            contentDescription = stringResource(R.string.config_inspect_desc),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.config_delete_desc),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddConfigDialog(
    initialRawText: String = "",
    onDismiss: () -> Unit,
    onOpenQrScanner: () -> Unit,
    onValidatePreview: (String) -> ValidationResult,
    onConfirm: (String, String) -> Unit
) {
    var rawText by remember(initialRawText) { mutableStateOf(initialRawText) }
    var sourceName by remember { mutableStateOf("") }
    val preview = remember(rawText) {
        if (rawText.isBlank()) null else onValidatePreview(rawText)
    }
    val isSubscriptionUrl = SubscriptionFetcher.isSubscriptionSourceInput(rawText)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_add_config_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = { Text(stringResource(R.string.label_config_or_sub)) },
                    placeholder = { Text(stringResource(R.string.hint_paste_config)) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_config_input")
                )

                OutlinedButton(
                    onClick = onOpenQrScanner,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_dialog_scan_qr_button")
                ) {
                    Icon(Icons.Filled.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_scan_qr))
                }

                if (isSubscriptionUrl) {
                    OutlinedTextField(
                        value = sourceName,
                        onValueChange = { sourceName = it },
                        label = { Text(stringResource(R.string.label_sub_name_optional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                preview?.let { res ->
                    Surface(
                        color = if (res.isValid) {
                            EmeraldPrimary.copy(alpha = 0.14f)
                        } else {
                            CoralError.copy(alpha = 0.14f)
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (res.isValid) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = if (res.isValid) EmeraldPrimary else CoralError,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = res.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (res.isValid) EmeraldPrimary else CoralError
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(rawText, sourceName) },
                enabled = rawText.isNotBlank() && (preview?.isValid == true),
                modifier = Modifier.testTag("confirm_add_config_button")
            ) {
                Text(stringResource(R.string.action_validate_and_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun InspectConfigDialog(
    config: VpnConfigEntity,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val qrBitmap = remember(config.rawUri) {
        QrCodeUtils.generateQrBitmap(config.rawUri, sizePx = 512)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(config.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(stringResource(R.string.inspect_protocol, config.protocol, config.security, config.transport))
                    Text(stringResource(R.string.inspect_server, config.serverHost, config.serverPort))
                    Text(stringResource(R.string.inspect_source, config.sourceName))
                    Text(stringResource(R.string.inspect_status, config.validationNote), color = EmeraldPrimary)
                }

                if (qrBitmap != null) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = config.name,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(180.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.inspect_qr_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = config.rawUri,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(config.rawUri))
                        Toast.makeText(
                            context,
                            context.getString(R.string.toast_config_copied),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.testTag("inspect_copy_config_button")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_copy))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        }
    )
}

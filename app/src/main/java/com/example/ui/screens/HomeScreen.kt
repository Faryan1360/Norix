package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.FragmentProfile
import com.example.data.local.RoutingMode
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.domain.ManagedFeedSync
import com.example.ui.components.NorixLogo
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NorixColors
import com.example.ui.theme.SkySecondary
import com.example.ui.util.FormattingUtils
import com.example.vpn.TunnelStatus
import com.example.vpn.VpnConnectionState
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    connectionState: VpnConnectionState,
    activeConfig: VpnConfigEntity?,
    availableConfigs: List<VpnConfigEntity>,
    isFetching: Boolean,
    statusBanner: String?,
    isTestingLatency: Boolean,
    http204LatencyMs: Int?,
    settings: UserSettings,
    onToggleConnection: () -> Unit,
    onSelectConfig: (VpnConfigEntity) -> Unit,
    onFetchServers: () -> Unit,
    onTestAllLatency: () -> Unit,
    onTestSingleLatency: (VpnConfigEntity) -> Unit,
    onTestHttp204: () -> Unit,
    onNavigateToConfigs: () -> Unit,
    onNavigateToSubscriptions: () -> Unit,
    onNavigateToLogs: () -> Unit,
    onToggleKillSwitch: (Boolean) -> Unit,
    onOpenKillSwitchSettings: () -> Unit,
    onCycleRoutingMode: () -> Unit,
    onToggleLanguage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.toast_config_copied)
    var showConfigPicker by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connectionState.status) {
        while (connectionState.status == TunnelStatus.CONNECTED) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
    }

    val statusColor by animateColorAsState(
        targetValue = when (connectionState.status) {
            TunnelStatus.CONNECTED -> EmeraldPrimary
            TunnelStatus.CONNECTING -> AmberTertiary
            TunnelStatus.ERROR -> CoralError
            TunnelStatus.DISCONNECTED -> NorixColors.primaryLight
        },
        animationSpec = spring(),
        label = "statusColor"
    )

    val statusLabel = when (connectionState.status) {
        TunnelStatus.CONNECTED -> stringResource(R.string.status_connected)
        TunnelStatus.CONNECTING -> stringResource(R.string.status_connecting)
        TunnelStatus.DISCONNECTED -> stringResource(R.string.status_disconnected)
        TunnelStatus.ERROR -> stringResource(R.string.status_error)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        statusColor.copy(alpha = 0.08f),
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background
                    )
                )
            ),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header Row (NorixLogo gets full width without truncation; compact controls on right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                NorixLogo(
                    size = 36.dp,
                    showText = true,
                    showTagline = true,
                    modifier = Modifier.weight(1f)
                )

                Spacer(Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TextButton(
                        onClick = onToggleLanguage,
                        modifier = Modifier.testTag("home_language_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Language,
                            contentDescription = stringResource(R.string.lang_switch_desc),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.lang_switch_short),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    IconButton(
                        onClick = onNavigateToLogs,
                        modifier = Modifier.testTag("home_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = stringResource(R.string.home_logs_desc),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Centered Status Pill above Hero Orb
            Surface(
                shape = RoundedCornerShape(50),
                color = statusColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Hero Power Orb
            PowerOrb(
                status = connectionState.status,
                accentColor = statusColor,
                onClick = onToggleConnection
            )

            Spacer(Modifier.height(12.dp))

            Text(
                text = when (connectionState.status) {
                    TunnelStatus.CONNECTED -> stringResource(R.string.action_disconnect)
                    TunnelStatus.CONNECTING -> stringResource(R.string.status_connecting)
                    else -> stringResource(R.string.action_connect)
                },
                style = MaterialTheme.typography.titleMedium,
                color = statusColor
            )

            if (connectionState.status == TunnelStatus.CONNECTED) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AssistChip(
                        onClick = onTestHttp204,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Speed,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = EmeraldPrimary
                            )
                        },
                        label = {
                            Text(
                                text = if (http204LatencyMs != null) {
                                    stringResource(R.string.home_http_204_result, http204LatencyMs)
                                } else {
                                    stringResource(R.string.home_http_204_prompt)
                                },
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        modifier = Modifier.testTag("home_http_204_chip")
                    )

                    if (!connectionState.exitIp.isNullOrBlank()) {
                        AssistChip(
                            onClick = onTestHttp204,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Public,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = SkySecondary
                                )
                            },
                            label = {
                                val country = connectionState.exitCountry?.ifBlank { null } ?: "GL"
                                Text(
                                    text = stringResource(R.string.home_exit_ip_badge, country, connectionState.exitIp),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMonoFontFamily
                                )
                            },
                            modifier = Modifier.testTag("home_exit_ip_chip")
                        )
                    }
                }
            }

            if (!connectionState.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = connectionState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // Active Server Card (opens quick bottom sheet picker if configs exist, otherwise Configs screen)
            ActiveServerCard(
                config = activeConfig,
                isFetching = isFetching,
                statusBanner = statusBanner,
                onFetchServers = onFetchServers,
                onCopyConfig = { cfg ->
                    clipboard.setText(AnnotatedString(cfg.rawUri))
                    Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                },
                onChangeServerClick = {
                    if (availableConfigs.isNotEmpty()) showConfigPicker = true
                    else onNavigateToConfigs()
                }
            )

            Spacer(Modifier.height(14.dp))

            // Live Telemetry Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TelemetryCard(
                    title = stringResource(R.string.label_download_speed),
                    value = FormattingUtils.formatSpeed(connectionState.downloadBytesPerSec),
                    subtitle = stringResource(R.string.label_total_prefix, FormattingUtils.formatBytes(connectionState.sessionRxBytes)),
                    icon = Icons.Filled.ArrowDownward,
                    accent = EmeraldPrimary,
                    modifier = Modifier.weight(1f)
                )
                TelemetryCard(
                    title = stringResource(R.string.label_upload_speed),
                    value = FormattingUtils.formatSpeed(connectionState.uploadBytesPerSec),
                    subtitle = stringResource(R.string.label_total_prefix, FormattingUtils.formatBytes(connectionState.sessionTxBytes)),
                    icon = Icons.Filled.ArrowUpward,
                    accent = SkySecondary,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TelemetryCard(
                    title = stringResource(R.string.label_total_traffic),
                    value = FormattingUtils.formatBytes(
                        connectionState.sessionRxBytes + connectionState.sessionTxBytes
                    ),
                    icon = Icons.Filled.Speed,
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                TelemetryCard(
                    title = stringResource(R.string.label_uptime),
                    value = if (connectionState.status == TunnelStatus.CONNECTED) {
                        FormattingUtils.formatDuration(connectionState.connectedSinceMs, nowMs)
                    } else {
                        "00:00"
                    },
                    icon = Icons.Filled.Timer,
                    accent = AmberTertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(14.dp))

            // Quick Action Row: Subscriptions & Kill Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onNavigateToSubscriptions,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_subscriptions_button")
                ) {
                    Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.home_subscriptions))
                }
                OutlinedButton(
                    onClick = onOpenKillSwitchSettings,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_kill_switch_button")
                ) {
                    Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.home_kill_switch_short))
                }
            }

            Spacer(Modifier.height(14.dp))

            // Kill Switch & Routing Controls
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onOpenKillSwitchSettings)
                            .padding(vertical = 4.dp)
                            .testTag("home_open_kill_switch_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = stringResource(R.string.label_kill_switch),
                                tint = if (settings.killSwitchEnabled) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.label_kill_switch),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = stringResource(R.string.desc_kill_switch_short),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = settings.killSwitchEnabled,
                            onCheckedChange = onToggleKillSwitch,
                            modifier = Modifier.testTag("home_kill_switch_toggle")
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onCycleRoutingMode)
                            .testTag("home_routing_mode_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Public,
                                    contentDescription = stringResource(R.string.label_routing_mode),
                                    tint = SkySecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = stringResource(R.string.label_routing_mode),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = settings.routingMode.title(settings.language),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Dns,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        val extras = buildList {
                            add(stringResource(R.string.label_tun_core))
                            add("DNS ${settings.dnsServer}")
                            if (settings.fragmentProfile != FragmentProfile.OFF) {
                                add("Fragment:${settings.fragmentProfile.name}")
                            }
                            if (settings.warpChainEnabled) {
                                add("WARP+")
                            }
                        }.joinToString(" • ")
                        Text(
                            text = extras,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showConfigPicker) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showConfigPicker = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.sheet_configs_count, availableConfigs.size),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isTestingLatency) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(horizontal = 10.dp)
                                    .size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            IconButton(
                                onClick = onTestAllLatency,
                                modifier = Modifier.testTag("sheet_test_all_ping_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Speed,
                                    contentDescription = stringResource(R.string.action_test_all),
                                    tint = SkySecondary
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                showConfigPicker = false
                                onNavigateToConfigs()
                            }
                        ) {
                            Text(stringResource(R.string.sheet_manage_all))
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = availableConfigs,
                        key = { it.id },
                        contentType = { "sheet_config" }
                    ) { cfg ->
                        val isSelected = cfg.id == activeConfig?.id
                        Surface(
                            color = if (isSelected) {
                                EmeraldPrimary.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .clickable {
                                    onSelectConfig(cfg)
                                    showConfigPicker = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cfg.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${cfg.protocol} • ${cfg.latencyMs?.let { "${it}ms" } ?: stringResource(R.string.label_unknown_ping)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = stringResource(R.string.label_selected),
                                            tint = EmeraldPrimary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = SkySecondary.copy(alpha = 0.12f),
                                        border = BorderStroke(0.75.dp, SkySecondary.copy(alpha = 0.28f)),
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable {
                                                clipboard.setText(AnnotatedString(cfg.rawUri))
                                                Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                                            }
                                            .testTag("sheet_copy_config_${cfg.id}")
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
                                    IconButton(onClick = { onTestSingleLatency(cfg) }) {
                                        Icon(
                                            imageVector = Icons.Filled.NetworkPing,
                                            contentDescription = stringResource(R.string.action_ping),
                                            tint = SkySecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun PowerOrb(
    status: TunnelStatus,
    accentColor: Color,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (status == TunnelStatus.CONNECTING) 900 else 2000,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    val isAnimated = status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(204.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseRadius = size.minDimension / 2f
            if (isAnimated) {
                drawCircle(
                    color = accentColor.copy(alpha = 0.14f),
                    radius = (baseRadius * 0.82f) * pulseScale
                )
                drawCircle(
                    color = accentColor.copy(alpha = 0.25f),
                    radius = baseRadius * 0.86f,
                    style = Stroke(width = 2.dp.toPx())
                )
            } else {
                drawCircle(
                    color = accentColor.copy(alpha = 0.12f),
                    radius = baseRadius * 0.84f,
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 12.dp,
            border = BorderStroke(
                width = 2.5.dp,
                brush = Brush.linearGradient(
                    colors = listOf(accentColor, accentColor.copy(alpha = 0.45f))
                )
            ),
            modifier = Modifier
                .size(144.dp)
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .testTag("power_connect_button")
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = if (status == TunnelStatus.CONNECTED) 0.28f else 0.12f),
                                Color.Transparent
                            )
                        )
                    )
            ) {
                Icon(
                    imageVector = if (status == TunnelStatus.CONNECTED) {
                        Icons.Filled.GppGood
                    } else {
                        Icons.Filled.PowerSettingsNew
                    },
                    contentDescription = stringResource(R.string.action_connect),
                    tint = accentColor,
                    modifier = Modifier.size(58.dp)
                )
            }
        }
    }
}

@Composable
private fun ActiveServerCard(
    config: VpnConfigEntity?,
    isFetching: Boolean,
    statusBanner: String?,
    onFetchServers: () -> Unit,
    onCopyConfig: (VpnConfigEntity) -> Unit,
    onChangeServerClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onChangeServerClick)
            .testTag("active_server_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.label_active_server),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                if (config != null) {
                    val isManaged = ManagedFeedSync.isManagedConfig(config)
                    Text(
                        text = if (isManaged) stringResource(R.string.managed_cloud_title) else config.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "${config.protocol} • ${config.security}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = if (isManaged) {
                                stringResource(R.string.managed_cloud_subtitle)
                            } else {
                                "${config.serverHost}:${config.serverPort}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (isFetching) {
                    Text(
                        text = stringResource(R.string.home_fetching_servers),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.home_please_wait),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.label_no_server_selected),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = statusBanner ?: stringResource(R.string.hint_select_or_fetch),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (config != null && !ManagedFeedSync.isManagedConfig(config)) {
                    Surface(
                        shape = CircleShape,
                        color = SkySecondary.copy(alpha = 0.12f),
                        border = BorderStroke(0.75.dp, SkySecondary.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .clip(CircleShape)
                            .clickable { onCopyConfig(config) }
                            .testTag("active_copy_config_button")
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
                config?.latencyMs?.let { ping ->
                    Surface(
                        color = when {
                            ping < 180 -> EmeraldPrimary.copy(alpha = 0.18f)
                            ping < 400 -> AmberTertiary.copy(alpha = 0.18f)
                            else -> CoralError.copy(alpha = 0.18f)
                        },
                        shape = RoundedCornerShape(8.dp)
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
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                if (config == null && isFetching) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else if (config == null) {
                    TextButton(
                        onClick = onFetchServers,
                        modifier = Modifier.testTag("home_fetch_servers_button")
                    ) {
                        Text(stringResource(R.string.home_action_fetch))
                    }
                } else {
                    TextButton(
                        onClick = onChangeServerClick,
                        modifier = Modifier.testTag("change_server_button")
                    ) {
                        Text(stringResource(R.string.home_action_select))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryCard(
    title: String,
    value: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

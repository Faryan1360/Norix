package com.example.ui.screens

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.local.AppLanguage
import com.example.data.local.FragmentProfile
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.domain.AppUpdateChecker
import com.example.domain.CloudflareScanResult
import com.example.domain.RuleSetStatus
import com.example.ui.theme.AmberTertiary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SkySecondary
import com.example.ui.util.launchIntentSafely
import com.example.vpn.TunnelLogEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: UserSettings,
    logs: List<TunnelLogEntry>,
    ruleSetStatus: RuleSetStatus = RuleSetStatus(),
    isUpdatingRules: Boolean = false,
    cfScanResults: List<CloudflareScanResult> = emptyList(),
    isScanningCf: Boolean = false,
    cfScanProgress: Pair<Int, Int> = 0 to 0,
    isGeneratingWarp: Boolean = false,
    wireguardConfigs: List<VpnConfigEntity> = emptyList(),
    isCheckingUpdate: Boolean = false,
    updateStatusMessage: String? = null,
    isSyncingManagedFeed: Boolean = false,
    managedSyncStatus: String? = null,
    onSelectLanguage: (AppLanguage) -> Unit,
    onToggleKillSwitch: (Boolean) -> Unit,
    onOpenKillSwitchSettings: () -> Unit,
    onSetDns: (String) -> Unit,
    onSelectFragmentProfile: (FragmentProfile) -> Unit = {},
    onToggleUseIranRuleSets: (Boolean) -> Unit = {},
    onUpdateIranRules: () -> Unit = {},
    onApplyCfCleanIp: (String) -> Unit = {},
    onScanCfIps: () -> Unit = {},
    onGenerateFreeWarp: () -> Unit = {},
    onToggleWarpChain: (Boolean) -> Unit = {},
    onSaveUpdateManifestUrl: (String) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onSaveAndSyncManagedFeed: (String, String) -> Unit = { _, _ -> },
    onToggleAutoUpdate: (Boolean) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onClearLogs: () -> Unit,
    onOpenLogs: () -> Unit,
    onShareReport: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var customDns by remember(settings.dnsServer) { mutableStateOf(settings.dnsServer) }
    var cfCleanIpInput by remember(settings.cloudflareCleanIp) { mutableStateOf(settings.cloudflareCleanIp) }
    var updateUrlInput by remember(settings.updateManifestUrl) { mutableStateOf(settings.updateManifestUrl) }
    var managedUrlInput by remember(settings.managedFeedUrl) { mutableStateOf(settings.managedFeedUrl) }
    var managedKeyInput by remember(settings.managedFeedKey) { mutableStateOf(settings.managedFeedKey) }
    var showCfScannerSheet by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.title_settings),
                style = MaterialTheme.typography.titleLarge
            )

            // App Language Selector Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Language, contentDescription = null, tint = SkySecondary)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.section_language),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = stringResource(R.string.desc_language),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    val languages = AppLanguage.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        languages.forEachIndexed { index, lang ->
                            SegmentedButton(
                                selected = settings.language == lang,
                                onClick = { onSelectLanguage(lang) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = languages.size),
                                modifier = Modifier.testTag("settings_lang_${lang.code}")
                            ) {
                                Text(
                                    text = if (lang == AppLanguage.PERSIAN) {
                                        stringResource(R.string.lang_persian)
                                    } else {
                                        stringResource(R.string.lang_english)
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Security & Kill Switch Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Security, contentDescription = null, tint = EmeraldPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.section_security),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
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
                        Switch(
                            checked = settings.killSwitchEnabled,
                            onCheckedChange = onToggleKillSwitch,
                            modifier = Modifier.testTag("settings_kill_switch_toggle")
                        )
                    }

                    Text(
                        text = stringResource(R.string.desc_system_vpn),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    FilledTonalButton(
                        onClick = onOpenKillSwitchSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_kill_switch_screen_button")
                    ) {
                        Text(stringResource(R.string.title_kill_switch))
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            context.launchIntentSafely(Intent(Settings.ACTION_VPN_SETTINGS))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_system_vpn_settings_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_open_system_vpn))
                    }
                }
            }

            // DNS Settings Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Dns, contentDescription = null, tint = SkySecondary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.section_dns),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    val presets = listOf(
                        "1.1.1.1" to "Cloudflare",
                        "8.8.8.8" to "Google",
                        "9.9.9.9" to "Quad9",
                        "94.140.14.14" to "AdGuard"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { (ip, label) ->
                            FilterChip(
                                selected = settings.dnsServer == ip,
                                onClick = {
                                    customDns = ip
                                    onSetDns(ip)
                                },
                                label = { Text("$label ($ip)") }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = customDns,
                            onValueChange = { customDns = it },
                            label = { Text(stringResource(R.string.label_custom_dns)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                if (customDns.isNotBlank()) onSetDns(customDns)
                            },
                            modifier = Modifier.testTag("apply_custom_dns_button")
                        ) {
                            Text(stringResource(R.string.action_apply))
                        }
                    }
                }
            }

            // Anti-DPI, Iran Rule-Sets, Cloudflare Scanner & WARP Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Tune, contentDescription = null, tint = EmeraldPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.section_anti_dpi),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    // Fragment Profile Segmented Selector
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.label_fragment_profile),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.desc_fragment_profile),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val fragmentProfiles = FragmentProfile.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        fragmentProfiles.forEachIndexed { index, profile ->
                            SegmentedButton(
                                selected = settings.fragmentProfile == profile,
                                onClick = { onSelectFragmentProfile(profile) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = fragmentProfiles.size),
                                modifier = Modifier.testTag("settings_fragment_${profile.name.lowercase()}")
                            ) {
                                Text(
                                    text = when (profile) {
                                        FragmentProfile.OFF -> stringResource(R.string.fragment_off)
                                        FragmentProfile.BALANCED -> stringResource(R.string.fragment_balanced)
                                        FragmentProfile.AGGRESSIVE -> stringResource(R.string.fragment_aggressive)
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // Iran GeoIP / GeoSite Binary Rule-Sets
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_iran_rulesets),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = stringResource(R.string.desc_iran_rulesets),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.useIranRuleSets,
                            onCheckedChange = onToggleUseIranRuleSets,
                            modifier = Modifier.testTag("settings_iran_rulesets_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (ruleSetStatus.isReady) {
                                stringResource(
                                    R.string.rulesets_ready_status,
                                    ruleSetStatus.geoipSizeKb,
                                    ruleSetStatus.geositeSizeKb
                                )
                            } else {
                                stringResource(R.string.rulesets_not_installed)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ruleSetStatus.isReady) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onUpdateIranRules,
                            enabled = !isUpdatingRules,
                            modifier = Modifier.testTag("settings_update_rules_button")
                        ) {
                            if (isUpdatingRules) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_update_rules))
                        }
                    }

                    HorizontalDivider()

                    // Cloudflare Clean IP Override + Scanner
                    Text(
                        text = stringResource(R.string.label_cf_clean_ip),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = cfCleanIpInput,
                            onValueChange = { cfCleanIpInput = it },
                            placeholder = { Text(stringResource(R.string.hint_cf_clean_ip)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_cf_clean_ip_input")
                        )
                        TextButton(
                            onClick = { onApplyCfCleanIp(cfCleanIpInput) },
                            modifier = Modifier.testTag("settings_apply_cf_ip_button")
                        ) {
                            Text(stringResource(R.string.action_apply))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                showCfScannerSheet = true
                                onScanCfIps()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_scan_cf_ips_button")
                        ) {
                            Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_scan_cf_ips))
                        }
                        if (settings.cloudflareCleanIp.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    cfCleanIpInput = ""
                                    onApplyCfCleanIp("")
                                },
                                modifier = Modifier.testTag("settings_clear_cf_ip_button")
                            ) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }

                    HorizontalDivider()

                    // Free Cloudflare WARP & Chaining
                    Text(
                        text = stringResource(R.string.label_warp_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    FilledTonalButton(
                        onClick = onGenerateFreeWarp,
                        enabled = !isGeneratingWarp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_generate_warp_button")
                    ) {
                        if (isGeneratingWarp) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.VpnKey, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_generate_warp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_warp_chain),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (wireguardConfigs.isNotEmpty()) {
                                    stringResource(R.string.desc_warp_chain)
                                } else {
                                    stringResource(R.string.desc_warp_chain_need_wg)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.warpChainEnabled,
                            onCheckedChange = onToggleWarpChain,
                            enabled = wireguardConfigs.isNotEmpty() || settings.warpChainEnabled,
                            modifier = Modifier.testTag("settings_warp_chain_toggle")
                        )
                    }
                }
            }

            // General & Theme Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Update, contentDescription = null, tint = SkySecondary)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.setting_auto_update))
                        }
                        Switch(
                            checked = settings.autoUpdateEnabled,
                            onCheckedChange = onToggleAutoUpdate,
                            modifier = Modifier.testTag("auto_update_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.DarkMode, contentDescription = null, tint = EmeraldPrimary)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.setting_dark_theme))
                        }
                        Switch(
                            checked = settings.darkTheme,
                            onCheckedChange = onToggleDarkTheme,
                            modifier = Modifier.testTag("dark_theme_toggle")
                        )
                    }
                }
            }

            // App Updates (In-App Checker via version.json)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = EmeraldPrimary)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.section_app_updates),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = stringResource(
                                    R.string.label_current_version,
                                    BuildConfig.VERSION_NAME,
                                    BuildConfig.VERSION_CODE
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = EmeraldPrimary
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.desc_app_updates),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = updateUrlInput,
                            onValueChange = { updateUrlInput = it },
                            label = { Text(stringResource(R.string.label_update_manifest_url)) },
                            placeholder = { Text(stringResource(R.string.hint_update_manifest_url)) },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_update_url_input")
                        )
                        TextButton(
                            onClick = { onSaveUpdateManifestUrl(updateUrlInput) },
                            modifier = Modifier.testTag("settings_save_update_url_button")
                        ) {
                            Text(stringResource(R.string.action_save_update_url))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val trimmedInput = updateUrlInput.trim()
                                if (trimmedInput.isNotEmpty() && trimmedInput != settings.updateManifestUrl) {
                                    onSaveUpdateManifestUrl(trimmedInput)
                                } else {
                                    onCheckForUpdates()
                                }
                            },
                            enabled = !isCheckingUpdate,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_check_updates_button")
                        ) {
                            if (isCheckingUpdate) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_check_updates),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(AppUpdateChecker.SAMPLE_VERSION_JSON_TEMPLATE))
                            Toast.makeText(
                                context,
                                context.getString(R.string.toast_version_json_copied),
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_copy_version_json_button")
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_copy_version_json))
                    }

                    if (!updateStatusMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = updateStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            // Hidden Managed Feed (Model 1)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CloudSync, contentDescription = null, tint = SkySecondary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.section_managed_feed),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Text(
                        text = stringResource(R.string.desc_managed_feed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = managedUrlInput,
                        onValueChange = { managedUrlInput = it },
                        label = { Text(stringResource(R.string.label_managed_feed_url)) },
                        placeholder = { Text(stringResource(R.string.hint_managed_feed_url)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_managed_feed_url_input")
                    )

                    OutlinedTextField(
                        value = managedKeyInput,
                        onValueChange = { managedKeyInput = it },
                        label = { Text(stringResource(R.string.label_managed_feed_key)) },
                        placeholder = { Text(stringResource(R.string.hint_managed_feed_key)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_managed_feed_key_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { onSaveAndSyncManagedFeed(managedUrlInput, managedKeyInput) },
                            enabled = !isSyncingManagedFeed,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_sync_managed_feed_button")
                        ) {
                            if (isSyncingManagedFeed) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_sync_managed_feed),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (settings.managedFeedUrl.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    managedUrlInput = ""
                                    managedKeyInput = ""
                                    onSaveAndSyncManagedFeed("", "")
                                },
                                modifier = Modifier.testTag("settings_clear_managed_feed_button")
                            ) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }

                    if (!managedSyncStatus.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = managedSyncStatus,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            // Live Diagnostic Logs
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Terminal, contentDescription = null, tint = EmeraldPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.section_logs),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = onOpenLogs,
                                modifier = Modifier.testTag("settings_open_logs_button")
                            ) {
                                Text(stringResource(R.string.action_full_view))
                            }
                            TextButton(
                                onClick = onClearLogs,
                                modifier = Modifier.testTag("clear_logs_button")
                            ) {
                                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_clear_logs))
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onShareReport,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_share_report_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_share_report))
                    }

                    Spacer(Modifier.height(8.dp))

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (logs.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.empty_logs_short),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                logs.take(30).forEach { entry ->
                                    Text(
                                        text = "[${entry.timestamp}] ${entry.message}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = if (entry.isError) CoralError else MaterialTheme.colorScheme.onSurface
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

    if (showCfScannerSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showCfScannerSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Public, contentDescription = null, tint = SkySecondary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.cf_scanner_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    if (!isScanningCf) {
                        TextButton(onClick = onScanCfIps) {
                            Text(stringResource(R.string.action_refresh))
                        }
                    }
                }

                if (isScanningCf) {
                    val (done, total) = cfScanProgress
                    val safeTotal = total.coerceAtLeast(1)
                    Text(
                        text = stringResource(R.string.cf_scanning_progress, done, safeTotal),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(
                        progress = { (done.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider()

                if (!isScanningCf && cfScanResults.isEmpty()) {
                    Text(
                        text = stringResource(R.string.cf_scan_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(cfScanResults, key = { it.ip }) { item ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable {
                                        cfCleanIpInput = item.ip
                                        onApplyCfCleanIp(item.ip)
                                        showCfScannerSheet = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(
                                            text = item.ip,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontFamily = JetBrainsMonoFontFamily
                                        )
                                        if (item.colo.isNotBlank()) {
                                            Text(
                                                text = stringResource(R.string.cf_colo_label, item.colo),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Surface(
                                        color = when {
                                            item.latencyMs < 200 -> EmeraldPrimary.copy(alpha = 0.16f)
                                            item.latencyMs < 450 -> AmberTertiary.copy(alpha = 0.16f)
                                            else -> CoralError.copy(alpha = 0.16f)
                                        },
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = "${item.latencyMs}ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = when {
                                                item.latencyMs < 200 -> EmeraldPrimary
                                                item.latencyMs < 450 -> AmberTertiary
                                                else -> CoralError
                                            },
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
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

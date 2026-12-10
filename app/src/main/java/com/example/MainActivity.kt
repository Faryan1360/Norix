package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.data.local.AppLanguage
import com.example.data.local.RoutingMode
import com.example.domain.AppUpdateChecker
import com.example.domain.DiagnosticReportBuilder
import com.example.ui.components.AppUpdateDialog
import com.example.ui.screens.ConfigsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.KillSwitchScreen
import com.example.ui.screens.LogScreen
import com.example.ui.screens.ProxiesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.SplitTunnelScreen
import com.example.ui.screens.SubscriptionsScreen
import com.example.ui.theme.NorixTheme
import com.example.ui.util.launchIntentSafely
import com.example.ui.util.wrapActivityWithAppLanguage
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch

const val ROUTE_CONNECT = "connect"
const val ROUTE_CONFIGS = "configs"
const val ROUTE_PROXIES = "proxies"
const val ROUTE_SPLIT_TUNNEL = "split_tunnel"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_KILL_SWITCH = "kill_switch"
const val ROUTE_SUBSCRIPTIONS = "subscriptions"
const val ROUTE_LOGS = "logs"

private data class NavTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val systemConfig = LocalConfiguration.current
            val localizedContext = remember(settings.language, this, systemConfig) {
                this.wrapActivityWithAppLanguage(settings.language)
            }
            val layoutDirection = if (settings.language == AppLanguage.PERSIAN) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }

            var showSplash by rememberSaveable { mutableStateOf(true) }

            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOnBackPressedDispatcherOwner provides this@MainActivity,
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedContext.resources.configuration,
                LocalLayoutDirection provides layoutDirection
            ) {
                NorixTheme(darkTheme = settings.darkTheme) {
                    Crossfade(
                        targetState = showSplash,
                        animationSpec = tween(durationMillis = 200),
                        label = "norixSplashTransition"
                    ) { isSplash ->
                        if (isSplash) {
                            SplashScreen(onFinished = { showSplash = false })
                        } else {
                            SeparNetApp(viewModel = viewModel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeparNetApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val activeConfig by viewModel.activeConfig.collectAsStateWithLifecycle()
    val visibleConfigs by viewModel.visibleConfigs.collectAsStateWithLifecycle()
    val isFetching by viewModel.isFetching.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val isTestingLatency by viewModel.isTestingLatency.collectAsStateWithLifecycle()
    val http204LatencyMs by viewModel.http204LatencyMs.collectAsStateWithLifecycle()
    val availableUpdate by viewModel.availableUpdate.collectAsStateWithLifecycle()

    var pendingConnectConfigId by remember { mutableStateOf<Long?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val configId = pendingConnectConfigId
        pendingConnectConfigId = null
        if (result.resultCode == Activity.RESULT_OK && configId != null) {
            viewModel.startVpnConnection(configId)
        } else {
            val msg = context.getString(R.string.err_vpn_permission_denied)
            viewModel.vpnStateManager.setError(msg)
            coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
        }
    }

    fun proceedToVpnPrepare(configId: Long) {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            pendingConnectConfigId = configId
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            viewModel.startVpnConnection(configId)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        val configId = pendingConnectConfigId ?: activeConfig?.id
        if (configId != null) {
            proceedToVpnPrepare(configId)
        }
    }

    fun handleToggleVpn() {
        if (viewModel.isTunnelActive()) {
            viewModel.stopVpnConnection()
            return
        }

        val targetConfig = activeConfig
        if (targetConfig == null) {
            val msg = context.getString(R.string.err_no_valid_config)
            coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
            navController.navigate(ROUTE_CONFIGS) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingConnectConfigId = targetConfig.id
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }

        proceedToVpnPrepare(targetConfig.id)
    }

    val tabs = remember {
        listOf(
            NavTab(ROUTE_CONNECT, R.string.nav_connect, Icons.Filled.PowerSettingsNew, Icons.Outlined.PowerSettingsNew),
            NavTab(ROUTE_CONFIGS, R.string.nav_configs, Icons.Filled.Dns, Icons.Outlined.Dns),
            NavTab(ROUTE_PROXIES, R.string.nav_proxies, Icons.Filled.VpnKey, Icons.Outlined.VpnKey),
            NavTab(ROUTE_SPLIT_TUNNEL, R.string.nav_split_tunnel, Icons.Filled.Apps, Icons.Outlined.Apps),
            NavTab(ROUTE_SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
        )
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_CONNECT

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun shareDiagnosticReport() {
        val report = DiagnosticReportBuilder.buildReport(
            logs = viewModel.logs.value,
            connectionState = connectionState,
            settings = settings,
            ruleSetStatus = viewModel.ruleSetStatus.value
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.share_report_chooser_title))
            putExtra(Intent.EXTRA_TEXT, report)
        }
        val chooser = Intent.createChooser(
            sendIntent,
            context.getString(R.string.share_report_chooser_title)
        )
        context.launchIntentSafely(chooser)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag("rail_tab_${tab.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_CONNECT,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_CONNECT) {
                        HomeScreen(
                            connectionState = connectionState,
                            activeConfig = activeConfig,
                            availableConfigs = visibleConfigs,
                            isFetching = isFetching,
                            statusBanner = statusBanner,
                            isTestingLatency = isTestingLatency,
                            http204LatencyMs = http204LatencyMs,
                            settings = settings,
                            onToggleConnection = ::handleToggleVpn,
                            onSelectConfig = viewModel::selectConfig,
                            onFetchServers = viewModel::fetchAllSubscriptions,
                            onTestAllLatency = viewModel::testAllLatencies,
                            onTestSingleLatency = viewModel::testSingleLatency,
                            onTestHttp204 = viewModel::testHttp204Connectivity,
                            onNavigateToConfigs = { navigateToTab(ROUTE_CONFIGS) },
                            onNavigateToSubscriptions = { navController.navigate(ROUTE_SUBSCRIPTIONS) },
                            onNavigateToLogs = { navController.navigate(ROUTE_LOGS) },
                            onToggleKillSwitch = viewModel::setKillSwitch,
                            onOpenKillSwitchSettings = { navController.navigate(ROUTE_KILL_SWITCH) },
                            onCycleRoutingMode = {
                                val next = if (settings.routingMode == RoutingMode.BYPASS_IRAN) {
                                    RoutingMode.GLOBAL
                                } else {
                                    RoutingMode.BYPASS_IRAN
                                }
                                viewModel.setRoutingMode(next)
                            },
                            onToggleLanguage = {
                                val next = if (settings.language == AppLanguage.PERSIAN) {
                                    AppLanguage.ENGLISH
                                } else {
                                    AppLanguage.PERSIAN
                                }
                                viewModel.setLanguage(next)
                            }
                        )
                    }

                    composable(ROUTE_CONFIGS) {
                        val configsUiState by viewModel.configsUiState.collectAsStateWithLifecycle()
                        val updatingSourceIds by viewModel.updatingSourceIds.collectAsStateWithLifecycle()
                        val isGeneratingWarp by viewModel.isGeneratingWarp.collectAsStateWithLifecycle()
                        ConfigsScreen(
                            uiState = configsUiState,
                            selectedConfigId = activeConfig?.id,
                            updatingSourceIds = updatingSourceIds,
                            onFetchAllSources = viewModel::fetchAllSubscriptions,
                            onRefreshSource = viewModel::refreshSingleSource,
                            onToggleSource = viewModel::toggleSourceEnabled,
                            onDeleteSource = viewModel::deleteSource,
                            onTestAllLatency = viewModel::testAllLatencies,
                            onTestAllRealUrlTests = viewModel::testAllRealUrlTests,
                            onTestSingleLatency = viewModel::testSingleLatency,
                            onSelectConfig = viewModel::selectConfig,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onDeleteConfig = viewModel::deleteConfig,
                            onSetProtocolFilter = viewModel::setProtocolFilter,
                            onToggleFavoritesOnly = viewModel::toggleFavoritesFilter,
                            onValidatePreview = viewModel::validateInputPreview,
                            onImportManual = viewModel::importManualInput,
                            onDismissBanner = viewModel::dismissBanner,
                            onOpenSubscriptions = { navController.navigate(ROUTE_SUBSCRIPTIONS) },
                            isGeneratingWarp = isGeneratingWarp,
                            onGenerateFreeWarp = viewModel::generateFreeWarpConfig
                        )
                    }

                    composable(ROUTE_PROXIES) {
                        val proxiesUiState by viewModel.proxiesUiState.collectAsStateWithLifecycle()
                        val updatingProxySourceIds by viewModel.updatingProxySourceIds.collectAsStateWithLifecycle()
                        LaunchedEffect(Unit) {
                            viewModel.ensureProxiesLoaded()
                        }
                        ProxiesScreen(
                            uiState = proxiesUiState,
                            updatingSourceIds = updatingProxySourceIds,
                            onFetchAllProxies = viewModel::fetchAllProxies,
                            onRefreshSource = viewModel::refreshSingleProxySource,
                            onToggleSource = viewModel::toggleProxySourceEnabled,
                            onDeleteSource = viewModel::deleteProxySource,
                            onTestAllLatency = viewModel::testAllProxyLatencies,
                            onTestSingleLatency = viewModel::testSingleProxyLatency,
                            onDeleteProxy = viewModel::deleteProxy,
                            onAddProxyInput = viewModel::addProxyInput,
                            onDismissBanner = viewModel::dismissProxyBanner
                        )
                    }

                    composable(ROUTE_SPLIT_TUNNEL) {
                        val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
                        val isLoadingApps by viewModel.isLoadingApps.collectAsStateWithLifecycle()
                        LaunchedEffect(Unit) {
                            viewModel.ensureInstalledAppsLoaded()
                        }
                        SplitTunnelScreen(
                            mode = settings.splitTunnelMode,
                            language = settings.language,
                            selectedPackages = settings.selectedPackages,
                            installedApps = installedApps,
                            isLoadingApps = isLoadingApps,
                            onSelectMode = viewModel::setSplitTunnelMode,
                            onTogglePackage = viewModel::toggleAppInSplitTunnel,
                            onClearSelection = viewModel::clearSelectedApps
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        val logs by viewModel.logs.collectAsStateWithLifecycle()
                        val ruleSetStatus by viewModel.ruleSetStatus.collectAsStateWithLifecycle()
                        val isUpdatingRules by viewModel.isUpdatingRules.collectAsStateWithLifecycle()
                        val cfScanResults by viewModel.cfScanResults.collectAsStateWithLifecycle()
                        val isScanningCf by viewModel.isScanningCf.collectAsStateWithLifecycle()
                        val cfScanProgress by viewModel.cfScanProgress.collectAsStateWithLifecycle()
                        val isGeneratingWarp by viewModel.isGeneratingWarp.collectAsStateWithLifecycle()
                        val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsStateWithLifecycle()
                        val updateStatusMessage by viewModel.updateStatusMessage.collectAsStateWithLifecycle()
                        val isSyncingManagedFeed by viewModel.isSyncingManagedFeed.collectAsStateWithLifecycle()
                        val managedSyncStatus by viewModel.managedSyncStatus.collectAsStateWithLifecycle()
                        val wireguardConfigs = remember(visibleConfigs) {
                            visibleConfigs.filter {
                                it.protocol.equals("WIREGUARD", ignoreCase = true) ||
                                    (it.protocol.equals("SINGBOX_JSON", ignoreCase = true) &&
                                        it.transport.equals("WIREGUARD", ignoreCase = true))
                            }
                        }
                        SettingsScreen(
                            settings = settings,
                            logs = logs,
                            ruleSetStatus = ruleSetStatus,
                            isUpdatingRules = isUpdatingRules,
                            cfScanResults = cfScanResults,
                            isScanningCf = isScanningCf,
                            cfScanProgress = cfScanProgress,
                            isGeneratingWarp = isGeneratingWarp,
                            wireguardConfigs = wireguardConfigs,
                            isCheckingUpdate = isCheckingUpdate,
                            updateStatusMessage = updateStatusMessage,
                            isSyncingManagedFeed = isSyncingManagedFeed,
                            managedSyncStatus = managedSyncStatus,
                            onSelectLanguage = viewModel::setLanguage,
                            onToggleKillSwitch = viewModel::setKillSwitch,
                            onOpenKillSwitchSettings = { navController.navigate(ROUTE_KILL_SWITCH) },
                            onSetDns = viewModel::setDnsServer,
                            onSelectFragmentProfile = viewModel::setFragmentProfile,
                            onToggleUseIranRuleSets = viewModel::setUseIranRuleSets,
                            onUpdateIranRules = viewModel::updateIranRuleSets,
                            onApplyCfCleanIp = viewModel::applyCloudflareCleanIp,
                            onScanCfIps = viewModel::scanCloudflareIps,
                            onGenerateFreeWarp = viewModel::generateFreeWarpConfig,
                            onToggleWarpChain = viewModel::setWarpChainEnabled,
                            onSaveUpdateManifestUrl = viewModel::setUpdateManifestUrl,
                            onCheckForUpdates = { viewModel.checkForAppUpdates(manual = true) },
                            onSaveAndSyncManagedFeed = viewModel::setManagedFeedConfig,
                            onToggleAutoUpdate = viewModel::setAutoUpdate,
                            onToggleDarkTheme = viewModel::setDarkTheme,
                            onClearLogs = viewModel::clearLogs,
                            onOpenLogs = { navController.navigate(ROUTE_LOGS) },
                            onShareReport = ::shareDiagnosticReport
                        )
                    }

                    composable(ROUTE_KILL_SWITCH) {
                        KillSwitchScreen(
                            settings = settings,
                            onBack = { navController.popBackStack() },
                            onToggleKillSwitch = viewModel::setKillSwitch,
                            onTogglePublicWifi = viewModel::setKillSwitchOnPublicWifi,
                            onToggleNotify = viewModel::setKillSwitchNotify,
                            onToggleAutoReconnect = viewModel::setKillSwitchAutoReconnect,
                            onToggleOnBoot = viewModel::setKillSwitchOnBoot
                        )
                    }

                    composable(ROUTE_SUBSCRIPTIONS) {
                        val configsUiState by viewModel.configsUiState.collectAsStateWithLifecycle()
                        val updatingSourceIds by viewModel.updatingSourceIds.collectAsStateWithLifecycle()
                        SubscriptionsScreen(
                            sources = configsUiState.sources,
                            updatingSourceIds = updatingSourceIds,
                            isFetching = configsUiState.isFetching,
                            statusBanner = configsUiState.statusBanner,
                            onDismissBanner = viewModel::dismissBanner,
                            onBack = { navController.popBackStack() },
                            onRefreshAll = viewModel::fetchAllSubscriptions,
                            onRefreshSource = viewModel::refreshSingleSource,
                            onToggleSource = viewModel::toggleSourceEnabled,
                            onAddSource = viewModel::addSubscriptionSource,
                            onDeleteSource = viewModel::deleteSource
                        )
                    }

                    composable(ROUTE_LOGS) {
                        val logs by viewModel.logs.collectAsStateWithLifecycle()
                        LogScreen(
                            logs = logs,
                            onBack = { navController.popBackStack() },
                            onClearLogs = viewModel::clearLogs,
                            onShareReport = ::shareDiagnosticReport
                        )
                    }
                }
            }
        }
    }

    availableUpdate?.let { update ->
        AppUpdateDialog(
            update = update,
            language = settings.language,
            onDownload = {
                if (AppUpdateChecker.isSafeHttpsUrl(update.downloadUrl)) {
                    context.launchIntentSafely(
                        Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl))
                    )
                }
                viewModel.dismissUpdateDialog()
            },
            onSkipVersion = viewModel::skipAvailableUpdate,
            onDismiss = viewModel::dismissUpdateDialog
        )
    }
}

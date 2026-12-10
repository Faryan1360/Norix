package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.SeparApplication
import com.example.data.local.AppLanguage
import com.example.data.local.FragmentProfile
import com.example.data.local.ProxySourceEntity
import com.example.data.local.RoutingMode
import com.example.data.local.SplitTunnelMode
import com.example.data.local.SubscriptionSourceEntity
import com.example.data.local.TelegramProxyEntity
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.domain.AppUpdateChecker
import com.example.domain.AppUpdateInfo
import com.example.domain.CloudflareIpScanner
import com.example.domain.CloudflareScanResult
import com.example.domain.ConfigParserAndValidator
import com.example.domain.InstalledAppInfo
import com.example.domain.LatencyTester
import com.example.domain.ManagedFeedSync
import com.example.domain.ManagedSyncOutcome
import com.example.domain.RuleSetStatus
import com.example.domain.SubscriptionFetcher
import com.example.domain.TelegramProxyFetcher
import com.example.domain.UpdateCheckOutcome
import com.example.domain.ValidationResult
import com.example.domain.WarpGenerator
import com.example.vpn.NorixTileService
import com.example.vpn.SeparVpnService
import com.example.vpn.TunnelLogEntry
import com.example.vpn.TunnelStatus
import com.example.vpn.VpnConnectionState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class ConfigsUiState(
    val configs: List<VpnConfigEntity> = emptyList(),
    val totalConfigsCount: Int = 0,
    val sources: List<SubscriptionSourceEntity> = emptyList(),
    val selectedProtocolFilter: String = "ALL",
    val favoritesOnly: Boolean = false,
    val isFetching: Boolean = false,
    val isTestingLatency: Boolean = false,
    val isRealUrlTesting: Boolean = false,
    val statusBanner: String? = null
)

data class ProxiesUiState(
    val proxies: List<TelegramProxyEntity> = emptyList(),
    val sources: List<ProxySourceEntity> = emptyList(),
    val isFetching: Boolean = false,
    val isTestingLatency: Boolean = false,
    val statusBanner: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContainer = application as SeparApplication
    private val dao = appContainer.database.vpnDao()
    private val prefsRepo = appContainer.preferencesRepository
    private val fetcher = appContainer.subscriptionFetcher
    private val proxyFetcher = appContainer.telegramProxyFetcher
    private val appsLoader = appContainer.installedAppsLoader
    private val ruleSetManager = appContainer.ruleSetManager
    private val appUpdateChecker = appContainer.appUpdateChecker
    private val managedFeedSync = appContainer.managedFeedSync
    val vpnStateManager = appContainer.vpnStateManager

    val settings: StateFlow<UserSettings> = prefsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserSettings())

    val connectionState: StateFlow<VpnConnectionState> = vpnStateManager.connectionState

    val logs: StateFlow<List<TunnelLogEntry>> = vpnStateManager.logs

    private val _protocolFilter = MutableStateFlow("ALL")
    private val _favoritesOnly = MutableStateFlow(false)
    private val _isFetching = MutableStateFlow(false)
    private val _updatingSourceIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _isTestingLatency = MutableStateFlow(false)
    private val _isRealUrlTesting = MutableStateFlow(false)
    private val _statusBanner = MutableStateFlow<String?>(null)

    private val _ruleSetStatus = MutableStateFlow(ruleSetManager.getStatus())
    private val _isUpdatingRules = MutableStateFlow(false)
    private val _cfScanResults = MutableStateFlow<List<CloudflareScanResult>>(emptyList())
    private val _isScanningCf = MutableStateFlow(false)
    private val _cfScanProgress = MutableStateFlow(0 to 0)
    private val _isGeneratingWarp = MutableStateFlow(false)
    private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
    private val _isCheckingUpdate = MutableStateFlow(false)
    private val _updateStatusMessage = MutableStateFlow<String?>(null)
    private val _isSyncingManagedFeed = MutableStateFlow(false)
    private val _managedSyncStatus = MutableStateFlow<String?>(null)

    val isFetching: StateFlow<Boolean> = _isFetching.asStateFlow()
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()
    val updatingSourceIds: StateFlow<Set<Long>> = _updatingSourceIds.asStateFlow()
    val isTestingLatency: StateFlow<Boolean> = _isTestingLatency.asStateFlow()
    val isRealUrlTesting: StateFlow<Boolean> = _isRealUrlTesting.asStateFlow()
    val ruleSetStatus: StateFlow<RuleSetStatus> = _ruleSetStatus.asStateFlow()
    val isUpdatingRules: StateFlow<Boolean> = _isUpdatingRules.asStateFlow()
    val cfScanResults: StateFlow<List<CloudflareScanResult>> = _cfScanResults.asStateFlow()
    val isScanningCf: StateFlow<Boolean> = _isScanningCf.asStateFlow()
    val cfScanProgress: StateFlow<Pair<Int, Int>> = _cfScanProgress.asStateFlow()
    val isGeneratingWarp: StateFlow<Boolean> = _isGeneratingWarp.asStateFlow()
    val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()
    val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()
    val isSyncingManagedFeed: StateFlow<Boolean> = _isSyncingManagedFeed.asStateFlow()
    val managedSyncStatus: StateFlow<String?> = _managedSyncStatus.asStateFlow()

    private val _http204LatencyMs = MutableStateFlow<Int?>(null)
    val http204LatencyMs: StateFlow<Int?> = _http204LatencyMs.asStateFlow()

    val allConfigs: StateFlow<List<VpnConfigEntity>> = dao.observeAllConfigs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val visibleConfigs: StateFlow<List<VpnConfigEntity>> = dao.observeAllConfigs()
        .map { list -> list.filterNot { ManagedFeedSync.isManagedConfig(it) } }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val configsUiState: StateFlow<ConfigsUiState> = combine(
        dao.observeAllConfigs(),
        dao.observeSources(),
        _protocolFilter,
        _favoritesOnly,
        _isFetching,
        _isTestingLatency,
        _isRealUrlTesting,
        _statusBanner
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val allConfigs = values[0] as List<VpnConfigEntity>
        @Suppress("UNCHECKED_CAST")
        val sources = values[1] as List<SubscriptionSourceEntity>
        val proto = values[2] as String
        val favOnly = values[3] as Boolean
        val fetching = values[4] as Boolean
        val testing = values[5] as Boolean
        val urlTesting = values[6] as Boolean
        val banner = values[7] as String?

        val publicConfigs = allConfigs.filterNot { ManagedFeedSync.isManagedConfig(it) }
        val filtered = publicConfigs.filter { cfg ->
            val matchesProto = when {
                proto == "ALL" -> true
                cfg.protocol.equals(proto, ignoreCase = true) -> true
                cfg.protocol.equals("SINGBOX_JSON", ignoreCase = true) &&
                    cfg.transport.equals(proto, ignoreCase = true) -> true
                else -> false
            }
            val matchesFav = !favOnly || cfg.isFavorite
            matchesProto && matchesFav
        }
        ConfigsUiState(
            configs = filtered,
            totalConfigsCount = publicConfigs.size,
            sources = sources,
            selectedProtocolFilter = proto,
            favoritesOnly = favOnly,
            isFetching = fetching,
            isTestingLatency = testing,
            isRealUrlTesting = urlTesting,
            statusBanner = banner
        )
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ConfigsUiState())

    val activeConfig: StateFlow<VpnConfigEntity?> = combine(
        dao.observeAllConfigs(),
        settings
    ) { configs, userSettings ->
        configs.firstOrNull { it.id == userSettings.selectedConfigId }
            ?: configs.firstOrNull { !ManagedFeedSync.isManagedConfig(it) }
            ?: configs.firstOrNull()
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _isFetchingProxies = MutableStateFlow(false)
    private val _updatingProxySourceIds = MutableStateFlow<Set<Long>>(emptySet())
    private val _isTestingProxyLatency = MutableStateFlow(false)
    private val _proxyStatusBanner = MutableStateFlow<String?>(null)
    val updatingProxySourceIds: StateFlow<Set<Long>> = _updatingProxySourceIds.asStateFlow()

    val proxiesUiState: StateFlow<ProxiesUiState> = combine(
        dao.observeAllProxies(),
        dao.observeProxySources(),
        _isFetchingProxies,
        _isTestingProxyLatency,
        _proxyStatusBanner
    ) { proxies, sources, fetching, testing, banner ->
        ProxiesUiState(
            proxies = proxies,
            sources = sources,
            isFetching = fetching,
            isTestingLatency = testing,
            statusBanner = banner
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ProxiesUiState())

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    @Volatile
    private var autoLoadedProxies = false

    @Volatile
    private var lastAutoRefreshedSessionMs: Long? = null
    private val isAutoRefreshingTelegramOnConnect = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            prefsRepo.settingsFlow.collect { updated ->
                appContainer.currentLanguage = updated.language
                vpnStateManager.language = updated.language
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            var prevStatus = TunnelStatus.DISCONNECTED
            vpnStateManager.connectionState.collect { state ->
                val becameConnected = prevStatus != TunnelStatus.CONNECTED && state.status == TunnelStatus.CONNECTED
                prevStatus = state.status
                val sessionMs = state.connectedSinceMs
                if (becameConnected && sessionMs != null && sessionMs != lastAutoRefreshedSessionMs) {
                    lastAutoRefreshedSessionMs = sessionMs
                    launch(Dispatchers.IO) {
                        refreshPendingTelegramSourcesOverActiveTunnel()
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            fetcher.ensureDefaultSourcesSeeded()
            proxyFetcher.ensureDefaultProxySourcesSeeded()
            val currentSettings = prefsRepo.settingsFlow.first()
            appContainer.currentLanguage = currentSettings.language
            vpnStateManager.language = currentSettings.language
            if (dao.getAllConfigsOnce().isEmpty() && currentSettings.autoUpdateEnabled) {
                fetchAllSubscriptions()
            } else if (currentSettings.autoUpdateEnabled) {
                val emptySources = dao.getSourcesOnce().filter {
                    it.isEnabled && (it.configCount == 0 || it.lastError != null)
                }
                if (emptySources.isNotEmpty()) {
                    launch(Dispatchers.IO) {
                        val startupSemaphore = Semaphore(5)
                        val addedCounts = coroutineScope {
                            emptySources.map { src ->
                                async {
                                    startupSemaphore.withPermit {
                                        fetcher.fetchSingleSource(src) { log ->
                                            vpnStateManager.addLog(log)
                                        }.first
                                    }
                                }
                            }.awaitAll()
                        }
                        if (addedCounts.any { it > 0 }) {
                            autoPingAndSelectBest()
                        }
                    }
                }
            }
            if (!ruleSetManager.getStatus().isReady && currentSettings.autoUpdateEnabled) {
                launch(Dispatchers.IO) {
                    updateIranRuleSets(showBanner = false)
                }
            }
            if (currentSettings.autoUpdateEnabled && currentSettings.updateManifestUrl.isNotBlank()) {
                launch(Dispatchers.IO) {
                    checkForAppUpdates(manual = false)
                }
            }
            if (currentSettings.autoUpdateEnabled &&
                (currentSettings.managedFeedUrl.isNotBlank() || ManagedFeedSync.DEFAULT_MANAGED_FEED_URL.isNotBlank())
            ) {
                launch(Dispatchers.IO) {
                    syncManagedFeed(manual = false)
                }
            }
        }
    }

    private suspend fun refreshPendingTelegramSourcesOverActiveTunnel() {
        delay(350)
        // Wait briefly if an initial startup subscription/proxy fetch is still completing
        var waitChecks = 0
        while ((_isFetching.value || _isFetchingProxies.value) && waitChecks < 25) {
            delay(400)
            waitChecks++
        }
        val state = vpnStateManager.connectionState.value
        if (state.status != TunnelStatus.CONNECTED || vpnStateManager.activeSocksProbePort !in 1..65535) {
            return
        }
        if (!prefsRepo.settingsFlow.first().autoUpdateEnabled) {
            return
        }
        if (!isAutoRefreshingTelegramOnConnect.compareAndSet(false, true)) {
            return
        }
        try {
            val (subSummary, proxySummary) = coroutineScope {
                val subDeferred = async {
                    fetcher.fetchPendingTelegramSources { log ->
                        vpnStateManager.addLog(log)
                    }
                }
                val proxyDeferred = async {
                    proxyFetcher.fetchPendingTelegramProxySources { log ->
                        vpnStateManager.addLog(log)
                    }
                }
                subDeferred.await() to proxyDeferred.await()
            }

            if (subSummary.totalAdded > 0) {
                vpnStateManager.i(
                    "TelegramSync",
                    msg(
                        "${subSummary.totalAdded} کانفیگ از ${subSummary.succeededSources} کانال تلگرامی خالی پس از اتصال واقعی دریافت شد.",
                        "Auto-loaded ${subSummary.totalAdded} configs from ${subSummary.succeededSources} pending Telegram channel(s) over active tunnel."
                    )
                )
                _statusBanner.value = msg(
                    "${subSummary.totalAdded} کانفیگ از کانال‌های تلگرامی پس از اتصال واقعی دریافت شد.",
                    "Loaded ${subSummary.totalAdded} configs from pending Telegram channels via active VPN."
                )
            }
            if (proxySummary.totalAdded > 0) {
                vpnStateManager.i(
                    "TelegramSync",
                    msg(
                        "${proxySummary.totalAdded} پروکسی از ${proxySummary.succeededSources} کانال تلگرامی خالی پس از اتصال واقعی دریافت شد.",
                        "Auto-loaded ${proxySummary.totalAdded} Telegram proxies from ${proxySummary.succeededSources} pending channel(s) over active tunnel."
                    )
                )
                _proxyStatusBanner.value = msg(
                    "${proxySummary.totalAdded} پروکسی از کانال‌های تلگرامی پس از اتصال واقعی دریافت شد.",
                    "Loaded ${proxySummary.totalAdded} proxies from pending Telegram channels via active VPN."
                )
            }
            val curSettings = prefsRepo.settingsFlow.first()
            val hasManagedUrl = curSettings.managedFeedUrl.isNotBlank() || ManagedFeedSync.DEFAULT_MANAGED_FEED_URL.isNotBlank()
            if (hasManagedUrl && dao.getAllConfigsOnce().none { ManagedFeedSync.isManagedConfig(it) }) {
                syncManagedFeedInternal(manual = false)
            }
        } finally {
            isAutoRefreshingTelegramOnConnect.set(false)
        }
    }

    private fun isPersian(): Boolean = appContainer.currentLanguage == AppLanguage.PERSIAN
    private fun msg(fa: String, en: String): String = if (isPersian()) fa else en

    fun ensureInstalledAppsLoaded() {
        if (_installedApps.value.isNotEmpty() || _isLoadingApps.value) return
        loadInstalledApps()
    }

    fun ensureProxiesLoaded() {
        if (autoLoadedProxies) return
        autoLoadedProxies = true
        viewModelScope.launch {
            if (dao.getAllProxiesOnce().isEmpty() && prefsRepo.settingsFlow.first().autoUpdateEnabled) {
                fetchAllProxies()
            }
        }
    }

    fun loadInstalledApps() {
        if (_isLoadingApps.value) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            _installedApps.value = appsLoader.loadLauncherApps()
            _isLoadingApps.value = false
        }
    }

    fun startVpnConnection(configId: Long) {
        SeparVpnService.startTunnel(getApplication(), configId)
    }

    fun stopVpnConnection() {
        SeparVpnService.stopTunnel(getApplication())
    }

    fun isTunnelActive(): Boolean {
        val status = connectionState.value.status
        return status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING
    }

    fun selectConfig(config: VpnConfigEntity) {
        viewModelScope.launch {
            prefsRepo.setSelectedConfigId(config.id)
            vpnStateManager.addLog(
                msg(
                    "سرور فعال به ${config.name} تغییر یافت.",
                    "Active server switched to ${config.name}."
                )
            )
            if (connectionState.value.status == TunnelStatus.CONNECTED ||
                connectionState.value.status == TunnelStatus.CONNECTING
            ) {
                startVpnConnection(config.id)
            }
        }
    }

    fun setProtocolFilter(protocol: String) {
        _protocolFilter.value = protocol
    }

    fun toggleFavoritesFilter() {
        _favoritesOnly.value = !_favoritesOnly.value
    }

    fun toggleFavorite(config: VpnConfigEntity) {
        viewModelScope.launch {
            dao.updateFavorite(config.id, !config.isFavorite)
        }
    }

    fun deleteConfig(config: VpnConfigEntity) {
        viewModelScope.launch {
            dao.deleteConfigById(config.id)
            reconcileSelectionAfterDeletion()
        }
    }

    private fun isWireGuardCompatible(cfg: VpnConfigEntity): Boolean {
        return cfg.protocol.equals("WIREGUARD", ignoreCase = true) ||
            (cfg.protocol.equals("SINGBOX_JSON", ignoreCase = true) &&
                cfg.transport.equals("WIREGUARD", ignoreCase = true))
    }

    private suspend fun reconcileSelectionAfterDeletion() {
        val currentSettings = prefsRepo.settingsFlow.first()
        val remaining = dao.getAllConfigsOnce()
        val selectedId = currentSettings.selectedConfigId
        if (selectedId != null && remaining.none { it.id == selectedId }) {
            val replacement = remaining.firstOrNull { !ManagedFeedSync.isManagedConfig(it) }
                ?: remaining.firstOrNull()
            prefsRepo.setSelectedConfigId(replacement?.id)
        }
        val warpId = currentSettings.warpChainConfigId
        if (warpId != null && remaining.none { it.id == warpId }) {
            val nextWg = remaining.firstOrNull { isWireGuardCompatible(it) }
            prefsRepo.setWarpChainConfigId(nextWg?.id)
            if (nextWg == null && currentSettings.warpChainEnabled) {
                prefsRepo.setWarpChainEnabled(false)
            }
        } else if (currentSettings.warpChainEnabled && remaining.none { isWireGuardCompatible(it) }) {
            prefsRepo.setWarpChainEnabled(false)
        }
    }

    fun fetchAllSubscriptions() {
        if (_isFetching.value) return
        viewModelScope.launch {
            _isFetching.value = true
            _statusBanner.value = msg(
                "در حال دریافت کانفیگ‌های جدید از منابع اشتراک…",
                "Fetching new configs from subscription sources…"
            )
            val summary = fetcher.fetchEnabledSources { log ->
                vpnStateManager.addLog(log)
            }
            _isFetching.value = false
            val allStored = dao.getAllConfigsOnce()
            _statusBanner.value = if (summary.totalAdded > 0) {
                msg(
                    "${summary.totalAdded} کانفیگ ایمن و معتبر از ${summary.succeededSources} منبع دریافت شد. در حال انتخاب کم‌ترین پینگ…",
                    "Fetched ${summary.totalAdded} verified configs from ${summary.succeededSources} sources. Selecting lowest latency…"
                )
            } else {
                val sampleError = dao.getSourcesOnce()
                    .firstOrNull { it.isEnabled && !it.lastError.isNullOrBlank() }
                    ?.lastError
                if (sampleError != null) {
                    msg(
                        "هیچ کانفیگی دریافت نشد (${summary.failedSources} منبع ناموفق): $sampleError",
                        "No configs fetched (${summary.failedSources} sources failed): $sampleError"
                    )
                } else {
                    msg(
                        "هیچ کانفیگ جدیدی دریافت نشد (${summary.failedSources} منبع ناموفق).",
                        "No new configs fetched (${summary.failedSources} sources failed)."
                    )
                }
            }
            if (allStored.isNotEmpty()) {
                autoPingAndSelectBest()
            }
        }
    }

    fun refreshSingleSource(source: SubscriptionSourceEntity) {
        if (_updatingSourceIds.value.contains(source.id)) return
        viewModelScope.launch {
            _updatingSourceIds.value = _updatingSourceIds.value + source.id
            val (added, rejected) = fetcher.fetchSingleSource(source) { log ->
                vpnStateManager.addLog(log)
            }
            _updatingSourceIds.value = _updatingSourceIds.value - source.id
            _statusBanner.value = if (added >= 0) {
                msg(
                    "${source.name}: $added کانفیگ ایمن و معتبر ($rejected نامعتبر)",
                    "${source.name}: $added valid configs ($rejected rejected)"
                )
            } else {
                msg("خطا در به‌روزرسانی ${source.name}", "Failed to update ${source.name}")
            }
            if (added > 0) {
                autoPingAndSelectBest()
            }
        }
    }

    private suspend fun autoPingAndSelectBest() = withContext(Dispatchers.IO) {
        val allStored = dao.getAllConfigsOnce()
        if (allStored.isEmpty()) return@withContext

        val sorted = allStored.sortedByDescending { ConfigParserAndValidator.securityScore(it) }
        val candidates = linkedSetOf<VpnConfigEntity>().apply {
            addAll(sorted.filter { it.protocol == "VLESS" && it.security == "REALITY" }.take(12))
            addAll(sorted.filter { it.protocol == "TUIC" }.take(8))
            addAll(sorted.filter { it.protocol == "HYSTERIA2" }.take(8))
            addAll(sorted.filter { it.protocol == "SINGBOX_JSON" }.take(10))
            addAll(sorted.filter { (it.protocol == "VLESS" || it.protocol == "TROJAN") && it.security == "TLS" }.take(8))
            addAll(sorted.filter { it.protocol == "VMESS" || it.protocol == "SHADOWSOCKS" || it.protocol == "WIREGUARD" }.take(4))
            for (cfg in sorted) {
                if (size >= 48) break
                add(cfg)
            }
        }.toList()

        // QUIC/UDP protocols (TUIC, Hysteria2, WireGuard) cannot be probed via TCP connect; probe TCP/stream configs with TCP/TLS first
        val tcpCandidates = candidates.filterNot { LatencyTester.isQuicOrUdpOnly(it) }
        val quicOrSingBoxCandidates = candidates.filter {
            LatencyTester.isQuicOrUdpOnly(it) || it.protocol.equals("SINGBOX_JSON", ignoreCase = true)
        }

        val semaphore = Semaphore(12)
        val probedTcp = tcpCandidates.map { cfg ->
            async {
                semaphore.withPermit {
                    val ping = LatencyTester.measureEffectiveLatency(cfg, 1800)
                    dao.updateLatency(cfg.id, ping)
                    cfg to ping
                }
            }
        }.awaitAll()

        // Measure real QUIC / sing-box / TUIC HTTP-204 latency directly via libbox when idle
        if (quicOrSingBoxCandidates.isNotEmpty() && !isTunnelActive()) {
            val currentSettings = prefsRepo.settingsFlow.first()
            val realResults = LatencyTester.measureBatchRealUrlTest(
                context = getApplication(),
                configs = quicOrSingBoxCandidates.take(24),
                settings = currentSettings
            )
            realResults.forEach { (id, ping) ->
                if (ping != null) {
                    dao.updateLatency(id, ping)
                }
            }
        }

        val liveCount = probedTcp.count { it.second != null }
        if (liveCount >= 5) {
            probedTcp.forEach { (cfg, ping) ->
                if (ping == null &&
                    !ManagedFeedSync.isManagedConfig(cfg) &&
                    !cfg.isFavorite &&
                    !cfg.protocol.equals("SINGBOX_JSON", ignoreCase = true)
                ) {
                    dao.deleteConfigById(cfg.id)
                }
            }
        }

        val updated = dao.getAllConfigsOnce()
        val publicUpdated = updated.filterNot { ManagedFeedSync.isManagedConfig(it) }
        val selectionPool = if (publicUpdated.isNotEmpty()) publicUpdated else updated
        val best = selectionPool
            .filter { it.latencyMs != null }
            .sortedWith(
                compareByDescending<VpnConfigEntity> {
                    ConfigParserAndValidator.securityScore(it) - (it.latencyMs ?: 0) / 25
                }.thenBy { it.latencyMs ?: Int.MAX_VALUE }
            )
            .firstOrNull()
            ?: selectionPool.maxByOrNull { ConfigParserAndValidator.securityScore(it) }

        if (best != null) {
            val currentSelectedId = prefsRepo.settingsFlow.first().selectedConfigId
            val currentSelected = updated.firstOrNull { it.id == currentSelectedId }
            if (currentSelected == null || (currentSelected.latencyMs == null && best.latencyMs != null)) {
                prefsRepo.setSelectedConfigId(best.id)
                val pingTxt = best.latencyMs?.let { "${it}ms" } ?: msg("آماده", "ready")
                vpnStateManager.i("Config", "Best server selected: ${best.name} ($pingTxt)")
                _statusBanner.value = msg(
                    "بهترین سرور با پینگ $pingTxt انتخاب شد: ${best.name}",
                    "Selected safest & fastest server ($pingTxt): ${best.name}"
                )
            }
        }
    }

    fun toggleSourceEnabled(source: SubscriptionSourceEntity) {
        viewModelScope.launch {
            dao.updateSource(source.copy(isEnabled = !source.isEnabled))
        }
    }

    fun addSubscriptionSource(name: String, url: String) {
        viewModelScope.launch {
            val rawInput = url.trim()
            if (SubscriptionFetcher.isPrivateTelegramLink(rawInput)) {
                _statusBanner.value = msg(
                    "لینک‌های t.me/c/... مربوط به کانال‌های خصوصی تلگرام هستند و بدون ورود به اکانت قابل دریافت نیستند.",
                    "Private t.me/c/... links require account login and cannot be fetched publicly."
                )
                return@launch
            }
            if (!SubscriptionFetcher.isSubscriptionSourceInput(rawInput)) {
                _statusBanner.value = msg(
                    "لینک اشتراک (https://...) یا آیدی کانال تلگرام (@channel) معتبر وارد کنید.",
                    "Enter a valid subscription URL (https://...) or Telegram handle (@channel)."
                )
                return@launch
            }
            val normalizedUrl = SubscriptionFetcher.normalizeSubscriptionUrl(rawInput)
            val existingSources = dao.getSourcesOnce()
            val duplicate = existingSources.firstOrNull {
                SubscriptionFetcher.normalizeSubscriptionUrl(it.url).equals(normalizedUrl, ignoreCase = true)
            }
            if (duplicate != null) {
                val target = if (!duplicate.isEnabled) {
                    duplicate.copy(isEnabled = true).also { dao.updateSource(it) }
                } else {
                    duplicate
                }
                _statusBanner.value = msg(
                    "این اشتراک از قبل وجود دارد («${target.name}»)؛ در حال به‌روزرسانی…",
                    "Subscription already exists (\"${target.name}\"); refreshing…"
                )
                refreshSingleSource(target)
                return@launch
            }

            val baseName = name.trim().ifBlank {
                if (rawInput.startsWith("@")) rawInput else msg("منبع سفارشی", "Custom Source")
            }
            val existingNames = existingSources.map { it.name.lowercase() }.toSet()
            var cleanName = baseName
            var suffix = 2
            while (cleanName.lowercase() in existingNames) {
                cleanName = "$baseName ($suffix)"
                suffix++
            }
            val id = dao.insertSource(
                SubscriptionSourceEntity(
                    name = cleanName,
                    url = normalizedUrl,
                    description = if (normalizedUrl.contains("t.me/", ignoreCase = true)) {
                        msg("کانال تلگرام اضافه‌شده توسط کاربر", "User-added Telegram channel")
                    } else {
                        msg("منبع اشتراک اضافه‌شده توسط کاربر", "User-added subscription feed")
                    },
                    isEnabled = true
                )
            )
            val created = dao.getSourcesOnce().firstOrNull { it.id == id }
            if (created != null) {
                refreshSingleSource(created)
            }
        }
    }

    fun deleteSource(source: SubscriptionSourceEntity) {
        viewModelScope.launch {
            dao.deleteSourceById(source.id)
            val stillInUse = dao.getSourcesOnce().any { it.name == source.name }
            if (!stillInUse) {
                dao.deleteConfigsBySource(source.name)
            }
            reconcileSelectionAfterDeletion()
        }
    }

    fun validateInputPreview(input: String): ValidationResult {
        val trimmed = input.trim()
        if (SubscriptionFetcher.isPrivateTelegramLink(trimmed)) {
            return ValidationResult(
                false,
                null,
                msg(
                    "لینک‌های t.me/c/... خصوصی هستند و قابل دریافت نیستند. آیدی عمومی (@channel) وارد کنید.",
                    "Private t.me/c/... links cannot be fetched publicly. Use a public @channel handle."
                )
            )
        }
        if (SubscriptionFetcher.isSubscriptionSourceInput(trimmed)) {
            val message = if (trimmed.startsWith("@") || trimmed.contains("t.me/", ignoreCase = true)) {
                msg("کانال تلگرام معتبر (آماده دریافت کانفیگ‌ها)", "Valid Telegram channel (ready to fetch)")
            } else {
                msg("لینک اشتراک معتبر (آماده دریافت)", "Valid subscription URL (ready to fetch)")
            }
            return ValidationResult(true, null, message)
        }
        val (valid, rejected) = ConfigParserAndValidator.parseAllConfigs(trimmed, msg("دستی", "Manual"))
        if (valid.isNotEmpty()) {
            val message = if (valid.size == 1 && rejected == 0) {
                valid.first().validationNote
            } else {
                msg(
                    "${valid.size} کانفیگ معتبر شناسایی شد" + if (rejected > 0) " ($rejected مورد نامعتبر)" else "",
                    "${valid.size} valid configs detected" + if (rejected > 0) " ($rejected invalid)" else ""
                )
            }
            return ValidationResult(true, valid.first(), message)
        }
        return ConfigParserAndValidator.checkConfig(trimmed, msg("دستی", "Manual"))
    }

    fun importManualInput(rawInput: String, customSourceName: String = "") {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        if (SubscriptionFetcher.isSubscriptionSourceInput(trimmed)) {
            val defaultLabel = if (trimmed.startsWith("@")) trimmed else msg("اشتراک دستی", "Manual Feed")
            addSubscriptionSource(customSourceName.ifBlank { defaultLabel }, trimmed)
            return
        }

        viewModelScope.launch {
            val sourceLabel = customSourceName.ifBlank { msg("دستی", "Manual") }
            val (validConfigs, rejected) = ConfigParserAndValidator.parseAllConfigs(trimmed, sourceLabel)
            if (validConfigs.isNotEmpty()) {
                if (validConfigs.size == 1) {
                    val newId = dao.insertConfig(validConfigs.first())
                    prefsRepo.setSelectedConfigId(newId)
                    _statusBanner.value = msg(
                        "کانفیگ معتبر ذخیره و انتخاب شد.",
                        "Valid config saved and selected."
                    )
                    vpnStateManager.i("Config", "Manual config added: ${validConfigs.first().name}")
                } else {
                    dao.insertConfigs(validConfigs)
                    val allStored = dao.getAllConfigsOnce()
                    val firstInserted = allStored.firstOrNull { it.rawUri == validConfigs.first().rawUri }
                    val currentSelectedId = prefsRepo.settingsFlow.first().selectedConfigId
                    if (firstInserted != null && (currentSelectedId == null || allStored.none { it.id == currentSelectedId })) {
                        prefsRepo.setSelectedConfigId(firstInserted.id)
                    }
                    _statusBanner.value = msg(
                        "${validConfigs.size} کانفیگ معتبر ذخیره شد" + if (rejected > 0) " ($rejected مورد نامعتبر نادیده گرفته شد)." else ".",
                        "${validConfigs.size} valid configs saved" + if (rejected > 0) " ($rejected invalid skipped)." else "."
                    )
                    vpnStateManager.i("Config", "${validConfigs.size} manual configs imported.")
                }
            } else {
                val single = ConfigParserAndValidator.checkConfig(trimmed, sourceLabel)
                _statusBanner.value = single.reason
                vpnStateManager.w("Config", "Rejected manual config: ${single.reason}")
            }
        }
    }

    fun testSingleLatency(config: VpnConfigEntity) {
        viewModelScope.launch {
            vpnStateManager.d("Ping", "→ ${config.serverHost}:${config.serverPort} (${config.name})")
            val ping = if (LatencyTester.isQuicOrUdpOnly(config) && !isTunnelActive()) {
                val currentSettings = prefsRepo.settingsFlow.first()
                LatencyTester.measureBatchRealUrlTest(
                    context = getApplication(),
                    configs = listOf(config),
                    settings = currentSettings
                )[config.id]
            } else {
                LatencyTester.measureEffectiveLatency(config)
            }
            dao.updateLatency(config.id, ping)
            if (ping != null) {
                vpnStateManager.i("Ping", msg("پینگ ${config.name}: ${ping}ms", "Ping ${config.name}: ${ping}ms"))
            } else {
                vpnStateManager.w("Ping", msg("پینگ ${config.name}: بدون پاسخ", "Ping ${config.name}: unreachable"))
            }
        }
    }

    fun testAllLatencies() {
        if (_isTestingLatency.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingLatency.value = true
            val list = dao.getAllConfigsOnce().filterNot { ManagedFeedSync.isManagedConfig(it) }
            vpnStateManager.i(
                "Ping",
                msg(
                    "شروع تست ${list.size} کانفیگ (concurrency=16)",
                    "Starting ping test for ${list.size} servers (concurrency=16)"
                )
            )
            val semaphore = Semaphore(16)
            val reachable = AtomicInteger(0)

            val tcpList = list.filterNot { LatencyTester.isQuicOrUdpOnly(it) }
            val quicList = list.filter { LatencyTester.isQuicOrUdpOnly(it) }

            tcpList.map { cfg ->
                async {
                    semaphore.withPermit {
                        val ping = LatencyTester.measureEffectiveLatency(cfg, 1400)
                        dao.updateLatency(cfg.id, ping)
                        if (ping != null) reachable.incrementAndGet()
                    }
                }
            }.awaitAll()

            if (quicList.isNotEmpty()) {
                if (!isTunnelActive()) {
                    val currentSettings = prefsRepo.settingsFlow.first()
                    val quicResults = LatencyTester.measureBatchRealUrlTest(
                        context = getApplication(),
                        configs = quicList.take(36),
                        settings = currentSettings
                    )
                    quicResults.forEach { (id, ping) ->
                        dao.updateLatency(id, ping)
                        if (ping != null) reachable.incrementAndGet()
                    }
                } else {
                    quicList.map { cfg ->
                        async {
                            semaphore.withPermit {
                                val ping = LatencyTester.measureTcpLatency(cfg.serverHost, cfg.serverPort, 1400)
                                dao.updateLatency(cfg.id, ping)
                                if (ping != null) reachable.incrementAndGet()
                            }
                        }
                    }.awaitAll()
                }
            }

            val reachableCount = reachable.get()
            _isTestingLatency.value = false
            val updated = dao.getAllConfigsOnce().filterNot { ManagedFeedSync.isManagedConfig(it) }
            val fastest = updated
                .filter { it.latencyMs != null }
                .sortedWith(
                    compareBy<VpnConfigEntity> { it.latencyMs ?: Int.MAX_VALUE }
                        .thenByDescending { ConfigParserAndValidator.securityScore(it) }
                )
                .firstOrNull()
            if (fastest != null) {
                val currentSelectedId = prefsRepo.settingsFlow.first().selectedConfigId
                val currentSelected = updated.firstOrNull { it.id == currentSelectedId }
                if (currentSelected == null || currentSelected.latencyMs == null) {
                    prefsRepo.setSelectedConfigId(fastest.id)
                }
            }
            _statusBanner.value = msg(
                "تست پینگ کامل شد: $reachableCount از ${list.size} سرور در دسترس است.",
                "Ping test finished: $reachableCount of ${list.size} servers reachable."
            )
            vpnStateManager.i("Ping", "Finished ping test: $reachableCount/${list.size} reachable.")
        }
    }

    fun testHttp204Connectivity() {
        viewModelScope.launch {
            vpnStateManager.d(
                "Ping",
                msg(
                    "بررسی کیفیت واقعی تونل با generate_204…",
                    "Checking live tunnel quality via generate_204…"
                )
            )
            val ms = LatencyTester.measureHttp204Latency(vpnStateManager.activeSocksProbePort)
            _http204LatencyMs.value = ms
            if (ms != null) {
                vpnStateManager.i(
                    "Ping",
                    msg("تست کیفیت HTTP 204 موفق: ${ms}ms", "HTTP 204 quality check OK: ${ms}ms")
                )
            } else {
                vpnStateManager.w(
                    "Ping",
                    msg("تست HTTP 204 ناموفق بود.", "HTTP 204 quality check failed.")
                )
            }
        }
    }

    fun testAllRealUrlTests() {
        if (_isRealUrlTesting.value || _isTestingLatency.value) return
        if (isTunnelActive()) {
            viewModelScope.launch {
                _isRealUrlTesting.value = true
                val liveMs = LatencyTester.measureHttp204Latency(vpnStateManager.activeSocksProbePort)
                _http204LatencyMs.value = liveMs
                _isRealUrlTesting.value = false
                _statusBanner.value = if (liveMs != null) {
                    msg(
                        "تونل فعال با موفقیت تست شد (HTTP 204: ${liveMs}ms). برای تست دسته‌ای همه سرورها ابتدا VPN را قطع کنید.",
                        "Active tunnel verified (HTTP 204: ${liveMs}ms). Disconnect VPN first to batch URL-test all servers."
                    )
                } else {
                    msg(
                        "تست واقعی تونل فعال ناموفق بود. برای تست دسته‌ای سرورها VPN را قطع کنید.",
                        "Active tunnel check failed. Disconnect VPN first to batch URL-test servers."
                    )
                }
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _isRealUrlTesting.value = true
            val all = dao.getAllConfigsOnce().filterNot { ManagedFeedSync.isManagedConfig(it) }
            val sorted = all.sortedWith(
                compareByDescending<VpnConfigEntity> { ConfigParserAndValidator.securityScore(it) }
                    .thenBy { it.latencyMs ?: Int.MAX_VALUE }
            )
            val candidates = linkedSetOf<VpnConfigEntity>().apply {
                addAll(sorted.filter { it.protocol == "VLESS" && it.security == "REALITY" }.take(6))
                addAll(sorted.filter { it.protocol == "TUIC" }.take(5))
                addAll(sorted.filter { it.protocol == "HYSTERIA2" }.take(4))
                addAll(sorted.filter { it.protocol == "SINGBOX_JSON" }.take(6))
                addAll(sorted.filter { it.protocol == "VLESS" || it.protocol == "TROJAN" }.take(5))
                for (cfg in sorted) {
                    if (size >= 24) break
                    add(cfg)
                }
            }.toList()

            _statusBanner.value = msg(
                "در حال تست واقعی (HTTP 204) روی ${candidates.size} کانفیگ منتخب با هسته sing-box…",
                "Running real HTTP 204 URL-test on ${candidates.size} selected servers via sing-box…"
            )
            vpnStateManager.i("URLTest", "Starting batch real URL-test for ${candidates.size} configs")

            val currentSettings = prefsRepo.settingsFlow.first()
            val results = LatencyTester.measureBatchRealUrlTest(
                context = getApplication(),
                configs = candidates,
                settings = currentSettings
            )
            var passed = 0
            results.forEach { (id, ping) ->
                dao.updateLatency(id, ping)
                if (ping != null) passed++
            }

            val updated = dao.getAllConfigsOnce()
            val best = updated
                .filter { it.id in results.keys && results[it.id] != null }
                .minByOrNull { it.latencyMs ?: Int.MAX_VALUE }
            if (best != null) {
                prefsRepo.setSelectedConfigId(best.id)
            }

            _isRealUrlTesting.value = false
            _statusBanner.value = msg(
                "تست واقعی (204) کامل شد: $passed از ${candidates.size} سرور اینترنت واقعی را باز کردند" +
                    (best?.let { " • بهترین: ${it.name} (${it.latencyMs}ms)" } ?: "."),
                "Real URL-test finished: $passed of ${candidates.size} servers passed live 204 check" +
                    (best?.let { " • Best: ${it.name} (${it.latencyMs}ms)" } ?: ".")
            )
            vpnStateManager.i("URLTest", "Real URL-test completed: $passed/${candidates.size} passed.")
        }
    }

    fun updateIranRuleSets(showBanner: Boolean = true) {
        if (_isUpdatingRules.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isUpdatingRules.value = true
            val updated = ruleSetManager.downloadOrUpdateIranRules { line ->
                vpnStateManager.i("Rules", line)
            }
            _ruleSetStatus.value = updated
            _isUpdatingRules.value = false
            if (showBanner) {
                _statusBanner.value = if (updated.isReady) {
                    msg(
                        "قوانین باینری ایران به‌روزرسانی شد (geoip: ${updated.geoipSizeKb} KB، geosite: ${updated.geositeSizeKb} KB).",
                        "Iran binary rule-sets updated (geoip: ${updated.geoipSizeKb} KB, geosite: ${updated.geositeSizeKb} KB)."
                    )
                } else {
                    msg(
                        "دانلود قوانین .srs ناموفق بود (قوانین داخلی همچنان فعال هستند).",
                        "Could not download .srs rule-sets (built-in Iran bypass rules remain active)."
                    )
                }
            }
        }
    }

    fun scanCloudflareIps() {
        if (_isScanningCf.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isScanningCf.value = true
            _cfScanResults.value = emptyList()
            _cfScanProgress.value = 0 to 24
            vpnStateManager.i("CFScan", msg("شروع اسکن آی‌پی تمیز کلودفلر…", "Starting Cloudflare clean IP scan…"))

            val found = CloudflareIpScanner.scanCleanIps(
                sampleCount = 24,
                timeoutMs = 2000
            ) { done, total ->
                _cfScanProgress.value = done to total
            }
            _cfScanResults.value = found
            _isScanningCf.value = false
            vpnStateManager.i(
                "CFScan",
                msg(
                    "اسکن کلودفلر پایان یافت: ${found.size} آی‌پی سالم یافت شد.",
                    "Cloudflare scan finished: ${found.size} reachable IPs found."
                )
            )
        }
    }

    fun applyCloudflareCleanIp(ip: String) {
        val clean = ip.trim()
        viewModelScope.launch {
            prefsRepo.setCloudflareCleanIp(clean)
            vpnStateManager.i(
                "AntiDPI",
                if (clean.isEmpty()) {
                    msg("آی‌پی جایگزین کلودفلر پاک شد.", "Cloudflare clean IP override cleared.")
                } else {
                    msg("آی‌پی تمیز کلودفلر روی $clean تنظیم شد.", "Cloudflare clean IP set to $clean.")
                }
            )
        }
    }

    fun generateFreeWarpConfig() {
        if (_isGeneratingWarp.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isGeneratingWarp.value = true
            vpnStateManager.i("WARP", msg("در حال ثبت کلید و پروفایل رایگان Cloudflare WARP…", "Registering free Cloudflare WARP profile…"))

            val result = WarpGenerator.registerFreeWarpProfile(
                socksPort = vpnStateManager.activeSocksProbePort
            )
            result.onSuccess { warp ->
                val check = ConfigParserAndValidator.checkConfig(warp.uri, "Cloudflare WARP")
                if (check.isValid && check.config != null) {
                    val insertedId = dao.insertConfig(check.config)
                    prefsRepo.setWarpChainConfigId(insertedId)
                    vpnStateManager.i("WARP", "Generated free WARP profile (${warp.endpoint})")
                    _statusBanner.value = msg(
                        "پروفایل رایگان Cloudflare WARP ساخته و ذخیره شد (${warp.endpoint}).",
                        "Free Cloudflare WARP profile generated and saved (${warp.endpoint})."
                    )
                } else {
                    vpnStateManager.w("WARP", "Generated WARP config validation failed: ${check.reason}")
                }
            }.onFailure { err ->
                val errMsg = err.localizedMessage ?: "Failed"
                vpnStateManager.w("WARP", msg("خطا در ساخت WARP: $errMsg", "WARP generation failed: $errMsg"))
                _statusBanner.value = msg(
                    "ساخت پروفایل WARP ناموفق بود ($errMsg). اگر کلودفلر روی این نت محدود است ابتدا با یک کانفیگ وصل شوید و دوباره امتحان کنید.",
                    "WARP registration failed ($errMsg). If Cloudflare is blocked on this ISP, connect a config first and retry."
                )
            }
            _isGeneratingWarp.value = false
        }
    }

    fun setFragmentProfile(profile: FragmentProfile) {
        viewModelScope.launch {
            prefsRepo.setFragmentProfile(profile)
            vpnStateManager.i(
                "AntiDPI",
                msg(
                    "پروفایل TLS Fragment تغییر یافت: ${profile.name}",
                    "TLS Fragment profile set to ${profile.name}"
                )
            )
        }
    }

    fun setUseIranRuleSets(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setUseIranRuleSets(enabled)
        }
    }

    fun setWarpChainEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setWarpChainEnabled(enabled)
        }
    }

    fun setWarpChainConfigId(id: Long?) {
        viewModelScope.launch {
            prefsRepo.setWarpChainConfigId(id)
        }
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    fun setKillSwitch(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setKillSwitch(enabled)
            vpnStateManager.addLog(
                msg(
                    "Kill Switch ${if (enabled) "فعال" else "غیرفعال"} شد.",
                    "Kill Switch ${if (enabled) "enabled" else "disabled"}."
                )
            )
        }
    }

    fun setKillSwitchOnPublicWifi(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setKillSwitchOnPublicWifi(enabled)
        }
    }

    fun setKillSwitchNotify(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setKillSwitchNotify(enabled)
        }
    }

    fun setKillSwitchAutoReconnect(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setKillSwitchAutoReconnect(enabled)
        }
    }

    fun setKillSwitchOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setKillSwitchOnBoot(enabled)
        }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        viewModelScope.launch {
            prefsRepo.setSplitTunnelMode(mode)
            val lang = appContainer.currentLanguage
            vpnStateManager.addLog(
                msg(
                    "حالت تونل اختصاصی: ${mode.title(lang)}",
                    "Split tunnel mode: ${mode.title(lang)}"
                )
            )
        }
    }

    fun toggleAppInSplitTunnel(packageName: String) {
        viewModelScope.launch {
            prefsRepo.togglePackageSelection(packageName)
        }
    }

    fun clearSelectedApps() {
        viewModelScope.launch {
            prefsRepo.setSelectedPackages(emptySet())
        }
    }

    fun setDnsServer(dns: String) {
        val clean = dns.trim()
        val isValidDns = clean.isNotEmpty() && !clean.any { it.isWhitespace() } && (
            clean.startsWith("https://", ignoreCase = true) ||
                clean.matches(Regex("^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$")) ||
                (clean.contains(':') && clean.all { it in "0123456789abcdefABCDEF:" })
            )
        if (!isValidDns) {
            vpnStateManager.w(
                "DNS",
                msg("آدرس DNS واردشده نامعتبر است: $clean", "Invalid DNS address: $clean")
            )
            return
        }
        viewModelScope.launch {
            prefsRepo.setDnsServer(clean)
            vpnStateManager.addLog(
                msg(
                    "DNS امن به $clean تغییر یافت.",
                    "Secure DNS updated to $clean."
                )
            )
        }
    }

    fun setRoutingMode(mode: RoutingMode) {
        viewModelScope.launch {
            prefsRepo.setRoutingMode(mode)
        }
    }

    fun setAutoUpdate(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAutoUpdate(enabled)
        }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setDarkTheme(enabled)
        }
    }

    fun setLanguage(language: AppLanguage) {
        appContainer.currentLanguage = language
        vpnStateManager.language = language
        _statusBanner.value = null
        _proxyStatusBanner.value = null
        _updateStatusMessage.value = null
        _managedSyncStatus.value = null
        viewModelScope.launch {
            prefsRepo.setLanguage(language)
            val state = connectionState.value
            com.example.widget.SeparWidgetProvider.updateAllWidgets(
                appContainer,
                state.status,
                state.activeConfig?.name,
                language
            )
            NorixTileService.requestUpdate(appContainer)
        }
    }

    fun clearLogs() {
        vpnStateManager.clearLogs()
    }

    // --- In-App Update Checker ---

    fun setUpdateManifestUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch {
                prefsRepo.setUpdateManifestUrl("")
                prefsRepo.setSkippedUpdateVersionCode(0)
                _availableUpdate.value = null
                _updateStatusMessage.value = null
            }
            return
        }
        val normalized = AppUpdateChecker.normalizeManifestUrl(trimmed)
        if (AppUpdateChecker.buildManifestCandidates(normalized).isEmpty()) {
            _updateStatusMessage.value = msg(
                "لینک version.json باید یک آدرس معتبر https:// باشد.",
                "version.json URL must be a valid https:// address."
            )
            return
        }
        viewModelScope.launch {
            prefsRepo.setUpdateManifestUrl(normalized)
            prefsRepo.setSkippedUpdateVersionCode(0)
            checkForAppUpdates(manual = true, overrideUrl = normalized)
        }
    }

    fun checkForAppUpdates(manual: Boolean = true, overrideUrl: String? = null) {
        if (_isCheckingUpdate.value) return
        viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = prefsRepo.settingsFlow.first()
            val targetUrl = overrideUrl?.let { AppUpdateChecker.normalizeManifestUrl(it) }
                ?: currentSettings.updateManifestUrl
            if (targetUrl.isBlank()) {
                if (manual) {
                    _updateStatusMessage.value = msg(
                        "ابتدا لینک version.json گیت‌هاب یا jsDelivr را وارد و ذخیره کنید.",
                        "Enter and save your GitHub/jsDelivr version.json URL first."
                    )
                }
                return@launch
            }
            _isCheckingUpdate.value = true
            when (
                val outcome = appUpdateChecker.checkForUpdate(
                    manifestUrl = targetUrl,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentVersionName = BuildConfig.VERSION_NAME
                )
            ) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    val info = outcome.info
                    _updateStatusMessage.value = msg(
                        "نسخه جدید آماده است: v${info.versionName} (ساخت ${info.versionCode})",
                        "New version available: v${info.versionName} (Build ${info.versionCode})"
                    )
                    if (manual || info.mandatory || info.versionCode != currentSettings.skippedUpdateVersionCode) {
                        _availableUpdate.value = info
                    }
                    vpnStateManager.i("Update", "New update available: v${info.versionName} (${info.versionCode})")
                }
                is UpdateCheckOutcome.UpToDate -> {
                    _availableUpdate.value = null
                    if (manual) {
                        _updateStatusMessage.value = msg(
                            "برنامه شما به‌روز است (v${outcome.currentVersionName}).",
                            "You are on the latest version (v${outcome.currentVersionName})."
                        )
                    }
                }
                is UpdateCheckOutcome.Error -> {
                    if (manual) {
                        _updateStatusMessage.value = msg(
                            "خطا در بررسی آپدیت: ${outcome.message}",
                            "Update check failed: ${outcome.message}"
                        )
                    }
                    vpnStateManager.w("Update", "Update check failed: ${outcome.message}")
                }
            }
            _isCheckingUpdate.value = false
        }
    }

    fun dismissUpdateDialog() {
        _availableUpdate.value = null
    }

    fun skipAvailableUpdate() {
        val code = _availableUpdate.value?.versionCode ?: return
        _availableUpdate.value = null
        viewModelScope.launch {
            prefsRepo.setSkippedUpdateVersionCode(code)
        }
    }

    // --- Hidden Managed Feed (Model 1) ---

    fun setManagedFeedConfig(url: String, key: String) {
        val trimmedUrl = url.trim()
        val trimmedKey = key.trim()
        if (trimmedUrl.isEmpty()) {
            viewModelScope.launch {
                prefsRepo.setManagedFeedConfig("", "")
                managedFeedSync.clearManagedConfigs()
                reconcileSelectionAfterDeletion()
                _managedSyncStatus.value = msg(
                    "فید مخفی مدیریت‌شده پاک و غیرفعال شد.",
                    "Hidden managed feed cleared and disabled."
                )
            }
            return
        }
        if (!ManagedFeedSync.isSafeHttpsUrl(trimmedUrl)) {
            _managedSyncStatus.value = msg(
                "لینک فید مدیریت‌شده باید یک آدرس معتبر https:// باشد.",
                "Managed feed URL must be a valid https:// address."
            )
            return
        }
        viewModelScope.launch {
            prefsRepo.setManagedFeedConfig(trimmedUrl, trimmedKey)
            syncManagedFeed(manual = true)
        }
    }

    fun syncManagedFeed(manual: Boolean = true) {
        if (_isSyncingManagedFeed.value) return
        viewModelScope.launch(Dispatchers.IO) {
            syncManagedFeedInternal(manual)
        }
    }

    private suspend fun syncManagedFeedInternal(manual: Boolean) {
        if (_isSyncingManagedFeed.value) return
        val currentSettings = prefsRepo.settingsFlow.first()
        _isSyncingManagedFeed.value = true
        try {
            when (
                val outcome = managedFeedSync.syncManagedFeed(
                    configuredUrl = currentSettings.managedFeedUrl,
                    configuredKey = currentSettings.managedFeedKey
                )
            ) {
                is ManagedSyncOutcome.NotConfigured -> {
                    if (manual) {
                        _managedSyncStatus.value = msg(
                            "ابتدا لینک managed_configs.json را وارد و ذخیره کنید.",
                            "Enter and save your managed_configs.json URL first."
                        )
                    }
                }
                is ManagedSyncOutcome.Synced -> {
                    vpnStateManager.i(
                        "ManagedCore",
                        msg(
                            "${outcome.count} سرور مخفی در لایه زیرین همگام‌سازی شد.",
                            "Synced ${outcome.count} protected servers in underlying layer."
                        )
                    )
                    if (manual) {
                        _managedSyncStatus.value = msg(
                            "${outcome.count} سرور محافظت‌شده در لایه زیرین ذخیره شد (مخفی از لیست کاربران).",
                            "Synced ${outcome.count} protected servers in underlying layer (hidden from public server list)."
                        )
                    }
                }
                is ManagedSyncOutcome.Error -> {
                    if (manual) {
                        _managedSyncStatus.value = msg(
                            "خطا در همگام‌سازی فید مخفی: ${outcome.reason}",
                            "Managed feed sync error: ${outcome.reason}"
                        )
                    }
                }
            }
        } finally {
            _isSyncingManagedFeed.value = false
        }
    }

    // --- Telegram MTProto / SOCKS Proxies (Separate Section) ---

    fun fetchAllProxies() {
        if (_isFetchingProxies.value) return
        viewModelScope.launch {
            _isFetchingProxies.value = true
            _proxyStatusBanner.value = msg(
                "در حال دریافت پروکسی‌های امن تلگرام (بدون نیاز به VPN)…",
                "Fetching secure Telegram proxies (no VPN required)…"
            )
            val summary = proxyFetcher.fetchEnabledProxySources { log ->
                vpnStateManager.addLog(log)
            }
            _isFetchingProxies.value = false
            _proxyStatusBanner.value = if (summary.totalAdded > 0) {
                msg(
                    "${summary.totalAdded} پروکسی تلگرام از ${summary.succeededSources} منبع دریافت شد.",
                    "Loaded ${summary.totalAdded} Telegram proxies from ${summary.succeededSources} sources."
                )
            } else {
                val sampleErr = dao.getProxySourcesOnce().firstOrNull { !it.lastError.isNullOrBlank() }?.lastError
                sampleErr ?: msg(
                    "پروکسی جدیدی دریافت نشد.",
                    "No new proxies were fetched."
                )
            }
            if (dao.getAllProxiesOnce().isNotEmpty()) {
                testAllProxyLatencies()
            }
        }
    }

    fun refreshSingleProxySource(source: ProxySourceEntity) {
        if (_updatingProxySourceIds.value.contains(source.id)) return
        viewModelScope.launch {
            _updatingProxySourceIds.value = _updatingProxySourceIds.value + source.id
            val added = proxyFetcher.fetchSingleProxySource(source) { log ->
                vpnStateManager.addLog(log)
            }
            _updatingProxySourceIds.value = _updatingProxySourceIds.value - source.id
            _proxyStatusBanner.value = if (added >= 0) {
                msg("${source.name}: $added پروکسی دریافت شد.", "${source.name}: $added proxies loaded.")
            } else {
                msg("خطا در دریافت پروکسی از ${source.name}", "Failed to fetch proxies from ${source.name}")
            }
        }
    }

    fun toggleProxySourceEnabled(source: ProxySourceEntity) {
        viewModelScope.launch {
            dao.updateProxySource(source.copy(isEnabled = !source.isEnabled))
        }
    }

    fun deleteProxySource(source: ProxySourceEntity) {
        viewModelScope.launch {
            dao.deleteProxySourceById(source.id)
            val stillInUse = dao.getProxySourcesOnce().any { it.name == source.name }
            if (!stillInUse) {
                dao.deleteProxiesBySource(source.name)
            }
        }
    }

    fun deleteProxy(proxy: TelegramProxyEntity) {
        viewModelScope.launch {
            dao.deleteProxyById(proxy.id)
        }
    }

    fun addProxyInput(name: String, rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        viewModelScope.launch {
            if (SubscriptionFetcher.isPrivateTelegramLink(trimmed)) {
                _proxyStatusBanner.value = msg(
                    "لینک‌های خصوصی t.me/c/... قابل دریافت نیستند.",
                    "Private t.me/c/... links cannot be fetched publicly."
                )
                return@launch
            }
            val directProxies = TelegramProxyFetcher.parseProxiesFromText(trimmed, name.ifBlank { msg("دستی", "Manual") })
            if (directProxies.isNotEmpty()) {
                dao.insertProxies(directProxies)
                _proxyStatusBanner.value = msg(
                    "${directProxies.size} پروکسی تلگرام اضافه شد.",
                    "Added ${directProxies.size} Telegram proxies."
                )
                return@launch
            }

            if (SubscriptionFetcher.isSubscriptionSourceInput(trimmed)) {
                val normalized = SubscriptionFetcher.normalizeSubscriptionUrl(trimmed)
                val existing = dao.getProxySourcesOnce()
                val duplicate = existing.firstOrNull {
                    SubscriptionFetcher.normalizeSubscriptionUrl(it.url).equals(normalized, ignoreCase = true)
                }
                if (duplicate != null) {
                    val target = if (!duplicate.isEnabled) {
                        duplicate.copy(isEnabled = true).also { dao.updateProxySource(it) }
                    } else {
                        duplicate
                    }
                    _proxyStatusBanner.value = msg(
                        "این منبع پروکسی از قبل وجود دارد («${target.name}»)؛ در حال به‌روزرسانی…",
                        "Proxy source already exists (\"${target.name}\"); refreshing…"
                    )
                    refreshSingleProxySource(target)
                    return@launch
                }

                val baseLabel = name.trim().ifBlank { if (trimmed.startsWith("@")) trimmed else msg("منبع پروکسی", "Proxy Source") }
                val existingNames = existing.map { it.name.lowercase() }.toSet()
                var label = baseLabel
                var suffix = 2
                while (label.lowercase() in existingNames) {
                    label = "$baseLabel ($suffix)"
                    suffix++
                }
                val id = dao.insertProxySource(
                    ProxySourceEntity(
                        name = label,
                        url = normalized,
                        description = msg("منبع اضافه‌شده توسط کاربر", "User-added proxy source"),
                        isEnabled = true
                    )
                )
                val created = dao.getProxySourcesOnce().firstOrNull { it.id == id }
                if (created != null) {
                    refreshSingleProxySource(created)
                }
            } else {
                _proxyStatusBanner.value = msg(
                    "لینک پروکسی (tg://proxy?...)، لینک ساب یا آیدی کانال عمومی (@channel) وارد کنید.",
                    "Enter a proxy link (tg://proxy?...), feed URL, or public @channel handle."
                )
            }
        }
    }

    fun testSingleProxyLatency(proxy: TelegramProxyEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val ping = LatencyTester.measureTcpLatency(proxy.server, proxy.port, 2000)
            dao.updateProxyLatency(proxy.id, ping)
        }
    }

    fun testAllProxyLatencies() {
        if (_isTestingProxyLatency.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingProxyLatency.value = true
            val list = dao.getAllProxiesOnce()
            val semaphore = Semaphore(8)
            val reachable = AtomicInteger(0)
            list.map { item ->
                async {
                    semaphore.withPermit {
                        val ping = LatencyTester.measureTcpLatency(item.server, item.port, 1800)
                        dao.updateProxyLatency(item.id, ping)
                        if (ping != null) reachable.incrementAndGet()
                    }
                }
            }.awaitAll()
            val reachableCount = reachable.get()
            _isTestingProxyLatency.value = false
            _proxyStatusBanner.value = msg(
                "تست پینگ پروکسی‌ها کامل شد: $reachableCount از ${list.size} پروکسی در دسترس است.",
                "Proxy ping finished: $reachableCount of ${list.size} proxies reachable."
            )
        }
    }

    fun dismissProxyBanner() {
        _proxyStatusBanner.value = null
    }
}

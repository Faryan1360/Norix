package com.example.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.SeparApplication
import com.example.data.local.AppLanguage
import com.example.data.local.FragmentProfile
import com.example.data.local.SplitTunnelMode
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.domain.ConfigParserAndValidator
import com.example.domain.LatencyTester
import com.example.ui.util.withAppLanguage
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

class SeparVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.example.vpn.ACTION_START"
        const val ACTION_STOP = "com.example.vpn.ACTION_STOP"
        const val EXTRA_CONFIG_ID = "extra_config_id"
        const val CHANNEL_ID = "separ_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_AUTO_FAILOVER_BACKUPS = 6

        fun startTunnel(context: Context, configId: Long): Boolean {
            val intent = Intent(context, SeparVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CONFIG_ID, configId)
            }
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.isSuccess
        }

        fun stopTunnel(context: Context): Boolean {
            val intent = Intent(context, SeparVpnService::class.java).apply {
                action = ACTION_STOP
            }
            return runCatching {
                context.startService(intent)
            }.isSuccess
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tunnelMutex = Mutex()
    private val connectionGeneration = AtomicLong(0L)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var commandServer: CommandServer? = null
    private var connectJob: Job? = null
    private var statsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeDefaultNetwork: Network? = null

    @Volatile
    private var lastDefaultInterfaceName: String? = null

    private data class DnsCacheEntry(
        val ips: List<String>,
        val expiresAtMs: Long
    )

    @Volatile
    private var interfaceUpdateListener: InterfaceUpdateListener? = null
    private val dnsExecutor = Executors.newFixedThreadPool(8)
    private val antiPoisonDnsCache = ConcurrentHashMap<String, DnsCacheEntry>()

    private val notificationManager: android.app.NotificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
    }
    private val openAppPendingIntent: PendingIntent by lazy {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
    private val stopVpnPendingIntent: PendingIntent by lazy {
        val stopIntent = Intent(this, SeparVpnService::class.java).apply {
            action = ACTION_STOP
        }
        PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private val appContainer by lazy { (application as SeparApplication) }

    private fun localizedCtx(): Context = this.withAppLanguage(appContainer.currentLanguage)

    private fun isPersian(): Boolean = appContainer.currentLanguage == AppLanguage.PERSIAN

    private fun tr(en: String, fa: String): String = if (isPersian()) fa else en

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnInternal(tr("Disconnected by user", "قطع اتصال توسط کاربر"))
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val configId = intent.getLongExtra(EXTRA_CONFIG_ID, -1L)
                val gen = connectionGeneration.incrementAndGet()
                val lctx = localizedCtx()
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(
                        title = lctx.getString(R.string.notif_title_active),
                        content = lctx.getString(R.string.status_connecting),
                        stopLabel = lctx.getString(R.string.notif_action_stop)
                    )
                )
                connectJob?.cancel()
                connectJob = serviceScope.launch {
                    establishTunnel(configId, emptySet(), gen)
                }
            }
            else -> {
                // System restarted START_STICKY service with null intent after process kill
                val gen = connectionGeneration.incrementAndGet()
                val lctx = localizedCtx()
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(
                        title = lctx.getString(R.string.notif_title_active),
                        content = lctx.getString(R.string.status_connecting),
                        stopLabel = lctx.getString(R.string.notif_action_stop)
                    )
                )
                connectJob?.cancel()
                connectJob = serviceScope.launch {
                    val settings = appContainer.preferencesRepository.settingsFlow.first()
                    if (connectionGeneration.get() != gen) return@launch
                    val configId = settings.selectedConfigId
                    if (settings.killSwitchEnabled && configId != null && prepare(this@SeparVpnService) == null) {
                        establishTunnel(configId, emptySet(), gen)
                    } else if (connectionGeneration.get() == gen) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun ensureLibboxSetup() {
        LibboxInitializer.ensureInitialized(this)
    }

    private fun allocateLocalPort(): Int {
        return runCatching {
            ServerSocket(0).use { it.localPort }
        }.getOrDefault(0)
    }

    private suspend fun establishTunnel(
        configId: Long,
        attemptedConfigIds: Set<Long> = emptySet(),
        gen: Long = connectionGeneration.get()
    ) {
        if (connectionGeneration.get() != gen) return
        val stateManager = appContainer.vpnStateManager
        val dao = appContainer.database.vpnDao()
        val settings = appContainer.preferencesRepository.settingsFlow.first()
        if (connectionGeneration.get() != gen) return
        appContainer.currentLanguage = settings.language
        stateManager.language = settings.language
        val lctx = this.withAppLanguage(settings.language)

        val config = if (configId > 0) dao.getConfigById(configId) else null
        if (config == null) {
            if (connectionGeneration.get() == gen) {
                stateManager.setError(lctx.getString(R.string.err_no_valid_config))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        val validation = ConfigParserAndValidator.checkConfig(config.rawUri, config.sourceName)
        if (!validation.isValid) {
            if (connectionGeneration.get() == gen) {
                stateManager.setError(
                    tr("Validation failed: ${validation.reason}", "اعتبارسنجی ناموفق: ${validation.reason}")
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        if (connectionGeneration.get() != gen) return
        stateManager.setConnecting(config, settings.killSwitchEnabled)

        tunnelMutex.withLock {
            if (connectionGeneration.get() != gen) return
            closeTunnelResourcesLocked()
        }

        val probePort = allocateLocalPort()

        val ruleStatus = appContainer.ruleSetManager.getStatus()
        val warpConfig = if (settings.warpChainEnabled) {
            settings.warpChainConfigId?.let { dao.getConfigById(it) }
                ?: dao.getAllConfigsOnce().firstOrNull {
                    it.id != config.id && (
                        it.protocol.equals("WIREGUARD", ignoreCase = true) ||
                            (it.protocol.equals("SINGBOX_JSON", ignoreCase = true) &&
                                it.transport.equals("WIREGUARD", ignoreCase = true))
                        )
                }
        } else {
            null
        }

        try {
            ensureLibboxSetup()
            var effectiveRuleStatus = ruleStatus
            var singBoxConfigJson = SingBoxConfigBuilder.buildConfig(
                config = config,
                settings = settings,
                socksProbePort = probePort,
                geoipRuleSetPath = effectiveRuleStatus.geoipPath,
                geositeRuleSetPath = effectiveRuleStatus.geositePath,
                warpChainConfig = warpConfig
            )
            var checkResult = runCatching { Libbox.checkConfig(singBoxConfigJson) }
            if (checkResult.isFailure && effectiveRuleStatus.isReady) {
                stateManager.w(
                    "Rules",
                    tr(
                        "Purging incompatible Iran .srs rule-set cache and retrying with built-in rules…",
                        "پاک‌سازی فایل قوانین ناسازگار ایران و ادامه با قوانین داخلی…"
                    )
                )
                appContainer.ruleSetManager.clearRuleSets()
                effectiveRuleStatus = appContainer.ruleSetManager.getStatus()
                singBoxConfigJson = SingBoxConfigBuilder.buildConfig(
                    config = config,
                    settings = settings,
                    socksProbePort = probePort,
                    geoipRuleSetPath = null,
                    geositeRuleSetPath = null,
                    warpChainConfig = warpConfig
                )
                checkResult = runCatching { Libbox.checkConfig(singBoxConfigJson) }
            }
            checkResult.onFailure { err ->
                throw IllegalStateException(
                    tr(
                        "Core config error: ${err.localizedMessage ?: "Invalid"}",
                        "خطای پیکربندی هسته: ${err.localizedMessage ?: "نامعتبر"}"
                    )
                )
            }

            val overrideOptions = OverrideOptions().apply {
                autoRedirect = false
            }
            val server = tunnelMutex.withLock {
                if (connectionGeneration.get() != gen) return
                val platformBridge = createPlatformBridge(config.name, settings)
                val commandHandler = createCommandHandler(gen)
                Libbox.newCommandServer(commandHandler, platformBridge).apply {
                    start()
                    startOrReloadService(singBoxConfigJson, overrideOptions)
                    commandServer = this
                }
            }

            var activeConfig: VpnConfigEntity = config
            var verifiedPing: Int? = if (probePort in 1..65535) {
                delay(75)
                if (connectionGeneration.get() != gen) return
                LatencyTester.measureSocksProxy204Latency(probePort, timeoutMs = 3600)
            } else {
                1
            }

            // If TLS Fragment or Cloudflare Clean IP is enabled and the selected server stalled,
            // retry the exact same server directly once before failing over to backups.
            if (
                verifiedPing == null &&
                probePort in 1..65535 &&
                (settings.fragmentProfile != FragmentProfile.OFF || settings.cloudflareCleanIp.isNotBlank())
            ) {
                val directSettings = settings.copy(
                    fragmentProfile = FragmentProfile.OFF,
                    cloudflareCleanIp = ""
                )
                val directJson = runCatching {
                    SingBoxConfigBuilder.buildConfig(
                        config = config,
                        settings = directSettings,
                        socksProbePort = probePort,
                        geoipRuleSetPath = effectiveRuleStatus.geoipPath,
                        geositeRuleSetPath = effectiveRuleStatus.geositePath,
                        warpChainConfig = warpConfig
                    )
                }.getOrNull()
                if (directJson != null && runCatching { Libbox.checkConfig(directJson) }.isSuccess) {
                    stateManager.w(
                        "Verify",
                        tr(
                            "${config.name} stalled with Fragment/CF IP; retrying same server directly…",
                            "سرور ${config.name} با تنظیمات Fragment/CF IP پاسخ نداد؛ تلاش مجدد مستقیم روی همین سرور…"
                        )
                    )
                    if (connectionGeneration.get() != gen) return
                    tunnelMutex.withLock {
                        if (connectionGeneration.get() != gen) return
                        server.startOrReloadService(directJson, overrideOptions)
                    }
                    delay(60)
                    if (connectionGeneration.get() != gen) return
                    val directPing = LatencyTester.measureSocksProxy204Latency(probePort, timeoutMs = 3200)
                    if (directPing != null) {
                        verifiedPing = directPing
                    }
                }
            }

            if (verifiedPing == null && probePort in 1..65535 && connectionGeneration.get() == gen) {
                dao.updateLatency(config.id, null)
                stateManager.w(
                    "Verify",
                    tr(
                        "${config.name} failed real internet traffic check (blocked/DPI). Auto-testing diverse backup servers…",
                        "سرور ${config.name} ترافیک واقعی اینترنت را عبور نداد (فیلتر یا تحریم). تست خودکار سرورهای پشتیبان آغاز شد…"
                    )
                )

                val backups = selectDiverseBackupCandidates(
                    allConfigs = dao.getAllConfigsOnce(),
                    excludedIds = attemptedConfigIds + config.id,
                    maxCount = MAX_AUTO_FAILOVER_BACKUPS
                )

                for (backup in backups) {
                    if (connectionGeneration.get() != gen) return
                    val backupCheck = ConfigParserAndValidator.checkConfig(backup.rawUri, backup.sourceName)
                    if (!backupCheck.isValid) continue

                    val nextJson = runCatching {
                        SingBoxConfigBuilder.buildConfig(
                            config = backup,
                            settings = settings,
                            socksProbePort = probePort,
                            geoipRuleSetPath = effectiveRuleStatus.geoipPath,
                            geositeRuleSetPath = effectiveRuleStatus.geositePath,
                            warpChainConfig = warpConfig
                        )
                    }.getOrNull() ?: continue
                    if (runCatching { Libbox.checkConfig(nextJson) }.isFailure) continue

                    if (connectionGeneration.get() != gen) return
                    stateManager.setConnecting(backup, settings.killSwitchEnabled)
                    stateManager.i(
                        "Verify",
                        tr(
                            "Testing live traffic through ${backup.name} (${backup.protocol})…",
                            "تست اینترنت واقعی از طریق ${backup.name} (${backup.protocol})…"
                        )
                    )

                    tunnelMutex.withLock {
                        if (connectionGeneration.get() != gen) return
                        server.startOrReloadService(nextJson, overrideOptions)
                    }
                    delay(60)
                    if (connectionGeneration.get() != gen) return
                    val backupPing = LatencyTester.measureSocksProxy204Latency(probePort, timeoutMs = 3000)
                    if (backupPing != null) {
                        dao.updateLatency(backup.id, backupPing)
                        appContainer.preferencesRepository.setSelectedConfigId(backup.id)
                        activeConfig = backup
                        verifiedPing = backupPing
                        break
                    } else {
                        dao.updateLatency(backup.id, null)
                    }
                }
            }

            if (connectionGeneration.get() != gen) return

            if (verifiedPing == null) {
                tunnelMutex.withLock {
                    if (connectionGeneration.get() == gen) {
                        closeTunnelResourcesLocked()
                    } else {
                        return
                    }
                }
                val failMsg = tr(
                    "None of the tested servers passed real internet verification on this network. Refresh subscriptions or switch protocol.",
                    "هیچ‌یک از سرورهای تست‌شده از فیلترینگ این شبکه عبور نکردند و اینترنت واقعی برقرار نشد. لطفاً منابع را به‌روزرسانی کرده یا سرور دیگری انتخاب کنید."
                )
                if (connectionGeneration.get() == gen) {
                    stateManager.setError(failMsg)
                    if (settings.killSwitchEnabled && settings.killSwitchNotify) {
                        showKillSwitchAlertNotification(failMsg)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return
            }

            if (verifiedPing > 0 && probePort in 1..65535) {
                dao.updateLatency(activeConfig.id, verifiedPing)
            }
            if (connectionGeneration.get() != gen) return
            stateManager.activeSocksProbePort = probePort
            stateManager.setConnected(activeConfig, settings.killSwitchEnabled)
            if (probePort in 1..65535) {
                serviceScope.launch {
                    val info = LatencyTester.fetchTunnelExitInfo(probePort) ?: return@launch
                    if (connectionGeneration.get() == gen &&
                        stateManager.connectionState.value.status == TunnelStatus.CONNECTED
                    ) {
                        stateManager.updateExitInfo(info.ip, info.countryCode)
                    }
                }
            }
            stateManager.i(
                "Core",
                tr(
                    "Verified live internet through ${activeConfig.protocol} (${verifiedPing}ms • DoH + anti-DPI active).",
                    "اینترنت واقعی از طریق ${activeConfig.protocol} تایید شد (${verifiedPing}ms • DoH و ضد فیلترینگ فعال)."
                )
            )

            if (settings.killSwitchEnabled && settings.killSwitchOnPublicWifi) {
                registerPublicWifiMonitor()
            }

            startNotificationAndStatsLoop(activeConfig.name, activeConfig.protocol)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (connectionGeneration.get() != gen) return
            tunnelMutex.withLock {
                if (connectionGeneration.get() == gen) {
                    closeTunnelResourcesLocked()
                } else {
                    return
                }
            }
            val errMsg = tr(
                "VPN Service Error: ${e.localizedMessage ?: "Unknown"}",
                "خطای سرویس VPN: ${e.localizedMessage ?: "نامشخص"}"
            )
            handleKillSwitchTrigger(
                configId = configId,
                reason = errMsg,
                settings = settings,
                attemptedConfigIds = attemptedConfigIds + configId,
                gen = gen
            )
        }
    }

    private fun selectDiverseBackupCandidates(
        allConfigs: List<VpnConfigEntity>,
        excludedIds: Set<Long>,
        maxCount: Int
    ): List<VpnConfigEntity> {
        val eligible = allConfigs
            .filter { it.id !in excludedIds && it.isValid }
            .sortedWith(
                compareByDescending<VpnConfigEntity> { it.latencyMs != null }
                    .thenByDescending { ConfigParserAndValidator.securityScore(it) }
                    .thenBy { it.latencyMs ?: Int.MAX_VALUE }
            )

        val picked = linkedSetOf<VpnConfigEntity>()
        val protocolOrder = listOf("VLESS", "HYSTERIA2", "TUIC", "TROJAN", "VMESS", "SHADOWSOCKS", "WIREGUARD")
        // First pass: take up to 2 per protocol for real diversity across anti-censorship transports
        for (proto in protocolOrder) {
            eligible.filter { it.protocol.equals(proto, ignoreCase = true) }
                .take(2)
                .forEach { if (picked.size < maxCount) picked.add(it) }
        }
        // Second pass: fill remaining slots by highest score/lowest latency
        for (cfg in eligible) {
            if (picked.size >= maxCount) break
            picked.add(cfg)
        }
        return picked.toList()
    }

    private fun createPlatformBridge(sessionName: String, settings: UserSettings): PlatformInterface {
        val stateManager = appContainer.vpnStateManager
        return object : PlatformInterface {
            override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

            override fun autoDetectInterfaceControl(fd: Int) {
                protect(fd)
            }

            override fun openTun(options: TunOptions): Int {
                val builder = Builder()
                    .setSession(sessionName)
                    .setMtu(options.mtu.takeIf { it > 0 } ?: 1280)

                // IPv4 addresses
                val inet4 = options.inet4Address
                var hasAddress = false
                while (inet4.hasNext()) {
                    val prefix = inet4.next()
                    builder.addAddress(prefix.address(), prefix.prefix())
                    hasAddress = true
                }
                if (!hasAddress) {
                    builder.addAddress("172.19.0.1", 30)
                }

                // IPv6 addresses (prevents carrier native IPv6 from bypassing TUN & stalling apps)
                val inet6 = options.inet6Address
                var hasInet6 = false
                while (inet6.hasNext()) {
                    val prefix = inet6.next()
                    if (runCatching { builder.addAddress(prefix.address(), prefix.prefix()) }.isSuccess) {
                        hasInet6 = true
                    }
                }
                if (!hasInet6) {
                    runCatching { builder.addAddress("fdfe:dcba:9876::1", 126) }
                }

                // Routes (route all traffic unless auto_route sets excluded/included ranges)
                val fallbackDnsIp = settings.dnsServer.trim().takeIf {
                    it.isNotBlank() && !it.startsWith("http", ignoreCase = true)
                } ?: "1.1.1.1"
                if (options.autoRoute) {
                    val dnsAddress = runCatching { options.dnsServerAddress.value }.getOrNull()
                    if (!dnsAddress.isNullOrBlank()) {
                        runCatching { builder.addDnsServer(dnsAddress) }
                            .onFailure { runCatching { builder.addDnsServer(fallbackDnsIp) } }
                    } else {
                        runCatching { builder.addDnsServer(fallbackDnsIp) }
                    }

                    val inet4Route = options.inet4RouteAddress
                    var hasRoute = false
                    while (inet4Route.hasNext()) {
                        val prefix = inet4Route.next()
                        if (runCatching { builder.addRoute(prefix.address(), prefix.prefix()) }.isSuccess) {
                            hasRoute = true
                        }
                    }
                    if (!hasRoute) {
                        runCatching { builder.addRoute("0.0.0.0", 0) }
                    }

                    val inet6Route = options.inet6RouteAddress
                    while (inet6Route.hasNext()) {
                        val prefix = inet6Route.next()
                        runCatching { builder.addRoute(prefix.address(), prefix.prefix()) }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runCatching {
                            val inet4Exclude = options.inet4RouteExcludeAddress
                            while (inet4Exclude != null && inet4Exclude.hasNext()) {
                                val prefix = inet4Exclude.next()
                                runCatching {
                                    builder.excludeRoute(
                                        android.net.IpPrefix(
                                            InetAddress.getByName(prefix.address()),
                                            prefix.prefix()
                                        )
                                    )
                                }
                            }
                        }
                        runCatching {
                            val inet6Exclude = options.inet6RouteExcludeAddress
                            while (inet6Exclude != null && inet6Exclude.hasNext()) {
                                val prefix = inet6Exclude.next()
                                runCatching {
                                    builder.excludeRoute(
                                        android.net.IpPrefix(
                                            InetAddress.getByName(prefix.address()),
                                            prefix.prefix()
                                        )
                                    )
                                }
                            }
                        }
                    }
                } else {
                    runCatching { builder.addRoute("0.0.0.0", 0) }
                    runCatching { builder.addRoute("::", 0) }
                    runCatching { builder.addDnsServer(fallbackDnsIp) }
                }

                // Apply Per-App Split Tunneling (always exclude self so proxy sockets don't loop)
                when (settings.splitTunnelMode) {
                    SplitTunnelMode.ALL -> {
                        runCatching { builder.addDisallowedApplication(packageName) }
                    }
                    SplitTunnelMode.ALLOW_LIST -> {
                        if (settings.selectedPackages.isNotEmpty()) {
                            settings.selectedPackages.forEach { pkg ->
                                if (pkg != packageName) {
                                    runCatching { builder.addAllowedApplication(pkg) }
                                }
                            }
                            stateManager.i(
                                "TUN",
                                tr(
                                    "Split tunnel (allow-list): ${settings.selectedPackages.size} apps",
                                    "تونل اختصاصی (فقط مجازها): ${settings.selectedPackages.size} برنامه"
                                )
                            )
                        } else {
                            runCatching { builder.addDisallowedApplication(packageName) }
                        }
                    }
                    SplitTunnelMode.DENY_LIST -> {
                        runCatching { builder.addDisallowedApplication(packageName) }
                        settings.selectedPackages.forEach { pkg ->
                            runCatching { builder.addDisallowedApplication(pkg) }
                        }
                        if (settings.selectedPackages.isNotEmpty()) {
                            stateManager.i(
                                "TUN",
                                tr(
                                    "Split tunnel (excluded): ${settings.selectedPackages.size} apps",
                                    "تونل اختصاصی (مستثنی): ${settings.selectedPackages.size} برنامه"
                                )
                            )
                        }
                    }
                }

                val previousVpn = vpnInterface
                val pfd = builder.establish()
                    ?: throw IllegalStateException(
                        tr(
                            "OS denied TUN interface creation.",
                            "ایجاد رابط TUN توسط سیستم‌عامل مجاز نشد."
                        )
                    )
                vpnInterface = pfd
                if (previousVpn != null && previousVpn !== pfd) {
                    runCatching { previousVpn.close() }
                }
                return pfd.fd
            }

            override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

            override fun findConnectionOwner(
                ipProtocol: Int,
                sourceAddress: String?,
                sourcePort: Int,
                destinationAddress: String?,
                destinationPort: Int
            ): ConnectionOwner {
                return ConnectionOwner()
            }

            override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
                interfaceUpdateListener = listener
                val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()

                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        antiPoisonDnsCache.clear()
                        activeDefaultNetwork = network
                        notifyDefaultInterfaceChanged(cm, network, allowReset = true)
                    }

                    override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                        activeDefaultNetwork = network
                        notifyDefaultInterfaceChanged(cm, network, linkProperties, allowReset = true)
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        activeDefaultNetwork = network
                        notifyDefaultInterfaceChanged(cm, network, capabilities = networkCapabilities, allowReset = false)
                    }

                    override fun onLost(network: Network) {
                        if (activeDefaultNetwork == network) {
                            antiPoisonDnsCache.clear()
                            activeDefaultNetwork = findFallbackPhysicalNetwork(cm, lostNetwork = network)
                            val fallbackNet = activeDefaultNetwork
                            if (fallbackNet != null) {
                                notifyDefaultInterfaceChanged(cm, fallbackNet, allowReset = true)
                            }
                        }
                    }
                }

                runCatching {
                    cm.registerNetworkCallback(request, callback)
                    defaultNetworkCallback = callback
                    // Seed immediately with active non-VPN network if available
                    val seedNet = cm.activeNetwork?.takeIf { net ->
                        val caps = cm.getNetworkCapabilities(net)
                        caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    } ?: findFallbackPhysicalNetwork(cm, lostNetwork = null)

                    if (seedNet != null) {
                        activeDefaultNetwork = seedNet
                        notifyDefaultInterfaceChanged(cm, seedNet, allowReset = false)
                    }
                }
            }

            override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
                interfaceUpdateListener = null
                lastDefaultInterfaceName = null
                val cb = defaultNetworkCallback ?: return
                val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                runCatching { cm.unregisterNetworkCallback(cb) }
                defaultNetworkCallback = null
                activeDefaultNetwork = null
            }

            override fun getInterfaces(): NetworkInterfaceIterator {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
                val collected = mutableListOf<LibboxNetworkInterface>()
                val seenNames = HashSet<String>()

                @Suppress("DEPRECATION")
                val networks = runCatching { cm.allNetworks }.getOrNull().orEmpty()
                for (net in networks) {
                    val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                    val lp = runCatching { cm.getLinkProperties(net) }.getOrNull() ?: continue
                    val ifaceName = lp.interfaceName ?: continue
                    if (ifaceName.startsWith("tun", ignoreCase = true)) continue
                    if (!seenNames.add(ifaceName)) continue

                    val idx = resolveInterfaceIndex(ifaceName)
                    val libboxIface = LibboxNetworkInterface().apply {
                        name = ifaceName
                        index = if (idx > 0) idx else 0
                        mtu = resolveInterfaceMtu(lp, ifaceName)
                        type = when {
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                            else -> Libbox.InterfaceTypeOther
                        }
                        metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                        flags = if (lp.linkAddresses.isNotEmpty()) 65 else 0
                        val addrStrings = lp.linkAddresses.mapNotNull { linkAddr ->
                            val ip = linkAddr.address?.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                            "$ip/${linkAddr.prefixLength}"
                        }
                        addresses = ListStringIterator(addrStrings)
                        val dnsStrings = lp.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }
                        dnsServer = ListStringIterator(dnsStrings)
                    }
                    collected.add(libboxIface)
                }

                return object : NetworkInterfaceIterator {
                    private var idx = 0
                    override fun hasNext(): Boolean = idx < collected.size
                    override fun next(): LibboxNetworkInterface = collected[idx++]
                }
            }

            override fun underNetworkExtension(): Boolean = false
            override fun includeAllNetworks(): Boolean = false
            override fun clearDNSCache() {}
            override fun readWIFIState(): WIFIState? = null

            override fun localDNSTransport(): LocalDNSTransport {
                return object : LocalDNSTransport {
                    // Route all direct-dns (local) queries through lookup() so ISP Payvandha
                    // poisoning (e.g. 10.10.34.*) is filtered and clean DoH/TCP fallback triggers.
                    override fun raw(): Boolean = false

                    override fun lookup(ctx: ExchangeContext?, network: String?, domain: String?) {
                        if (ctx == null || domain.isNullOrBlank()) {
                            ctx?.errorCode(-1)
                            return
                        }
                        dnsExecutor.execute {
                            try {
                                val resolvedIps = resolveAntiPoisonedDomain(domain, network)
                                if (resolvedIps.isNotEmpty()) {
                                    ctx.success(resolvedIps.joinToString("\n"))
                                } else {
                                    ctx.errorCode(-1)
                                }
                            } catch (_: Exception) {
                                ctx.errorCode(-1)
                            }
                        }
                    }

                    override fun exchange(ctx: ExchangeContext?, message: ByteArray?) {
                        ctx?.errorCode(-1)
                    }
                }
            }

            override fun systemCertificates(): StringIterator? = null
            override fun sendNotification(notification: LibboxNotification?) {}
        }
    }

    private fun resolveAntiPoisonedDomain(domain: String, networkHint: String?): List<String> {
        val wantV4 = networkHint == null || networkHint.isBlank() || networkHint.equals("ip4", ignoreCase = true)
        val wantV6 = networkHint == null || networkHint.isBlank() || networkHint.equals("ip6", ignoreCase = true)

        // Direct IP literal requires no DNS lookup
        if (domain.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || domain.contains(':')) {
            return listOf(domain)
        }

        val normalizedDomain = domain.trim().lowercase()
        val cacheKey = "${networkHint.orEmpty().lowercase()}:$normalizedDomain"
        val nowMs = System.currentTimeMillis()
        antiPoisonDnsCache[cacheKey]?.let { cached ->
            if (cached.expiresAtMs > nowMs && cached.ips.isNotEmpty()) {
                return cached.ips
            }
            antiPoisonDnsCache.remove(cacheKey)
        }

        fun cacheAndReturn(ips: List<String>): List<String> {
            if (ips.isNotEmpty()) {
                antiPoisonDnsCache[cacheKey] = DnsCacheEntry(ips, nowMs + 180_000L)
            }
            return ips
        }

        // 1. Try system DNS first, strictly filtering Iran ISP Payvandha / spoofed private IPs
        val net = activeDefaultNetwork
        val sysAddrs = runCatching {
            if (net != null) net.getAllByName(domain) else InetAddress.getAllByName(domain)
        }.getOrNull().orEmpty()

        val cleanSysIps = sysAddrs
            .filter { addr ->
                !isPoisonedOrPrivateIp(addr) &&
                    ((wantV4 && addr is Inet4Address) || (wantV6 && addr is Inet6Address))
            }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .distinct()

        if (cleanSysIps.isNotEmpty()) return cacheAndReturn(cleanSysIps)

        // 2. Fallback: Encrypted DoH JSON raced concurrently across Cloudflare & Google IPs (bypasses UDP/53 spoofing)
        if (wantV4) {
            val socketFactory = net?.socketFactory ?: SocketFactory.getDefault()
            val dohEndpoints = listOf(
                "https://1.1.1.1/dns-query",
                "https://1.0.0.1/dns-query",
                "https://8.8.8.8/resolve"
            )
            val dohIps = queryDohJsonConcurrent(dohEndpoints, domain, maxWaitMs = 1400L)
            if (dohIps.isNotEmpty()) return cacheAndReturn(dohIps)

            // 3. Second fallback: Clean DNS-over-TCP (port 53 TCP is rarely UDP-poisoned by Payvandha)
            for (tcpDns in listOf("8.8.8.8", "9.9.9.9")) {
                val tcpIps = queryDnsOverTcpA(socketFactory, tcpDns, domain)
                if (tcpIps.isNotEmpty()) return cacheAndReturn(tcpIps)
            }
        }

        return emptyList()
    }

    private fun queryDohJsonConcurrent(
        endpoints: List<String>,
        domain: String,
        maxWaitMs: Long
    ): List<String> {
        val completionService = ExecutorCompletionService<List<String>>(dnsExecutor)
        val futures = endpoints.map { ep ->
            completionService.submit(Callable { queryDohJsonA(ep, domain) })
        }
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs)
        var completed = 0
        try {
            while (completed < futures.size) {
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) break
                val finished: Future<List<String>> = completionService.poll(remainingNanos, TimeUnit.NANOSECONDS) ?: break
                completed++
                val ips = runCatching { finished.get() }.getOrNull().orEmpty()
                if (ips.isNotEmpty()) {
                    return ips
                }
            }
        } finally {
            futures.forEach { if (!it.isDone) it.cancel(true) }
        }
        return emptyList()
    }

    private fun isPoisonedOrPrivateIp(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isMulticastAddress ||
            addr.isSiteLocalAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 10.0.0.0/8 (catches Payvandha 10.10.34.34-37), 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 0.0.0.0/8
            if (b0 == 0 || b0 == 10 || b0 == 127) return true
            if (b0 == 100 && b1 in 64..127) return true
            if (b0 == 169 && b1 == 254) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
        } else if (bytes.size == 16) {
            // Reject IPv6 ULA fc00::/7
            val b0 = bytes[0].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true
        }
        return false
    }

    private fun queryDohJsonA(dohEndpointBaseUrl: String, domain: String): List<String> {
        return runCatching {
            val encoded = URLEncoder.encode(domain, "UTF-8")
            val url = URL("$dohEndpointBaseUrl?name=$encoded&type=A")
            val net = activeDefaultNetwork
            val conn = (if (net != null) net.openConnection(url) else url.openConnection()) as HttpURLConnection
            conn.connectTimeout = 1100
            conn.readTimeout = 1100
            conn.setRequestProperty("Accept", "application/dns-json")
            try {
                if (conn.responseCode != 200) return@runCatching emptyList()
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                val answers = json.optJSONArray("Answer") ?: return@runCatching emptyList()
                val out = mutableListOf<String>()
                for (i in 0 until answers.length()) {
                    val item = answers.optJSONObject(i) ?: continue
                    if (item.optInt("type") == 1) {
                        val ipStr = item.optString("data").trim()
                        val addr = runCatching { InetAddress.getByName(ipStr) }.getOrNull()
                        if (addr is Inet4Address && !isPoisonedOrPrivateIp(addr)) {
                            out.add(ipStr)
                        }
                    }
                }
                out.distinct()
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyList())
    }

    private fun queryDnsOverTcpA(socketFactory: SocketFactory, dnsServerIp: String, domain: String): List<String> {
        return runCatching {
            val packet = buildDnsAQueryPacket(domain)
            val framed = ByteArray(packet.size + 2).apply {
                this[0] = ((packet.size shr 8) and 0xFF).toByte()
                this[1] = (packet.size and 0xFF).toByte()
                System.arraycopy(packet, 0, this, 2, packet.size)
            }
            val socket = (runCatching { socketFactory.createSocket() }.getOrNull() ?: Socket())
            socket.use { s ->
                s.soTimeout = 2000
                s.connect(InetSocketAddress(dnsServerIp, 53), 1800)
                s.getOutputStream().apply {
                    write(framed)
                    flush()
                }
                val dis = DataInputStream(s.getInputStream())
                val len = dis.readUnsignedShort()
                if (len <= 12 || len > 4096) return@runCatching emptyList()
                val resp = ByteArray(len)
                dis.readFully(resp)
                parseDnsAResponse(resp)
            }
        }.getOrDefault(emptyList())
    }

    private fun buildDnsAQueryPacket(domain: String): ByteArray {
        val baos = ByteArrayOutputStream()
        // Header: ID=0x42,0x24; Flags=0x01,0x00; QD=1; AN=0; NS=0; AR=0
        baos.write(byteArrayOf(0x42, 0x24, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        domain.trim('.').split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.isNotEmpty() && bytes.size < 64) {
                baos.write(bytes.size)
                baos.write(bytes)
            }
        }
        baos.write(0x00) // root terminator
        baos.write(byteArrayOf(0x00, 0x01, 0x00, 0x01)) // QTYPE=A (1), QCLASS=IN (1)
        return baos.toByteArray()
    }

    private fun parseDnsAResponse(resp: ByteArray): List<String> {
        if (resp.size < 12) return emptyList()
        val qdCount = ((resp[4].toInt() and 0xFF) shl 8) or (resp[5].toInt() and 0xFF)
        val anCount = ((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)
        var offset = 12

        fun skipName() {
            while (offset < resp.size) {
                val len = resp[offset].toInt() and 0xFF
                if (len == 0) {
                    offset += 1
                    return
                }
                if ((len and 0xC0) == 0xC0) {
                    offset += 2
                    return
                }
                offset += 1 + len
            }
        }

        repeat(qdCount) {
            skipName()
            offset += 4
        }

        val ips = mutableListOf<String>()
        repeat(anCount) {
            if (offset + 10 > resp.size) return ips
            skipName()
            if (offset + 10 > resp.size) return ips
            val rType = ((resp[offset].toInt() and 0xFF) shl 8) or (resp[offset + 1].toInt() and 0xFF)
            val rdLength = ((resp[offset + 8].toInt() and 0xFF) shl 8) or (resp[offset + 9].toInt() and 0xFF)
            offset += 10
            if (offset + rdLength > resp.size) return ips
            if (rType == 1 && rdLength == 4) {
                val raw4 = resp.copyOfRange(offset, offset + 4)
                val addr = runCatching { InetAddress.getByAddress(raw4) }.getOrNull()
                if (addr is Inet4Address && !isPoisonedOrPrivateIp(addr)) {
                    addr.hostAddress?.let { ips.add(it) }
                }
            }
            offset += rdLength
        }
        return ips.distinct()
    }

    private fun findFallbackPhysicalNetwork(cm: ConnectivityManager, lostNetwork: Network?): Network? {
        @Suppress("DEPRECATION")
        val all = runCatching { cm.allNetworks }.getOrNull().orEmpty()
        return all.firstOrNull { net ->
            net != lostNetwork &&
                runCatching {
                    val caps = cm.getNetworkCapabilities(net)
                    caps != null &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                }.getOrDefault(false)
        }
    }

    private fun resolveInterfaceIndex(ifaceName: String): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val osIdx = runCatching { android.system.Os.if_nametoindex(ifaceName) }.getOrDefault(0)
            if (osIdx > 0) return osIdx
        }
        val sysIdx = runCatching {
            File("/sys/class/net/$ifaceName/ifindex")
                .takeIf { it.canRead() }
                ?.readText()
                ?.trim()
                ?.toIntOrNull()
        }.getOrNull()
        return sysIdx?.takeIf { it > 0 } ?: -1
    }

    private fun resolveInterfaceMtu(lp: LinkProperties, ifaceName: String): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && lp.mtu > 0) {
            return lp.mtu
        }
        val sysMtu = runCatching {
            File("/sys/class/net/$ifaceName/mtu")
                .takeIf { it.canRead() }
                ?.readText()
                ?.trim()
                ?.toIntOrNull()
        }.getOrNull()
        return sysMtu?.takeIf { it > 0 } ?: 1500
    }

    private fun notifyDefaultInterfaceChanged(
        cm: ConnectivityManager,
        network: Network,
        linkProperties: LinkProperties? = null,
        capabilities: NetworkCapabilities? = null,
        allowReset: Boolean = false
    ) {
        val listener = interfaceUpdateListener ?: return
        val lp = linkProperties ?: runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return
        val ifaceName = lp.interfaceName ?: return
        val ifaceIndex = resolveInterfaceIndex(ifaceName)
        val caps = capabilities ?: runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        val isExpensive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
        val changed = lastDefaultInterfaceName != null && lastDefaultInterfaceName != ifaceName
        lastDefaultInterfaceName = ifaceName
        runCatching {
            listener.updateDefaultInterface(ifaceName, ifaceIndex, isExpensive, false)
        }
        if (allowReset && changed) {
            runCatching { commandServer?.resetNetwork() }
        }
    }

    private class ListStringIterator(private val items: List<String>) : StringIterator {
        private var idx = 0
        override fun hasNext(): Boolean = idx < items.size
        override fun len(): Int = items.size
        override fun next(): String = items[idx++]
    }

    private fun createCommandHandler(gen: Long): CommandServerHandler {
        val stateManager = appContainer.vpnStateManager
        return object : CommandServerHandler {
            override fun serviceStop() {
                serviceScope.launch {
                    if (connectionGeneration.get() == gen) {
                        stopVpnInternal(tr("Core service stopped", "سرویس هسته متوقف شد"), expectedGen = gen)
                    }
                }
            }

            override fun serviceReload() {
                stateManager.i("sing-box", tr("Service reload requested", "درخواست بارگذاری مجدد سرویس"))
            }

            override fun getSystemProxyStatus(): SystemProxyStatus {
                return SystemProxyStatus().apply {
                    available = false
                    enabled = false
                }
            }

            override fun setSystemProxyEnabled(enabled: Boolean) {}

            override fun writeDebugMessage(message: String?) {
                if (!message.isNullOrBlank()) {
                    stateManager.d("sing-box", message.trim())
                }
            }
        }
    }

    private fun registerPublicWifiMonitor() {
        unregisterPublicWifiMonitor()
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                appContainer.vpnStateManager.addLog(
                    tr(
                        "Wi-Fi network connected • Kill Switch protection active.",
                        "اتصال به شبکه Wi-Fi شناسایی شد • محافظت Kill Switch فعال است."
                    )
                )
            }

            override fun onLost(network: Network) {
                appContainer.vpnStateManager.addLog(
                    tr(
                        "Wi-Fi network lost • Checking Kill Switch status.",
                        "شبکه Wi-Fi قطع شد • وضعیت Kill Switch بررسی می‌شود."
                    )
                )
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterPublicWifiMonitor() {
        val cb = networkCallback ?: return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(cb) }
        networkCallback = null
    }

    private suspend fun handleKillSwitchTrigger(
        configId: Long,
        reason: String,
        settings: UserSettings,
        attemptedConfigIds: Set<Long>,
        gen: Long
    ) {
        if (connectionGeneration.get() != gen) return
        val stateManager = appContainer.vpnStateManager
        if (settings.killSwitchEnabled) {
            stateManager.setError(
                tr("$reason (Kill Switch active)", "$reason (Kill Switch فعال)")
            )
            if (settings.killSwitchNotify) {
                showKillSwitchAlertNotification(reason)
            }
            if (settings.killSwitchAutoReconnect && attemptedConfigIds.size < 3) {
                val fallback = appContainer.database.vpnDao().getAllConfigsOnce()
                    .filter { it.id !in attemptedConfigIds && it.id != configId && it.isValid }
                    .sortedWith(
                        compareByDescending<VpnConfigEntity> {
                            ConfigParserAndValidator.securityScore(it)
                        }.thenBy { it.latencyMs ?: Int.MAX_VALUE }
                    )
                    .firstOrNull()
                if (fallback != null && connectionGeneration.get() == gen) {
                    stateManager.addLog(
                        tr(
                            "Auto-reconnecting to fallback server: ${fallback.name}",
                            "اتصال مجدد خودکار به سرور جایگزین: ${fallback.name}"
                        )
                    )
                    appContainer.preferencesRepository.setSelectedConfigId(fallback.id)
                    establishTunnel(fallback.id, attemptedConfigIds + configId, gen)
                    return
                }
            }
        } else {
            stateManager.setError(reason)
        }
        if (connectionGeneration.get() == gen) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun showKillSwitchAlertNotification(reason: String) {
        val lctx = localizedCtx()
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(lctx.getString(R.string.notif_ks_alert_title))
            .setContentText(reason)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID + 1, notif)
    }

    private fun startNotificationAndStatsLoop(serverName: String, protocol: String) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            val startRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
            val startTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
            var prevRx = startRx
            var prevTx = startTx
            var cachedLang = appContainer.currentLanguage
            var cachedCtx = this@SeparVpnService.withAppLanguage(cachedLang)
            var cachedTitle = cachedCtx.getString(R.string.notif_title_active)
            var cachedStopLabel = cachedCtx.getString(R.string.notif_action_stop)

            while (isActive) {
                delay(1000)
                val nowRx = TrafficStats.getTotalRxBytes().coerceAtLeast(prevRx)
                val nowTx = TrafficStats.getTotalTxBytes().coerceAtLeast(prevTx)
                val rxSpeed = (nowRx - prevRx).coerceAtLeast(0L)
                val txSpeed = (nowTx - prevTx).coerceAtLeast(0L)
                prevRx = nowRx
                prevTx = nowTx

                val totalRx = (nowRx - startRx).coerceAtLeast(0L)
                val totalTx = (nowTx - startTx).coerceAtLeast(0L)

                appContainer.vpnStateManager.updateTrafficStats(
                    rxPerSec = rxSpeed,
                    txPerSec = txSpeed,
                    totalRx = totalRx,
                    totalTx = totalTx
                )

                val currentLang = appContainer.currentLanguage
                if (currentLang != cachedLang) {
                    cachedLang = currentLang
                    cachedCtx = this@SeparVpnService.withAppLanguage(currentLang)
                    cachedTitle = cachedCtx.getString(R.string.notif_title_active)
                    cachedStopLabel = cachedCtx.getString(R.string.notif_action_stop)
                }

                val notifText = "$serverName ($protocol) • ↓${formatRate(rxSpeed)} ↑${formatRate(txSpeed)}"
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildNotification(cachedTitle, notifText, cachedStopLabel)
                )
            }
        }
    }

    private fun buildNotification(title: String, content: String, stopLabel: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                stopLabel,
                stopVpnPendingIntent
            )
            .build()
    }

    private fun closeTunnelResourcesLocked() {
        appContainer.vpnStateManager.activeSocksProbePort = 0
        antiPoisonDnsCache.clear()
        unregisterPublicWifiMonitor()
        defaultNetworkCallback?.let { cb ->
            val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(cb) }
            defaultNetworkCallback = null
        }
        statsJob?.cancel()
        runCatching { commandServer?.closeService() }
        runCatching { commandServer?.close() }
        commandServer = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    private fun stopVpnInternal(reason: String, expectedGen: Long? = null) {
        val stopGen = if (expectedGen != null) {
            if (!connectionGeneration.compareAndSet(expectedGen, expectedGen + 1)) return
            expectedGen + 1
        } else {
            connectionGeneration.incrementAndGet()
        }
        connectJob?.cancel()
        connectJob = null
        appContainer.vpnStateManager.setDisconnected(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        serviceScope.launch {
            tunnelMutex.withLock {
                if (connectionGeneration.get() == stopGen) {
                    closeTunnelResourcesLocked()
                    stopSelf()
                }
            }
        }
    }

    override fun onRevoke() {
        stopVpnInternal(
            tr(
                "VPN permission revoked by system or another app",
                "دسترسی VPN توسط سیستم یا برنامه دیگر لغو شد"
            )
        )
        super.onRevoke()
    }

    override fun onDestroy() {
        connectionGeneration.incrementAndGet()
        closeTunnelResourcesLocked()
        dnsExecutor.shutdownNow()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun formatRate(bytesPerSec: Long): String {
        return when {
            bytesPerSec < 1024 -> "${bytesPerSec}B/s"
            bytesPerSec < 1024 * 1024 -> "${bytesPerSec / 1024}KB/s"
            else -> String.format(java.util.Locale.US, "%.1fMB/s", bytesPerSec / (1024f * 1024f))
        }
    }
}

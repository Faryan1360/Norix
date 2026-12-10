package com.example.domain

import com.example.data.local.SubscriptionSourceEntity
import com.example.data.local.VpnDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

data class FetchSummary(
    val totalAdded: Int,
    val succeededSources: Int,
    val failedSources: Int
)

private data class DefaultFeedSpec(
    val name: String,
    val url: String,
    val description: String,
    val fallbacks: List<String>
)

class SubscriptionFetcher(
    private val vpnDao: VpnDao,
    private val okHttpClient: OkHttpClient = sharedOkHttpClient,
    private val socksPortProvider: () -> Int = { 0 }
) {

    companion object {
        val sharedOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 32
                        maxRequestsPerHost = 12
                    }
                )
                .connectionPool(ConnectionPool(10, 3, TimeUnit.MINUTES))
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(9, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        @Volatile
        private var cachedProxyPort: Int = -1
        @Volatile
        private var cachedProxiedClient: OkHttpClient? = null
        private val proxyClientLock = Any()

        fun sharedProxiedOkHttpClient(baseClient: OkHttpClient, socksPort: Int): OkHttpClient {
            if (baseClient === sharedOkHttpClient) {
                synchronized(proxyClientLock) {
                    val existing = cachedProxiedClient
                    if (cachedProxyPort == socksPort && existing != null) {
                        return existing
                    }
                    return baseClient.newBuilder()
                        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                        .build()
                        .also {
                            cachedProxyPort = socksPort
                            cachedProxiedClient = it
                        }
                }
            }
            return baseClient.newBuilder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                .build()
        }

        private const val TG_RSS_BRIDGE_PREFIX = "https://tg.i-c-a.su/rss/"

        private val TELEGRAM_HANDLE_REGEX = Regex("^@[A-Za-z0-9_]{3,}$")
        private val TELEGRAM_PRIVATE_REGEX = Regex(
            "^(?:https?://)?(?:t\\.me|telegram\\.me)/(?:c/|joinchat/|\\+).*$",
            RegexOption.IGNORE_CASE
        )
        private val TELEGRAM_DOMAIN_REGEX = Regex(
            "^(?:https?://)?(?:t\\.me|telegram\\.me)/(?:s/)?(?!c/|joinchat/|\\+)([A-Za-z0-9_]{3,})(?:[/?#].*)?$",
            RegexOption.IGNORE_CASE
        )

        fun isPrivateTelegramLink(input: String): Boolean {
            return TELEGRAM_PRIVATE_REGEX.matches(input.trim())
        }

        fun isSubscriptionSourceInput(input: String): Boolean {
            val trimmed = input.trim()
            if (trimmed.isEmpty() || isPrivateTelegramLink(trimmed)) return false
            return trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                TELEGRAM_HANDLE_REGEX.matches(trimmed) ||
                TELEGRAM_DOMAIN_REGEX.matches(trimmed)
        }

        fun normalizeSubscriptionUrl(input: String): String {
            val trimmed = input.trim()
            if (isPrivateTelegramLink(trimmed)) return trimmed
            if (TELEGRAM_HANDLE_REGEX.matches(trimmed)) {
                val handle = trimmed.removePrefix("@")
                return "https://t.me/s/$handle"
            }
            TELEGRAM_DOMAIN_REGEX.matchEntire(trimmed)?.let { match ->
                val handle = match.groupValues[1]
                return "https://t.me/s/$handle"
            }
            return trimmed
        }

        internal fun extractTelegramHandle(url: String): String? {
            return TELEGRAM_DOMAIN_REGEX.matchEntire(url.trim())?.groupValues?.getOrNull(1)
        }
    }

    private val fastDirectTelegramClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val fastRssBridgeClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private val defaultFeeds = listOf(
        DefaultFeedSpec(
            name = "PSG Lite (Telegram Verified)",
            url = "https://raw.githubusercontent.com/itsyebekhe/PSG/main/lite/subscriptions/xray/mix",
            description = "Health-checked & pinged feed aggregated from Telegram channels",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/itsyebekhe/PSG@main/lite/subscriptions/xray/mix"
            )
        ),
        DefaultFeedSpec(
            name = "Epodonios (Live Feed)",
            url = "https://raw.githubusercontent.com/xsyszf/Epodonios-v2ray-configs/main/Splitted-By-Protocol/vless.txt",
            description = "Auto-aggregated VLESS & Trojan feed with jsDelivr CDN mirror",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/xsyszf/Epodonios-v2ray-configs@main/Splitted-By-Protocol/vless.txt",
                "https://raw.githubusercontent.com/xsyszf/Epodonios-v2ray-configs/main/Splitted-By-Protocol/trojan.txt"
            )
        ),
        DefaultFeedSpec(
            name = "ConfigForge (Check-Host Ping)",
            url = "https://raw.githubusercontent.com/ShatakVPN/ConfigForge-V2Ray/main/configs/light.txt",
            description = "Filtered low-latency nodes verified via Check-Host probes",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/ShatakVPN/ConfigForge-V2Ray@main/configs/light.txt",
                "https://raw.githubusercontent.com/ShatakVPN/ConfigForge-V2Ray/main/configs/vless.txt"
            )
        ),
        DefaultFeedSpec(
            name = "MatinGhanbari (Hysteria2 & VLESS)",
            url = "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/hysteria2.txt",
            description = "Curated Hysteria2 & VLESS feed with 0xRadikal fallback",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/MatinGhanbari/v2ray-configs@main/subscriptions/filtered/subs/hysteria2.txt",
                "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/protocols/hysteria2.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/protocols/hysteria2.txt",
                "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/vless.txt"
            )
        ),
        DefaultFeedSpec(
            name = "@FreakConfig (Telegram)",
            url = "https://t.me/s/FreakConfig",
            description = "Telegram channel @FreakConfig • VLESS, VMess & REALITY",
            fallbacks = listOf("https://t.me/s/freakconfig")
        ),
        DefaultFeedSpec(
            name = "@oneclickvpnkeys (Telegram)",
            url = "https://t.me/s/oneclickvpnkeys",
            description = "Telegram channel @oneclickvpnkeys • VLESS, Hysteria2 & SS",
            fallbacks = listOf("https://t.me/s/oneclickvpnkey")
        ),
        DefaultFeedSpec(
            name = "V2Go (Xray Tested)",
            url = "https://raw.githubusercontent.com/Danialsamadi/v2go/main/AllConfigsSub.txt",
            description = "Configs verified with live Xray core traffic tests",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/Danialsamadi/v2go@main/AllConfigsSub.txt"
            )
        ),
        DefaultFeedSpec(
            name = "Barry-Far (15-Min Auto)",
            url = "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/Sub1.txt",
            description = "Auto-updated every 15 min • VLESS, REALITY & Trojan",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/barry-far/V2ray-Config@main/Sub1.txt",
                "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/Splitted-By-Protocol/vless.txt"
            )
        ),
        DefaultFeedSpec(
            name = "Eternity (High Speed)",
            url = "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/Eternity",
            description = "Selected low-ping nodes tested for speed and stability",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/mahdibland/V2RayAggregator@master/Eternity"
            )
        ),
        DefaultFeedSpec(
            name = "PSG Sing-Box (Mix JSON)",
            url = "https://raw.githubusercontent.com/itsyebekhe/PSG/main/lite/subscriptions/singbox/mix.json",
            description = "Verified sing-box native JSON outbounds (VLESS, Trojan, VMess, SS, Hysteria2)",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/itsyebekhe/PSG@main/lite/subscriptions/singbox/mix.json",
                "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/verified/singbox.json",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/verified/singbox.json",
                "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/singbox.json",
                "https://cdn.jsdelivr.net/gh/Au1rxx/free-vpn-subscriptions@main/output/singbox.json",
                "https://raw.githubusercontent.com/itsyebekhe/PSG/main/subscriptions/singbox/mix.json"
            )
        ),
        DefaultFeedSpec(
            name = "TUIC Curated (QUIC Fast)",
            url = "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/tuic.txt",
            description = "Low-latency QUIC/UDP TUIC v5 feeds with multi-mirror fallback",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/morpheusadam/v2ray-config@main/subs/bundles/tuic.txt",
                "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/protocol/tuic/singbox-0001.json",
                "https://cdn.jsdelivr.net/gh/Au1rxx/free-vpn-subscriptions@main/output/protocol/tuic/singbox-0001.json",
                "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/protocols/tuic.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/protocols/tuic.txt",
                "https://raw.githubusercontent.com/MohammadBahemmat/V2ray-Collector/main/servers/tuic_servers.txt",
                "https://cdn.jsdelivr.net/gh/MohammadBahemmat/V2ray-Collector@main/servers/tuic_servers.txt"
            )
        ),
        DefaultFeedSpec(
            name = "Radikal Top100 (Verified)",
            url = "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt",
            description = "Health-tested Top 100 multi-protocol feed with jsDelivr mirror",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/top100.txt",
                "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/verified/configs.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/verified/configs.txt"
            )
        ),
        DefaultFeedSpec(
            name = "WARP & WireGuard (Curated)",
            url = "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/wireguard.txt",
            description = "Cloudflare WARP & WireGuard UDP endpoints with sing-box & jsDelivr mirrors",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/morpheusadam/v2ray-config@main/subs/bundles/wireguard.txt",
                "https://raw.githubusercontent.com/Au1rxx/free-vpn-subscriptions/main/output/protocol/wireguard/singbox-0001.json",
                "https://cdn.jsdelivr.net/gh/Au1rxx/free-vpn-subscriptions@main/output/protocol/wireguard/singbox-0001.json"
            )
        )
    )

    suspend fun ensureDefaultSourcesSeeded() = withContext(Dispatchers.IO) {
        val existing = vpnDao.getSourcesOnce()
        if (existing.isEmpty()) {
            vpnDao.insertSources(
                defaultFeeds.map {
                    SubscriptionSourceEntity(
                        name = it.name,
                        url = it.url,
                        description = it.description,
                        isEnabled = true
                    )
                }
            )
            return@withContext
        }

        // Migrate legacy/404 default URLs and normalize Telegram @channel / t.me URLs
        val psgFeed = defaultFeeds[0]
        val epodoniosFeed = defaultFeeds[1]
        val matinFeed = defaultFeeds[3]
        val oneClickFeed = defaultFeeds[5]
        val v2goFeed = defaultFeeds[6]
        val barryFeed = defaultFeeds[7]
        val singBoxSpec = defaultFeeds[9]
        val tuicSpec = defaultFeeds[10]
        val legacyBrokenTuicPatterns = listOf(
            "MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/tuic",
            "MatinGhanbari/v2ray-configs@main/subscriptions/filtered/subs/tuic",
            "itsyebekhe/PSG/main/subscriptions/xray/normal/tuic",
            "itsyebekhe/PSG@main/subscriptions/xray/normal/tuic",
            "Epodonios-v2ray-configs/main/Splitted-By-Protocol/tuic",
            "Epodonios-v2ray-configs@main/Splitted-By-Protocol/tuic",
            "barry-far/V2ray-Config/main/Splitted-By-Protocol/tuic",
            "ShatakVPN/ConfigForge-V2Ray/main/configs/tuic"
        )
        val validTuicUrls = (listOf(tuicSpec.url) + tuicSpec.fallbacks).map { it.lowercase() }.toSet()
        val validPsgUrls = (listOf(psgFeed.url) + psgFeed.fallbacks).map { it.lowercase() }.toSet()
        val validEpodoniosUrls = (listOf(epodoniosFeed.url) + epodoniosFeed.fallbacks).map { it.lowercase() }.toSet()

        val workingSources = existing.toMutableList()
        var dirty = false

        workingSources.forEachIndexed { idx, src ->
            val normalizedUrl = normalizeSubscriptionUrl(src.url)
            val normalizedLower = normalizedUrl.lowercase()
            val isLegacyBrokenTuic = legacyBrokenTuicPatterns.any {
                src.url.contains(it, ignoreCase = true)
            } || (src.name == tuicSpec.name && normalizedLower !in validTuicUrls)

            val replacement = when {
                isLegacyBrokenTuic -> tuicSpec
                src.name == singBoxSpec.name && src.lastError != null -> singBoxSpec
                normalizedLower.endsWith("/oneclickvpnkey") -> oneClickFeed
                src.url.contains("MatinGhanbari/v2ray-configs", ignoreCase = true) &&
                    src.url.contains("super-sub.txt", ignoreCase = true) -> matinFeed
                src.url.contains("0xRadikal/Free-v2ray-Configs", ignoreCase = true) &&
                    src.url.contains("All_Configs_Sub", ignoreCase = true) -> psgFeed
                src.url.contains("itsyebekhe/PSG", ignoreCase = true) &&
                    !src.url.contains("singbox", ignoreCase = true) &&
                    !src.url.contains("/tuic", ignoreCase = true) &&
                    normalizedLower !in validPsgUrls -> psgFeed
                src.url.contains("Epodonios", ignoreCase = true) &&
                    !src.url.contains("tuic", ignoreCase = true) &&
                    normalizedLower !in validEpodoniosUrls -> epodoniosFeed
                src.url.contains("balochscript/free-vpn-configs", ignoreCase = true) ||
                    src.url.contains("kobabi/kobabi.github.io", ignoreCase = true) -> v2goFeed
                src.url.contains("barry-far/V2ray-Configs", ignoreCase = true) -> barryFeed
                else -> null
            }

            if (replacement != null) {
                if (src.name != replacement.name) {
                    vpnDao.deleteConfigsBySource(src.name)
                }
                val updated = src.copy(
                    name = replacement.name,
                    url = replacement.url,
                    description = replacement.description,
                    configCount = if (src.name != replacement.name) 0 else src.configCount,
                    lastError = null
                )
                vpnDao.updateSource(updated)
                workingSources[idx] = updated
                dirty = true
            } else if (normalizedUrl != src.url || (normalizedLower.contains("t.me/s/") && src.lastError != null)) {
                val updated = src.copy(url = normalizedUrl, lastError = null)
                vpnDao.updateSource(updated)
                workingSources[idx] = updated
                dirty = true
            }
        }

        // Ensure all current built-in feeds are present
        val normalizedExisting = workingSources.map { normalizeSubscriptionUrl(it.url).lowercase() }.toSet()
        val missing = defaultFeeds
            .filter { feed ->
                val allUrlsForFeed = (listOf(feed.url) + feed.fallbacks).map { it.lowercase() }.toSet()
                normalizedExisting.none { it in allUrlsForFeed }
            }
            .map {
                SubscriptionSourceEntity(
                    name = it.name,
                    url = it.url,
                    description = it.description,
                    isEnabled = true
                )
            }
        if (missing.isNotEmpty() || dirty) {
            if (missing.isNotEmpty()) {
                vpnDao.insertSources(missing)
            }
        }
    }

    suspend fun fetchEnabledSources(
        onLog: (String) -> Unit
    ): FetchSummary = withContext(Dispatchers.IO) {
        ensureDefaultSourcesSeeded()
        val sources = vpnDao.getSourcesOnce().filter { it.isEnabled }
        if (sources.isEmpty()) {
            onLog("No active subscription sources enabled.")
            return@withContext FetchSummary(0, 0, 0)
        }

        val semaphore = Semaphore(4)
        val results = coroutineScope {
            sources.map { source ->
                async {
                    semaphore.withPermit {
                        fetchSingleSource(source, onLog).first
                    }
                }
            }.awaitAll()
        }

        var addedTotal = 0
        var succeeded = 0
        var failed = 0
        results.forEach { count ->
            if (count >= 0) {
                addedTotal += count
                succeeded++
            } else {
                failed++
            }
        }

        FetchSummary(
            totalAdded = addedTotal,
            succeededSources = succeeded,
            failedSources = failed
        )
    }

    /**
     * Refreshes only enabled Telegram channel sources that have not yielded any configs yet
     * (configCount == 0 and no stored configs from that source). Intended to run automatically
     * right after a real VPN connection succeeds so blocked t.me channels load via the active tunnel.
     */
    suspend fun fetchPendingTelegramSources(
        onLog: (String) -> Unit
    ): FetchSummary = withContext(Dispatchers.IO) {
        ensureDefaultSourcesSeeded()
        val storedSourceNames = vpnDao.getAllConfigsOnce().map { it.sourceName }.toSet()
        val pendingTelegram = vpnDao.getSourcesOnce().filter { src ->
            src.isEnabled &&
                extractTelegramHandle(normalizeSubscriptionUrl(src.url)) != null &&
                src.configCount == 0 &&
                src.name !in storedSourceNames
        }
        if (pendingTelegram.isEmpty()) {
            return@withContext FetchSummary(0, 0, 0)
        }

        val semaphore = Semaphore(3)
        val results = coroutineScope {
            pendingTelegram.map { source ->
                async {
                    semaphore.withPermit {
                        fetchSingleSource(source, onLog).first
                    }
                }
            }.awaitAll()
        }

        var addedTotal = 0
        var succeeded = 0
        var failed = 0
        results.forEach { count ->
            if (count >= 0) {
                addedTotal += count
                succeeded++
            } else {
                failed++
            }
        }
        FetchSummary(addedTotal, succeeded, failed)
    }

    suspend fun fetchSingleSource(
        source: SubscriptionSourceEntity,
        onLog: (String) -> Unit
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        onLog("Fetching subscription from ${source.name}…")
        val normalizedPrimary = normalizeSubscriptionUrl(source.url)
        val candidateUrls = buildCandidateUrls(normalizedPrimary)
        var lastExceptionMsg = "Network error"

        for (candidateUrl in candidateUrls) {
            try {
                val bodyText = executeHttpGet(candidateUrl)
                val (parsedConfigs, rejected) = ConfigParserAndValidator.parseAllConfigs(
                    rawInput = bodyText,
                    sourceName = source.name
                )
                if (parsedConfigs.isEmpty()) {
                    lastExceptionMsg = if (candidateUrl.contains("t.me/", ignoreCase = true)) {
                        "No secure configs found (Telegram channel may require VPN)"
                    } else {
                        "No valid encrypted configs found"
                    }
                    continue
                }

                // Deduplicate endpoints per transport layer (tcp vs udp/quic) keeping highest security
                val deduped = parsedConfigs
                    .sortedByDescending { ConfigParserAndValidator.securityScore(it) }
                    .distinctBy { cfg ->
                        val isUdp = cfg.transport.uppercase() in setOf("QUIC", "UDP", "TUIC", "HYSTERIA2", "WIREGUARD") ||
                            cfg.protocol.uppercase() in setOf("TUIC", "HYSTERIA2", "WIREGUARD")
                        val layer = if (isUdp) "udp" else "tcp"
                        "$layer:${cfg.serverHost.lowercase()}:${cfg.serverPort}"
                    }

                val prioritized = buildList {
                    val picked = linkedSetOf<com.example.data.local.VpnConfigEntity>()
                    picked.addAll(deduped.filter { it.protocol == "VLESS" && it.security == "REALITY" }.take(14))
                    picked.addAll(deduped.filter { it.protocol == "TUIC" }.take(12))
                    picked.addAll(deduped.filter { it.protocol == "HYSTERIA2" }.take(10))
                    picked.addAll(deduped.filter {
                        it.protocol == "WIREGUARD" ||
                            (it.protocol == "SINGBOX_JSON" && it.transport.equals("WIREGUARD", ignoreCase = true))
                    }.take(10))
                    picked.addAll(deduped.filter { it.protocol == "SINGBOX_JSON" }.take(14))
                    picked.addAll(deduped.filter { (it.protocol == "VLESS" || it.protocol == "TROJAN") && it.security == "TLS" }.take(10))
                    for (item in deduped) {
                        if (picked.size >= 60) break
                        picked.add(item)
                    }
                    addAll(picked.take(60))
                }

                vpnDao.deleteConfigsBySource(source.name)
                vpnDao.insertConfigs(prioritized)

                // Preserve canonical t.me/s/ URL when temporary RSS bridge succeeded
                val persistedUrl = if (candidateUrl.startsWith(TG_RSS_BRIDGE_PREFIX, ignoreCase = true)) {
                    normalizedPrimary
                } else {
                    candidateUrl
                }
                vpnDao.updateSource(
                    source.copy(
                        url = persistedUrl,
                        lastUpdatedAt = System.currentTimeMillis(),
                        configCount = prioritized.size,
                        lastError = null
                    )
                )
                onLog("${source.name}: Saved ${prioritized.size} secure configs ($rejected filtered out).")
                return@withContext prioritized.size to rejected
            } catch (e: Exception) {
                lastExceptionMsg = e.localizedMessage ?: "Network error"
                onLog("Attempt failed for ${source.name} ($candidateUrl): $lastExceptionMsg")
            }
        }

        val storedCount = vpnDao.getAllConfigsOnce().count { it.sourceName == source.name }
        vpnDao.updateSource(
            source.copy(
                url = normalizedPrimary,
                lastUpdatedAt = System.currentTimeMillis(),
                configCount = storedCount,
                lastError = lastExceptionMsg
            )
        )
        onLog("Failed to fetch ${source.name}: $lastExceptionMsg")
        -1 to 0
    }

    private fun executeHttpGet(url: String): String {
        val isTelegram = url.contains("t.me/", ignoreCase = true) ||
            url.contains("telegram.me/", ignoreCase = true)
        val isRssBridge = url.startsWith(TG_RSS_BRIDGE_PREFIX, ignoreCase = true)
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                if (isTelegram || isRssBridge) {
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                } else {
                    "sing-box/1.13.0"
                }
            )
            .header(
                "Accept",
                when {
                    isRssBridge -> "application/rss+xml,application/xml,text/xml,*/*;q=0.8"
                    isTelegram -> "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                    else -> "*/*"
                }
            )
            .header("Accept-Language", "en-US,en;q=0.9,fa;q=0.8")
            .build()

        val socksPort = socksPortProvider()
        // If VPN is connected and source is Telegram, try active tunnel SOCKS first, else direct fallback
        if (isTelegram && socksPort in 1..65535) {
            return runCatching { executeWithClient(proxiedClient(socksPort), request) }
                .getOrElse { executeWithClient(fastDirectTelegramClient, request) }
        }

        val directClient = when {
            isRssBridge -> fastRssBridgeClient
            isTelegram && socksPort !in 1..65535 -> fastDirectTelegramClient
            else -> okHttpClient
        }
        return try {
            executeWithClient(directClient, request)
        } catch (directErr: Exception) {
            if (socksPort in 1..65535) {
                executeWithClient(proxiedClient(socksPort), request)
            } else {
                throw directErr
            }
        }
    }

    private fun executeWithClient(client: OkHttpClient, request: Request): String {
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            response.body?.string().orEmpty()
        }
    }

    private fun proxiedClient(port: Int): OkHttpClient {
        return sharedProxiedOkHttpClient(okHttpClient, port)
    }

    internal fun buildCandidateUrls(primaryUrl: String): List<String> {
        val normalized = normalizeSubscriptionUrl(primaryUrl)
        val matchedFeed = defaultFeeds.firstOrNull { spec ->
            spec.url.equals(normalized, ignoreCase = true) ||
                spec.fallbacks.any { it.equals(normalized, ignoreCase = true) }
        }

        val result = linkedSetOf<String>()
        val isTelegramChannel = extractTelegramHandle(normalized) != null
        val vpnActive = socksPortProvider() in 1..65535

        if (isTelegramChannel) {
            val tgUrls = linkedSetOf(normalized).apply {
                matchedFeed?.let { spec ->
                    add(spec.url)
                    addAll(spec.fallbacks)
                }
            }
            val rssBridges = tgUrls.mapNotNull { u ->
                extractTelegramHandle(u)?.let { handle -> "$TG_RSS_BRIDGE_PREFIX$handle?limit=30" }
            }.distinct()

            if (vpnActive) {
                result.addAll(tgUrls)
                result.addAll(rssBridges)
            } else {
                // VPN is OFF: query VPN-free RSS bridge first so @FreakConfig / @oneclickvpnkeys work cleanly
                result.addAll(rssBridges)
                result.addAll(tgUrls)
            }
            return result.toList()
        }

        result.add(normalized)
        toJsDelivrMirror(normalized)?.let { result.add(it) }
        matchedFeed?.let { spec ->
            result.add(spec.url)
            result.addAll(spec.fallbacks)
            toJsDelivrMirror(spec.url)?.let { result.add(it) }
        }
        return result.toList()
    }

    internal fun toJsDelivrMirror(url: String): String? {
        val prefix = "https://raw.githubusercontent.com/"
        if (!url.startsWith(prefix, ignoreCase = true)) return null
        val rest = url.substring(prefix.length)
        val parts = rest.split("/", limit = 4)
        if (parts.size < 4) return null
        val (owner, repo, branch, filePath) = parts
        if (owner.isBlank() || repo.isBlank() || branch.isBlank() || filePath.isBlank()) return null
        if (branch.equals("refs", ignoreCase = true)) return null
        return "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$filePath"
    }
}

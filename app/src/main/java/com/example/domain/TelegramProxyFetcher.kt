package com.example.domain

import com.example.data.local.ProxySourceEntity
import com.example.data.local.TelegramProxyEntity
import com.example.data.local.VpnDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class ProxyFetchSummary(
    val totalAdded: Int,
    val succeededSources: Int,
    val failedSources: Int
)

private data class DefaultProxyFeedSpec(
    val name: String,
    val url: String,
    val description: String,
    val fallbacks: List<String> = emptyList()
)

class TelegramProxyFetcher(
    private val vpnDao: VpnDao,
    private val okHttpClient: OkHttpClient = SubscriptionFetcher.sharedOkHttpClient,
    private val socksPortProvider: () -> Int = { 0 }
) {

    private val fastRssBridgeClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    companion object {
        private val MTPROTO_LINK_REGEX = Regex(
            """(?i)(?:tg://|https?://(?:t\.me|telegram\.me)/)(?:proxy|socks)\?[^\s<>"'`]+"""
        )

        fun parseProxiesFromText(rawBody: String, sourceName: String): List<TelegramProxyEntity> {
            val trimmed = rawBody.removePrefix("\uFEFF").trim()
            if (trimmed.isEmpty()) return emptyList()

            val results = linkedMapOf<String, TelegramProxyEntity>()

            // 1. Parse JSON feeds (e.g., 0xRadikal proxies.json, tgproxypink proxies.json)
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                parseProxiesFromJson(trimmed, sourceName).forEach { entity ->
                    val dedupKey = "${entity.proxyType}:${entity.server}:${entity.port}:${entity.secret}"
                    results.putIfAbsent(dedupKey, entity)
                }
            }

            // 2. Parse tg://proxy? / https://t.me/proxy? / tg://socks? links from plaintext, HTML, or RSS XML
            val cleaned = trimmed
                .replace("&amp;lt;", "<")
                .replace("&amp;gt;", ">")
                .replace("&amp;quot;", "\"")
                .replace("&amp;amp;", "&amp;")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
                .replace("&apos;", "'")
                .replace("<![CDATA[", "")
                .replace("]]>", "")
                .replace(Regex("(?i)<wbr\\s*/?>"), "")
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&amp;", "&")

            MTPROTO_LINK_REGEX.findAll(cleaned).forEach { match ->
                val rawLink = match.value.trim().trimEnd('.', ',', ';', ')', ']', '`', '"', '\'')
                parseSingleProxyUri(rawLink, sourceName)?.let { entity ->
                    val dedupKey = "${entity.proxyType}:${entity.server}:${entity.port}:${entity.secret}"
                    results.putIfAbsent(dedupKey, entity)
                }
            }
            return results.values.toList()
        }

        private fun parseProxiesFromJson(jsonText: String, sourceName: String): List<TelegramProxyEntity> {
            val cleanJson = jsonText.removePrefix("\uFEFF").trim()
            val results = mutableListOf<TelegramProxyEntity>()
            runCatching {
                val array: JSONArray = when {
                    cleanJson.startsWith("[") -> JSONArray(cleanJson)
                    cleanJson.startsWith("{") -> {
                        val root = JSONObject(cleanJson)
                        root.optJSONArray("proxies")
                            ?: root.optJSONArray("data")
                            ?: root.optJSONArray("items")
                            ?: root.optJSONArray("list")
                    }
                    else -> null
                } ?: return@runCatching

                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val embeddedLink = obj.optString("link").ifBlank {
                        obj.optString("url").ifBlank { obj.optString("tg_link") }
                    }.trim()
                    if (embeddedLink.isNotEmpty()) {
                        parseSingleProxyUri(embeddedLink, sourceName)?.let {
                            results.add(it)
                            continue
                        }
                    }

                    val host = obj.optString("host").ifBlank {
                        obj.optString("server").ifBlank { obj.optString("ip") }
                    }.trim()
                    val port = obj.optInt("port", -1).takeIf { it in 1..65535 }
                        ?: obj.optString("port").toIntOrNull()
                        ?: -1
                    val secret = obj.optString("secret").trim()
                    val user = obj.optString("user").ifBlank { obj.optString("username") }.trim()
                    val pass = obj.optString("pass").ifBlank { obj.optString("password") }.trim()

                    if (!isValidPublicHost(host) || port !in 1..65535) continue

                    if (secret.isNotBlank()) {
                        buildMtprotoEntity(host, port, secret, sourceName)?.let { results.add(it) }
                    } else if (obj.optString("type").equals("socks", ignoreCase = true) ||
                        obj.optString("type").equals("socks5", ignoreCase = true)
                    ) {
                        results.add(buildSocksEntity(host, port, user, pass, sourceName))
                    }
                }
            }
            return results
        }

        fun parseSingleProxyUri(rawLink: String, sourceName: String): TelegramProxyEntity? {
            val trimmed = rawLink.trim()
            if (trimmed.isEmpty()) return null

            val lower = trimmed.lowercase()
            val isSocks = lower.contains("/socks?") || lower.startsWith("tg://socks?")
            val isMtproto = lower.contains("/proxy?") || lower.startsWith("tg://proxy?")
            if (!isSocks && !isMtproto) return null

            val query = trimmed.substringAfter('?', "")
            if (query.isBlank()) return null
            val params = parseQueryParams(query)

            val server = params["server"]?.trim().orEmpty()
            val port = params["port"]?.trim()?.toIntOrNull() ?: -1
            if (!isValidPublicHost(server) || port !in 1..65535) return null

            return if (isMtproto) {
                val secret = params["secret"]?.trim().orEmpty()
                buildMtprotoEntity(server, port, secret, sourceName)
            } else {
                val user = params["user"]?.trim().orEmpty()
                val pass = params["pass"]?.trim().orEmpty()
                buildSocksEntity(server, port, user, pass, sourceName)
            }
        }

        private fun isValidPublicHost(host: String): Boolean {
            val h = host.trim().lowercase()
            if (h.isBlank() || h == "127.0.0.1" || h == "0.0.0.0" || h == "localhost" || h == "::1") {
                return false
            }
            if (h.startsWith("10.") || h.startsWith("192.168.")) return false
            if (h.startsWith("172.")) {
                val second = h.removePrefix("172.").substringBefore('.').toIntOrNull()
                if (second != null && second in 16..31) return false
            }
            return true
        }

        private fun buildMtprotoEntity(
            server: String,
            port: Int,
            secret: String,
            sourceName: String
        ): TelegramProxyEntity? {
            if (secret.length < 16) return null
            val secLabel = classifyMtprotoSecret(secret)
            val queryPart = "server=${encodeParam(server)}&port=$port&secret=${encodeParam(secret)}"
            return TelegramProxyEntity(
                server = server,
                port = port,
                secret = secret,
                proxyType = "MTPROTO",
                securityLabel = secLabel,
                shareUrl = "https://t.me/proxy?$queryPart",
                tgDeepLink = "tg://proxy?$queryPart",
                sourceName = sourceName
            )
        }

        private fun buildSocksEntity(
            server: String,
            port: Int,
            user: String,
            pass: String,
            sourceName: String
        ): TelegramProxyEntity {
            val creds = buildString {
                append("server=").append(encodeParam(server)).append("&port=").append(port)
                if (user.isNotEmpty()) append("&user=").append(encodeParam(user))
                if (pass.isNotEmpty()) append("&pass=").append(encodeParam(pass))
            }
            return TelegramProxyEntity(
                server = server,
                port = port,
                username = user,
                password = pass,
                proxyType = "SOCKS5",
                securityLabel = if (user.isNotEmpty()) "SOCKS5 (Auth)" else "SOCKS5",
                shareUrl = "https://t.me/socks?$creds",
                tgDeepLink = "tg://socks?$creds",
                sourceName = sourceName
            )
        }

        private fun classifyMtprotoSecret(secret: String): String {
            val clean = secret.trim().lowercase()
            return when {
                clean.startsWith("ee") && clean.length > 34 -> "FakeTLS (ee)"
                clean.startsWith("dd") && clean.length >= 34 -> "Padded Secure (dd)"
                else -> "MTProto Standard"
            }
        }

        fun securityScore(proxy: TelegramProxyEntity): Int {
            val clean = proxy.secret.lowercase()
            return when {
                proxy.proxyType == "MTPROTO" && clean.startsWith("ee") -> 100
                proxy.proxyType == "MTPROTO" && clean.startsWith("dd") -> 85
                proxy.proxyType == "MTPROTO" -> 70
                else -> 50
            }
        }

        private fun parseQueryParams(rawQuery: String): Map<String, String> {
            return rawQuery.split("&")
                .mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx <= 0) null
                    else decodeUrl(pair.substring(0, idx)) to decodeUrl(pair.substring(idx + 1))
                }
                .toMap()
        }

        private fun decodeUrl(value: String): String {
            return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }

        private fun encodeParam(value: String): String {
            return runCatching { java.net.URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)
        }
    }

    // VPN-free jsDelivr CDN / GitHub sources are placed first so proxies load cleanly without a VPN.
    private val defaultProxyFeeds = listOf(
        DefaultProxyFeedSpec(
            name = "Radikal Top100 (jsDelivr)",
            url = "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/top100.txt",
            description = "Tested against Telegram DCs every 15 min • FakeTLS",
            fallbacks = listOf(
                "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/top100.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/secure/tg.txt",
                "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/secure/tg.txt"
            )
        ),
        DefaultProxyFeedSpec(
            name = "Radikal FakeTLS Anti-DPI (jsDelivr)",
            url = "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/faketls/tg.txt",
            description = "Censorship-resistant FakeTLS (ee) proxies with JSON fallback",
            fallbacks = listOf(
                "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/faketls/tg.txt",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/faketls/proxies.json",
                "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/resilient/tg.txt"
            )
        ),
        DefaultProxyFeedSpec(
            name = "TGProxyPink MTProto (jsDelivr)",
            url = "https://cdn.jsdelivr.net/gh/tgproxypink/telegram-proxy-list@main/mtproto.txt",
            description = "Live FakeTLS & MTProto list with structured JSON fallback",
            fallbacks = listOf(
                "https://raw.githubusercontent.com/tgproxypink/telegram-proxy-list/main/mtproto.txt",
                "https://cdn.jsdelivr.net/gh/tgproxypink/telegram-proxy-list@main/proxies.json",
                "https://raw.githubusercontent.com/tgproxypink/telegram-proxy-list/main/proxies.json"
            )
        ),
        DefaultProxyFeedSpec(
            name = "SoliSpirit MTProto (jsDelivr)",
            url = "https://cdn.jsdelivr.net/gh/SoliSpirit/mtproto@master/all_proxies.txt",
            description = "Verified MTProto proxy aggregator with regular updates",
            fallbacks = listOf(
                "https://cdn.jsdelivr.net/gh/SoliSpirit/mtproto@master/verified.txt",
                "https://raw.githubusercontent.com/SoliSpirit/mtproto/master/all_proxies.txt",
                "https://cdn.jsdelivr.net/gh/aliilapro/MTProtoProxy@main/mtproto.txt"
            )
        ),
        DefaultProxyFeedSpec(
            name = "TGMTProxy Hourly (jsDelivr)",
            url = "https://cdn.jsdelivr.net/gh/tgmtproxy/telegram-mtproto-proxy-list@main/proxies.txt",
            description = "Hourly MTProto feed prioritizing active servers",
            fallbacks = listOf(
                "https://raw.githubusercontent.com/tgmtproxy/telegram-mtproto-proxy-list/main/proxies.txt"
            )
        ),
        DefaultProxyFeedSpec(
            name = "@ProxyMTProto",
            url = "https://t.me/s/ProxyMTProto",
            description = "Active FakeTLS & dd Telegram MTProto proxy channel",
            fallbacks = listOf("https://t.me/s/MTProtoProxies")
        ),
        DefaultProxyFeedSpec(
            name = "@iRoProxy",
            url = "https://t.me/s/iRoProxy",
            description = "Daily anti-censorship Telegram proxy channel",
            fallbacks = listOf("https://t.me/s/TelMTProto")
        ),
        DefaultProxyFeedSpec(
            name = "@HiProxy",
            url = "https://t.me/s/HiProxy",
            description = "Selected low-ping Telegram proxy channel",
            fallbacks = listOf("https://t.me/s/ProxyDaemi")
        )
    )

    suspend fun ensureDefaultProxySourcesSeeded() = withContext(Dispatchers.IO) {
        val existing = vpnDao.getProxySourcesOnce()
        if (existing.isEmpty()) {
            vpnDao.insertProxySources(
                defaultProxyFeeds.map {
                    ProxySourceEntity(
                        name = it.name,
                        url = it.url,
                        description = it.description,
                        isEnabled = true
                    )
                }
            )
            return@withContext
        }

        val radikalTopFeed = defaultProxyFeeds[0]
        val radikalFakeTlsFeed = defaultProxyFeeds[1]
        val tgProxyPinkFeed = defaultProxyFeeds[2]
        val proxyMtprotoFeed = defaultProxyFeeds[5]

        val working = existing.toMutableList()
        working.forEachIndexed { idx, src ->
            val normalized = SubscriptionFetcher.normalizeSubscriptionUrl(src.url)
            val replacement = when {
                src.url.contains("zakky8/mtproto-proxy-pro", ignoreCase = true) -> radikalFakeTlsFeed
                src.url.contains("hookzof/socks5_list", ignoreCase = true) ||
                    src.url.contains("mtpro.xyz", ignoreCase = true) -> tgProxyPinkFeed
                normalized.equals("https://t.me/s/iMTProto", ignoreCase = true) -> proxyMtprotoFeed
                src.url.contains("0xRadikal/Free-Telegram-Proxy", ignoreCase = true) &&
                    src.url.contains("faketls.txt", ignoreCase = true) -> radikalTopFeed
                else -> null
            }

            if (replacement != null) {
                if (src.name != replacement.name) {
                    vpnDao.deleteProxiesBySource(src.name)
                }
                val updated = src.copy(
                    name = replacement.name,
                    url = replacement.url,
                    description = replacement.description,
                    proxyCount = if (src.name != replacement.name) 0 else src.proxyCount,
                    lastError = null
                )
                vpnDao.updateProxySource(updated)
                working[idx] = updated
            } else if (normalized != src.url || (normalized.contains("t.me/s/", ignoreCase = true) && src.lastError != null)) {
                val updated = src.copy(url = normalized, lastError = null)
                vpnDao.updateProxySource(updated)
                working[idx] = updated
            }
        }

        val existingUrls = working.map { SubscriptionFetcher.normalizeSubscriptionUrl(it.url).lowercase() }.toSet()
        val missing = defaultProxyFeeds
            .filter { feed ->
                val allUrls = (listOf(feed.url) + feed.fallbacks).map { it.lowercase() }
                allUrls.none { it in existingUrls }
            }
            .map {
                ProxySourceEntity(
                    name = it.name,
                    url = it.url,
                    description = it.description,
                    isEnabled = true
                )
            }
        if (missing.isNotEmpty()) {
            vpnDao.insertProxySources(missing)
        }
    }

    suspend fun fetchEnabledProxySources(
        onLog: (String) -> Unit
    ): ProxyFetchSummary = withContext(Dispatchers.IO) {
        ensureDefaultProxySourcesSeeded()
        val sources = vpnDao.getProxySourcesOnce().filter { it.isEnabled }
        if (sources.isEmpty()) {
            return@withContext ProxyFetchSummary(0, 0, 0)
        }

        var addedTotal = 0
        var succeeded = 0
        var failed = 0
        val semaphore = Semaphore(4)

        val counts = coroutineScope {
            sources.map { source ->
                async {
                    semaphore.withPermit {
                        fetchSingleProxySource(source, onLog)
                    }
                }
            }.awaitAll()
        }

        counts.forEach { count ->
            if (count >= 0) {
                addedTotal += count
                succeeded++
            } else {
                failed++
            }
        }
        ProxyFetchSummary(addedTotal, succeeded, failed)
    }

    /**
     * Refreshes only enabled Telegram proxy channels that have not yielded any proxies yet
     * (proxyCount == 0 and no stored proxies from that source) once a real VPN tunnel is active.
     */
    suspend fun fetchPendingTelegramProxySources(
        onLog: (String) -> Unit
    ): ProxyFetchSummary = withContext(Dispatchers.IO) {
        ensureDefaultProxySourcesSeeded()
        val storedProxySourceNames = vpnDao.getAllProxiesOnce().map { it.sourceName }.toSet()
        val pendingTelegram = vpnDao.getProxySourcesOnce().filter { src ->
            src.isEnabled &&
                SubscriptionFetcher.extractTelegramHandle(SubscriptionFetcher.normalizeSubscriptionUrl(src.url)) != null &&
                src.proxyCount == 0 &&
                src.name !in storedProxySourceNames
        }
        if (pendingTelegram.isEmpty()) {
            return@withContext ProxyFetchSummary(0, 0, 0)
        }

        var addedTotal = 0
        var succeeded = 0
        var failed = 0
        val semaphore = Semaphore(3)

        val counts = coroutineScope {
            pendingTelegram.map { source ->
                async {
                    semaphore.withPermit {
                        fetchSingleProxySource(source, onLog)
                    }
                }
            }.awaitAll()
        }

        counts.forEach { count ->
            if (count >= 0) {
                addedTotal += count
                succeeded++
            } else {
                failed++
            }
        }
        ProxyFetchSummary(addedTotal, succeeded, failed)
    }

    suspend fun fetchSingleProxySource(
        source: ProxySourceEntity,
        onLog: (String) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val normalizedPrimary = SubscriptionFetcher.normalizeSubscriptionUrl(source.url)
        val candidateUrls = buildCandidateUrls(normalizedPrimary)
        onLog("Fetching Telegram proxies from ${source.name}…")
        var lastErrorMsg = "Network error"

        for (candidateUrl in candidateUrls) {
            try {
                val body = executeHttpGet(candidateUrl)
                val allParsed = parseProxiesFromText(body, source.name)
                    .sortedByDescending { securityScore(it) }
                    .distinctBy { "${it.server.lowercase()}:${it.port}" }
                val secureOnly = allParsed.filter { securityScore(it) >= 85 }
                val parsed = (if (secureOnly.isNotEmpty()) secureOnly else allParsed).take(50)

                if (parsed.isEmpty()) {
                    lastErrorMsg = if (candidateUrl.contains("t.me/", ignoreCase = true)) {
                        "No proxy links found (t.me may require VPN)"
                    } else {
                        "No valid proxies found in feed"
                    }
                    continue
                }

                vpnDao.deleteProxiesBySource(source.name)
                vpnDao.insertProxies(parsed)
                val persistedUrl = if (candidateUrl.contains("tg.i-c-a.su/rss/", ignoreCase = true)) {
                    normalizedPrimary
                } else {
                    candidateUrl
                }
                vpnDao.updateProxySource(
                    source.copy(
                        url = persistedUrl,
                        lastUpdatedAt = System.currentTimeMillis(),
                        proxyCount = parsed.size,
                        lastError = null
                    )
                )
                onLog("${source.name}: ${parsed.size} Telegram proxies loaded.")
                return@withContext parsed.size
            } catch (e: Exception) {
                lastErrorMsg = e.localizedMessage ?: "Network error"
            }
        }

        val storedCount = vpnDao.getAllProxiesOnce().count { it.sourceName == source.name }
        vpnDao.updateProxySource(
            source.copy(
                url = normalizedPrimary,
                lastUpdatedAt = System.currentTimeMillis(),
                proxyCount = storedCount,
                lastError = lastErrorMsg
            )
        )
        onLog("${source.name}: $lastErrorMsg")
        -1
    }

    internal fun buildCandidateUrls(primaryUrl: String): List<String> {
        val normalized = SubscriptionFetcher.normalizeSubscriptionUrl(primaryUrl)
        val matched = defaultProxyFeeds.firstOrNull { spec ->
            spec.url.equals(normalized, ignoreCase = true) ||
                spec.fallbacks.any { it.equals(normalized, ignoreCase = true) }
        }
        val result = linkedSetOf<String>()
        if (SubscriptionFetcher.extractTelegramHandle(normalized) != null) {
            val tgUrls = linkedSetOf(normalized).apply {
                matched?.let { spec ->
                    add(spec.url)
                    addAll(spec.fallbacks)
                }
            }
            val rssBridges = tgUrls.mapNotNull { u ->
                SubscriptionFetcher.extractTelegramHandle(u)?.let { h ->
                    "https://tg.i-c-a.su/rss/$h?limit=30"
                }
            }.distinct()
            if (socksPortProvider() in 1..65535) {
                result.addAll(tgUrls)
                result.addAll(rssBridges)
            } else {
                result.addAll(rssBridges)
                result.addAll(tgUrls)
            }
            return result.toList()
        }

        result.add(normalized)
        toJsDelivrMirror(normalized)?.let { result.add(it) }
        matched?.let { spec ->
            result.add(spec.url)
            result.addAll(spec.fallbacks)
            toJsDelivrMirror(spec.url)?.let { result.add(it) }
        }
        return result.toList()
    }

    private fun toJsDelivrMirror(url: String): String? {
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

    private fun executeHttpGet(url: String): String {
        val isTelegram = url.contains("t.me/", ignoreCase = true) ||
            url.contains("telegram.me/", ignoreCase = true)
        val isRssBridge = url.contains("tg.i-c-a.su/rss/", ignoreCase = true)
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                if (isTelegram || isRssBridge) {
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                } else {
                    "Norix/1.0"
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
        if (isTelegram && socksPort in 1..65535) {
            return runCatching { executeWithClient(proxiedClient(socksPort), request) }
                .getOrElse { executeWithClient(okHttpClient, request) }
        }

        val baseClient = if (isRssBridge) fastRssBridgeClient else okHttpClient
        return try {
            executeWithClient(baseClient, request)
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
        return SubscriptionFetcher.sharedProxiedOkHttpClient(okHttpClient, port)
    }
}

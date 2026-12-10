package com.example.vpn

import android.util.Base64
import com.example.data.local.FragmentProfile
import com.example.data.local.RoutingMode
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.data.local.VpnProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

object SingBoxConfigBuilder {

    private val DOH_IP_SERVERS = setOf(
        "1.1.1.1", "1.0.0.1",
        "8.8.8.8", "8.8.4.4",
        "9.9.9.9", "149.112.112.112",
        "94.140.14.14", "94.140.15.15"
    )

    private val BUILTIN_IRAN_BYPASS_SUFFIXES = listOf(
        ".ir",
        "digikala.com",
        "aparat.com",
        "filimo.com",
        "rubika.ir",
        "eitaa.com",
        "bale.ai",
        "sheypoor.com",
        "torob.com",
        "snapp.ir",
        "tapsi.ir",
        "shaparak.ir"
    )

    fun buildConfig(
        config: VpnConfigEntity,
        settings: UserSettings,
        socksProbePort: Int = 0,
        geoipRuleSetPath: String? = null,
        geositeRuleSetPath: String? = null,
        warpChainConfig: VpnConfigEntity? = null
    ): String {
        val outbound = buildProxyOutbound(
            config = config,
            tag = "proxy",
            fragmentProfile = settings.fragmentProfile,
            cloudflareCleanIp = settings.cloudflareCleanIp
        )
        val warpOutbound = warpChainConfig?.takeIf { warp ->
            settings.warpChainEnabled &&
                warp.id != config.id &&
                !config.protocol.equals(VpnProtocol.WIREGUARD.name, ignoreCase = true) &&
                !(config.protocol.equals(VpnProtocol.SINGBOX_JSON.name, ignoreCase = true) &&
                    config.transport.equals("WIREGUARD", ignoreCase = true))
        }?.let { warp ->
            runCatching {
                buildProxyOutbound(
                    config = warp,
                    tag = "warp",
                    fragmentProfile = FragmentProfile.OFF,
                    cloudflareCleanIp = ""
                ).apply {
                    put("detour", "proxy")
                }
            }.getOrNull()
        }
        val finalOutboundTag = if (warpOutbound != null) "warp" else "proxy"
        val rawDns = settings.dnsServer.trim()
        val dnsIp = rawDns.takeIf {
            it.isNotBlank() && !it.any(Char::isWhitespace)
        } ?: "1.1.1.1"

        val root = JSONObject()

        root.put(
            "log",
            JSONObject().apply {
                put("level", "info")
                put("timestamp", false)
            }
        )

        root.put(
            "dns",
            JSONObject().apply {
                put(
                    "servers",
                    JSONArray().apply {
                        if (dnsIp.startsWith("https://", ignoreCase = true)) {
                            val parsedUri = runCatching { java.net.URI(dnsIp) }.getOrNull()
                            val afterScheme = dnsIp.substringAfter("://", "")
                            val host = parsedUri?.host?.trim('[', ']')?.ifBlank { null }
                                ?: afterScheme.substringBefore("/").substringBefore(":").ifBlank { "dns.google" }
                            val port = parsedUri?.port?.takeIf { it in 1..65535 } ?: 443
                            val rawPath = parsedUri?.rawPath?.trim('/')?.ifBlank { null }
                                ?: afterScheme.substringAfter("/", "").trim('/').ifBlank { null }
                                ?: "dns-query"
                            val path = "/$rawPath"
                            put(
                                JSONObject().apply {
                                    put("tag", "remote-dns")
                                    put("type", "https")
                                    put("server", host)
                                    put("server_port", port)
                                    put("path", path)
                                    if (!isIpLiteral(host)) {
                                        put("domain_resolver", "direct-dns")
                                    }
                                    put("detour", "proxy")
                                }
                            )
                        } else if (dnsIp in DOH_IP_SERVERS) {
                            put(
                                JSONObject().apply {
                                    put("tag", "remote-dns")
                                    put("type", "https")
                                    put("server", dnsIp)
                                    put("server_port", 443)
                                    put("path", "/dns-query")
                                    put("detour", "proxy")
                                }
                            )
                        } else {
                            put(
                                JSONObject().apply {
                                    put("tag", "remote-dns")
                                    put("type", "tcp")
                                    put("server", dnsIp)
                                    put("server_port", 53)
                                    put("detour", "proxy")
                                }
                            )
                        }
                        put(
                            JSONObject().apply {
                                put("tag", "direct-dns")
                                put("type", "local")
                            }
                        )
                    }
                )
                put(
                    "rules",
                    JSONArray().apply {
                        if (settings.routingMode == RoutingMode.BYPASS_IRAN) {
                            put(
                                JSONObject().apply {
                                    put("domain_suffix", JSONArray(BUILTIN_IRAN_BYPASS_SUFFIXES))
                                    put("server", "direct-dns")
                                }
                            )
                            if (settings.useIranRuleSets && !geositeRuleSetPath.isNullOrBlank()) {
                                put(
                                    JSONObject().apply {
                                        put("rule_set", JSONArray().put("geosite-ir"))
                                        put("server", "direct-dns")
                                    }
                                )
                            }
                        }
                    }
                )
                put("final", "remote-dns")
                put("strategy", "ipv4_only")
                put("independent_cache", true)
            }
        )

        root.put(
            "inbounds",
            JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("type", "tun")
                        put("tag", "tun-in")
                        put(
                            "address",
                            JSONArray()
                                .put("172.19.0.1/30")
                                .put("fdfe:dcba:9876::1/126")
                        )
                        put("mtu", 1280)
                        put("auto_route", true)
                        put("strict_route", false)
                        put("stack", "gvisor")
                    }
                )
                if (socksProbePort in 1..65535) {
                    put(
                        JSONObject().apply {
                            put("type", "socks")
                            put("tag", "probe-in")
                            put("listen", "127.0.0.1")
                            put("listen_port", socksProbePort)
                        }
                    )
                }
            }
        )

        root.put(
            "outbounds",
            JSONArray().apply {
                put(outbound)
                if (warpOutbound != null) {
                    put(warpOutbound)
                }
                put(
                    JSONObject().apply {
                        put("type", "direct")
                        put("tag", "direct")
                    }
                )
            }
        )

        val activeRuleSetTags = mutableListOf<String>()
        val ruleSetArray = JSONArray()
        if (settings.routingMode == RoutingMode.BYPASS_IRAN && settings.useIranRuleSets) {
            if (!geositeRuleSetPath.isNullOrBlank()) {
                activeRuleSetTags.add("geosite-ir")
                ruleSetArray.put(
                    JSONObject().apply {
                        put("tag", "geosite-ir")
                        put("type", "local")
                        put("format", "binary")
                        put("path", geositeRuleSetPath)
                    }
                )
            }
            if (!geoipRuleSetPath.isNullOrBlank()) {
                activeRuleSetTags.add("geoip-ir")
                ruleSetArray.put(
                    JSONObject().apply {
                        put("tag", "geoip-ir")
                        put("type", "local")
                        put("format", "binary")
                        put("path", geoipRuleSetPath)
                    }
                )
            }
        }

        root.put(
            "route",
            JSONObject().apply {
                put("auto_detect_interface", true)
                put("default_domain_resolver", "direct-dns")
                put("final", finalOutboundTag)
                if (ruleSetArray.length() > 0) {
                    put("rule_set", ruleSetArray)
                }
                put(
                    "rules",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("action", "sniff")
                            }
                        )
                        put(
                            JSONObject().apply {
                                put("protocol", "dns")
                                put("action", "hijack-dns")
                            }
                        )
                        put(
                            JSONObject().apply {
                                put("protocol", "quic")
                                put("action", "reject")
                            }
                        )
                        put(
                            JSONObject().apply {
                                put("ip_is_private", true)
                                put("outbound", "direct")
                            }
                        )
                        if (settings.routingMode == RoutingMode.BYPASS_IRAN) {
                            put(
                                JSONObject().apply {
                                    put("domain_suffix", JSONArray(BUILTIN_IRAN_BYPASS_SUFFIXES))
                                    put("outbound", "direct")
                                }
                            )
                            if (activeRuleSetTags.isNotEmpty()) {
                                put(
                                    JSONObject().apply {
                                        put("rule_set", JSONArray(activeRuleSetTags))
                                        put("outbound", "direct")
                                    }
                                )
                            }
                        }
                    }
                )
            }
        )

        return root.toString(2)
    }

    /**
     * Builds a non-TUN sing-box configuration containing N SOCKS5 probe inbounds paired 1:1
     * with N candidate proxy outbounds so real HTTPS/204 traffic can be tested in parallel
     * without requiring VpnService permission.
     */
    fun buildProbeBatchConfig(
        candidates: List<Pair<Int, VpnConfigEntity>>,
        settings: UserSettings
    ): String {
        val root = JSONObject()
        root.put(
            "log",
            JSONObject().apply {
                put("level", "error")
                put("timestamp", false)
            }
        )
        root.put(
            "dns",
            JSONObject().apply {
                put(
                    "servers",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("tag", "direct-dns")
                                put("type", "local")
                            }
                        )
                    }
                )
                put("final", "direct-dns")
                put("strategy", "ipv4_only")
            }
        )

        val inbounds = JSONArray()
        val outbounds = JSONArray()
        val rules = JSONArray().apply {
            put(JSONObject().apply { put("action", "sniff") })
        }

        candidates.forEachIndexed { index, (port, config) ->
            val inboundTag = "probe-$index"
            val outboundTag = "proxy-$index"
            inbounds.put(
                JSONObject().apply {
                    put("type", "socks")
                    put("tag", inboundTag)
                    put("listen", "127.0.0.1")
                    put("listen_port", port)
                }
            )
            outbounds.put(
                buildProxyOutbound(
                    config = config,
                    tag = outboundTag,
                    fragmentProfile = settings.fragmentProfile,
                    cloudflareCleanIp = settings.cloudflareCleanIp
                )
            )
            rules.put(
                JSONObject().apply {
                    put("inbound", JSONArray().put(inboundTag))
                    put("outbound", outboundTag)
                }
            )
        }
        outbounds.put(
            JSONObject().apply {
                put("type", "direct")
                put("tag", "direct")
            }
        )

        root.put("inbounds", inbounds)
        root.put("outbounds", outbounds)
        root.put(
            "route",
            JSONObject().apply {
                put("auto_detect_interface", false)
                put("default_domain_resolver", "direct-dns")
                put("final", "direct")
                put("rules", rules)
            }
        )
        return root.toString(2)
    }

    private fun buildProxyOutbound(
        config: VpnConfigEntity,
        tag: String = "proxy",
        fragmentProfile: FragmentProfile = FragmentProfile.BALANCED,
        cloudflareCleanIp: String = ""
    ): JSONObject {
        val raw = config.rawUri.trim()
        if (raw.startsWith("{")) {
            val parsed = JSONObject(raw)
            val outbounds = parsed.optJSONArray("outbounds")
            val candidate = if (outbounds != null) {
                (0 until outbounds.length()).asSequence()
                    .mapNotNull { outbounds.optJSONObject(it) }
                    .firstOrNull {
                        it.optString("type").lowercase() in listOf(
                            "vless", "vmess", "trojan", "hysteria2", "tuic", "shadowsocks", "wireguard"
                        )
                    }
            } else if (parsed.optString("type").isNotBlank()) {
                parsed
            } else {
                null
            }
            if (candidate != null) {
                val out = JSONObject(candidate.toString()).apply {
                    put("tag", tag)
                    // External sing-box feeds often embed detour/domain_resolver tags not present in our core config
                    remove("detour")
                    if (has("domain_resolver")) {
                        put("domain_resolver", "direct-dns")
                    }
                }
                val type = out.optString("type").lowercase()
                val tlsObj = out.optJSONObject("tls")
                if (tlsObj != null) {
                    tlsObj.remove("insecure")
                    val rawAlpn = tlsObj.opt("alpn")
                    if (rawAlpn is String && rawAlpn.isNotBlank()) {
                        val arr = JSONArray()
                        rawAlpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
                        tlsObj.put("alpn", arr)
                    }
                }
                if (type in listOf("tuic", "hysteria2") && tlsObj != null) {
                    tlsObj.remove("utls")
                }
                if (type == "tuic" && tlsObj != null && (!tlsObj.has("alpn") || tlsObj.optJSONArray("alpn")?.length() == 0)) {
                    tlsObj.put("alpn", JSONArray().put("h3"))
                }
                val transportObj = out.optJSONObject("transport")
                if (transportObj != null && transportObj.has("path")) {
                    val p = transportObj.optString("path").trim()
                    if (p.isNotEmpty() && !p.startsWith("/")) {
                        transportObj.put("path", "/$p")
                    }
                }
                if (type == "wireguard") {
                    normalizeWireGuardJsonOutbound(out)
                }
                if (type in listOf("vless", "vmess", "trojan") && tlsObj?.optBoolean("enabled", false) == true) {
                    val isReality = tlsObj.optJSONObject("reality")?.optBoolean("enabled", false) == true
                    if (!isReality && !out.has("tls_fragment")) {
                        applyFragmentSettings(out, "tls", fragmentProfile)
                    }
                }
                return out
            }
        }

        val lower = raw.lowercase()
        val cleanIp = cloudflareCleanIp.trim()
        return when {
            lower.startsWith("vless://") -> buildVlessOutbound(raw, config, tag, fragmentProfile, cleanIp)
            lower.startsWith("vmess://") -> buildVmessOutbound(raw, config, tag, fragmentProfile, cleanIp)
            lower.startsWith("trojan://") -> buildTrojanOutbound(raw, config, tag, fragmentProfile, cleanIp)
            lower.startsWith("ss://") -> buildShadowsocksOutbound(raw, config, tag)
            lower.startsWith("hy2://") || lower.startsWith("hysteria2://") -> buildHysteria2Outbound(raw, config, tag)
            lower.startsWith("tuic://") -> buildTuicOutbound(raw, config, tag)
            lower.startsWith("wg://") ||
                lower.startsWith("wireguard://") ||
                lower.startsWith("warp://") -> buildWireGuardOutbound(raw, config, tag)
            config.protocol.equals("WIREGUARD", ignoreCase = true) -> buildWireGuardOutbound(raw, config, tag)
            else -> throw IllegalArgumentException("Unsupported core config protocol: ${config.protocol}")
        }
    }

    private fun applyFragmentSettings(
        out: JSONObject,
        security: String,
        fragmentProfile: FragmentProfile
    ) {
        if (security != "tls") return
        when (fragmentProfile) {
            FragmentProfile.OFF -> Unit
            FragmentProfile.BALANCED -> {
                out.put("tls_fragment", true)
                out.put("tls_fragment_fallback_delay", "300ms")
            }
            FragmentProfile.AGGRESSIVE -> {
                out.put("tls_fragment", true)
                out.put("tls_fragment_fallback_delay", "150ms")
                out.put("tls_record_fragment", true)
            }
        }
    }

    private fun resolveEffectiveServerHost(
        originalHost: String,
        security: String,
        transport: String,
        cloudflareCleanIp: String
    ): String {
        if (cloudflareCleanIp.isBlank()) return originalHost
        val cdnTransport = transport.lowercase() in setOf("ws", "websocket", "grpc", "httpupgrade", "http", "h2")
        return if (security.equals("tls", ignoreCase = true) && cdnTransport) {
            cloudflareCleanIp
        } else {
            originalHost
        }
    }

    private fun buildVlessOutbound(
        raw: String,
        config: VpnConfigEntity,
        tag: String,
        fragmentProfile: FragmentProfile,
        cloudflareCleanIp: String
    ): JSONObject {
        val parts = parseUriParts(raw)
        val params = parts.queryParams
        val rawTransport = params["type"]?.lowercase()?.ifBlank { null } ?: "tcp"
        val transport = if (rawTransport == "raw") "tcp" else rawTransport
        val security = params["security"]?.lowercase()?.ifBlank { null } ?: "none"
        val origHost = parts.host.ifBlank { config.serverHost }
        val effectiveHost = resolveEffectiveServerHost(origHost, security, transport, cloudflareCleanIp)
        val out = JSONObject().apply {
            put("type", "vless")
            put("tag", tag)
            put("server", effectiveHost)
            put("server_port", parts.port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("uuid", parts.credential)
            put("packet_encoding", "xudp")
        }
        val flow = params["flow"]?.trim().orEmpty()
        if (transport == "tcp" && flow.equals("xtls-rprx-vision", ignoreCase = true)) {
            out.put("flow", "xtls-rprx-vision")
        }
        buildTlsObject(params, defaultSecurity = "none", fallbackHost = origHost)?.let {
            out.put("tls", it)
        }
        buildTransportObject(params, fallbackHost = origHost)?.let {
            out.put("transport", it)
        }
        applyFragmentSettings(out, security, fragmentProfile)
        return out
    }

    private fun buildTrojanOutbound(
        raw: String,
        config: VpnConfigEntity,
        tag: String,
        fragmentProfile: FragmentProfile,
        cloudflareCleanIp: String
    ): JSONObject {
        val parts = parseUriParts(raw)
        val params = parts.queryParams
        val security = params["security"]?.lowercase()?.ifBlank { null } ?: "tls"
        val rawTransport = params["type"]?.lowercase()?.ifBlank { null } ?: "tcp"
        val transport = if (rawTransport == "raw") "tcp" else rawTransport
        val origHost = parts.host.ifBlank { config.serverHost }
        val effectiveHost = resolveEffectiveServerHost(origHost, security, transport, cloudflareCleanIp)
        val out = JSONObject().apply {
            put("type", "trojan")
            put("tag", tag)
            put("server", effectiveHost)
            put("server_port", parts.port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("password", parts.credential)
        }
        buildTlsObject(params, defaultSecurity = "tls", fallbackHost = origHost)?.let {
            out.put("tls", it)
        }
        buildTransportObject(params, fallbackHost = origHost)?.let {
            out.put("transport", it)
        }
        applyFragmentSettings(out, security, fragmentProfile)
        return out
    }

    private fun buildVmessOutbound(
        raw: String,
        config: VpnConfigEntity,
        tag: String,
        fragmentProfile: FragmentProfile,
        cloudflareCleanIp: String
    ): JSONObject {
        val payload = raw.substringAfter("vmess://", "").substringBefore('#').trim()
        val decoded = decodeBase64Flexible(payload)
            ?: throw IllegalArgumentException("Failed to decode VMess payload")
        val json = JSONObject(decoded)

        val origHost = json.optString("add").ifBlank { config.serverHost }
        val port = json.optString("port").toIntOrNull() ?: json.optInt("port", config.serverPort)
        val uuid = json.optString("id")
        val alterId = json.optString("aid").toIntOrNull() ?: json.optInt("aid", 0)
        val cipher = json.optString("scy", "auto").ifBlank { "auto" }
        val net = json.optString("net", "tcp").lowercase()
        val headerType = json.optString("type").lowercase()
        val tls = json.optString("tls", "none").lowercase()
        val sni = json.optString("sni").ifBlank { json.optString("host") }.ifBlank { origHost }
        val wsHost = json.optString("host").ifBlank { sni }
        val path = json.optString("path", "/")
        val fp = json.optString("fp")
        val alpn = json.optString("alpn")
        val effectiveHost = resolveEffectiveServerHost(origHost, tls, net, cloudflareCleanIp)

        val out = JSONObject().apply {
            put("type", "vmess")
            put("tag", tag)
            put("server", effectiveHost)
            put("server_port", port)
            put("uuid", uuid)
            put("security", cipher)
            put("alter_id", alterId)
            put("packet_encoding", "xudp")
        }

        if (tls == "tls") {
            val tlsParams = mapOf(
                "security" to "tls",
                "sni" to sni,
                "fp" to fp,
                "alpn" to alpn
            )
            buildTlsObject(tlsParams, defaultSecurity = "tls", fallbackHost = origHost)?.let {
                out.put("tls", it)
            }
            applyFragmentSettings(out, "tls", fragmentProfile)
        }

        val transportParams = mutableMapOf(
            "type" to net,
            "headerType" to headerType,
            "host" to wsHost,
            "path" to path
        )
        if (net == "grpc") {
            transportParams["serviceName"] = path.removePrefix("/")
        }
        buildTransportObject(transportParams, fallbackHost = origHost)?.let {
            out.put("transport", it)
        }

        return out
    }

    private fun buildShadowsocksOutbound(raw: String, config: VpnConfigEntity, tag: String): JSONObject {
        val withoutScheme = raw.substringAfter("ss://")
        val mainPart = withoutScheme.substringBefore("#").substringBefore("?")

        val (method, password, host, port) = if (mainPart.contains("@")) {
            val userInfoRaw = mainPart.substringBeforeLast("@")
            val serverPart = mainPart.substringAfterLast("@").substringBefore("/")
            val (h, p) = splitHostPort(serverPart)
            val decodedUser = if (userInfoRaw.contains(":")) {
                decodeUrl(userInfoRaw)
            } else {
                decodeBase64Flexible(userInfoRaw) ?: decodeUrl(userInfoRaw)
            }
            val m = decodedUser.substringBefore(":")
            val pwd = decodedUser.substringAfter(":", "")
            Quad(m, pwd, h, p)
        } else {
            val decoded = decodeBase64Flexible(mainPart)
                ?: throw IllegalArgumentException("Invalid Shadowsocks URI format")
            val userPart = decoded.substringBeforeLast("@")
            val serverPart = decoded.substringAfterLast("@").substringBefore("/")
            val (h, p) = splitHostPort(serverPart)
            Quad(userPart.substringBefore(":"), userPart.substringAfter(":", ""), h, p)
        }

        return JSONObject().apply {
            put("type", "shadowsocks")
            put("tag", tag)
            put("server", host.ifBlank { config.serverHost })
            put("server_port", port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("method", method.ifBlank { "aes-256-gcm" })
            put("password", password)
        }
    }

    private fun buildHysteria2Outbound(raw: String, config: VpnConfigEntity, tag: String): JSONObject {
        val parts = parseUriParts(raw)
        val params = parts.queryParams
        val out = JSONObject().apply {
            put("type", "hysteria2")
            put("tag", tag)
            put("server", parts.host.ifBlank { config.serverHost })
            put("server_port", parts.port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("password", parts.credential)
        }
        val obfsType = params["obfs"].orEmpty()
        val obfsPassword = params["obfs-password"].orEmpty()
        if (obfsType.equals("salamander", ignoreCase = true) && obfsPassword.isNotBlank()) {
            out.put(
                "obfs",
                JSONObject().apply {
                    put("type", "salamander")
                    put("password", obfsPassword)
                }
            )
        }
        buildTlsObject(
            params = params,
            defaultSecurity = "tls",
            fallbackHost = parts.host,
            includeUtls = false
        )?.let {
            out.put("tls", it)
        }
        return out
    }

    private fun buildTuicOutbound(raw: String, config: VpnConfigEntity, tag: String): JSONObject {
        val parts = parseUriParts(raw)
        val params = parts.queryParams
        val uuid = parts.credential.substringBefore(":")
        val password = parts.credential.substringAfter(":", "")
        val congestion = (params["congestion_control"] ?: params["congestion-control"])
            ?.lowercase()
            ?.takeIf { it in setOf("cubic", "new_reno", "bbr") }
            ?: "bbr"
        val udpMode = (params["udp_relay_mode"] ?: params["udp-relay-mode"])
            ?.lowercase()
            ?.takeIf { it in setOf("native", "quic") }
            ?: "native"
        val out = JSONObject().apply {
            put("type", "tuic")
            put("tag", tag)
            put("server", parts.host.ifBlank { config.serverHost })
            put("server_port", parts.port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("uuid", uuid)
            put("password", password)
            put("congestion_control", congestion)
            put("udp_relay_mode", udpMode)
            if (params["zero_rtt_handshake"] == "1" || params["reduce_rtt"] == "1") {
                put("zero_rtt_handshake", true)
            }
        }
        val tlsParams = if (params["alpn"].isNullOrBlank()) {
            params + ("alpn" to "h3")
        } else {
            params
        }
        buildTlsObject(
            params = tlsParams,
            defaultSecurity = "tls",
            fallbackHost = parts.host,
            includeUtls = false
        )?.let {
            out.put("tls", it)
        }
        return out
    }

    private fun buildWireGuardOutbound(raw: String, config: VpnConfigEntity, tag: String): JSONObject {
        val parts = parseUriParts(raw)
        val params = parts.queryParams
        val localAddresses = (params["address"] ?: "10.0.0.2/32")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map {
                when {
                    it.contains("/") -> it
                    it.contains(":") -> "$it/128"
                    else -> "$it/32"
                }
            }

        val privateKey = parts.credential.ifBlank { params["privatekey"].orEmpty() }.replace(' ', '+').trim()
        val peerPubKey = params["publickey"].orEmpty().replace(' ', '+').trim()
        val preSharedKey = params["presharedkey"]?.replace(' ', '+')?.trim().orEmpty()

        return JSONObject().apply {
            put("type", "wireguard")
            put("tag", tag)
            put("server", parts.host.ifBlank { config.serverHost })
            put("server_port", parts.port.takeIf { it in 1..65535 } ?: config.serverPort)
            put("local_address", JSONArray(localAddresses))
            put("private_key", privateKey)
            put("peer_public_key", peerPubKey)
            if (preSharedKey.isNotBlank()) {
                put("pre_shared_key", preSharedKey)
            }
            parseWireGuardReserved(params["reserved"])?.let { put("reserved", it) }
            put("mtu", params["mtu"]?.toIntOrNull() ?: 1280)
        }
    }

    private fun normalizeWireGuardJsonOutbound(out: JSONObject) {
        val peer = out.optJSONArray("peers")?.optJSONObject(0)
        if (!out.has("local_address") && out.has("address")) {
            val rawAddress = out.opt("address")
            val rawAddrs: List<String> = if (rawAddress is JSONArray) {
                (0 until rawAddress.length())
                    .mapNotNull { rawAddress.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
            } else if (rawAddress is String) {
                rawAddress.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            } else {
                emptyList()
            }
            val normalizedList = rawAddrs.map { addr ->
                when {
                    addr.contains("/") -> addr
                    addr.contains(":") -> "$addr/128"
                    else -> "$addr/32"
                }
            }
            if (normalizedList.isNotEmpty()) {
                out.put("local_address", JSONArray(normalizedList))
            }
        }
        if (peer != null) {
            if (out.optString("server").isBlank()) {
                val peerHost = peer.optString("address").trim()
                if (peerHost.isNotBlank()) out.put("server", peerHost)
            }
            if (out.optInt("server_port", 0) !in 1..65535) {
                val peerPort = peer.optInt("port", 0)
                if (peerPort in 1..65535) out.put("server_port", peerPort)
            }
            if (out.optString("peer_public_key").isBlank()) {
                val pub = peer.optString("public_key").trim()
                if (pub.isNotBlank()) out.put("peer_public_key", pub)
            }
            if (!out.has("pre_shared_key") && peer.has("pre_shared_key")) {
                val psk = peer.optString("pre_shared_key").trim()
                if (psk.isNotBlank()) out.put("pre_shared_key", psk)
            }
            if (!out.has("reserved") && peer.has("reserved")) {
                parseWireGuardReserved(peer.opt("reserved"))?.let { out.put("reserved", it) }
            }
        }
        listOf("private_key", "peer_public_key", "pre_shared_key").forEach { keyField ->
            val v = out.optString(keyField).trim()
            if (v.isNotEmpty()) {
                out.put(keyField, v.replace(' ', '+'))
            }
        }
        if (out.has("reserved")) {
            val normalizedReserved = parseWireGuardReserved(out.opt("reserved"))
            if (normalizedReserved != null) {
                out.put("reserved", normalizedReserved)
            } else {
                out.remove("reserved")
            }
        }
        out.remove("peers")
        out.remove("address")
        out.remove("system")
        out.remove("name")
        out.remove("listen_port")
        if (!out.has("mtu")) {
            out.put("mtu", 1280)
        }
    }

    private fun parseWireGuardReserved(rawReserved: Any?): JSONArray? {
        val bytesList: List<Int> = when (rawReserved) {
            is JSONArray -> {
                (0 until rawReserved.length()).map { rawReserved.optInt(it, 0) and 0xFF }
            }
            is String -> {
                val s = rawReserved.trim()
                if (s.isEmpty()) return null
                val commaParsed = s.split(",").mapNotNull { it.trim().toIntOrNull() }
                if (commaParsed.size == 3) {
                    commaParsed.map { it and 0xFF }
                } else {
                    val decoded = runCatching { Base64.decode(s.replace(' ', '+'), Base64.DEFAULT) }.getOrNull()
                    if (decoded != null && decoded.size >= 3) {
                        listOf(
                            decoded[0].toInt() and 0xFF,
                            decoded[1].toInt() and 0xFF,
                            decoded[2].toInt() and 0xFF
                        )
                    } else {
                        return null
                    }
                }
            }
            else -> return null
        }
        if (bytesList.size != 3 || bytesList.all { it == 0 }) return null
        return JSONArray(bytesList)
    }

    private fun buildTlsObject(
        params: Map<String, String>,
        defaultSecurity: String,
        fallbackHost: String,
        includeUtls: Boolean = true
    ): JSONObject? {
        val sec = params["security"]?.lowercase()?.ifBlank { null } ?: defaultSecurity
        if (sec != "tls" && sec != "reality") return null

        val sni = params["sni"]?.ifBlank { null }
            ?: params["peer"]?.ifBlank { null }
            ?: params["host"]?.ifBlank { null }
            ?: fallbackHost

        val tlsObj = JSONObject().apply {
            put("enabled", true)
            if (sni.isNotBlank()) put("server_name", sni)
        }

        val alpnList = params["alpn"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (alpnList.isNotEmpty()) {
            tlsObj.put("alpn", JSONArray(alpnList))
        }

        if (includeUtls) {
            val rawFp = params["fp"]?.trim()?.lowercase().orEmpty()
            val supportedFps = setOf(
                "chrome", "firefox", "edge", "safari", "360", "qq", "ios", "android", "random", "randomized"
            )
            val fp = if (rawFp in supportedFps) rawFp else "chrome"
            tlsObj.put(
                "utls",
                JSONObject().apply {
                    put("enabled", true)
                    put("fingerprint", fp)
                }
            )
        }

        if (sec == "reality") {
            tlsObj.put(
                "reality",
                JSONObject().apply {
                    put("enabled", true)
                    put("public_key", params["pbk"].orEmpty())
                    put("short_id", params["sid"].orEmpty())
                }
            )
        }

        return tlsObj
    }

    private fun buildTransportObject(
        params: Map<String, String>,
        fallbackHost: String
    ): JSONObject? {
        val rawType = params["type"]?.lowercase()?.ifBlank { null } ?: "tcp"
        val type = if (rawType == "raw") "tcp" else rawType
        val headerType = params["headerType"]?.lowercase()?.ifBlank { null }
        val resolvedType = if (type == "tcp" && headerType == "http") "http" else type
        return when (resolvedType) {
            "ws", "websocket" -> JSONObject().apply {
                put("type", "ws")
                val rawPath = params["path"]?.trim()?.ifBlank { null } ?: "/"
                val edMatch = Regex("""([?&])ed=(\d+)""").find(rawPath)
                val strippedPath = if (edMatch != null) {
                    val stripped = rawPath.replace(edMatch.value, "")
                    when {
                        stripped.isBlank() -> "/"
                        stripped.contains("&") && !stripped.contains("?") -> stripped.replaceFirst('&', '?')
                        else -> stripped.trimEnd('?', '&').ifBlank { "/" }
                    }
                } else {
                    rawPath
                }
                val cleanPath = if (strippedPath.startsWith("/")) strippedPath else "/$strippedPath"
                put("path", cleanPath)
                edMatch?.groupValues?.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }?.let { edVal ->
                    put("max_early_data", edVal)
                    put("early_data_header_name", "Sec-WebSocket-Protocol")
                }
                val hostHeader = params["host"]?.ifBlank { null }
                    ?: params["sni"]?.ifBlank { null }
                    ?: fallbackHost
                if (hostHeader.isNotBlank()) {
                    put("headers", JSONObject().apply { put("Host", hostHeader) })
                }
            }
            "grpc" -> JSONObject().apply {
                put("type", "grpc")
                val serviceName = params["serviceName"]?.ifBlank { null }
                    ?: params["path"]?.removePrefix("/")?.ifBlank { null }
                    ?: ""
                put("service_name", serviceName)
            }
            "httpupgrade" -> JSONObject().apply {
                put("type", "httpupgrade")
                val rawHttpPath = params["path"]?.trim()?.ifBlank { null } ?: "/"
                put("path", if (rawHttpPath.startsWith("/")) rawHttpPath else "/$rawHttpPath")
                val hostHeader = params["host"]?.ifBlank { null } ?: fallbackHost
                if (hostHeader.isNotBlank()) put("host", hostHeader)
            }
            "http", "h2" -> JSONObject().apply {
                put("type", "http")
                val rawH2Path = params["path"]?.trim()?.ifBlank { null } ?: "/"
                put("path", if (rawH2Path.startsWith("/")) rawH2Path else "/$rawH2Path")
                val hostHeader = params["host"]?.ifBlank { null } ?: fallbackHost
                if (hostHeader.isNotBlank()) {
                    val hosts = hostHeader.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (hosts.isNotEmpty()) put("host", JSONArray(hosts))
                }
            }
            else -> null
        }
    }

    private data class UriParts(
        val credential: String,
        val host: String,
        val port: Int,
        val queryParams: Map<String, String>
    )

    private data class Quad(
        val first: String,
        val second: String,
        val third: String,
        val fourth: Int
    )

    private fun parseUriParts(rawUri: String): UriParts {
        val afterScheme = rawUri.substringAfter("://", "")
        val mainAndQuery = afterScheme.substringBefore('#')
        val authorityAndPath = mainAndQuery.substringBefore('?')
        val rawQuery = mainAndQuery.substringAfter('?', "")
        val authority = extractAuthorityBeforePath(authorityAndPath)
        val atIdx = authority.lastIndexOf('@')
        val credential = if (atIdx >= 0) decodeUrl(authority.substring(0, atIdx).trim()) else ""
        val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1).trim() else authority.trim()
        val (host, port) = splitHostPort(hostPort)
        return UriParts(credential, host, port, parseQuery(rawQuery))
    }

    private fun extractAuthorityBeforePath(authorityAndPath: String): String {
        val firstSlash = authorityAndPath.indexOf('/')
        if (firstSlash < 0) return authorityAndPath
        val lastAt = authorityAndPath.lastIndexOf('@')
        if (lastAt > firstSlash) {
            val afterAt = authorityAndPath.substring(lastAt + 1)
            val candidateHostPort = afterAt.substringBefore('/')
            if (splitHostPort(candidateHostPort).second in 1..65535) {
                return authorityAndPath.substring(0, lastAt + 1) + candidateHostPort
            }
        }
        return authorityAndPath.substring(0, firstSlash)
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int> {
        val trimmed = hostPort.trim()
        if (trimmed.isEmpty()) return "" to -1
        return if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) return "" to -1
            val host = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: -1 else -1
            host to port
        } else {
            val lastColon = trimmed.lastIndexOf(':')
            if (lastColon <= 0) return "" to -1
            val host = trimmed.substring(0, lastColon).trim()
            val port = trimmed.substring(lastColon + 1).toIntOrNull() ?: -1
            host to port
        }
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else decodeUrl(pair.substring(0, idx)) to decodeUrl(pair.substring(idx + 1))
            }
            .toMap()
    }

    private fun decodeUrl(value: String): String {
        if (value.isEmpty()) return ""
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun isIpLiteral(host: String): Boolean {
        return host.contains(':') || host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$"))
    }

    private fun decodeBase64Flexible(input: String): String? {
        val clean = input.replace("\\s".toRegex(), "").trimEnd('=')
        if (clean.isEmpty()) return null
        val standard = clean.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            1 -> return null
            else -> standard
        }
        for (flags in listOf(Base64.NO_WRAP, Base64.DEFAULT)) {
            val decoded = runCatching {
                String(Base64.decode(padded, flags), Charsets.UTF_8)
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        return null
    }
}

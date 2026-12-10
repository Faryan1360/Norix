package com.example.domain

import android.util.Base64
import com.example.data.local.VpnConfigEntity
import com.example.data.local.VpnProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

data class ValidationResult(
    val isValid: Boolean,
    val config: VpnConfigEntity? = null,
    val reason: String
)

object ConfigParserAndValidator {

    private val SUPPORTED_SCHEMES = listOf(
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hy2://",
        "hysteria2://",
        "tuic://",
        "wireguard://",
        "wg://",
        "warp://"
    )

    private val INLINE_URI_REGEX = Regex(
        """(?i)(?:vless|vmess|trojan|ss|hy2|hysteria2|tuic|wireguard|wg|warp)://[^\s<>"'`]+"""
    )

    private val UUID_REGEX = Regex(
        """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"""
    )

    private val SAFE_SS_METHODS = setOf(
        "aes-128-gcm",
        "aes-256-gcm",
        "chacha20-ietf-poly1305",
        "xchacha20-ietf-poly1305",
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    )

    private val SUPPORTED_STREAM_TRANSPORTS = setOf(
        "tcp", "raw", "ws", "websocket", "grpc", "httpupgrade", "http", "h2"
    )

    fun decodeSubscriptionPayload(rawBody: String): List<String> {
        val trimmed = rawBody.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList()

        // Single/multi-outbound sing-box JSON or JSONC (e.g. //profile-title headers before '{')
        extractSingBoxJsonCandidate(trimmed)?.let { jsonCandidate ->
            return listOf(jsonCandidate)
        }

        // Plaintext URI list, Markdown, or HTML page (such as Telegram t.me/s/ preview)
        val directLines = extractSupportedLines(trimmed)
        if (directLines.isNotEmpty()) {
            return directLines
        }

        // Skip Base64 fallback for HTML error/preview pages
        if (looksLikeHtml(trimmed)) return emptyList()

        // Otherwise attempt Base64 decoding (standard for V2Ray subscription feeds)
        val decoded = tryDecodeBase64(trimmed) ?: return emptyList()
        val decodedTrimmed = decoded.removePrefix("\uFEFF").trim()
        extractSingBoxJsonCandidate(decodedTrimmed)?.let { jsonCandidate ->
            return listOf(jsonCandidate)
        }
        return extractSupportedLines(decodedTrimmed)
    }

    internal fun extractSingBoxJsonCandidate(rawInput: String): String? {
        val clean = rawInput.removePrefix("\uFEFF").trim()
        if (clean.isEmpty() || looksLikeHtml(clean)) return null
        if (clean.startsWith("{") || clean.startsWith("[")) return clean

        val stripped = clean.lineSequence()
            .dropWhile { line ->
                val t = line.trim()
                t.isEmpty() || t.startsWith("//") || t.startsWith("#")
            }
            .filterNot { line ->
                val t = line.trim()
                t.startsWith("//") || t.startsWith("#")
            }
            .joinToString("\n")
            .trim()
        return stripped.takeIf { it.startsWith("{") || it.startsWith("[") }
    }

    private fun looksLikeHtml(text: String): Boolean {
        val sample = text.take(512).lowercase()
        return sample.contains("<!doctype html") ||
            sample.contains("<html") ||
            sample.contains("<div") ||
            sample.contains("<body") ||
            sample.contains("<?xml") ||
            sample.contains("<rss") ||
            sample.contains("<feed")
    }

    private fun normalizeHtmlAndEntities(text: String): String {
        val containsMarkupOrEntities = looksLikeHtml(text) ||
            text.contains("<br", ignoreCase = true) ||
            text.contains("<code>", ignoreCase = true) ||
            text.contains("<description", ignoreCase = true) ||
            text.contains("&lt;", ignoreCase = true) ||
            text.contains("&amp;", ignoreCase = true)
        if (!containsMarkupOrEntities) return text

        return text
            // 1. Unescape tag/attribute entities FIRST (including double-escaped RSS entities)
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
            .replace("&nbsp;", " ")
            // 2. Strip CDATA wrappers & HTML/XML tags now that escaped tags are visible
            .replace("<![CDATA[", "")
            .replace("]]>", "")
            .replace(Regex("(?i)<wbr\\s*/?>"), "")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</?(?:p|div|code|pre|li|tr|td|h[1-6]|blockquote|description|item|title)[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            // 3. Finally unescape query-string ampersands
            .replace("&amp;", "&")
            .replace("&#38;", "&")
    }

    private fun extractSupportedLines(text: String): List<String> {
        val normalized = normalizeHtmlAndEntities(text)
        val collected = linkedSetOf<String>()

        for (rawLine in normalized.lines()) {
            val line = rawLine.trim().trim('`', '"', '\'', ',', ';')
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue

            if (SUPPORTED_SCHEMES.any { line.startsWith(it, ignoreCase = true) }) {
                collected.add(line)
            } else {
                INLINE_URI_REGEX.findAll(line).forEach { match ->
                    val candidate = match.value.trim().trimEnd('.', ',', ';', ')', ']', '`', '"', '\'')
                    if (candidate.isNotEmpty()) {
                        collected.add(candidate)
                    }
                }
            }
        }
        return collected.toList()
    }

    /**
     * Ranks configs so the safest, modern anti-censorship protocols appear first:
     * VLESS+REALITY > Hysteria2/TUIC > VLESS+TLS > Trojan+TLS > VMess+TLS > WireGuard > Shadowsocks AEAD.
     */
    fun securityScore(config: VpnConfigEntity): Int {
        val proto = config.protocol.uppercase()
        val sec = config.security.uppercase()
        return when {
            proto == VpnProtocol.VLESS.name && sec == "REALITY" -> 100
            proto == VpnProtocol.HYSTERIA2.name -> 95
            proto == VpnProtocol.SINGBOX_JSON.name && sec == "REALITY" -> 92
            proto == VpnProtocol.TUIC.name -> 90
            proto == VpnProtocol.VLESS.name && sec == "TLS" -> 85
            proto == VpnProtocol.TROJAN.name && (sec == "TLS" || sec == "REALITY") -> 82
            proto == VpnProtocol.SINGBOX_JSON.name && sec == "TLS" -> 80
            proto == VpnProtocol.VMESS.name && sec == "TLS" -> 72
            proto == VpnProtocol.WIREGUARD.name -> 68
            proto == VpnProtocol.SHADOWSOCKS.name -> 55
            else -> 0
        }
    }

    private fun isInvalidOrLoopbackHost(host: String): Boolean {
        val h = host.trim().trim('[', ']').lowercase()
        if (h.isEmpty() || h.length > 253 || h.any { it.isWhitespace() }) return true
        if (h == "localhost" || h == "::1" || h == "::" || h == "0.0.0.0") return true
        if (h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".invalid") ||
            h.endsWith(".arpa") || h.endsWith(".ir")
        ) {
            return true
        }
        if (!h.contains('.') && !h.contains(':')) return true
        if (h.startsWith(".") || h.endsWith(".") || h.startsWith("-") || h.endsWith("-")) return true
        if (h.contains(':')) {
            val firstGroup = h.substringBefore(':')
            if (firstGroup.startsWith("fe80") || firstGroup.startsWith("fc") || firstGroup.startsWith("fd")) {
                return true
            }
        }
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.") ||
            h.startsWith("169.254.") || h.startsWith("0.")
        ) {
            return true
        }
        if (h.startsWith("172.")) {
            val second = h.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        if (h.startsWith("100.")) {
            val second = h.removePrefix("100.").substringBefore('.').toIntOrNull()
            if (second != null && second in 64..127) return true
        }
        return false
    }

    private fun isAllowsInsecure(params: Map<String, String>): Boolean {
        return params["allowInsecure"] == "1" ||
            params["allow_insecure"] == "1" ||
            params["insecure"] == "1" ||
            params["allowInsecure"].equals("true", ignoreCase = true) ||
            params["allow_insecure"].equals("true", ignoreCase = true) ||
            params["insecure"].equals("true", ignoreCase = true)
    }

    /**
     * Parses a raw payload (single URI, multi-line list, Base64, or sing-box JSON) into verified secure configs.
     */
    fun parseAllConfigs(rawInput: String, sourceName: String = "Manual"): Pair<List<VpnConfigEntity>, Int> {
        val trimmed = rawInput.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList<VpnConfigEntity>() to 0

        val jsonCandidate = extractSingBoxJsonCandidate(trimmed)
        if (jsonCandidate != null) {
            val jsonConfigs = parseSingBoxJsonAll(jsonCandidate, sourceName)
            return if (jsonConfigs.isNotEmpty()) {
                jsonConfigs.distinctBy { it.rawUri } to 0
            } else {
                emptyList<VpnConfigEntity>() to 1
            }
        }

        val lines = decodeSubscriptionPayload(trimmed)
        if (lines.isEmpty()) return emptyList<VpnConfigEntity>() to 1

        val valid = mutableListOf<VpnConfigEntity>()
        var rejected = 0
        for (line in lines) {
            val innerJson = extractSingBoxJsonCandidate(line)
            if (innerJson != null) {
                val jsonConfigs = parseSingBoxJsonAll(innerJson, sourceName)
                if (jsonConfigs.isNotEmpty()) valid.addAll(jsonConfigs) else rejected++
            } else {
                val res = checkConfig(line, sourceName)
                if (res.isValid && res.config != null) {
                    valid.add(res.config)
                } else {
                    rejected++
                }
            }
        }
        return valid.distinctBy { it.rawUri } to rejected
    }

    fun checkConfig(rawInput: String, sourceName: String = "Manual"): ValidationResult {
        val trimmed = rawInput.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) {
            return ValidationResult(false, null, "Config text is empty.")
        }

        val jsonCandidate = extractSingBoxJsonCandidate(trimmed)
        if (jsonCandidate != null) {
            val all = parseSingBoxJsonAll(jsonCandidate, sourceName)
            return if (all.isNotEmpty()) {
                ValidationResult(true, all.first(), all.first().validationNote)
            } else {
                parseSingBoxJson(jsonCandidate, sourceName)
            }
        }

        val uriInput = if (trimmed.contains("&amp;", ignoreCase = true)) {
            trimmed.replace("&amp;", "&")
        } else {
            trimmed
        }
        val lower = uriInput.lowercase()
        return when {
            lower.startsWith("vless://") -> parseUriProtocol(uriInput, VpnProtocol.VLESS, sourceName)
            lower.startsWith("trojan://") -> parseUriProtocol(uriInput, VpnProtocol.TROJAN, sourceName)
            lower.startsWith("hy2://") || lower.startsWith("hysteria2://") ->
                parseUriProtocol(uriInput, VpnProtocol.HYSTERIA2, sourceName)
            lower.startsWith("tuic://") -> parseUriProtocol(uriInput, VpnProtocol.TUIC, sourceName)
            lower.startsWith("wg://") ||
                lower.startsWith("wireguard://") ||
                lower.startsWith("warp://") ->
                parseUriProtocol(uriInput, VpnProtocol.WIREGUARD, sourceName)
            lower.startsWith("vmess://") -> parseVmess(uriInput, sourceName)
            lower.startsWith("ss://") -> parseShadowsocks(uriInput, sourceName)
            else -> ValidationResult(
                false,
                null,
                "Unsupported protocol. Allowed: vless, vmess, trojan, hy2, tuic, ss, wg, or sing-box JSON."
            )
        }
    }

    /**
     * Resilient URI parser enforcing encryption (TLS/REALITY), strong credentials,
     * compatible transports, and verified public endpoints.
     */
    private fun parseUriProtocol(
        rawUri: String,
        protocol: VpnProtocol,
        sourceName: String
    ): ValidationResult {
        return try {
            val afterScheme = rawUri.substringAfter("://", "")
            if (afterScheme.isBlank()) {
                return ValidationResult(false, null, "Config content after scheme is empty.")
            }

            val hashIdx = afterScheme.indexOf('#')
            val mainAndQuery = if (hashIdx >= 0) afterScheme.substring(0, hashIdx) else afterScheme
            val rawFragment = if (hashIdx >= 0) afterScheme.substring(hashIdx + 1) else ""

            val queryIdx = mainAndQuery.indexOf('?')
            val authorityAndPath = if (queryIdx >= 0) mainAndQuery.substring(0, queryIdx) else mainAndQuery
            val rawQuery = if (queryIdx >= 0) mainAndQuery.substring(queryIdx + 1) else ""

            val authority = extractAuthorityBeforePath(authorityAndPath)
            val atIdx = authority.lastIndexOf('@')
            val credential = if (atIdx >= 0) decodeUrlComponent(authority.substring(0, atIdx).trim()) else ""
            val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1).trim() else authority.trim()

            val (host, port) = splitHostPort(hostPort)
            if (isInvalidOrLoopbackHost(host)) {
                return ValidationResult(false, null, "Server address ($host) is local or invalid.")
            }
            if (port !in 1..65535) {
                return ValidationResult(false, null, "Invalid port ($port). Must be between 1 and 65535.")
            }

            val queryParams = parseQueryParams(rawQuery)
            if (isAllowsInsecure(queryParams)) {
                return ValidationResult(false, null, "Rejected: insecure TLS certificate verification is disabled.")
            }

            when (protocol) {
                VpnProtocol.VLESS -> {
                    if (!UUID_REGEX.matches(credential)) {
                        return ValidationResult(false, null, "Rejected: VLESS requires a valid UUID.")
                    }
                }
                VpnProtocol.TUIC -> {
                    val uuidPart = credential.substringBefore(":")
                    if (!UUID_REGEX.matches(uuidPart)) {
                        return ValidationResult(false, null, "Rejected: TUIC requires a valid UUID.")
                    }
                }
                VpnProtocol.TROJAN, VpnProtocol.HYSTERIA2 -> {
                    if (credential.isBlank()) {
                        return ValidationResult(false, null, "Missing password credential in config.")
                    }
                }
                VpnProtocol.WIREGUARD -> {
                    val privateKey = credential.ifBlank { queryParams["privatekey"].orEmpty().trim() }.replace(' ', '+').trim()
                    val publicKey = queryParams["publickey"].orEmpty().replace(' ', '+').trim()
                    if (privateKey.length < 32 || publicKey.length < 32) {
                        return ValidationResult(false, null, "Rejected: WireGuard requires valid private and public keys.")
                    }
                }
                else -> Unit
            }

            val security = queryParams["security"]?.lowercase()?.ifBlank { null }
                ?: when (protocol) {
                    VpnProtocol.HYSTERIA2, VpnProtocol.TUIC -> "tls"
                    VpnProtocol.WIREGUARD -> "curve25519"
                    VpnProtocol.TROJAN -> "tls"
                    else -> "none"
                }

            if (protocol != VpnProtocol.WIREGUARD && security != "tls" && security != "reality") {
                return ValidationResult(false, null, "Rejected: unencrypted ${protocol.displayName} config (requires TLS or REALITY).")
            }

            if (security == "reality" && queryParams["pbk"].isNullOrBlank()) {
                return ValidationResult(false, null, "REALITY config is missing a valid public key (pbk).")
            }

            val rawTransport = queryParams["type"]?.lowercase()?.ifBlank { null }
                ?: if (protocol == VpnProtocol.HYSTERIA2 || protocol == VpnProtocol.TUIC) "quic"
                else if (protocol == VpnProtocol.WIREGUARD) "udp"
                else "tcp"
            val transport = if (rawTransport == "raw") "tcp" else rawTransport

            if (protocol in listOf(VpnProtocol.VLESS, VpnProtocol.TROJAN) &&
                transport !in SUPPORTED_STREAM_TRANSPORTS
            ) {
                return ValidationResult(false, null, "Unsupported or unstable transport ($transport) for core.")
            }

            val remark = rawFragment.takeIf { it.isNotBlank() }?.let { decodeUrlComponent(it).trim() }
                ?.takeIf { it.isNotBlank() }
                ?: "${protocol.displayName} • $host"

            val entity = VpnConfigEntity(
                name = remark,
                protocol = protocol.name,
                serverHost = host,
                serverPort = port,
                security = security.uppercase(),
                transport = transport.uppercase(),
                rawUri = rawUri,
                sourceName = sourceName,
                isValid = true,
                validationNote = "Verified (${protocol.displayName} / ${security.uppercase()})"
            )
            ValidationResult(true, entity, entity.validationNote)
        } catch (e: Exception) {
            ValidationResult(false, null, "URI parse error: ${e.localizedMessage ?: "Invalid"}")
        }
    }

    private fun parseVmess(rawUri: String, sourceName: String): ValidationResult {
        val afterScheme = rawUri.substringAfter("vmess://", "").trim()
        val payload = afterScheme.substringBefore('#').trim()
        val fallbackRemark = afterScheme.substringAfter('#', "").trim()

        val decoded = tryDecodeBase64(payload)
            ?: return ValidationResult(false, null, "Invalid Base64 encoding in VMess link.")

        return try {
            val json = JSONObject(decoded)
            val host = json.optString("add").trim()
            val port = json.optString("port").toIntOrNull() ?: json.optInt("port", -1)
            val id = json.optString("id").trim()
            val ps = json.optString("ps").trim()
            val net = json.optString("net", "tcp").ifBlank { "tcp" }.lowercase()
            val tls = json.optString("tls", "none").ifBlank { "none" }.lowercase()

            if (isInvalidOrLoopbackHost(host)) {
                return ValidationResult(false, null, "VMess server address (add) is invalid or local.")
            }
            if (port !in 1..65535) {
                return ValidationResult(false, null, "Invalid VMess port ($port).")
            }
            if (!UUID_REGEX.matches(id)) {
                return ValidationResult(false, null, "Rejected: VMess requires a valid UUID.")
            }
            if (tls != "tls") {
                return ValidationResult(false, null, "Rejected: unencrypted VMess config (TLS required).")
            }
            if (net !in SUPPORTED_STREAM_TRANSPORTS) {
                return ValidationResult(false, null, "Unsupported or unstable VMess transport ($net).")
            }

            val name = ps.ifBlank {
                decodeUrlComponent(fallbackRemark).trim().ifBlank { "VMess • $host" }
            }
            val entity = VpnConfigEntity(
                name = name,
                protocol = VpnProtocol.VMESS.name,
                serverHost = host,
                serverPort = port,
                security = tls.uppercase(),
                transport = net.uppercase(),
                rawUri = rawUri,
                sourceName = sourceName,
                isValid = true,
                validationNote = "Verified (VMess / TLS)"
            )
            ValidationResult(true, entity, entity.validationNote)
        } catch (_: Exception) {
            ValidationResult(false, null, "Invalid inner VMess JSON structure.")
        }
    }

    private fun parseShadowsocks(rawUri: String, sourceName: String): ValidationResult {
        return try {
            val withoutScheme = rawUri.substringAfter("ss://")
            val fragmentPart = withoutScheme.substringAfter("#", "")
            val mainPart = withoutScheme.substringBefore("#").substringBefore("?")

            val (method, password, host, port) = if (mainPart.contains("@")) {
                val userInfoRaw = mainPart.substringBeforeLast("@")
                val serverPart = mainPart.substringAfterLast("@").substringBefore("/")
                val (h, p) = splitHostPort(serverPart)
                val decodedUser = if (userInfoRaw.contains(":")) {
                    decodeUrlComponent(userInfoRaw)
                } else {
                    tryDecodeBase64(userInfoRaw) ?: userInfoRaw
                }
                val m = decodedUser.substringBefore(":").trim().lowercase()
                val pwd = decodedUser.substringAfter(":", "")
                listOf(m, pwd, h, p.toString())
            } else {
                val decoded = tryDecodeBase64(mainPart)
                    ?: return ValidationResult(false, null, "Invalid Base64 format in Shadowsocks link.")
                if (!decoded.contains("@")) {
                    return ValidationResult(false, null, "Invalid Shadowsocks structure.")
                }
                val userPart = decoded.substringBeforeLast("@")
                val serverPart = decoded.substringAfterLast("@").substringBefore("/")
                val (h, p) = splitHostPort(serverPart)
                val m = userPart.substringBefore(":").trim().lowercase()
                val pwd = userPart.substringAfter(":", "")
                listOf(m, pwd, h, p.toString())
            }

            val parsedPort = port.toIntOrNull() ?: -1
            if (isInvalidOrLoopbackHost(host) || parsedPort !in 1..65535) {
                return ValidationResult(false, null, "Invalid Shadowsocks server or port.")
            }
            if (method !in SAFE_SS_METHODS || password.isBlank()) {
                return ValidationResult(false, null, "Rejected: Shadowsocks requires a modern AEAD cipher.")
            }

            val remark = fragmentPart.takeIf { it.isNotBlank() }?.let { decodeUrlComponent(it).trim() }
                ?.takeIf { it.isNotBlank() }
                ?: "Shadowsocks • $host"

            val entity = VpnConfigEntity(
                name = remark,
                protocol = VpnProtocol.SHADOWSOCKS.name,
                serverHost = host,
                serverPort = parsedPort,
                security = "AEAD",
                transport = "TCP",
                rawUri = rawUri,
                sourceName = sourceName,
                isValid = true,
                validationNote = "Verified (Shadowsocks / AEAD)"
            )
            ValidationResult(true, entity, entity.validationNote)
        } catch (_: Exception) {
            ValidationResult(false, null, "Failed to parse Shadowsocks link.")
        }
    }

    private fun parseSingBoxJsonAll(rawJson: String, sourceName: String): List<VpnConfigEntity> {
        return try {
            val trimmed = extractSingBoxJsonCandidate(rawJson) ?: return emptyList()
            val outbounds: JSONArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> {
                    val root = JSONObject(trimmed)
                    when {
                        root.optJSONArray("outbounds") != null -> root.getJSONArray("outbounds")
                        root.optJSONArray("endpoints") != null -> root.getJSONArray("endpoints")
                        root.optString("type").isNotBlank() -> JSONArray().put(root)
                        else -> return emptyList()
                    }
                }
            }
            val results = mutableListOf<VpnConfigEntity>()

            for (i in 0 until outbounds.length()) {
                val item = outbounds.optJSONObject(i) ?: continue
                val type = item.optString("type").lowercase()
                if (type !in listOf("vless", "vmess", "trojan", "hysteria2", "tuic", "shadowsocks", "wireguard")) {
                    continue
                }
                val peerObj = item.optJSONArray("peers")?.optJSONObject(0)
                val host = item.optString("server").ifBlank { peerObj?.optString("address").orEmpty() }.trim()
                val port = item.optInt("server_port", -1).takeIf { it in 1..65535 }
                    ?: item.optString("server_port").toIntOrNull()
                    ?: peerObj?.optInt("port", -1)
                    ?: -1
                if (isInvalidOrLoopbackHost(host) || port !in 1..65535) continue

                val tlsObj = item.optJSONObject("tls")
                if (tlsObj?.optBoolean("insecure", false) == true) continue

                val realityEnabled = tlsObj?.optJSONObject("reality")?.optBoolean("enabled", false) == true
                val tlsExplicit = tlsObj?.has("enabled") == true
                val tlsEnabled = when {
                    tlsObj == null -> false
                    tlsExplicit -> tlsObj.optBoolean("enabled", false)
                    type in listOf("tuic", "hysteria2") -> true
                    else -> false
                }
                if (type in listOf("vless", "vmess", "trojan", "hysteria2", "tuic") &&
                    !tlsEnabled && !realityEnabled
                ) {
                    continue
                }
                if (type == "shadowsocks") {
                    val ssMethod = item.optString("method").trim().lowercase()
                    if (ssMethod !in SAFE_SS_METHODS) continue
                }
                if (type == "wireguard") {
                    val priv = item.optString("private_key").trim()
                    val pub = item.optString("peer_public_key").ifBlank { peerObj?.optString("public_key").orEmpty() }.trim()
                    if (priv.length < 32 || pub.length < 32) continue
                }

                // Strip unsupported stream transports that crash sing-box 1.13
                val transportType = item.optJSONObject("transport")?.optString("type")?.lowercase().orEmpty()
                if (transportType.isNotBlank() && transportType !in SUPPORTED_STREAM_TRANSPORTS) {
                    continue
                }

                val tag = item.optString("tag").ifBlank { "sing-box • $host" }
                val security = when {
                    realityEnabled -> "REALITY"
                    tlsEnabled -> "TLS"
                    type == "wireguard" -> "CURVE25519"
                    else -> "AEAD"
                }

                val normalizedItem = JSONObject(item.toString()).apply {
                    if ((tlsEnabled || realityEnabled) && tlsObj != null && !tlsObj.has("enabled")) {
                        put("tls", JSONObject(tlsObj.toString()).put("enabled", true))
                    }
                }
                val singleOutboundJson = JSONObject().apply {
                    put("outbounds", JSONArray().put(normalizedItem))
                }.toString()

                results.add(
                    VpnConfigEntity(
                        name = tag,
                        protocol = VpnProtocol.SINGBOX_JSON.name,
                        serverHost = host,
                        serverPort = port,
                        security = security,
                        transport = type.uppercase(),
                        rawUri = singleOutboundJson,
                        sourceName = sourceName,
                        isValid = true,
                        validationNote = "Verified (sing-box ${type.uppercase()})"
                    )
                )
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseSingBoxJson(rawJson: String, sourceName: String): ValidationResult {
        return try {
            val trimmed = extractSingBoxJsonCandidate(rawJson)
                ?: return ValidationResult(false, null, "sing-box JSON is missing the outbounds array.")
            val outbounds: JSONArray = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                when {
                    root.optJSONArray("outbounds") != null -> root.getJSONArray("outbounds")
                    root.optJSONArray("endpoints") != null -> root.getJSONArray("endpoints")
                    root.optString("type").isNotBlank() -> JSONArray().put(root)
                    else -> return ValidationResult(false, null, "sing-box JSON is missing the outbounds array.")
                }
            }

            var targetOutbound: JSONObject? = null
            for (i in 0 until outbounds.length()) {
                val item = outbounds.optJSONObject(i) ?: continue
                val type = item.optString("type").lowercase()
                if (type in listOf("vless", "vmess", "trojan", "hysteria2", "tuic", "shadowsocks", "wireguard")) {
                    targetOutbound = item
                    break
                }
            }

            if (targetOutbound == null) {
                return ValidationResult(false, null, "No valid proxy outbound found in sing-box JSON.")
            }

            val peerObj = targetOutbound.optJSONArray("peers")?.optJSONObject(0)
            val host = targetOutbound.optString("server").ifBlank { peerObj?.optString("address").orEmpty() }.trim()
            val port = targetOutbound.optInt("server_port", -1).takeIf { it in 1..65535 }
                ?: targetOutbound.optString("server_port").toIntOrNull()
                ?: peerObj?.optInt("port", -1)
                ?: -1
            if (isInvalidOrLoopbackHost(host) || port !in 1..65535) {
                return ValidationResult(false, null, "Invalid server host or port in sing-box JSON.")
            }

            val parsed = parseSingBoxJsonAll(rawJson, sourceName).firstOrNull()
            if (parsed != null) ValidationResult(true, parsed, parsed.validationNote)
            else ValidationResult(false, null, "Rejected: sing-box outbound does not meet security requirements.")
        } catch (e: Exception) {
            ValidationResult(false, null, "Invalid JSON format: ${e.localizedMessage ?: ""}")
        }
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

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else decodeUrlComponent(pair.substring(0, idx)) to decodeUrlComponent(pair.substring(idx + 1))
            }
            .toMap()
    }

    private fun decodeUrlComponent(value: String): String {
        if (value.isEmpty()) return ""
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun tryDecodeBase64(input: String): String? {
        val clean = input.replace("\\s".toRegex(), "").trimEnd('=')
        if (clean.isEmpty()) return null
        val standard = clean.replace('-', '+').replace('_', '/')
        val normalized = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            1 -> return null
            else -> standard
        }

        for (flags in listOf(Base64.NO_WRAP, Base64.DEFAULT)) {
            val decoded = runCatching {
                val bytes = Base64.decode(normalized, flags)
                String(bytes, Charsets.UTF_8)
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        return null
    }
}

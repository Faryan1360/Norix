package com.example.domain

import android.content.Context
import android.util.Base64
import com.example.data.local.UserSettings
import com.example.data.local.VpnConfigEntity
import com.example.vpn.LibboxInitializer
import com.example.vpn.SingBoxConfigBuilder
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class ExitIpInfo(
    val ip: String,
    val countryCode: String,
    val colo: String = ""
)

object LatencyTester {

    private val probeClient: OkHttpClient by lazy {
        SubscriptionFetcher.sharedOkHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Measures real TCP handshake latency (in milliseconds) to the target server host and port.
     * Returns null if unreachable or timed out.
     */
    suspend fun measureTcpLatency(host: String, port: Int, timeoutMs: Int = 2500): Int? =
        withContext(Dispatchers.IO) {
            runCatching {
                Socket().use { socket ->
                    val start = System.nanoTime()
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt()
                    elapsedMs.coerceAtLeast(1)
                }
            }.getOrNull()
        }

    fun isQuicOrUdpOnly(config: VpnConfigEntity): Boolean {
        val p = config.protocol.uppercase()
        val t = config.transport.uppercase()
        return p in setOf("TUIC", "HYSTERIA2", "WIREGUARD") ||
            (p == "SINGBOX_JSON" && t in setOf("TUIC", "HYSTERIA2", "WIREGUARD"))
    }

    /**
     * Measures effective handshake latency for a VPN config:
     * - For TLS stream protocols (VLESS+TLS, TROJAN+TLS, VMESS+TLS, and TCP/WS/gRPC SINGBOX_JSON),
     *   performs TCP + TLS SNI ClientHello handshake so SNI DPI resets are detected early.
     * - For REALITY, SHADOWSOCKS, or QUIC/UDP nodes, performs a fast TCP probe fallback.
     */
    suspend fun measureEffectiveLatency(config: VpnConfigEntity, timeoutMs: Int = 1800): Int? =
        withContext(Dispatchers.IO) {
            val isTlsStreamSingBox = config.protocol.equals("SINGBOX_JSON", ignoreCase = true) &&
                config.transport.uppercase() in setOf("VLESS", "TROJAN", "VMESS") &&
                config.security.equals("TLS", ignoreCase = true)
            val shouldProbeTls = (config.security.equals("TLS", ignoreCase = true) &&
                config.protocol in setOf("VLESS", "TROJAN", "VMESS") &&
                config.transport !in setOf("QUIC", "UDP")) || isTlsStreamSingBox

            if (!shouldProbeTls) {
                return@withContext measureTcpLatency(config.serverHost, config.serverPort, timeoutMs)
            }

            val sni = extractSniHost(config)
            runCatching {
                Socket().use { rawSocket ->
                    rawSocket.soTimeout = timeoutMs
                    val start = System.nanoTime()
                    rawSocket.connect(InetSocketAddress(config.serverHost, config.serverPort), timeoutMs)
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val sslSocket = factory.createSocket(
                        rawSocket,
                        sni,
                        config.serverPort,
                        true
                    ) as SSLSocket
                    sslSocket.use { tlsSocket ->
                        tlsSocket.soTimeout = timeoutMs
                        if (!isIpLiteral(sni)) {
                            tlsSocket.sslParameters = tlsSocket.sslParameters.apply {
                                serverNames = listOf(SNIHostName(sni))
                                endpointIdentificationAlgorithm = "HTTPS"
                            }
                        }
                        tlsSocket.startHandshake()
                        val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt()
                        elapsedMs.coerceAtLeast(1)
                    }
                }
            }.getOrNull()
        }

    /**
     * Performs a real end-to-end SOCKS5 RFC-1928 DOMAINNAME CONNECT + TLS HTTPS /generate_204 probe
     * directly through the running sing-box tunnel (`127.0.0.1:socksPort`).
     *
     * Because domain resolution is delegated to sing-box (ATYP = DOMAINNAME), carrier DNS poisoning
     * cannot interfere, and a non-null result proves DNS + proxy handshake + remote egress all work.
     */
    suspend fun measureSocksProxy204Latency(socksPort: Int, timeoutMs: Int = 3200): Int? =
        withContext(Dispatchers.IO) {
            if (socksPort !in 1..65535) return@withContext null
            coroutineScope {
                val primary = async {
                    probeHttps204OverSocks5(socksPort, "cp.cloudflare.com", "/generate_204", timeoutMs)
                }
                val secondary = async {
                    probeHttps204OverSocks5(socksPort, "www.gstatic.com", "/generate_204", timeoutMs)
                }
                val (winner, other) = select<Pair<Int?, kotlinx.coroutines.Deferred<Int?>>> {
                    primary.onAwait { res -> res to secondary }
                    secondary.onAwait { res -> res to primary }
                }
                val finalResult = winner ?: other.await()
                coroutineContext[Job]?.cancelChildren()
                finalResult
            }
        }

    /**
     * Measures real HTTP 204 connectivity latency (generate_204).
     * When [activeSocksPort] is provided, routes the probe inside the active sing-box tunnel even
     * though SeparNet itself is excluded from TUN.
     */
    suspend fun measureHttp204Latency(activeSocksPort: Int = 0): Int? = withContext(Dispatchers.IO) {
        if (activeSocksPort in 1..65535) {
            return@withContext measureSocksProxy204Latency(activeSocksPort, timeoutMs = 4000)
        }
        val urls = listOf(
            "https://cp.cloudflare.com/generate_204",
            "https://www.gstatic.com/generate_204"
        )
        for (url in urls) {
            val result = runCatching {
                val request = Request.Builder()
                    .url(url)
                    .head()
                    .build()
                val start = System.nanoTime()
                probeClient.newCall(request).execute().use { response ->
                    if (response.code == 204 || response.isSuccessful) {
                        val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt()
                        elapsedMs.coerceAtLeast(1)
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (result != null) return@withContext result
        }
        null
    }

    private fun connectLocalSocksWithRetry(port: Int, timeoutMs: Int): Socket {
        var lastError: Exception? = null
        repeat(6) { attempt ->
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs.coerceAtMost(1000))
                return socket
            } catch (e: java.net.ConnectException) {
                runCatching { socket.close() }
                lastError = e
                if (attempt < 5) {
                    runCatching { Thread.sleep(45) }
                }
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
        throw (lastError ?: java.net.ConnectException("Unable to reach 127.0.0.1:$port"))
    }

    private suspend fun probeHttps204OverSocks5(
        socksPort: Int,
        targetHost: String,
        targetPath: String,
        timeoutMs: Int
    ): Int? {
        val activeSocketRef = AtomicReference<Socket?>(null)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            activeSocketRef.getAndSet(null)?.let { s -> runCatching { s.close() } }
        }
        return try {
            runCatching {
                val start = System.nanoTime()
                connectLocalSocksWithRetry(socksPort, timeoutMs).use { rawSocket ->
                    activeSocketRef.set(rawSocket)

                    val out = rawSocket.getOutputStream()
                    val input = BufferedInputStream(rawSocket.getInputStream())

                    // SOCKS5 Greeting: VER=5, NMETHODS=1, NO AUTH=0
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                    out.flush()
                    val methodReply = readExactBytes(input, 2)
                    if (methodReply[0] != 0x05.toByte() || methodReply[1] != 0x00.toByte()) {
                        return@runCatching null
                    }

                    // SOCKS5 CONNECT with ATYP=0x03 (DOMAINNAME) -> ATYP resolved remotely by sing-box
                    val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
                    val connectReq = ByteArray(7 + hostBytes.size)
                    connectReq[0] = 0x05 // VER
                    connectReq[1] = 0x01 // CMD CONNECT
                    connectReq[2] = 0x00 // RSV
                    connectReq[3] = 0x03 // ATYP DOMAINNAME
                    connectReq[4] = hostBytes.size.toByte()
                    System.arraycopy(hostBytes, 0, connectReq, 5, hostBytes.size)
                    connectReq[5 + hostBytes.size] = ((443 shr 8) and 0xFF).toByte()
                    connectReq[6 + hostBytes.size] = (443 and 0xFF).toByte()
                    out.write(connectReq)
                    out.flush()

                    val respHeader = readExactBytes(input, 4)
                    if (respHeader[0] != 0x05.toByte() || respHeader[1] != 0x00.toByte()) {
                        return@runCatching null
                    }
                    val bindAddrLen = when (respHeader[3].toInt() and 0xFF) {
                        0x01 -> 4
                        0x04 -> 16
                        0x03 -> (readExactBytes(input, 1)[0].toInt() and 0xFF)
                        else -> return@runCatching null
                    }
                    readExactBytes(input, bindAddrLen + 2)

                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val sslSocket = factory.createSocket(rawSocket, targetHost, 443, true) as SSLSocket
                    activeSocketRef.set(sslSocket)
                    sslSocket.use { tlsSocket ->
                        tlsSocket.soTimeout = timeoutMs
                        tlsSocket.sslParameters = tlsSocket.sslParameters.apply {
                            serverNames = listOf(SNIHostName(targetHost))
                            endpointIdentificationAlgorithm = "HTTPS"
                        }
                        tlsSocket.startHandshake()

                        val httpReq = "HEAD $targetPath HTTP/1.1\r\n" +
                            "Host: $targetHost\r\n" +
                            "User-Agent: Norix\r\n" +
                            "Connection: close\r\n\r\n"
                        tlsSocket.outputStream.write(httpReq.toByteArray(Charsets.US_ASCII))
                        tlsSocket.outputStream.flush()

                        val statusLine = readAsciiLine(tlsSocket.inputStream)
                        val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
                        if (code == 204 || code in 200..299) {
                            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt()
                            elapsedMs.coerceAtLeast(1)
                        } else {
                            null
                        }
                    }
                }
            }.getOrNull()
        } finally {
            cancelHandle?.dispose()
            activeSocketRef.set(null)
        }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read <= 0) throw IllegalStateException("Unexpected EOF")
            offset += read
        }
        return buf
    }

    private fun readAsciiLine(input: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 256) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun extractSniHost(config: VpnConfigEntity): String {
        val raw = config.rawUri.trim()
        val lower = raw.lowercase()
        if (raw.startsWith("{")) {
            val sni = runCatching {
                val root = JSONObject(raw)
                val out = root.optJSONArray("outbounds")?.optJSONObject(0) ?: root
                out.optJSONObject("tls")?.optString("server_name")?.ifBlank { null }
                    ?: out.optJSONObject("transport")?.optJSONObject("headers")?.optString("Host")?.ifBlank { null }
                    ?: out.optJSONObject("transport")?.optString("host")?.ifBlank { null }
            }.getOrNull()
            if (!sni.isNullOrBlank()) return sni.trim()
            return config.serverHost
        }
        if (lower.startsWith("vmess://")) {
            val payload = raw.substringAfter("vmess://", "").substringBefore('#').trim()
            val clean = payload.replace("\\s".toRegex(), "").trimEnd('=')
            val padded = when (clean.length % 4) {
                2 -> "$clean=="
                3 -> "$clean="
                1 -> ""
                else -> clean
            }
            if (padded.isNotEmpty()) {
                val decoded = runCatching {
                    String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
                }.getOrNull()
                if (!decoded.isNullOrBlank()) {
                    val json = runCatching { JSONObject(decoded) }.getOrNull()
                    val vmessSni = json?.optString("sni")?.ifBlank { null }
                        ?: json?.optString("host")?.ifBlank { null }
                    if (!vmessSni.isNullOrBlank()) return vmessSni.trim()
                }
            }
            return config.serverHost
        }

        val query = raw.substringBefore('#').substringAfter('?', "")
        if (query.isNotBlank()) {
            val params = query.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else decodeParam(pair.substring(0, idx)).lowercase() to decodeParam(pair.substring(idx + 1)).trim()
            }.toMap()
            val sni = params["sni"]?.ifBlank { null }
                ?: params["peer"]?.ifBlank { null }
                ?: params["host"]?.ifBlank { null }
            if (!sni.isNullOrBlank()) return sni
        }
        return config.serverHost
    }

    private fun decodeParam(value: String): String {
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    /**
     * Queries Cloudflare's trace endpoint over the running SOCKS5 probe port to determine
     * the real external exit IP and 2-letter country code while VPN is active.
     */
    suspend fun fetchTunnelExitInfo(socksPort: Int, timeoutMs: Int = 4000): ExitIpInfo? =
        withContext(Dispatchers.IO) {
            if (socksPort !in 1..65535) return@withContext null
            runCatching {
                connectLocalSocksWithRetry(socksPort, timeoutMs).use { rawSocket ->

                    val out = rawSocket.getOutputStream()
                    val input = BufferedInputStream(rawSocket.getInputStream())
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                    out.flush()
                    val methodReply = readExactBytes(input, 2)
                    if (methodReply[0] != 0x05.toByte() || methodReply[1] != 0x00.toByte()) {
                        return@runCatching null
                    }

                    val targetHost = "1.1.1.1"
                    val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
                    val connectReq = ByteArray(7 + hostBytes.size)
                    connectReq[0] = 0x05
                    connectReq[1] = 0x01
                    connectReq[2] = 0x00
                    connectReq[3] = 0x03
                    connectReq[4] = hostBytes.size.toByte()
                    System.arraycopy(hostBytes, 0, connectReq, 5, hostBytes.size)
                    connectReq[5 + hostBytes.size] = ((443 shr 8) and 0xFF).toByte()
                    connectReq[6 + hostBytes.size] = (443 and 0xFF).toByte()
                    out.write(connectReq)
                    out.flush()

                    val respHeader = readExactBytes(input, 4)
                    if (respHeader[0] != 0x05.toByte() || respHeader[1] != 0x00.toByte()) {
                        return@runCatching null
                    }
                    val bindAddrLen = when (respHeader[3].toInt() and 0xFF) {
                        0x01 -> 4
                        0x04 -> 16
                        0x03 -> (readExactBytes(input, 1)[0].toInt() and 0xFF)
                        else -> return@runCatching null
                    }
                    readExactBytes(input, bindAddrLen + 2)

                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val sslSocket = factory.createSocket(rawSocket, "cloudflare-dns.com", 443, true) as SSLSocket
                    sslSocket.use { tlsSocket ->
                        tlsSocket.soTimeout = timeoutMs
                        tlsSocket.sslParameters = tlsSocket.sslParameters.apply {
                            serverNames = listOf(SNIHostName("cloudflare-dns.com"))
                        }
                        tlsSocket.startHandshake()

                        val httpReq = "GET /cdn-cgi/trace HTTP/1.1\r\n" +
                            "Host: 1.1.1.1\r\n" +
                            "User-Agent: Norix\r\n" +
                            "Connection: close\r\n\r\n"
                        tlsSocket.outputStream.write(httpReq.toByteArray(Charsets.US_ASCII))
                        tlsSocket.outputStream.flush()

                        var ip = ""
                        var loc = ""
                        var colo = ""
                        tlsSocket.inputStream.bufferedReader().use { reader ->
                            val statusLine = reader.readLine().orEmpty()
                            if (!statusLine.contains("200")) return@runCatching null
                            while (true) {
                                val line = reader.readLine() ?: break
                                when {
                                    line.startsWith("ip=") -> ip = line.removePrefix("ip=").trim()
                                    line.startsWith("loc=") -> loc = line.removePrefix("loc=").trim()
                                    line.startsWith("colo=") -> colo = line.removePrefix("colo=").trim()
                                }
                                if (ip.isNotEmpty() && loc.isNotEmpty() && colo.isNotEmpty()) break
                            }
                        }
                        if (ip.isNotBlank()) ExitIpInfo(ip = ip, countryCode = loc, colo = colo) else null
                    }
                }
            }.getOrNull()
        }

    /**
     * Performs a real batch URL-Test (`generate_204`) through a temporary non-TUN sing-box
     * CommandServer when VPN is disconnected, probing up to 12 configs per batch concurrently.
     * Falls back cleanly if native libbox is unavailable (e.g., JVM unit tests).
     */
    suspend fun measureBatchRealUrlTest(
        context: Context,
        configs: List<VpnConfigEntity>,
        settings: UserSettings
    ): Map<Long, Int?> = withContext(Dispatchers.IO) {
        if (configs.isEmpty()) return@withContext emptyMap()
        val results = LinkedHashMap<Long, Int?>()

        val canUseLibbox = runCatching {
            LibboxInitializer.ensureInitialized(context)
            true
        }.getOrElse { false }

        if (!canUseLibbox) {
            configs.forEach { cfg ->
                results[cfg.id] = measureEffectiveLatency(cfg, 1800)
            }
            return@withContext results
        }

        val chunks = configs.chunked(12)
        for (chunk in chunks) {
            val allocated = chunk.mapNotNull { cfg ->
                val port = runCatching { ServerSocket(0).use { it.localPort } }.getOrDefault(0)
                if (port in 1..65535) port to cfg else null
            }
            if (allocated.isEmpty()) continue

            val batchJson = runCatching {
                SingBoxConfigBuilder.buildProbeBatchConfig(allocated, settings)
            }.getOrNull() ?: continue

            var server: io.nekohasekai.libbox.CommandServer? = null
            try {
                server = Libbox.newCommandServer(NoOpCommandHandler, NonTunPlatformBridge)
                server.startWithTemporaryPort()
                val overrideOpts = OverrideOptions().apply { autoRedirect = false }
                server.startOrReloadService(batchJson, overrideOpts)
                delay(90)

                val chunkLatencies = coroutineScope {
                    allocated.map { (port, cfg) ->
                        async {
                            val ping = measureSocksProxy204Latency(port, timeoutMs = 3200)
                            cfg.id to ping
                        }
                    }.awaitAll()
                }
                chunkLatencies.forEach { (id, ping) ->
                    results[id] = ping
                }
            } catch (_: Throwable) {
                allocated.forEach { (_, cfg) ->
                    if (!results.containsKey(cfg.id)) {
                        results[cfg.id] = null
                    }
                }
            } finally {
                runCatching { server?.closeService() }
                runCatching { server?.close() }
            }
        }
        results
    }

    private object NoOpCommandHandler : CommandServerHandler {
        override fun serviceStop() {}
        override fun serviceReload() {}
        override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus().apply {
            available = false
            enabled = false
        }
        override fun setSystemProxyEnabled(enabled: Boolean) {}
        override fun writeDebugMessage(message: String?) {}
    }

    private object NonTunPlatformBridge : PlatformInterface {
        override fun usePlatformAutoDetectInterfaceControl(): Boolean = false
        override fun autoDetectInterfaceControl(fd: Int) {}
        override fun openTun(options: TunOptions?): Int = -1
        override fun useProcFS(): Boolean = false
        override fun findConnectionOwner(
            ipProtocol: Int,
            sourceAddress: String?,
            sourcePort: Int,
            destinationAddress: String?,
            destinationPort: Int
        ): ConnectionOwner = ConnectionOwner()
        override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {}
        override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {}
        override fun getInterfaces(): NetworkInterfaceIterator = object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = false
            override fun next(): io.nekohasekai.libbox.NetworkInterface {
                throw NoSuchElementException()
            }
        }
        override fun underNetworkExtension(): Boolean = false
        override fun includeAllNetworks(): Boolean = false
        override fun clearDNSCache() {}
        override fun readWIFIState(): WIFIState? = null
        override fun localDNSTransport(): LocalDNSTransport? = null
        override fun systemCertificates(): StringIterator? = null
        override fun sendNotification(notification: LibboxNotification?) {}
    }

    private fun isIpLiteral(host: String): Boolean {
        return host.contains(':') || host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$"))
    }
}

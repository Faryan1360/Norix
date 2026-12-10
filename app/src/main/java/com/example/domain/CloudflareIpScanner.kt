package com.example.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

data class CloudflareScanResult(
    val ip: String,
    val latencyMs: Int,
    val colo: String = ""
)

/**
 * Free on-device Cloudflare Anycast clean-IP scanner.
 * Probes diverse Cloudflare IPv4 prefixes using real TCP + TLS ClientHello + /cdn-cgi/trace
 * to locate non-throttled, non-blocked IPs on restricted ISPs.
 */
object CloudflareIpScanner {

    private val CF_PREFIXES = listOf(
        "104.16", "104.17", "104.18", "104.19", "104.21", "104.22", "104.24",
        "172.64", "172.65", "172.66", "172.67",
        "162.159", "188.114", "141.101", "198.41"
    )

    internal fun generateCandidateIps(count: Int = 24, random: Random = Random.Default): List<String> {
        val picked = linkedSetOf<String>()
        val prefixes = CF_PREFIXES.shuffled(random)
        var idx = 0
        while (picked.size < count && idx < count * 3) {
            val prefix = prefixes[idx % prefixes.size]
            val third = when (prefix) {
                "188.114" -> random.nextInt(96, 100)
                "141.101" -> random.nextInt(64, 128)
                "198.41" -> random.nextInt(128, 255)
                else -> random.nextInt(1, 254)
            }
            val fourth = random.nextInt(2, 250)
            picked.add("$prefix.$third.$fourth")
            idx++
        }
        return picked.toList()
    }

    suspend fun scanCleanIps(
        sampleCount: Int = 24,
        timeoutMs: Int = 2000,
        onProgress: (tested: Int, total: Int) -> Unit = { _, _ -> }
    ): List<CloudflareScanResult> = withContext(Dispatchers.IO) {
        val candidates = generateCandidateIps(sampleCount)
        val semaphore = Semaphore(8)
        var testedCount = 0
        val lock = Any()

        val results = coroutineScope {
            candidates.map { ip ->
                async {
                    semaphore.withPermit {
                        val res = probeCloudflareIp(ip, timeoutMs)
                        val current = synchronized(lock) {
                            testedCount += 1
                            testedCount
                        }
                        onProgress(current, candidates.size)
                        res
                    }
                }
            }.awaitAll()
        }

        results.filterNotNull().sortedBy { it.latencyMs }
    }

    private fun probeCloudflareIp(ip: String, timeoutMs: Int): CloudflareScanResult? {
        return runCatching {
            Socket().use { rawSocket ->
                rawSocket.soTimeout = timeoutMs
                val start = System.nanoTime()
                rawSocket.connect(InetSocketAddress(ip, 443), timeoutMs)
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val sslSocket = factory.createSocket(rawSocket, "cloudflare.com", 443, true) as SSLSocket
                sslSocket.soTimeout = timeoutMs
                sslSocket.sslParameters = sslSocket.sslParameters.apply {
                    serverNames = listOf(SNIHostName("cloudflare.com"))
                }
                sslSocket.startHandshake()

                val req = "GET /cdn-cgi/trace HTTP/1.1\r\n" +
                    "Host: cloudflare.com\r\n" +
                    "User-Agent: Norix\r\n" +
                    "Connection: close\r\n\r\n"
                sslSocket.outputStream.write(req.toByteArray(Charsets.US_ASCII))
                sslSocket.outputStream.flush()

                val reader = BufferedInputStream(sslSocket.inputStream).bufferedReader()
                val statusLine = reader.readLine().orEmpty()
                if (!statusLine.contains("200")) return@runCatching null

                var colo = ""
                var lineCount = 0
                while (lineCount < 35) {
                    val line = reader.readLine() ?: break
                    lineCount++
                    if (line.startsWith("colo=")) {
                        colo = line.removePrefix("colo=").trim()
                        break
                    }
                }
                val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt().coerceAtLeast(1)
                CloudflareScanResult(ip = ip, latencyMs = elapsedMs, colo = colo)
            }
        }.getOrNull()
    }
}

package com.example.domain

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class WarpProfileResult(
    val uri: String,
    val endpoint: String,
    val reserved: String
)

/**
 * Free Cloudflare WARP WireGuard profile generator using RFC 7748 Curve25519 (X25519).
 * Works on all Android versions (API 24+) without paid API keys.
 */
object WarpGenerator {

    private const val WARP_REG_URL = "https://api.cloudflareclient.com/v0a2158/reg"
    private const val DEFAULT_WARP_ENDPOINT = "162.159.192.1"
    private const val DEFAULT_WARP_PORT = 2408

    // Pure-Kotlin RFC 7748 X25519 scalar basepoint multiplication
    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)
    private val BASE_U = BigInteger.valueOf(9)

    internal fun generateX25519KeyPair(random: SecureRandom = SecureRandom()): Pair<String, String> {
        val privBytes = ByteArray(32)
        random.nextBytes(privBytes)
        // Clamp per RFC 7748
        privBytes[0] = (privBytes[0].toInt() and 248).toByte()
        privBytes[31] = (privBytes[31].toInt() and 127).toByte()
        privBytes[31] = (privBytes[31].toInt() or 64).toByte()

        val pubBytes = x25519ScalarMultBase(privBytes)
        return Base64.encodeToString(privBytes, Base64.NO_WRAP) to
            Base64.encodeToString(pubBytes, Base64.NO_WRAP)
    }

    private fun x25519ScalarMultBase(kBytes: ByteArray): ByteArray {
        val k = decodeLittleEndian(kBytes)
        var x1 = BASE_U
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (k.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)

            val daPlusCb = da.add(cb).mod(P)
            val daMinusCb = da.subtract(cb).mod(P)
            x3 = daPlusCb.multiply(daPlusCb).mod(P)
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P)
        }
        if (swap != 0) {
            x2 = x3
            z2 = z3
        }
        val zInv = z2.modPow(P.subtract(BigInteger.valueOf(2L)), P)
        val u = x2.multiply(zInv).mod(P)
        return encodeLittleEndian32(u)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val rev = bytes.reversedArray()
        return BigInteger(1, rev)
    }

    private fun encodeLittleEndian32(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(32)
        // be is big-endian; copy backwards into little-endian 32 bytes
        var outIdx = 0
        for (i in be.size - 1 downTo 0) {
            if (outIdx >= 32) break
            out[outIdx++] = be[i]
        }
        return out
    }

    suspend fun registerFreeWarpProfile(
        okHttpClient: OkHttpClient = SubscriptionFetcher.sharedOkHttpClient,
        socksPort: Int = 0
    ): Result<WarpProfileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val (privKey, pubKey) = generateX25519KeyPair()
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val bodyJson = JSONObject().apply {
                put("key", pubKey)
                put("install_id", "")
                put("fcm_token", "")
                put("tos", isoFormat.format(Date()))
                put("model", "Android")
                put("serial_number", "")
                put("type", "Android")
                put("locale", "en_US")
            }.toString()

            val client = if (socksPort in 1..65535) {
                okHttpClient.newBuilder()
                    .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                    .build()
            } else {
                okHttpClient
            }

            val req = Request.Builder()
                .url(WARP_REG_URL)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", "okhttp/3.12.1")
                .header("CF-Client-Version", "a-6.30-3596")
                .build()

            val respJson = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("WARP registration failed (HTTP ${resp.code})")
                }
                JSONObject(resp.body?.string().orEmpty())
            }

            val configObj = respJson.getJSONObject("config")
            val clientIdB64 = configObj.optString("client_id")
            val reserved = decodeReservedBytes(clientIdB64)

            val iface = configObj.getJSONObject("interface").getJSONObject("addresses")
            val v4 = iface.optString("v4", "172.16.0.2").let { if (it.contains("/")) it else "$it/32" }

            val peer = configObj.getJSONArray("peers").getJSONObject(0)
            val peerPub = peer.getString("public_key")
            val endpointHost = DEFAULT_WARP_ENDPOINT
            val endpointPort = DEFAULT_WARP_PORT

            val uri = buildString {
                append("wg://")
                append(privKey)
                append("@")
                append(endpointHost)
                append(":")
                append(endpointPort)
                append("?publickey=").append(java.net.URLEncoder.encode(peerPub, "UTF-8"))
                append("&address=").append(java.net.URLEncoder.encode(v4, "UTF-8"))
                if (reserved.isNotBlank()) {
                    append("&reserved=").append(java.net.URLEncoder.encode(reserved, "UTF-8"))
                }
                append("&mtu=1280#Norix+WARP")
            }

            WarpProfileResult(
                uri = uri,
                endpoint = "$endpointHost:$endpointPort",
                reserved = reserved
            )
        }
    }

    internal fun decodeReservedBytes(clientIdBase64: String): String {
        if (clientIdBase64.isBlank()) return ""
        val decoded = runCatching { Base64.decode(clientIdBase64.trim(), Base64.DEFAULT) }.getOrNull()
            ?: return ""
        if (decoded.size < 3) return ""
        return "${decoded[0].toInt() and 0xFF},${decoded[1].toInt() and 0xFF},${decoded[2].toInt() and 0xFF}"
    }
}

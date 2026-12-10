package com.example.domain

import android.util.Base64
import com.example.data.local.VpnConfigEntity
import com.example.data.local.VpnDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed interface ManagedSyncOutcome {
    data object NotConfigured : ManagedSyncOutcome
    data class Synced(val count: Int) : ManagedSyncOutcome
    data class Error(val reason: String) : ManagedSyncOutcome
}

/**
 * Underlying hidden feed synchronizer for Model 1 (Server-Side Managed Telegram Bot).
 * - Zero Telegram Bot Tokens or Chat IDs are stored in or accessed by the Android app.
 * - Syncs verified configs into Room under [MANAGED_SOURCE_NAME], completely hidden from public server lists.
 * - Supports both plaintext and AES-256-GCM encrypted `norix-managed-v1` JSON envelopes.
 */
class ManagedFeedSync(
    private val vpnDao: VpnDao,
    private val okHttpClient: OkHttpClient = SubscriptionFetcher.sharedOkHttpClient,
    private val socksPortProvider: () -> Int = { 0 }
) {

    companion object {
        const val MANAGED_SOURCE_NAME = "__NORIX_CORE_MANAGED__"

        // Optional build-time defaults before distributing final APK to end-users:
        const val DEFAULT_MANAGED_FEED_URL = ""
        const val DEFAULT_MANAGED_FEED_KEY = ""

        fun isManagedConfig(config: VpnConfigEntity?): Boolean {
            return config?.sourceName == MANAGED_SOURCE_NAME
        }

        fun isSafeHttpsUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val host = trimmed.removePrefix("https://")
                .removePrefix("HTTPS://")
                .substringBefore("/")
                .substringBefore(":")
                .lowercase()
            return host.isNotBlank() &&
                host != "localhost" &&
                !host.startsWith("127.") &&
                !host.startsWith("10.") &&
                !host.startsWith("192.168.")
        }

        fun decryptPayload(
            ivBase64: String,
            payloadBase64: String,
            secretKey: String
        ): String {
            require(secretKey.isNotBlank()) { "Decryption key is required" }
            val iv = Base64.decode(ivBase64.trim(), Base64.DEFAULT)
            val cipherBytes = Base64.decode(payloadBase64.trim(), Base64.DEFAULT)
            val keyDigest = MessageDigest.getInstance("SHA-256")
                .digest(secretKey.toByteArray(Charsets.UTF_8))
            val keySpec = SecretKeySpec(keyDigest, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(cipherBytes)
            return String(plain, Charsets.UTF_8)
        }

        fun encryptForTest(plainText: String, secretKey: String): Pair<String, String> {
            val iv = ByteArray(12).apply { java.security.SecureRandom().nextBytes(this) }
            val keyDigest = MessageDigest.getInstance("SHA-256")
                .digest(secretKey.toByteArray(Charsets.UTF_8))
            val keySpec = SecretKeySpec(keyDigest, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(iv, Base64.NO_WRAP) to
                Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        }

        fun parseManagedBody(rawBody: String, secretKey: String): List<VpnConfigEntity> {
            val trimmed = rawBody.removePrefix("\uFEFF").trim()
            if (trimmed.isEmpty()) return emptyList()

            val extractedText = if (trimmed.startsWith("{")) {
                runCatching {
                    val obj = JSONObject(trimmed)
                    if (obj.optString("format") == "norix-managed-v1") {
                        val contentObj = if (obj.optBoolean("encrypted", false)) {
                            val decrypted = decryptPayload(
                                ivBase64 = obj.getString("iv"),
                                payloadBase64 = obj.getString("payload"),
                                secretKey = secretKey
                            )
                            JSONObject(decrypted)
                        } else {
                            obj
                        }
                        val arr = contentObj.optJSONArray("configs")
                        if (arr != null) {
                            (0 until arr.length())
                                .mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
                                .joinToString("\n")
                        } else {
                            ""
                        }
                    } else {
                        trimmed
                    }
                }.getOrElse { throw it }
            } else {
                trimmed
            }

            if (extractedText.isBlank()) return emptyList()
            val (parsed, _) = ConfigParserAndValidator.parseAllConfigs(
                rawInput = extractedText,
                sourceName = MANAGED_SOURCE_NAME
            )
            return parsed
                .sortedByDescending { ConfigParserAndValidator.securityScore(it) }
                .distinctBy { cfg ->
                    val isUdp = cfg.protocol.uppercase() in setOf("TUIC", "HYSTERIA2", "WIREGUARD") ||
                        cfg.transport.uppercase() in setOf("QUIC", "UDP", "WIREGUARD")
                    "${if (isUdp) "udp" else "tcp"}:${cfg.serverHost.lowercase()}:${cfg.serverPort}"
                }
                .take(50)
        }
    }

    suspend fun syncManagedFeed(
        configuredUrl: String,
        configuredKey: String
    ): ManagedSyncOutcome = withContext(Dispatchers.IO) {
        val effectiveUrl = configuredUrl.trim().ifBlank { DEFAULT_MANAGED_FEED_URL.trim() }
        val effectiveKey = configuredKey.trim().ifBlank { DEFAULT_MANAGED_FEED_KEY.trim() }

        if (effectiveUrl.isBlank()) {
            return@withContext ManagedSyncOutcome.NotConfigured
        }
        if (!isSafeHttpsUrl(effectiveUrl)) {
            return@withContext ManagedSyncOutcome.Error("Managed feed URL must use a public https:// host.")
        }

        val candidates = linkedSetOf(effectiveUrl).apply {
            toJsDelivrMirror(effectiveUrl)?.let { add(it) }
        }

        var lastError = "Network unavailable"
        for (candidate in candidates) {
            try {
                val body = executeGet(candidate)
                val configs = parseManagedBody(body, effectiveKey)
                vpnDao.deleteConfigsBySource(MANAGED_SOURCE_NAME)
                if (configs.isNotEmpty()) {
                    vpnDao.insertConfigs(configs)
                }
                return@withContext ManagedSyncOutcome.Synced(configs.size)
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: "Sync error"
            }
        }
        ManagedSyncOutcome.Error(lastError)
    }

    suspend fun clearManagedConfigs() = withContext(Dispatchers.IO) {
        vpnDao.deleteConfigsBySource(MANAGED_SOURCE_NAME)
    }

    private fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json,text/plain,*/*")
            .header("User-Agent", "Norix/1.0")
            .build()

        val socksPort = socksPortProvider()
        return try {
            executeWithClient(okHttpClient, request)
        } catch (directErr: Exception) {
            if (socksPort in 1..65535) {
                executeWithClient(SubscriptionFetcher.sharedProxiedOkHttpClient(okHttpClient, socksPort), request)
            } else {
                throw directErr
            }
        }
    }

    private fun executeWithClient(client: OkHttpClient, request: Request): String {
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            resp.body?.string().orEmpty()
        }
    }

    private fun toJsDelivrMirror(url: String): String? {
        val prefix = "https://raw.githubusercontent.com/"
        if (!url.startsWith(prefix, ignoreCase = true)) return null
        val parts = url.substring(prefix.length).split("/", limit = 4)
        if (parts.size < 4) return null
        val (owner, repo, branch, path) = parts
        if (owner.isBlank() || repo.isBlank() || branch.isBlank() || path.isBlank()) return null
        if (branch.equals("refs", ignoreCase = true)) return null
        return "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path"
    }
}

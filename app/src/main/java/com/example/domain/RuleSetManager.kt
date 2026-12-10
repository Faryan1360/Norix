package com.example.domain

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

data class RuleSetStatus(
    val geoipPath: String? = null,
    val geositePath: String? = null,
    val geoipSizeKb: Long = 0L,
    val geositeSizeKb: Long = 0L,
    val updatedAtMs: Long? = null
) {
    val isReady: Boolean get() = geoipPath != null || geositePath != null
}

/**
 * Manages free offline binary sing-box rule-sets (`geoip-ir.srs` & `geosite-ir.srs`)
 * from SagerNet's official repositories via jsDelivr CDN (with raw GitHub fallback).
 */
class RuleSetManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient = SubscriptionFetcher.sharedOkHttpClient,
    private val socksPortProvider: () -> Int = { 0 }
) {
    private val rulesDir: File
        get() = File(context.filesDir, "rules").apply { mkdirs() }

    private val geoipFile: File
        get() = File(rulesDir, "geoip-ir.srs")

    private val geositeFile: File
        get() = File(rulesDir, "geosite-ir.srs")

    companion object {
        internal fun isValidSrsBytes(bytes: ByteArray): Boolean {
            if (bytes.size < 64) return false
            // sing-box binary rule-set files start with ASCII magic 'SRS' + version byte (1..16)
            return bytes[0] == 'S'.code.toByte() &&
                bytes[1] == 'R'.code.toByte() &&
                bytes[2] == 'S'.code.toByte() &&
                (bytes[3].toInt() and 0xFF) in 1..16
        }

        private fun isValidSrsFile(file: File): Boolean {
            if (!file.exists() || file.length() < 64L) return false
            return runCatching {
                val header = ByteArray(4)
                file.inputStream().use { it.read(header) == 4 } &&
                    header[0] == 'S'.code.toByte() &&
                    header[1] == 'R'.code.toByte() &&
                    header[2] == 'S'.code.toByte() &&
                    (header[3].toInt() and 0xFF) in 1..16
            }.getOrDefault(false)
        }
    }

    fun clearRuleSets() {
        runCatching { if (geoipFile.exists()) geoipFile.delete() }
        runCatching { if (geositeFile.exists()) geositeFile.delete() }
    }

    fun getStatus(): RuleSetStatus {
        val hasGeoip = isValidSrsFile(geoipFile)
        if (!hasGeoip && geoipFile.exists()) {
            runCatching { geoipFile.delete() }
        }
        val hasGeosite = isValidSrsFile(geositeFile)
        if (!hasGeosite && geositeFile.exists()) {
            runCatching { geositeFile.delete() }
        }
        val latestMod = listOfNotNull(
            geoipFile.takeIf { hasGeoip }?.lastModified(),
            geositeFile.takeIf { hasGeosite }?.lastModified()
        ).maxOrNull()
        return RuleSetStatus(
            geoipPath = geoipFile.takeIf { hasGeoip }?.absolutePath,
            geositePath = geositeFile.takeIf { hasGeosite }?.absolutePath,
            geoipSizeKb = if (hasGeoip) (geoipFile.length() / 1024L).coerceAtLeast(1L) else 0L,
            geositeSizeKb = if (hasGeosite) (geositeFile.length() / 1024L).coerceAtLeast(1L) else 0L,
            updatedAtMs = latestMod
        )
    }

    suspend fun downloadOrUpdateIranRules(onLog: (String) -> Unit = {}): RuleSetStatus =
        withContext(Dispatchers.IO) {
            val geoipUrls = listOf(
                "https://cdn.jsdelivr.net/gh/Chocolate4U/Iran-sing-box-rules@rule-set/geoip-ir.srs",
                "https://raw.githubusercontent.com/Chocolate4U/Iran-sing-box-rules/rule-set/geoip-ir.srs",
                "https://cdn.jsdelivr.net/gh/SagerNet/sing-geoip@rule-set/geoip-ir.srs",
                "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-ir.srs"
            )
            val geositeUrls = listOf(
                "https://cdn.jsdelivr.net/gh/Chocolate4U/Iran-sing-box-rules@rule-set/geosite-ir.srs",
                "https://raw.githubusercontent.com/Chocolate4U/Iran-sing-box-rules/rule-set/geosite-ir.srs"
            )

            val okIp = downloadFile(geoipUrls, geoipFile)
            onLog(if (okIp) "geoip-ir.srs updated (${geoipFile.length() / 1024} KB)" else "Failed to download geoip-ir.srs")

            val okSite = downloadFile(geositeUrls, geositeFile)
            onLog(if (okSite) "geosite-ir.srs updated (${geositeFile.length() / 1024} KB)" else "Failed to download geosite-ir.srs")

            getStatus()
        }

    private fun downloadFile(urls: List<String>, target: File): Boolean {
        val socksPort = socksPortProvider()
        val clients = buildList {
            if (socksPort in 1..65535) {
                add(SubscriptionFetcher.sharedProxiedOkHttpClient(okHttpClient, socksPort))
            }
            add(okHttpClient)
        }

        for (url in urls) {
            for (client in clients) {
                val ok = runCatching {
                    val req = Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use false
                        val bytes = resp.body?.bytes() ?: return@use false
                        if (!isValidSrsBytes(bytes)) return@use false
                        val tmp = File(target.parentFile, "${target.name}.tmp")
                        tmp.writeBytes(bytes)
                        if (target.exists()) target.delete()
                        tmp.renameTo(target)
                    }
                }.getOrDefault(false)
                if (ok) return true
            }
        }
        return false
    }
}

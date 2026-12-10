package com.example.domain

import com.example.BuildConfig
import com.example.data.local.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI

data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val changelogEn: String,
    val changelogFa: String,
    val mandatory: Boolean = false
) {
    fun localizedChangelog(language: AppLanguage): String {
        return when (language) {
            AppLanguage.PERSIAN -> changelogFa.ifBlank { changelogEn }
            AppLanguage.ENGLISH -> changelogEn.ifBlank { changelogFa }
        }
    }
}

sealed class UpdateCheckOutcome {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckOutcome()
    data class UpToDate(val currentVersionName: String, val currentVersionCode: Int) : UpdateCheckOutcome()
    data class Error(val message: String) : UpdateCheckOutcome()
}

class AppUpdateChecker(
    private val okHttpClient: OkHttpClient = SubscriptionFetcher.sharedOkHttpClient,
    private val socksPortProvider: () -> Int = { 0 }
) {

    companion object {
        const val SAMPLE_VERSION_JSON_TEMPLATE = """{
  "versionCode": 2,
  "versionName": "1.1.0",
  "downloadUrl": "https://github.com/YOUR_USER/YOUR_REPO/releases/latest",
  "changelog": "• Improved TUIC & sing-box stability\n• Updated Iran GeoIP/GeoSite rules",
  "changelogFa": "• بهبود پایداری TUIC و sing-box\n• به‌روزرسانی قوانین GeoIP/GeoSite ایران",
  "mandatory": false
}"""

        fun normalizeManifestUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            // Convert standard GitHub blob URL -> raw.githubusercontent.com automatically
            val blobRegex = Regex(
                """^https://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.+)$""",
                RegexOption.IGNORE_CASE
            )
            blobRegex.matchEntire(trimmed)?.let { m ->
                val (owner, repo, branch, path) = m.destructured
                return "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
            }
            return trimmed
        }

        fun buildManifestCandidates(rawUrl: String): List<String> {
            val normalized = normalizeManifestUrl(rawUrl)
            if (!isSafeHttpsUrl(normalized)) return emptyList()
            val candidates = linkedSetOf(normalized)
            toJsDelivrMirror(normalized)?.let { candidates.add(it) }
            toRawGitHubFromJsDelivr(normalized)?.let { candidates.add(it) }
            return candidates.toList()
        }

        internal fun isSafeHttpsUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            if (trimmed.any { it.isWhitespace() }) return false
            return runCatching {
                val parsed = URI(trimmed)
                parsed.scheme.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()
            }.getOrDefault(false)
        }

        private fun toJsDelivrMirror(url: String): String? {
            val prefix = "https://raw.githubusercontent.com/"
            if (!url.startsWith(prefix, ignoreCase = true)) return null
            val parts = url.substring(prefix.length).split("/", limit = 4)
            if (parts.size < 4) return null
            val (owner, repo, branch, path) = parts
            if (owner.isBlank() || repo.isBlank() || branch.isBlank() || path.isBlank()) return null
            return "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path"
        }

        private fun toRawGitHubFromJsDelivr(url: String): String? {
            val prefix = "https://cdn.jsdelivr.net/gh/"
            if (!url.startsWith(prefix, ignoreCase = true)) return null
            val rest = url.substring(prefix.length)
            val atIdx = rest.indexOf('@')
            if (atIdx <= 0) return null
            val ownerRepo = rest.substring(0, atIdx)
            val branchAndPath = rest.substring(atIdx + 1)
            val slashIdx = branchAndPath.indexOf('/')
            if (slashIdx <= 0) return null
            val branch = branchAndPath.substring(0, slashIdx)
            val path = branchAndPath.substring(slashIdx + 1)
            if (ownerRepo.isBlank() || branch.isBlank() || path.isBlank()) return null
            return "https://raw.githubusercontent.com/$ownerRepo/$branch/$path"
        }

        fun parseAndValidateUpdate(
            jsonText: String,
            currentVersionCode: Int = BuildConfig.VERSION_CODE
        ): AppUpdateInfo? {
            val clean = jsonText.removePrefix("\uFEFF").trim()
            if (!clean.startsWith("{")) return null
            val root = runCatching { JSONObject(clean) }.getOrNull() ?: return null

            val remoteCode = root.optInt("versionCode", -1).takeIf { it > 0 }
                ?: root.optInt("version_code", -1).takeIf { it > 0 }
                ?: return null
            if (remoteCode <= currentVersionCode) return null

            val versionName = root.optString("versionName")
                .ifBlank { root.optString("version_name") }
                .ifBlank { "v$remoteCode" }
                .trim()

            val downloadUrl = root.optString("downloadUrl")
                .ifBlank { root.optString("download_url") }
                .ifBlank { root.optString("apkUrl") }
                .trim()
            if (!isSafeHttpsUrl(downloadUrl)) return null

            val changelogEn = root.optString("changelog")
                .ifBlank { root.optString("changelogEn") }
                .ifBlank { root.optString("changelog_en") }
                .trim()
            val changelogFa = root.optString("changelogFa")
                .ifBlank { root.optString("changelog_fa") }
                .trim()
            val mandatory = root.optBoolean("mandatory", false) ||
                root.optBoolean("force", false)

            return AppUpdateInfo(
                versionCode = remoteCode,
                versionName = versionName,
                downloadUrl = downloadUrl,
                changelogEn = changelogEn,
                changelogFa = changelogFa,
                mandatory = mandatory
            )
        }
    }

    suspend fun checkForUpdate(
        manifestUrl: String,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val candidates = buildManifestCandidates(manifestUrl)
        if (candidates.isEmpty()) {
            return@withContext UpdateCheckOutcome.Error("Invalid HTTPS version.json URL")
        }

        var lastError = "Network error"
        for (url in candidates) {
            try {
                val body = executeGet(url)
                val trimmed = body.removePrefix("\uFEFF").trim()
                if (!trimmed.startsWith("{")) {
                    lastError = "Response is not valid JSON"
                    continue
                }
                val parsedRoot = runCatching { JSONObject(trimmed) }.getOrNull()
                val hasVersionCode = parsedRoot != null &&
                    (parsedRoot.optInt("versionCode", -1) > 0 || parsedRoot.optInt("version_code", -1) > 0)
                if (!hasVersionCode) {
                    lastError = "Missing versionCode in version.json"
                    continue
                }

                val updateInfo = parseAndValidateUpdate(trimmed, currentVersionCode)
                return@withContext if (updateInfo != null) {
                    UpdateCheckOutcome.UpdateAvailable(updateInfo)
                } else {
                    val remoteCode = parsedRoot.optInt("versionCode", -1)
                        .takeIf { it > 0 } ?: parsedRoot.optInt("version_code", -1)
                    val hasSafeUrl = isSafeHttpsUrl(
                        parsedRoot.optString("downloadUrl")
                            .ifBlank { parsedRoot.optString("download_url") }
                            .ifBlank { parsedRoot.optString("apkUrl") }
                    )
                    if (remoteCode > currentVersionCode && !hasSafeUrl) {
                        UpdateCheckOutcome.Error("Invalid HTTPS downloadUrl in version.json")
                    } else {
                        UpdateCheckOutcome.UpToDate(currentVersionName, currentVersionCode)
                    }
                }
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: "Network error"
            }
        }
        UpdateCheckOutcome.Error(lastError)
    }

    private fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Norix-Updater/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/json,text/plain,*/*")
            .header("Cache-Control", "no-cache")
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
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            response.body?.string().orEmpty()
        }
    }
}

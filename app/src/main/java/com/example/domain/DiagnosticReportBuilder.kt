package com.example.domain

import android.os.Build
import com.example.BuildConfig
import com.example.data.local.UserSettings
import com.example.vpn.LogLevel
import com.example.vpn.TunnelLogEntry
import com.example.vpn.VpnConnectionState

object DiagnosticReportBuilder {

    private val uriCredentialRegex = Regex(
        """\b(vless|vmess|trojan|ss|tuic|hy2|hysteria2|wg|wireguard|warp)://\S+""",
        RegexOption.IGNORE_CASE
    )
    private val sensitiveKvRegex = Regex(
        """(?i)\b(uuid|password|private_key|secret|pbk|public_key)\s*[:=]\s*["']?([^\s"',}]+)["']?"""
    )

    fun sanitizeText(input: String): String {
        val noUris = uriCredentialRegex.replace(input) { match ->
            "${match.groupValues[1].lowercase()}://[REDACTED]"
        }
        return sensitiveKvRegex.replace(noUris) { match ->
            "${match.groupValues[1]}=[REDACTED]"
        }
    }

    fun buildReport(
        logs: List<TunnelLogEntry>,
        connectionState: VpnConnectionState,
        settings: UserSettings,
        ruleSetStatus: RuleSetStatus = RuleSetStatus(),
        maxLogLines: Int = 80
    ): String {
        val sb = StringBuilder()
        sb.appendLine("=== Norix Diagnostic Report ===")
        sb.appendLine("App Version: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("Language: ${settings.language.code}")
        sb.appendLine()

        sb.appendLine("--- Tunnel & Config Summary ---")
        sb.appendLine("Status: ${connectionState.status.name}")
        if (!connectionState.errorMessage.isNullOrBlank()) {
            sb.appendLine("Last Error: ${sanitizeText(connectionState.errorMessage)}")
        }
        if (!connectionState.exitCountry.isNullOrBlank()) {
            sb.appendLine("Exit Country: ${connectionState.exitCountry}")
        }
        val active = connectionState.activeConfig
        if (active != null) {
            val safeSource = if (ManagedFeedSync.isManagedConfig(active)) "ManagedCore" else active.sourceName
            sb.appendLine(
                "Active Config: ${active.protocol} / ${active.transport} / ${active.security} " +
                    "(port=${active.serverPort}, source=$safeSource)"
            )
        } else {
            sb.appendLine("Active Config: None")
        }
        sb.appendLine()

        sb.appendLine("--- Network & Anti-DPI Settings ---")
        sb.appendLine("Routing Mode: ${settings.routingMode.name}")
        sb.appendLine("DNS: ${settings.dnsServer}")
        sb.appendLine("Fragment Profile: ${settings.fragmentProfile.name}")
        sb.appendLine(
            "Iran Rule-Sets: enabled=${settings.useIranRuleSets}, " +
                "ready=${ruleSetStatus.isReady} " +
                "(geoip=${ruleSetStatus.geoipSizeKb}KB, geosite=${ruleSetStatus.geositeSizeKb}KB)"
        )
        sb.appendLine("CF Clean IP Override: ${if (settings.cloudflareCleanIp.isNotBlank()) "SET" else "OFF"}")
        sb.appendLine("WARP Chain: ${settings.warpChainEnabled}")
        sb.appendLine(
            "Kill Switch: enabled=${settings.killSwitchEnabled}, " +
                "autoReconnect=${settings.killSwitchAutoReconnect}, " +
                "onBoot=${settings.killSwitchOnBoot}"
        )
        sb.appendLine("Split Tunnel: ${settings.splitTunnelMode.name} (apps=${settings.selectedPackages.size})")
        sb.appendLine()

        sb.appendLine("--- Logs (latest ${logs.take(maxLogLines).size} of ${logs.size}) ---")
        val selectedLogs = if (logs.size <= maxLogLines) {
            logs
        } else {
            val priorityErrors = logs.filter { it.level == LogLevel.ERROR || it.level == LogLevel.WARNING }
                .take(maxLogLines / 2)
            val recentRest = logs.filterNot { it in priorityErrors }
                .take(maxLogLines - priorityErrors.size)
            (priorityErrors + recentRest).distinct()
        }

        if (selectedLogs.isEmpty()) {
            sb.appendLine("(no logs recorded)")
        } else {
            selectedLogs.forEach { entry ->
                sb.appendLine(sanitizeText(entry.formatted))
            }
        }
        return sb.toString().trimEnd()
    }
}

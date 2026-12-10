package com.example.vpn

import com.example.data.local.AppLanguage
import com.example.data.local.VpnConfigEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class TunnelStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

enum class LogLevel(val label: String) {
    DEBUG("DEBUG"),
    INFO("INFO"),
    WARNING("WARNING"),
    ERROR("ERROR")
}

private val logIdSequence = AtomicLong(1L)

data class TunnelLogEntry(
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val id: Long = logIdSequence.getAndIncrement()
) {
    val isError: Boolean get() = level == LogLevel.ERROR
    val formatted: String get() = "[$timestamp] [${level.label}] [$tag] $message"
}

data class VpnConnectionState(
    val status: TunnelStatus = TunnelStatus.DISCONNECTED,
    val activeConfig: VpnConfigEntity? = null,
    val downloadBytesPerSec: Long = 0L,
    val uploadBytesPerSec: Long = 0L,
    val sessionRxBytes: Long = 0L,
    val sessionTxBytes: Long = 0L,
    val connectedSinceMs: Long? = null,
    val killSwitchActive: Boolean = false,
    val errorMessage: String? = null,
    val exitIp: String? = null,
    val exitCountry: String? = null
)

class VpnStateManager {
    private val _connectionState = MutableStateFlow(VpnConnectionState())
    val connectionState: StateFlow<VpnConnectionState> = _connectionState.asStateFlow()

    private val _logs = MutableStateFlow<List<TunnelLogEntry>>(emptyList())
    val logs: StateFlow<List<TunnelLogEntry>> = _logs.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private fun currentTimestamp(): String = synchronized(timeFormat) {
        timeFormat.format(Date())
    }

    var onWidgetRefreshNeeded: ((TunnelStatus, String?) -> Unit)? = null

    @Volatile
    var language: AppLanguage = AppLanguage.ENGLISH

    @Volatile
    var activeSocksProbePort: Int = 0

    private fun tr(en: String, fa: String): String = if (language == AppLanguage.PERSIAN) fa else en

    fun setConnecting(config: VpnConfigEntity, killSwitch: Boolean) {
        _connectionState.value = VpnConnectionState(
            status = TunnelStatus.CONNECTING,
            activeConfig = config,
            killSwitchActive = killSwitch,
            errorMessage = null
        )
        i(
            "VPN",
            tr(
                "Connecting to ${config.name} (${config.protocol})…",
                "شروع اتصال به ${config.name} (${config.protocol})…"
            )
        )
        onWidgetRefreshNeeded?.invoke(TunnelStatus.CONNECTING, config.name)
    }

    fun setConnected(config: VpnConfigEntity, killSwitch: Boolean) {
        _connectionState.update {
            it.copy(
                status = TunnelStatus.CONNECTED,
                activeConfig = config,
                connectedSinceMs = System.currentTimeMillis(),
                killSwitchActive = killSwitch,
                errorMessage = null
            )
        }
        i(
            "VPN",
            tr(
                "Connected: ${config.name} • Kill Switch: ${if (killSwitch) "ON" else "OFF"}",
                "اتصال موفق: ${config.name} • Kill Switch: ${if (killSwitch) "فعال" else "غیرفعال"}"
            )
        )
        onWidgetRefreshNeeded?.invoke(TunnelStatus.CONNECTED, config.name)
    }

    fun updateTrafficStats(
        rxPerSec: Long,
        txPerSec: Long,
        totalRx: Long,
        totalTx: Long
    ) {
        _connectionState.update {
            if (it.status != TunnelStatus.CONNECTED) it
            else it.copy(
                downloadBytesPerSec = rxPerSec,
                uploadBytesPerSec = txPerSec,
                sessionRxBytes = totalRx,
                sessionTxBytes = totalTx
            )
        }
    }

    fun updateExitInfo(ip: String?, countryCode: String?) {
        _connectionState.update {
            if (it.status != TunnelStatus.CONNECTED) it
            else it.copy(exitIp = ip, exitCountry = countryCode)
        }
    }

    fun setDisconnected(reason: String? = null) {
        activeSocksProbePort = 0
        val lastName = _connectionState.value.activeConfig?.name
        _connectionState.update {
            VpnConnectionState(
                status = TunnelStatus.DISCONNECTED,
                activeConfig = it.activeConfig,
                errorMessage = reason
            )
        }
        if (reason != null) {
            w("VPN", tr("Tunnel disconnected: $reason", "تونل قطع شد: $reason"))
        } else {
            i("VPN", tr("VPN disconnected.", "اتصال VPN قطع شد."))
        }
        onWidgetRefreshNeeded?.invoke(TunnelStatus.DISCONNECTED, lastName)
    }

    fun setError(message: String) {
        activeSocksProbePort = 0
        val lastName = _connectionState.value.activeConfig?.name
        _connectionState.update {
            it.copy(
                status = TunnelStatus.ERROR,
                downloadBytesPerSec = 0L,
                uploadBytesPerSec = 0L,
                errorMessage = message
            )
        }
        e("VPN", message)
        onWidgetRefreshNeeded?.invoke(TunnelStatus.ERROR, lastName)
    }

    fun d(tag: String, message: String) = addLog(message, LogLevel.DEBUG, tag)
    fun i(tag: String, message: String) = addLog(message, LogLevel.INFO, tag)
    fun w(tag: String, message: String) = addLog(message, LogLevel.WARNING, tag)
    fun e(tag: String, message: String) = addLog(message, LogLevel.ERROR, tag)

    fun addLog(
        message: String,
        level: LogLevel = LogLevel.INFO,
        tag: String = "Core",
        isError: Boolean = false
    ) {
        val resolvedLevel = if (isError) LogLevel.ERROR else level
        val entry = TunnelLogEntry(
            timestamp = currentTimestamp(),
            level = resolvedLevel,
            tag = tag,
            message = message
        )
        _logs.update { current ->
            (listOf(entry) + current).take(500)
        }
    }

    fun clearLogs() {
        _logs.value = listOf(
            TunnelLogEntry(
                timestamp = currentTimestamp(),
                level = LogLevel.INFO,
                tag = "LogService",
                message = tr("Logs cleared", "لاگ پاک شد")
            )
        )
    }
}

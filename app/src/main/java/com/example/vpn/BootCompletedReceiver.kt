package com.example.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.example.SeparApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        val app = context.applicationContext as? SeparApplication ?: run {
            pendingResult.finish()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = app.preferencesRepository.settingsFlow.first()
                app.currentLanguage = settings.language
                app.vpnStateManager.language = settings.language
                val isFa = settings.language == com.example.data.local.AppLanguage.PERSIAN
                if (settings.killSwitchEnabled && settings.killSwitchOnBoot) {
                    val configId = settings.selectedConfigId
                        ?: app.database.vpnDao().getAllConfigsOnce().firstOrNull()?.id
                    val prepared = VpnService.prepare(context) == null
                    if (configId != null && prepared) {
                        app.vpnStateManager.addLog(
                            if (isFa) "راه‌اندازی خودکار پس از بوت سیستم (Kill Switch)"
                            else "Auto-starting VPN after system boot (Kill Switch)"
                        )
                        if (!SeparVpnService.startTunnel(context, configId)) {
                            app.vpnStateManager.addLog(
                                if (isFa) "خطا در راه‌اندازی خودکار بوت: محدودیت پس‌زمینه سیستم‌عامل"
                                else "Boot auto-start blocked by OS background restriction",
                                isError = true
                            )
                        }
                    } else {
                        app.vpnStateManager.addLog(
                            if (isFa) "شروع خودکار پس از بوت انجام نشد (عدم انتخاب سرور یا نیاز به تأیید مجوز VPN)."
                            else "Boot auto-start skipped (no server selected or VPN permission needed).",
                            isError = true
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

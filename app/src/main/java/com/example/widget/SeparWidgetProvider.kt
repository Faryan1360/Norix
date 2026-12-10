package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.SeparApplication
import com.example.data.local.AppLanguage
import com.example.ui.util.withAppLanguage
import com.example.vpn.SeparVpnService
import com.example.vpn.TunnelStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SeparWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.example.widget.ACTION_WIDGET_TOGGLE"

        fun updateAllWidgets(
            context: Context,
            status: TunnelStatus,
            serverName: String?,
            language: AppLanguage? = null
        ) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, SeparWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return

            val resolvedLanguage = language
                ?: (context.applicationContext as? SeparApplication)?.currentLanguage
                ?: AppLanguage.ENGLISH

            for (id in ids) {
                val views = buildRemoteViews(context, status, serverName, resolvedLanguage)
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(
            context: Context,
            status: TunnelStatus,
            serverName: String?,
            language: AppLanguage
        ): RemoteViews {
            val localizedContext = context.withAppLanguage(language)
            val views = RemoteViews(context.packageName, R.layout.widget_separ_vpn)

            val (statusText, statusColor, buttonText) = when (status) {
                TunnelStatus.CONNECTED -> Triple(
                    localizedContext.getString(R.string.status_connected),
                    0xFF00E5A3.toInt(),
                    localizedContext.getString(R.string.action_disconnect)
                )
                TunnelStatus.CONNECTING -> Triple(
                    localizedContext.getString(R.string.status_connecting),
                    0xFFF59E0B.toInt(),
                    localizedContext.getString(R.string.action_disconnect)
                )
                TunnelStatus.ERROR -> Triple(
                    localizedContext.getString(R.string.status_error),
                    0xFFFB7185.toInt(),
                    localizedContext.getString(R.string.action_connect)
                )
                TunnelStatus.DISCONNECTED -> Triple(
                    localizedContext.getString(R.string.status_disconnected),
                    0xFF38BDF8.toInt(),
                    localizedContext.getString(R.string.action_connect)
                )
            }

            views.setTextViewText(R.id.widget_title, localizedContext.getString(R.string.app_name))
            views.setTextViewText(R.id.widget_status_badge, statusText)
            views.setTextColor(R.id.widget_status_badge, statusColor)
            views.setTextViewText(
                R.id.widget_server_name,
                serverName ?: localizedContext.getString(R.string.label_no_server_selected)
            )
            views.setTextViewText(R.id.widget_toggle_button, buttonText)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                10,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPending)

            val toggleIntent = Intent(context, SeparWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE
            }
            val togglePending = PendingIntent.getBroadcast(
                context,
                11,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_button, togglePending)

            return views
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val app = context.applicationContext as? SeparApplication
        val state = app?.vpnStateManager?.connectionState?.value
        val status = state?.status ?: TunnelStatus.DISCONNECTED
        val serverName = state?.activeConfig?.name
        val language = app?.currentLanguage ?: AppLanguage.ENGLISH
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context, status, serverName, language))
        }
        if (app != null) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val savedLang = app.preferencesRepository.settingsFlow.first().language
                    app.currentLanguage = savedLang
                    updateAllWidgets(context, status, serverName, savedLang)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_WIDGET_TOGGLE) return

        val pendingResult = goAsync()
        val app = context.applicationContext as? SeparApplication ?: run {
            pendingResult.finish()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val state = app.vpnStateManager.connectionState.value
                if (state.status == TunnelStatus.CONNECTED || state.status == TunnelStatus.CONNECTING) {
                    SeparVpnService.stopTunnel(context)
                } else {
                    val settings = app.preferencesRepository.settingsFlow.first()
                    val configId = settings.selectedConfigId
                        ?: app.database.vpnDao().getAllConfigsOnce().firstOrNull()?.id
                    val prepared = VpnService.prepare(context) == null
                    val launched = if (configId != null && prepared) {
                        SeparVpnService.startTunnel(context, configId)
                    } else {
                        false
                    }
                    if (!launched) {
                        val openIntent = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        runCatching { context.startActivity(openIntent) }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

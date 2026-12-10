package com.example.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.R
import com.example.SeparApplication
import com.example.data.local.AppLanguage
import com.example.ui.util.withAppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NorixTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    companion object {
        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    requestListeningState(
                        context.applicationContext,
                        ComponentName(context.applicationContext, NorixTileService::class.java)
                    )
                }
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val app = application as? SeparApplication ?: return
        collectJob?.cancel()
        collectJob = scope.launch {
            val savedLang = withContext(Dispatchers.IO) {
                runCatching { app.preferencesRepository.settingsFlow.first().language }
                    .getOrDefault(app.currentLanguage)
            }
            app.currentLanguage = savedLang
            app.vpnStateManager.language = savedLang
            app.vpnStateManager.connectionState.collect { state ->
                updateTileUi(state, app.currentLanguage)
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? SeparApplication ?: return
        val status = app.vpnStateManager.connectionState.value.status

        if (status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING) {
            SeparVpnService.stopTunnel(this)
            return
        }

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            openMainActivity()
            return
        }

        scope.launch(Dispatchers.IO) {
            val settings = app.preferencesRepository.settingsFlow.first()
            val dao = app.database.vpnDao()
            val targetId = settings.selectedConfigId?.takeIf { dao.getConfigById(it) != null }
                ?: dao.getAllConfigsOnce().firstOrNull { it.isValid }?.id

            if (targetId != null) {
                SeparVpnService.startTunnel(this@NorixTileService, targetId)
            } else {
                withContext(Dispatchers.Main) {
                    openMainActivity()
                }
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                42,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTileUi(state: VpnConnectionState, language: AppLanguage) {
        val tile = qsTile ?: return
        val lctx = withAppLanguage(language)
        tile.label = lctx.getString(R.string.tile_label)
        when (state.status) {
            TunnelStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = state.activeConfig?.name ?: lctx.getString(R.string.status_connected)
                }
            }
            TunnelStatus.CONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = lctx.getString(R.string.status_connecting)
                }
            }
            TunnelStatus.DISCONNECTED, TunnelStatus.ERROR -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = state.activeConfig?.name ?: lctx.getString(R.string.status_disconnected)
                }
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

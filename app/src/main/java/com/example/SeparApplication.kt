package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.example.data.local.SeparDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.domain.AppUpdateChecker
import com.example.domain.InstalledAppsLoader
import com.example.domain.ManagedFeedSync
import com.example.domain.RuleSetManager
import com.example.domain.SubscriptionFetcher
import com.example.domain.TelegramProxyFetcher
import com.example.vpn.NorixTileService
import com.example.vpn.SeparVpnService
import com.example.vpn.VpnStateManager
import com.example.widget.SeparWidgetProvider

class SeparApplication : Application() {

    val database: SeparDatabase by lazy { SeparDatabase.getInstance(this) }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val subscriptionFetcher: SubscriptionFetcher by lazy {
        SubscriptionFetcher(database.vpnDao(), socksPortProvider = { vpnStateManager.activeSocksProbePort })
    }
    val telegramProxyFetcher: TelegramProxyFetcher by lazy {
        TelegramProxyFetcher(database.vpnDao(), socksPortProvider = { vpnStateManager.activeSocksProbePort })
    }
    val installedAppsLoader: InstalledAppsLoader by lazy { InstalledAppsLoader(this) }
    val ruleSetManager: RuleSetManager by lazy {
        RuleSetManager(this, socksPortProvider = { vpnStateManager.activeSocksProbePort })
    }
    val appUpdateChecker: AppUpdateChecker by lazy {
        AppUpdateChecker(socksPortProvider = { vpnStateManager.activeSocksProbePort })
    }
    val managedFeedSync: ManagedFeedSync by lazy {
        ManagedFeedSync(database.vpnDao(), socksPortProvider = { vpnStateManager.activeSocksProbePort })
    }
    val vpnStateManager: VpnStateManager by lazy {
        VpnStateManager().apply {
            language = currentLanguage
            onWidgetRefreshNeeded = { status, serverName ->
                SeparWidgetProvider.updateAllWidgets(this@SeparApplication, status, serverName, currentLanguage)
                NorixTileService.requestUpdate(this@SeparApplication)
            }
            i("App", "Application initialized")
        }
    }

    @Volatile
    var currentLanguage: com.example.data.local.AppLanguage = com.example.data.local.AppLanguage.ENGLISH

    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                vpnStateManager.e("Crash", "${thread.name}: ${throwable.message ?: throwable.javaClass.simpleName}")
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        createVpnNotificationChannel()
    }

    private fun createVpnNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SeparVpnService.CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
}

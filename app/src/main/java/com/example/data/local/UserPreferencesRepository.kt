package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "separ_settings")

data class UserSettings(
    val killSwitchEnabled: Boolean = true,
    val killSwitchOnPublicWifi: Boolean = false,
    val killSwitchNotify: Boolean = true,
    val killSwitchAutoReconnect: Boolean = true,
    val killSwitchOnBoot: Boolean = false,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DENY_LIST,
    val selectedPackages: Set<String> = emptySet(),
    val selectedConfigId: Long? = null,
    val dnsServer: String = "1.1.1.1",
    val routingMode: RoutingMode = RoutingMode.BYPASS_IRAN,
    val autoUpdateEnabled: Boolean = true,
    val darkTheme: Boolean = true,
    val language: AppLanguage = AppLanguage.ENGLISH,
    val fragmentProfile: FragmentProfile = FragmentProfile.BALANCED,
    val useIranRuleSets: Boolean = true,
    val cloudflareCleanIp: String = "",
    val warpChainEnabled: Boolean = false,
    val warpChainConfigId: Long? = null,
    val autoConnectOnNetworkChange: Boolean = false,
    val updateManifestUrl: String = "",
    val skippedUpdateVersionCode: Int = 0,
    val managedFeedUrl: String = "",
    val managedFeedKey: String = ""
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val KILL_SWITCH = booleanPreferencesKey("kill_switch_enabled")
        val KILL_SWITCH_PUBLIC_WIFI = booleanPreferencesKey("kill_switch_public_wifi")
        val KILL_SWITCH_NOTIFY = booleanPreferencesKey("kill_switch_notify")
        val KILL_SWITCH_AUTO_RECONNECT = booleanPreferencesKey("kill_switch_auto_reconnect")
        val KILL_SWITCH_ON_BOOT = booleanPreferencesKey("kill_switch_on_boot")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val SELECTED_PACKAGES = stringSetPreferencesKey("selected_packages")
        val SELECTED_CONFIG_ID = longPreferencesKey("selected_config_id")
        val DNS_SERVER = stringPreferencesKey("dns_server")
        val ROUTING_MODE = stringPreferencesKey("routing_mode")
        val AUTO_UPDATE = booleanPreferencesKey("auto_update_enabled")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val FRAGMENT_PROFILE = stringPreferencesKey("fragment_profile")
        val USE_IRAN_RULE_SETS = booleanPreferencesKey("use_iran_rule_sets")
        val CLOUDFLARE_CLEAN_IP = stringPreferencesKey("cloudflare_clean_ip")
        val WARP_CHAIN_ENABLED = booleanPreferencesKey("warp_chain_enabled")
        val WARP_CHAIN_CONFIG_ID = longPreferencesKey("warp_chain_config_id")
        val AUTO_CONNECT_NETWORK_CHANGE = booleanPreferencesKey("auto_connect_network_change")
        val UPDATE_MANIFEST_URL = stringPreferencesKey("update_manifest_url")
        val SKIPPED_UPDATE_VERSION_CODE = intPreferencesKey("skipped_update_version_code")
        val MANAGED_FEED_URL = stringPreferencesKey("managed_feed_url")
        val MANAGED_FEED_KEY = stringPreferencesKey("managed_feed_key")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val splitMode = prefs[Keys.SPLIT_TUNNEL_MODE]?.let {
            runCatching { SplitTunnelMode.valueOf(it) }.getOrNull()
        } ?: SplitTunnelMode.DENY_LIST

        val routing = prefs[Keys.ROUTING_MODE]?.let {
            runCatching { RoutingMode.valueOf(it) }.getOrNull()
        } ?: RoutingMode.BYPASS_IRAN

        val language = prefs[Keys.APP_LANGUAGE]?.let { code ->
            AppLanguage.entries.firstOrNull { it.code == code || it.name == code }
        } ?: AppLanguage.ENGLISH

        val fragment = prefs[Keys.FRAGMENT_PROFILE]?.let {
            runCatching { FragmentProfile.valueOf(it) }.getOrNull()
        } ?: FragmentProfile.BALANCED

        UserSettings(
            killSwitchEnabled = prefs[Keys.KILL_SWITCH] ?: true,
            killSwitchOnPublicWifi = prefs[Keys.KILL_SWITCH_PUBLIC_WIFI] ?: false,
            killSwitchNotify = prefs[Keys.KILL_SWITCH_NOTIFY] ?: true,
            killSwitchAutoReconnect = prefs[Keys.KILL_SWITCH_AUTO_RECONNECT] ?: true,
            killSwitchOnBoot = prefs[Keys.KILL_SWITCH_ON_BOOT] ?: false,
            splitTunnelMode = splitMode,
            selectedPackages = prefs[Keys.SELECTED_PACKAGES] ?: emptySet(),
            selectedConfigId = prefs[Keys.SELECTED_CONFIG_ID],
            dnsServer = prefs[Keys.DNS_SERVER] ?: "1.1.1.1",
            routingMode = routing,
            autoUpdateEnabled = prefs[Keys.AUTO_UPDATE] ?: true,
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            language = language,
            fragmentProfile = fragment,
            useIranRuleSets = prefs[Keys.USE_IRAN_RULE_SETS] ?: true,
            cloudflareCleanIp = prefs[Keys.CLOUDFLARE_CLEAN_IP] ?: "",
            warpChainEnabled = prefs[Keys.WARP_CHAIN_ENABLED] ?: false,
            warpChainConfigId = prefs[Keys.WARP_CHAIN_CONFIG_ID],
            autoConnectOnNetworkChange = prefs[Keys.AUTO_CONNECT_NETWORK_CHANGE] ?: false,
            updateManifestUrl = prefs[Keys.UPDATE_MANIFEST_URL] ?: "",
            skippedUpdateVersionCode = prefs[Keys.SKIPPED_UPDATE_VERSION_CODE] ?: 0,
            managedFeedUrl = prefs[Keys.MANAGED_FEED_URL] ?: "",
            managedFeedKey = prefs[Keys.MANAGED_FEED_KEY] ?: ""
        )
    }

    suspend fun setKillSwitch(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KILL_SWITCH] = enabled }
    }

    suspend fun setKillSwitchOnPublicWifi(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KILL_SWITCH_PUBLIC_WIFI] = enabled }
    }

    suspend fun setKillSwitchNotify(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KILL_SWITCH_NOTIFY] = enabled }
    }

    suspend fun setKillSwitchAutoReconnect(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KILL_SWITCH_AUTO_RECONNECT] = enabled }
    }

    suspend fun setKillSwitchOnBoot(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KILL_SWITCH_ON_BOOT] = enabled }
    }

    suspend fun setSplitTunnelMode(mode: SplitTunnelMode) {
        context.dataStore.edit { it[Keys.SPLIT_TUNNEL_MODE] = mode.name }
    }

    suspend fun togglePackageSelection(packageName: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.SELECTED_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (current.contains(packageName)) {
                current.remove(packageName)
            } else {
                current.add(packageName)
            }
            prefs[Keys.SELECTED_PACKAGES] = current
        }
    }

    suspend fun setSelectedPackages(packages: Set<String>) {
        context.dataStore.edit { it[Keys.SELECTED_PACKAGES] = packages }
    }

    suspend fun setSelectedConfigId(id: Long?) {
        context.dataStore.edit { prefs ->
            if (id == null) prefs.remove(Keys.SELECTED_CONFIG_ID)
            else prefs[Keys.SELECTED_CONFIG_ID] = id
        }
    }

    suspend fun setDnsServer(dns: String) {
        context.dataStore.edit { it[Keys.DNS_SERVER] = dns }
    }

    suspend fun setRoutingMode(mode: RoutingMode) {
        context.dataStore.edit { it[Keys.ROUTING_MODE] = mode.name }
    }

    suspend fun setAutoUpdate(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_UPDATE] = enabled }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.APP_LANGUAGE] = language.code }
    }

    suspend fun setFragmentProfile(profile: FragmentProfile) {
        context.dataStore.edit { it[Keys.FRAGMENT_PROFILE] = profile.name }
    }

    suspend fun setUseIranRuleSets(enabled: Boolean) {
        context.dataStore.edit { it[Keys.USE_IRAN_RULE_SETS] = enabled }
    }

    suspend fun setCloudflareCleanIp(ip: String) {
        context.dataStore.edit { it[Keys.CLOUDFLARE_CLEAN_IP] = ip.trim() }
    }

    suspend fun setWarpChainEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WARP_CHAIN_ENABLED] = enabled }
    }

    suspend fun setWarpChainConfigId(id: Long?) {
        context.dataStore.edit { prefs ->
            if (id == null) prefs.remove(Keys.WARP_CHAIN_CONFIG_ID)
            else prefs[Keys.WARP_CHAIN_CONFIG_ID] = id
        }
    }

    suspend fun setAutoConnectOnNetworkChange(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CONNECT_NETWORK_CHANGE] = enabled }
    }

    suspend fun setUpdateManifestUrl(url: String) {
        context.dataStore.edit { it[Keys.UPDATE_MANIFEST_URL] = url.trim() }
    }

    suspend fun setSkippedUpdateVersionCode(versionCode: Int) {
        context.dataStore.edit { it[Keys.SKIPPED_UPDATE_VERSION_CODE] = versionCode }
    }

    suspend fun setManagedFeedConfig(url: String, key: String) {
        context.dataStore.edit {
            it[Keys.MANAGED_FEED_URL] = url.trim()
            it[Keys.MANAGED_FEED_KEY] = key.trim()
        }
    }
}

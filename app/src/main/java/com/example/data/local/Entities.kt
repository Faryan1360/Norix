package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class VpnProtocol(val displayName: String, val badge: String) {
    VLESS("VLESS", "VLESS"),
    VMESS("VMess", "VMESS"),
    TROJAN("Trojan", "TROJAN"),
    HYSTERIA2("Hysteria2", "HY2"),
    TUIC("TUIC", "TUIC"),
    SHADOWSOCKS("Shadowsocks", "SS"),
    WIREGUARD("WireGuard", "WG"),
    SINGBOX_JSON("sing-box", "JSON")
}

enum class AppLanguage(val code: String, val nativeName: String) {
    ENGLISH("en", "English"),
    PERSIAN("fa", "فارسی")
}

enum class SplitTunnelMode(
    val titleFa: String,
    val titleEn: String,
    val shortLabelFa: String,
    val shortLabelEn: String,
    val descriptionFa: String,
    val descriptionEn: String
) {
    ALL(
        titleFa = "غیرفعال (همه برنامه‌ها)",
        titleEn = "Disabled (All apps)",
        shortLabelFa = "غیرفعال",
        shortLabelEn = "Off",
        descriptionFa = "ترافیک تمام برنامه‌ها از تونل عبور می‌کند",
        descriptionEn = "Traffic from all apps routes through the VPN tunnel"
    ),
    ALLOW_LIST(
        titleFa = "فقط اینها (Allow-list)",
        titleEn = "Allow-list only",
        shortLabelFa = "فقط اینها",
        shortLabelEn = "Allow",
        descriptionFa = "فقط اپ‌های انتخاب‌شده از VPN عبور می‌کنند",
        descriptionEn = "Only selected apps route through the VPN"
    ),
    DENY_LIST(
        titleFa = "بجز اینها (Deny-list)",
        titleEn = "Exclude apps (Deny-list)",
        shortLabelFa = "بجز اینها",
        shortLabelEn = "Bypass",
        descriptionFa = "اپ‌های انتخاب‌شده بدون فیلترشکن متصل می‌شوند",
        descriptionEn = "Selected apps bypass the VPN and connect directly"
    );

    fun title(lang: AppLanguage): String = if (lang == AppLanguage.PERSIAN) titleFa else titleEn
    fun shortLabel(lang: AppLanguage): String = if (lang == AppLanguage.PERSIAN) shortLabelFa else shortLabelEn
    fun description(lang: AppLanguage): String = if (lang == AppLanguage.PERSIAN) descriptionFa else descriptionEn
}

enum class RoutingMode(val titleFa: String, val titleEn: String) {
    BYPASS_IRAN("دور زدن سایت‌ها و IPهای ایران", "Bypass Iranian sites & IPs"),
    GLOBAL("عبور کامل تمام ترافیک (Global)", "Route all traffic (Global)");

    fun title(lang: AppLanguage): String = if (lang == AppLanguage.PERSIAN) titleFa else titleEn
}

enum class FragmentProfile(val titleFa: String, val titleEn: String) {
    OFF("خاموش (استاندارد)", "Off (Standard)"),
    BALANCED("متعادل (۳۰۰ms)", "Balanced (300ms)"),
    AGGRESSIVE("ضد فیلترینگ قوی (۱۵۰ms + Record)", "Aggressive (150ms + Record)");

    fun title(lang: AppLanguage): String = if (lang == AppLanguage.PERSIAN) titleFa else titleEn
}

@Entity(tableName = "vpn_configs")
data class VpnConfigEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val protocol: String,
    val serverHost: String,
    val serverPort: Int,
    val security: String,
    val transport: String,
    val rawUri: String,
    val sourceName: String,
    val latencyMs: Int? = null,
    val isValid: Boolean = true,
    val validationNote: String = "",
    val isFavorite: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "subscription_sources")
data class SubscriptionSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val url: String,
    val description: String,
    val isEnabled: Boolean = true,
    val lastUpdatedAt: Long? = null,
    val configCount: Int = 0,
    val lastError: String? = null
)

@Entity(tableName = "telegram_proxies")
data class TelegramProxyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val server: String,
    val port: Int,
    val secret: String = "",
    val username: String = "",
    val password: String = "",
    val proxyType: String = "MTPROTO", // MTPROTO or SOCKS5
    val securityLabel: String = "MTProto Standard",
    val shareUrl: String,
    val tgDeepLink: String,
    val sourceName: String,
    val latencyMs: Int? = null,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "proxy_sources")
data class ProxySourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val url: String,
    val description: String,
    val isEnabled: Boolean = true,
    val lastUpdatedAt: Long? = null,
    val proxyCount: Int = 0,
    val lastError: String? = null
)

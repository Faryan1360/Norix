package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import com.example.data.local.AppLanguage
import com.example.data.local.FragmentProfile
import com.example.data.local.RoutingMode
import com.example.data.local.SeparDatabase
import com.example.data.local.SplitTunnelMode
import com.example.data.local.SubscriptionSourceEntity
import com.example.data.local.UserSettings
import com.example.domain.AppUpdateChecker
import com.example.domain.CloudflareIpScanner
import com.example.domain.ConfigParserAndValidator
import com.example.domain.DiagnosticReportBuilder
import com.example.domain.ManagedFeedSync
import com.example.domain.ManagedSyncOutcome
import com.example.domain.RuleSetManager
import com.example.domain.SubscriptionFetcher
import com.example.domain.TelegramProxyFetcher
import com.example.domain.UpdateCheckOutcome
import com.example.domain.WarpGenerator
import java.io.File
import com.example.ui.util.QrCodeUtils
import com.example.ui.util.findActivity
import com.example.ui.util.withAppLanguage
import com.example.ui.util.wrapActivityWithAppLanguage
import com.example.vpn.SingBoxConfigBuilder
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Norix", context.getString(R.string.app_name))
        assertEquals(AppLanguage.ENGLISH, UserSettings().language)
        assertEquals(AppLanguage.ENGLISH, AppLanguage.entries.first())
        assertEquals("Norix", context.withAppLanguage(AppLanguage.ENGLISH).getString(R.string.app_name))
        assertEquals("Norix", context.withAppLanguage(AppLanguage.PERSIAN).getString(R.string.app_name))
        assertEquals("Light to Freedom", context.withAppLanguage(AppLanguage.ENGLISH).getString(R.string.app_tagline))
        assertEquals("نوری به آزادی", context.withAppLanguage(AppLanguage.PERSIAN).getString(R.string.app_tagline))
    }

    @Test
    fun `validate vless reality config`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality&pbk=abc123&type=tcp#Germany-Reality"
        val res = ConfigParserAndValidator.checkConfig(uri)
        assertTrue(res.isValid)
        assertEquals("Germany-Reality", res.config?.name)
        assertEquals("de.example.com", res.config?.serverHost)
        assertEquals(443, res.config?.serverPort)
        assertEquals("REALITY", res.config?.security)
    }

    @Test
    fun `validate vless config with unencoded emojis spaces pipes brackets and query question mark`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@cdn.example.com:2083?security=tls&type=ws&path=/ws?ed=2048#🇩🇪 DE | [WS] 100% سرور آزاد"
        val res = ConfigParserAndValidator.checkConfig(uri)
        assertTrue(res.isValid)
        assertEquals("🇩🇪 DE | [WS] 100% سرور آزاد", res.config?.name)
        assertEquals("cdn.example.com", res.config?.serverHost)
        assertEquals(2083, res.config?.serverPort)
        assertEquals("WS", res.config?.transport)
        assertEquals("TLS", res.config?.security)
    }

    @Test
    fun `validate vmess config with trailing remark and integer port`() {
        val vmessJson = """{"v":"2","ps":"","add":"vmess.example.com","port":443,"id":"22222222-2222-2222-2222-222222222222","net":"ws","tls":"tls"}"""
        val encoded = Base64.encodeToString(vmessJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.NO_PADDING)
        val uri = "vmess://$encoded#🇺🇸 US | VMess"
        val res = ConfigParserAndValidator.checkConfig(uri)
        assertTrue(res.isValid)
        assertEquals("🇺🇸 US | VMess", res.config?.name)
        assertEquals("vmess.example.com", res.config?.serverHost)
        assertEquals(443, res.config?.serverPort)
    }

    @Test
    fun `validate shadowsocks sip002 with plugin query and legacy base64`() {
        val sip002 = "ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNzd29yZA@ss1.example.com:8388/?plugin=obfs-local%3Bobfs%3Dhttp#SS-Plugin"
        val res1 = ConfigParserAndValidator.checkConfig(sip002)
        assertTrue(res1.isValid)
        assertEquals("SS-Plugin", res1.config?.name)
        assertEquals("ss1.example.com", res1.config?.serverHost)
        assertEquals(8388, res1.config?.serverPort)

        val legacyCreds = Base64.encodeToString(
            "aes-256-gcm:secret@ss2.example.com:9443".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.NO_PADDING
        )
        val res2 = ConfigParserAndValidator.checkConfig("ss://$legacyCreds#LegacyNode")
        assertTrue(res2.isValid)
        assertEquals("LegacyNode", res2.config?.name)
        assertEquals("ss2.example.com", res2.config?.serverHost)
        assertEquals(9443, res2.config?.serverPort)
    }

    @Test
    fun `parse unpadded base64 subscription with profile-title header`() {
        val rawFeed = """
            #profile-title: base64:U2VwYXJOZXQ=
            #subscription-userinfo: upload=0; download=0
            vless://11111111-1111-1111-1111-111111111111@nl.example.com:443?security=tls&type=tcp#🇳🇱 NL Node
            trojan://secret@fr.example.com:443?security=tls#🇫🇷 FR | Trojan
        """.trimIndent()
        val unpaddedBase64 = Base64.encodeToString(
            rawFeed.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.NO_PADDING
        )
        val (valid, rejected) = ConfigParserAndValidator.parseAllConfigs(unpaddedBase64, "SubTest")
        assertEquals(2, valid.size)
        assertEquals(0, rejected)
        assertEquals("🇳🇱 NL Node", valid[0].name)
        assertEquals("🇫🇷 FR | Trojan", valid[1].name)
    }

    @Test
    fun `reject reality config missing public key`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality&type=tcp#Broken"
        val res = ConfigParserAndValidator.checkConfig(uri)
        assertFalse(res.isValid)
    }

    @Test
    fun `parse multi outbound singbox json`() {
        val json = """
            {
              "outbounds": [
                {
                  "type": "direct",
                  "tag": "direct-out"
                },
                {
                  "type": "hysteria2",
                  "tag": "hy2-node",
                  "server": "198.51.100.10",
                  "server_port": 8443,
                  "tls": { "enabled": true }
                },
                {
                  "type": "vless",
                  "tag": "vless-node",
                  "server": "203.0.113.20",
                  "server_port": 443,
                  "tls": { "enabled": true, "reality": { "enabled": true } }
                }
              ]
            }
        """.trimIndent()
        val (valid, rejected) = ConfigParserAndValidator.parseAllConfigs(json, "JSON")
        assertEquals(2, valid.size)
        assertEquals(0, rejected)
        assertEquals("hy2-node", valid[0].name)
        assertEquals(8443, valid[0].serverPort)
        assertEquals("vless-node", valid[1].name)
        assertEquals("REALITY", valid[1].security)
    }

    @Test
    fun `reject loopback and private trap hosts and rank reality highest`() {
        val trap = ConfigParserAndValidator.checkConfig("vless://11111111-1111-1111-1111-111111111111@127.0.0.1:80#JoinChannel")
        assertFalse(trap.isValid)

        val ss = ConfigParserAndValidator.checkConfig("ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNzd29yZA@1.1.1.1:8388#SS").config!!
        val reality = ConfigParserAndValidator.checkConfig(
            "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality&pbk=abc123&type=tcp#Reality"
        ).config!!
        assertTrue(ConfigParserAndValidator.securityScore(reality) > ConfigParserAndValidator.securityScore(ss))
    }

    @Test
    fun `subscription fetcher migrates legacy 404 urls and falls back to jsdelivr mirror`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            // Simulate old broken DB row returning 404 previously
            dao.insertSources(
                listOf(
                    SubscriptionSourceEntity(
                        name = "Old Radikal",
                        url = "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/All_Configs_Sub.txt",
                        description = "old",
                        isEnabled = true,
                        configCount = 0
                    )
                )
            )

            val mockBody = """
                ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNzd29yZA@ss.example.com:8388#SS-Node
                vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality&pbk=xyz123&type=tcp#Reality-Node
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    val code = if (url.contains("cdn.jsdelivr.net")) 200 else 404
                    val bodyStr = if (code == 200) mockBody else "Not Found"
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 200) "OK" else "Not Found")
                        .body(bodyStr.toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()

            val fetcher = SubscriptionFetcher(dao, mockClient)
            fetcher.ensureDefaultSourcesSeeded()
            val sources = dao.getSourcesOnce()
            assertEquals(13, sources.size)
            assertFalse(sources.any { it.url.contains("All_Configs_Sub.txt") })
            assertTrue(sources.any { it.url.contains("xsyszf/Epodonios-v2ray-configs") })
            assertTrue(sources.any { it.url.contains("ShatakVPN/ConfigForge-V2Ray") })
            assertTrue(sources.any { it.url.contains("MatinGhanbari/v2ray-configs") && it.url.contains("hysteria2.txt") })
            assertTrue(sources.any { it.url.contains("singbox/mix.json") })
            assertTrue(sources.any { it.url.contains("tuic.txt") })
            assertTrue(sources.any { it.url.contains("morpheusadam/v2ray-config/main/subs/bundles/wireguard.txt") })
            assertTrue(sources.any { it.url.contains("0xRadikal/Free-v2ray-Configs/main/top100.txt") })
            assertTrue(sources.any { it.url.equals("https://t.me/s/FreakConfig", ignoreCase = true) })
            assertTrue(sources.any { it.url.equals("https://t.me/s/oneclickvpnkeys", ignoreCase = true) })

            val (added, rejected) = fetcher.fetchSingleSource(sources.first()) {}
            assertEquals(2, added)
            assertEquals(0, rejected)
            val savedConfigs = dao.getAllConfigsOnce()
            // Reality node should be prioritized above SS
            assertEquals("Reality-Node", savedConfigs.first().name)
            // Working mirror URL should be persisted
            assertTrue(dao.getSourcesOnce().first().url.contains("cdn.jsdelivr.net"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `extract configs from telegram html preview with entities and tags`() {
        val html = """
            <!DOCTYPE html>
            <html><body>
            <div class="tgme_widget_message_text js-message_text" dir="auto">
                کانفیگ جدید و پرسرعت:<br/>
                <code>vless://11111111-1111-1111-1111-111111111111@tg.example.com:443?security=reality&amp;pbk=pub123&amp;fp=chrome&amp;type=tcp#FreakConfig 🚀</code><br/>
                لینک دوم: trojan://pass123@tr.example.com:443?security=tls&amp;sni=tr.example.com#OneClick
            </div>
            </body></html>
        """.trimIndent()

        val (valid, rejected) = ConfigParserAndValidator.parseAllConfigs(html, "@FreakConfig")
        assertEquals(2, valid.size)
        assertEquals(0, rejected)
        assertEquals("tg.example.com", valid[0].serverHost)
        assertEquals("REALITY", valid[0].security)
        assertEquals("tr.example.com", valid[1].serverHost)
    }

    @Test
    fun `normalize telegram handles and fetch fallback channel`() = runBlocking {
        assertTrue(SubscriptionFetcher.isSubscriptionSourceInput("@FreakConfig"))
        assertTrue(SubscriptionFetcher.isSubscriptionSourceInput("t.me/oneclickvpnkey"))
        assertEquals("https://t.me/s/FreakConfig", SubscriptionFetcher.normalizeSubscriptionUrl("@FreakConfig"))
        assertEquals("https://t.me/s/oneclickvpnkey", SubscriptionFetcher.normalizeSubscriptionUrl("https://t.me/oneclickvpnkey"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val telegramSource = SubscriptionSourceEntity(
                id = 99L,
                name = "@oneclickvpnkey",
                url = "https://t.me/s/oneclickvpnkey",
                description = "tg",
                isEnabled = true
            )
            dao.insertSources(listOf(telegramSource))

            val htmlWithConfig = """
                <html><body><div class="tgme_widget_message_text">
                <code>vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@ok.example.com:443?security=tls&amp;type=ws&amp;path=/ws#OKVPN</code>
                </div></body></html>
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    val body = if (url.endsWith("oneclickvpnkeys")) htmlWithConfig else "<html><body><div>Empty</div></body></html>"
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("text/html".toMediaType()))
                        .build()
                }
                .build()

            val fetcher = SubscriptionFetcher(dao, mockClient)
            val (added, _) = fetcher.fetchSingleSource(telegramSource) {}
            assertEquals(1, added)
            assertEquals("OKVPN", dao.getAllConfigsOnce().first().name)
        } finally {
            db.close()
        }
    }

    @Test
    fun `singbox config builder generates valid 1_13 json with doh dualstack tun quic reject and vless reality`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality&pbk=abc123&sid=01ab&sni=www.google.com&type=tcp#DE-Reality"
        val entity = ConfigParserAndValidator.checkConfig(uri).config!!
        val settings = UserSettings(dnsServer = "1.1.1.1", routingMode = RoutingMode.BYPASS_IRAN)

        val jsonStr = SingBoxConfigBuilder.buildConfig(entity, settings, socksProbePort = 18080)
        val root = JSONObject(jsonStr)

        val dnsServers = root.getJSONObject("dns").getJSONArray("servers")
        assertEquals("https", dnsServers.getJSONObject(0).getString("type"))
        assertEquals("1.1.1.1", dnsServers.getJSONObject(0).getString("server"))
        assertEquals(443, dnsServers.getJSONObject(0).getInt("server_port"))
        assertEquals("/dns-query", dnsServers.getJSONObject(0).getString("path"))
        assertEquals("local", dnsServers.getJSONObject(1).getString("type"))
        assertTrue(root.getJSONObject("dns").getBoolean("independent_cache"))

        val inbounds = root.getJSONArray("inbounds")
        val tunIn = inbounds.getJSONObject(0)
        assertEquals(1280, tunIn.getInt("mtu"))
        assertEquals(2, tunIn.getJSONArray("address").length())
        assertEquals("172.19.0.1/30", tunIn.getJSONArray("address").getString(0))
        assertEquals("fdfe:dcba:9876::1/126", tunIn.getJSONArray("address").getString(1))

        val probeIn = inbounds.getJSONObject(1)
        assertEquals("socks", probeIn.getString("type"))
        assertEquals("probe-in", probeIn.getString("tag"))
        assertEquals(18080, probeIn.getInt("listen_port"))

        val route = root.getJSONObject("route")
        assertEquals("direct-dns", route.getString("default_domain_resolver"))
        assertEquals("hijack-dns", route.getJSONArray("rules").getJSONObject(1).getString("action"))
        assertEquals("quic", route.getJSONArray("rules").getJSONObject(2).getString("protocol"))
        assertEquals("reject", route.getJSONArray("rules").getJSONObject(2).getString("action"))

        val proxyOutbound = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", proxyOutbound.getString("type"))
        assertEquals("proxy", proxyOutbound.getString("tag"))
        assertEquals("de.example.com", proxyOutbound.getString("server"))
        assertFalse(proxyOutbound.has("tls_fragment"))
        val tlsObj = proxyOutbound.getJSONObject("tls")
        assertTrue(tlsObj.getJSONObject("reality").getBoolean("enabled"))
        assertEquals("chrome", tlsObj.getJSONObject("utls").getString("fingerprint"))
    }

    @Test
    fun `reject private telegram t_me_c links cleanly`() {
        val link1 = "https://t.me/c/1796213998/108538"
        val link2 = "https://t.me/c/1796213998/432502"
        assertTrue(SubscriptionFetcher.isPrivateTelegramLink(link1))
        assertTrue(SubscriptionFetcher.isPrivateTelegramLink(link2))
        assertFalse(SubscriptionFetcher.isSubscriptionSourceInput(link1))
        assertFalse(SubscriptionFetcher.isSubscriptionSourceInput(link2))
    }

    @Test
    fun `telegram proxy fetcher seeds vpn-free feeds and loads proxies even when t_me is blocked`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val plainFeed = """
                https://t.me/proxy?server=198.51.100.1&port=443&secret=dd00000000000000000000000000000000
                tg://proxy?server=203.0.113.5&port=8443&secret=ee112233445566778899aabbccddeeff007777772e676f6f676c652e636f6d
                tg://proxy?server=127.0.0.1&port=443&secret=ee112233445566778899aabbccddeeff007777772e676f6f676c652e636f6d
            """.trimIndent()
            val jsonFeed = "\uFEFF" + """
                {
                  "proxies": [
                    {"host":"198.51.100.42","port":443,"secret":"ee2233445566778899aabbccddeeff00117777772e676f6f676c652e636f6d"},
                    {"link":"https://t.me/proxy?server=198.51.100.88&port=8443&secret=ee33445566778899aabbccddeeff0011227777772e676f6f676c652e636f6d"},
                    {"host":"10.0.0.1","port":443,"secret":"dd00000000000000000000000000000000"}
                  ]
                }
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    when {
                        url.contains("t.me/") || url.contains("tg.i-c-a.su/") -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
                            .message("Blocked without VPN")
                            .body("Blocked".toResponseBody("text/plain".toMediaType()))
                            .build()
                        url.contains("mtproto.txt") -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Simulated fallback")
                            .body("Not Found".toResponseBody("text/plain".toMediaType()))
                            .build()
                        url.contains("proxies.json") -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(jsonFeed.toResponseBody("application/json".toMediaType()))
                            .build()
                        else -> Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(plainFeed.toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
                .build()

            val proxyFetcher = TelegramProxyFetcher(dao, mockClient)
            proxyFetcher.ensureDefaultProxySourcesSeeded()
            val sources = dao.getProxySourcesOnce()
            assertEquals(8, sources.size)
            assertTrue(sources.any { it.url.contains("cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/top100.txt") })
            assertTrue(sources.any { it.url.contains("cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/faketls/tg.txt") })
            assertTrue(sources.any { it.url.contains("cdn.jsdelivr.net/gh/tgproxypink/telegram-proxy-list") })
            assertTrue(sources.any { it.url == "https://t.me/s/ProxyMTProto" })
            assertTrue(sources.any { it.url == "https://t.me/s/iRoProxy" })
            assertTrue(sources.any { it.url == "https://t.me/s/HiProxy" })

            // Verify embedded link JSON parsing with UTF-8 BOM works cleanly
            val jsonParsed = TelegramProxyFetcher.parseProxiesFromText(jsonFeed, "JSONTest")
            assertEquals(2, jsonParsed.size)
            assertTrue(jsonParsed.any { it.server == "198.51.100.88" && it.port == 8443 })

            val summary = proxyFetcher.fetchEnabledProxySources {}
            assertEquals(5, summary.succeededSources)
            assertEquals(3, summary.failedSources)
            assertEquals(10, summary.totalAdded)

            val proxies = dao.getAllProxiesOnce()
            assertEquals(10, proxies.size)
            assertTrue(proxies.none { it.server == "127.0.0.1" || it.server == "10.0.0.1" })
            assertTrue(proxies.any { it.server == "198.51.100.42" && it.securityLabel.contains("FakeTLS") })
            // Crucial isolation check: VPN configs table must remain untouched
            assertEquals(0, dao.getAllConfigsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `bilingual resources and enum labels switch cleanly between Persian and English`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val faContext = baseContext.withAppLanguage(AppLanguage.PERSIAN)
        val enContext = baseContext.withAppLanguage(AppLanguage.ENGLISH)

        assertEquals("Norix", faContext.getString(R.string.app_name))
        assertEquals("Norix", enContext.getString(R.string.app_name))
        assertEquals("نوری به آزادی", faContext.getString(R.string.app_tagline))
        assertEquals("Light to Freedom", enContext.getString(R.string.app_tagline))
        assertEquals("سرورها", faContext.getString(R.string.nav_configs))
        assertEquals("Servers", enContext.getString(R.string.nav_configs))
        assertEquals("پروکسی", faContext.getString(R.string.nav_proxies))
        assertEquals("Proxies", enContext.getString(R.string.nav_proxies))

        assertTrue(SplitTunnelMode.DENY_LIST.title(AppLanguage.PERSIAN) != SplitTunnelMode.DENY_LIST.title(AppLanguage.ENGLISH))
        assertTrue(RoutingMode.BYPASS_IRAN.title(AppLanguage.PERSIAN) != RoutingMode.BYPASS_IRAN.title(AppLanguage.ENGLISH))
    }

    @Test
    fun `localized activity wrapper composes rememberLauncherForActivityResult without crashing`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            var composedAppName: String? = null
            var hasLauncher = false
            var hasBackOwner = false

            activity.setContent {
                val wrapped = activity.wrapActivityWithAppLanguage(AppLanguage.ENGLISH)
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides activity,
                    LocalOnBackPressedDispatcherOwner provides activity,
                    LocalContext provides wrapped,
                    LocalConfiguration provides wrapped.resources.configuration
                ) {
                    rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) { }
                    hasLauncher = LocalActivityResultRegistryOwner.current != null
                    hasBackOwner = LocalOnBackPressedDispatcherOwner.current != null
                    composedAppName = stringResource(R.string.app_name)
                }
            }

            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(hasLauncher)
            assertTrue(hasBackOwner)
            assertEquals("Norix", composedAppName)

            val wrappedFa = activity.wrapActivityWithAppLanguage(AppLanguage.PERSIAN)
            assertEquals("Norix", wrappedFa.getString(R.string.app_name))
            assertEquals("نوری به آزادی", wrappedFa.getString(R.string.app_tagline))
            assertNotNull(wrappedFa.findActivity())
            assertTrue(wrappedFa.findActivity() is ActivityResultRegistryOwner)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `strict validator rejects unencrypted allowInsecure weak ciphers bad uuids unsupported transports and private hosts`() {
        // Unencrypted VLESS
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=none&type=tcp#NoTLS"
            ).isValid
        )
        // MITM allowInsecure=1
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=tls&allowInsecure=1&type=ws#InsecureTLS"
            ).isValid
        )
        // Non-UUID VLESS
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://not-a-valid-uuid@de.example.com:443?security=tls&type=tcp#BadUUID"
            ).isValid
        )
        // Unsupported Xray-only / unstable transports for sing-box 1.13
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=tls&type=xhttp#XHTTP"
            ).isValid
        )
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=tls&type=kcp#KCP"
            ).isValid
        )
        // Unencrypted VMess
        val vmessNoTls = Base64.encodeToString(
            """{"v":"2","ps":"Plain","add":"vmess.example.com","port":80,"id":"22222222-2222-2222-2222-222222222222","net":"ws","tls":""}"""
                .toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.NO_PADDING
        )
        assertFalse(ConfigParserAndValidator.checkConfig("vmess://$vmessNoTls").isValid)

        // Weak Shadowsocks rc4-md5 vs modern AEAD 2022
        val weakSs = Base64.encodeToString("rc4-md5:pass123".toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.NO_PADDING)
        assertFalse(ConfigParserAndValidator.checkConfig("ss://$weakSs@ss.example.com:8388#WeakSS").isValid)
        val ss2022 = Base64.encodeToString("2022-blake3-aes-128-gcm:SecretKeyMaterial==".toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.NO_PADDING)
        assertTrue(ConfigParserAndValidator.checkConfig("ss://$ss2022@ss.example.com:8388#StrongSS").isValid)

        // WireGuard missing publickey
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "wg://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=@wg.example.com:51820#NoPub"
            ).isValid
        )

        // CGNAT, link-local, and .local hosts
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@100.64.1.1:443?security=tls&type=tcp#CGNAT"
            ).isValid
        )
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@169.254.1.1:443?security=tls&type=tcp#LinkLocal"
            ).isValid
        )
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@router.local:443?security=tls&type=tcp#Local"
            ).isValid
        )
    }

    @Test
    fun `singbox builder maps tcp http headerType and normalizes doh path`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@cdn.example.com:443?security=tls&type=tcp&headerType=http&host=edge.example.com&path=/api#HTTP-Obfs"
        val entity = ConfigParserAndValidator.checkConfig(uri).config!!
        val settings = UserSettings(dnsServer = "https://dns.google/", routingMode = RoutingMode.GLOBAL)

        val root = JSONObject(SingBoxConfigBuilder.buildConfig(entity, settings))
        val remoteDns = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("https", remoteDns.getString("type"))
        assertEquals("dns.google", remoteDns.getString("server"))
        assertEquals("/dns-query", remoteDns.getString("path"))

        val proxyOutbound = root.getJSONArray("outbounds").getJSONObject(0)
        val transport = proxyOutbound.getJSONObject("transport")
        assertEquals("http", transport.getString("type"))
        assertEquals("/api", transport.getString("path"))
    }

    @Test
    fun `subscription fetcher deduplicates same host and port keeping highest security config`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val feedBody = """
                ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNzd29yZA@shared.example.com:443#SameEndpointSS
                vless://11111111-1111-1111-1111-111111111111@shared.example.com:443?security=reality&pbk=abc123&type=tcp#SameEndpointReality
            """.trimIndent()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(feedBody.toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()

            val src = SubscriptionSourceEntity(
                id = 55L,
                name = "DedupFeed",
                url = "https://example.com/sub.txt",
                description = "test",
                isEnabled = true
            )
            dao.insertSources(listOf(src))
            val fetcher = SubscriptionFetcher(dao, mockClient)
            val (added, rejected) = fetcher.fetchSingleSource(src) {}
            assertEquals(1, added)
            assertEquals(0, rejected)
            val stored = dao.getAllConfigsOnce()
            assertEquals(1, stored.size)
            assertEquals("SameEndpointReality", stored.first().name)
        } finally {
            db.close()
        }
    }

    @Test
    fun `singbox builder enables tls_fragment utls ws early_data and strips invalid flow on non-tcp`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@cdn.example.com:443?security=tls&type=ws&flow=xtls-rprx-vision&path=/ws?ed=2048&host=edge.example.com#WS-TLS"
        val entity = ConfigParserAndValidator.checkConfig(uri).config!!
        val root = JSONObject(SingBoxConfigBuilder.buildConfig(entity, UserSettings()))
        val outbound = root.getJSONArray("outbounds").getJSONObject(0)

        assertTrue(outbound.getBoolean("tls_fragment"))
        assertEquals("300ms", outbound.getString("tls_fragment_fallback_delay"))
        assertFalse(outbound.has("flow"))
        assertEquals("chrome", outbound.getJSONObject("tls").getJSONObject("utls").getString("fingerprint"))

        val transport = outbound.getJSONObject("transport")
        assertEquals("ws", transport.getString("type"))
        assertEquals("/ws", transport.getString("path"))
        assertEquals(2048, transport.getInt("max_early_data"))
        assertEquals("Sec-WebSocket-Protocol", transport.getString("early_data_header_name"))
    }

    @Test
    fun `validator rejects domestic dot-ir exit hosts and ranks modern anti-censorship protocols first`() {
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@node.example.ir:443?security=tls&type=tcp#DomesticIR"
            ).isValid
        )

        val hy2 = ConfigParserAndValidator.checkConfig(
            "hy2://secret@de.example.com:8443?sni=de.example.com#Hy2"
        ).config!!
        val ss = ConfigParserAndValidator.checkConfig(
            "ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNzd29yZA@1.1.1.1:8388#SS"
        ).config!!
        assertTrue(ConfigParserAndValidator.securityScore(hy2) > ConfigParserAndValidator.securityScore(ss))
    }

    @Test
    fun `singbox builder applies fragment profiles, cloudflare clean ip override, iran rulesets, and warp chaining`() {
        val wsUri = "vless://11111111-1111-1111-1111-111111111111@orig.example.com:443?security=tls&type=ws&path=/ws&host=orig.example.com&sni=orig.example.com#WS-CDN"
        val wsConfig = ConfigParserAndValidator.checkConfig(wsUri).config!!.copy(id = 1L)

        val realityUri = "vless://11111111-1111-1111-1111-111111111111@real.example.com:443?security=reality&pbk=abc123&type=tcp&sni=www.google.com#Reality"
        val realityConfig = ConfigParserAndValidator.checkConfig(realityUri).config!!.copy(id = 2L)

        val warpUri = "wg://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=@162.159.192.1:2408?publickey=bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=&address=172.16.0.2/32&reserved=12,34,56&mtu=1280#Norix-WARP"
        val warpConfig = ConfigParserAndValidator.checkConfig(warpUri).config!!.copy(id = 3L)

        val aggressiveSettings = UserSettings(
            fragmentProfile = FragmentProfile.AGGRESSIVE,
            cloudflareCleanIp = "104.18.12.34",
            useIranRuleSets = true,
            routingMode = RoutingMode.BYPASS_IRAN,
            warpChainEnabled = true,
            warpChainConfigId = 3L
        )
        val builtWs = JSONObject(
            SingBoxConfigBuilder.buildConfig(
                config = wsConfig,
                settings = aggressiveSettings,
                geoipRuleSetPath = "/tmp/geoip-ir.srs",
                geositeRuleSetPath = "/tmp/geosite-ir.srs",
                warpChainConfig = warpConfig
            )
        )
        val proxyOut = builtWs.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("104.18.12.34", proxyOut.getString("server"))
        assertEquals("orig.example.com", proxyOut.getJSONObject("tls").getString("server_name"))
        assertEquals("orig.example.com", proxyOut.getJSONObject("transport").getJSONObject("headers").getString("Host"))
        assertTrue(proxyOut.getBoolean("tls_fragment"))
        assertEquals("150ms", proxyOut.getString("tls_fragment_fallback_delay"))
        assertTrue(proxyOut.getBoolean("tls_record_fragment"))

        val warpOut = builtWs.getJSONArray("outbounds").getJSONObject(1)
        assertEquals("wireguard", warpOut.getString("type"))
        assertEquals("warp", warpOut.getString("tag"))
        assertEquals("proxy", warpOut.getString("detour"))
        assertEquals(3, warpOut.getJSONArray("reserved").length())
        assertEquals(12, warpOut.getJSONArray("reserved").getInt(0))

        val route = builtWs.getJSONObject("route")
        assertEquals("warp", route.getString("final"))
        assertEquals(2, route.getJSONArray("rule_set").length())
        assertEquals("/tmp/geosite-ir.srs", route.getJSONArray("rule_set").getJSONObject(0).getString("path"))

        // Fragment OFF & REALITY must never override server with CF clean IP
        val offSettings = UserSettings(
            fragmentProfile = FragmentProfile.OFF,
            cloudflareCleanIp = "104.18.12.34"
        )
        val builtReality = JSONObject(SingBoxConfigBuilder.buildConfig(realityConfig, offSettings))
        val realityOut = builtReality.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("real.example.com", realityOut.getString("server"))
        assertFalse(realityOut.has("tls_fragment"))
    }

    @Test
    fun `buildProbeBatchConfig pairs multiple socks inbounds 1_to_1 without tun`() {
        val cfg1 = ConfigParserAndValidator.checkConfig(
            "vless://11111111-1111-1111-1111-111111111111@s1.example.com:443?security=tls&type=ws#S1"
        ).config!!.copy(id = 10L)
        val cfg2 = ConfigParserAndValidator.checkConfig(
            "hy2://pass@s2.example.com:8443?sni=s2.example.com#S2"
        ).config!!.copy(id = 20L)

        val batch = JSONObject(
            SingBoxConfigBuilder.buildProbeBatchConfig(
                candidates = listOf(19001 to cfg1, 19002 to cfg2),
                settings = UserSettings()
            )
        )
        val inbounds = batch.getJSONArray("inbounds")
        assertEquals(2, inbounds.length())
        assertEquals("socks", inbounds.getJSONObject(0).getString("type"))
        assertEquals(19001, inbounds.getJSONObject(0).getInt("listen_port"))
        assertEquals("probe-1", inbounds.getJSONObject(1).getString("tag"))

        val rules = batch.getJSONObject("route").getJSONArray("rules")
        assertEquals("proxy-0", rules.getJSONObject(1).getString("outbound"))
        assertEquals("proxy-1", rules.getJSONObject(2).getString("outbound"))
    }

    @Test
    fun `cloudflare scanner candidates, warp keygen, and qr roundtrip work cleanly`() {
        val candidates = CloudflareIpScanner.generateCandidateIps(16)
        assertEquals(16, candidates.size)
        assertTrue(candidates.all { ip -> ip.matches(Regex("""^\d+\.\d+\.\d+\.\d+$""")) })

        val (priv, pub) = WarpGenerator.generateX25519KeyPair()
        assertEquals(32, Base64.decode(priv, Base64.NO_WRAP).size)
        assertEquals(32, Base64.decode(pub, Base64.NO_WRAP).size)
        val reservedB64 = Base64.encodeToString(byteArrayOf(0x0c, 0x22, 0x38), Base64.NO_WRAP)
        assertEquals("12,34,56", WarpGenerator.decodeReservedBytes(reservedB64))

        val testUri = "vless://11111111-1111-1111-1111-111111111111@qr.example.com:443?security=reality&pbk=xyz#QRTest"
        val qrImage = QrCodeUtils.generateQrBitmap(testUri, 256)
        assertNotNull(qrImage)
        val decoded = QrCodeUtils.decodeQrFromBitmap(qrImage!!.asAndroidBitmap())
        assertEquals(testUri, decoded)
    }

    @Test
    fun `warp chaining never double-wraps wireguard or singbox_json wireguard outbounds and tile strings localize`() {
        val singBoxWgJson = """
            {
              "outbounds": [
                {
                  "type": "wireguard",
                  "tag": "wg-json-out",
                  "server": "162.159.192.1",
                  "server_port": 2408,
                  "local_address": ["172.16.0.2/32"],
                  "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                  "peer_public_key": "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="
                }
              ]
            }
        """.trimIndent()
        val parsedWgJson = ConfigParserAndValidator.checkConfig(singBoxWgJson, "JSON").config!!.copy(id = 40L)
        assertEquals("SINGBOX_JSON", parsedWgJson.protocol)
        assertEquals("WIREGUARD", parsedWgJson.transport)

        val warpUri = "wg://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=@162.159.192.1:2408?publickey=bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=&address=172.16.0.2/32&mtu=1280#Norix-WARP"
        val warpConfig = ConfigParserAndValidator.checkConfig(warpUri).config!!.copy(id = 41L)

        val built = JSONObject(
            SingBoxConfigBuilder.buildConfig(
                config = parsedWgJson,
                settings = UserSettings(warpChainEnabled = true, warpChainConfigId = 41L),
                warpChainConfig = warpConfig
            )
        )
        val outbounds = built.getJSONArray("outbounds")
        val tags = (0 until outbounds.length()).map { outbounds.getJSONObject(it).getString("tag") }
        assertFalse(tags.contains("warp"))
        assertEquals("proxy", built.getJSONObject("route").getString("final"))

        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val enCtx = baseContext.withAppLanguage(AppLanguage.ENGLISH)
        val faCtx = baseContext.withAppLanguage(AppLanguage.PERSIAN)
        assertEquals("Norix VPN", enCtx.getString(R.string.tile_label))
        assertEquals("Norix VPN", faCtx.getString(R.string.tile_label))
        assertEquals("Connected & Secure", enCtx.getString(R.string.status_connected))
        assertEquals("متصل و ایمن", faCtx.getString(R.string.status_connected))
        assertEquals("Disconnected", enCtx.getString(R.string.status_disconnected))
        assertEquals("قطع شده", faCtx.getString(R.string.status_disconnected))
    }

    @Test
    fun `tuic and singbox json outbounds parse build safely without quic utls or dangling detour`() {
        val tuicUri = "tuic://11111111-1111-1111-1111-111111111111:secretPass@tuic.example.com:8443?congestion_control=bbr&udp_relay_mode=native&sni=tuic.example.com#Fast-TUIC"
        val tuicRes = ConfigParserAndValidator.checkConfig(tuicUri, "TUIC-Test")
        assertTrue(tuicRes.isValid)
        val tuicCfg = tuicRes.config!!
        assertEquals("TUIC", tuicCfg.protocol)

        val builtTuic = JSONObject(SingBoxConfigBuilder.buildConfig(tuicCfg, UserSettings()))
        val tuicOutbound = builtTuic.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("tuic", tuicOutbound.getString("type"))
        val tuicTls = tuicOutbound.getJSONObject("tls")
        assertTrue(tuicTls.getBoolean("enabled"))
        assertFalse(tuicTls.has("utls"))
        assertEquals("h3", tuicTls.getJSONArray("alpn").getString(0))

        // sing-box mix.json with BOM, selector/direct outbounds, dangling detour, domain_resolver, and TUIC with uTLS
        val mixJson = "\uFEFF" + """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy-group", "outbounds": ["tuic-node"]},
                {"type": "direct", "tag": "direct"},
                {
                  "type": "tuic",
                  "tag": "tuic-node",
                  "server": "198.51.100.77",
                  "server_port": 443,
                  "uuid": "22222222-2222-2222-2222-222222222222",
                  "password": "pw",
                  "detour": "missing-relay",
                  "domain_resolver": "old-dns-tag",
                  "tls": {
                    "server_name": "edge.example.com",
                    "utls": {"enabled": true, "fingerprint": "chrome"}
                  }
                }
              ]
            }
        """.trimIndent()
        val (parsedJson, rejected) = ConfigParserAndValidator.parseAllConfigs(mixJson, "PSG Sing-Box")
        assertEquals(0, rejected)
        assertEquals(1, parsedJson.size)
        val sbCfg = parsedJson.first()
        assertEquals("SINGBOX_JSON", sbCfg.protocol)
        assertEquals("TUIC", sbCfg.transport)
        assertEquals("TLS", sbCfg.security)

        val builtSb = JSONObject(SingBoxConfigBuilder.buildConfig(sbCfg, UserSettings()))
        val sbOutbound = builtSb.getJSONArray("outbounds").getJSONObject(0)
        assertFalse(sbOutbound.has("detour"))
        assertEquals("direct-dns", sbOutbound.getString("domain_resolver"))
        assertFalse(sbOutbound.getJSONObject("tls").has("utls"))
        assertEquals("h3", sbOutbound.getJSONObject("tls").getJSONArray("alpn").getString(0))
    }

    @Test
    fun `app update checker normalizes github urls, mirrors jsdelivr, validates https, and localizes strings`() = runBlocking {
        val blobUrl = "https://github.com/norix-app/norix/blob/main/version.json"
        val normalized = AppUpdateChecker.normalizeManifestUrl(blobUrl)
        assertEquals("https://raw.githubusercontent.com/norix-app/norix/main/version.json", normalized)

        val candidates = AppUpdateChecker.buildManifestCandidates(blobUrl)
        assertEquals(
            listOf(
                "https://raw.githubusercontent.com/norix-app/norix/main/version.json",
                "https://cdn.jsdelivr.net/gh/norix-app/norix@main/version.json"
            ),
            candidates
        )

        // Parsing checks
        val validJson = "\uFEFF" + """
            {
              "versionCode": 5,
              "versionName": "1.4.0",
              "downloadUrl": "https://github.com/norix-app/norix/releases/latest",
              "changelog": "English notes",
              "changelogFa": "یادداشت فارسی",
              "mandatory": true
            }
        """.trimIndent()
        val parsed = AppUpdateChecker.parseAndValidateUpdate(validJson, currentVersionCode = 1)
        assertNotNull(parsed)
        assertEquals(5, parsed!!.versionCode)
        assertEquals("1.4.0", parsed.versionName)
        assertTrue(parsed.mandatory)
        assertEquals("English notes", parsed.localizedChangelog(AppLanguage.ENGLISH))
        assertEquals("یادداشت فارسی", parsed.localizedChangelog(AppLanguage.PERSIAN))

        // Older / equal version code should return null
        assertEquals(null, AppUpdateChecker.parseAndValidateUpdate(validJson, currentVersionCode = 5))
        assertEquals(null, AppUpdateChecker.parseAndValidateUpdate(validJson, currentVersionCode = 6))

        // Insecure http:// or javascript: downloadUrl must be rejected
        val httpJson = """{"versionCode": 9, "versionName": "2.0", "downloadUrl": "http://evil.example.com/a.apk"}"""
        assertEquals(null, AppUpdateChecker.parseAndValidateUpdate(httpJson, currentVersionCode = 1))
        val jsJson = """{"versionCode": 9, "versionName": "2.0", "downloadUrl": "javascript:alert(1)"}"""
        assertEquals(null, AppUpdateChecker.parseAndValidateUpdate(jsJson, currentVersionCode = 1))

        // Mock OkHttp client: GitHub raw fails 404 -> falls back cleanly to jsDelivr mirror
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("cdn.jsdelivr.net")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(validJson.toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val checker = AppUpdateChecker(okHttpClient = mockClient)
        val outcome = checker.checkForUpdate(blobUrl, currentVersionCode = 1, currentVersionName = "1.0.0")
        assertTrue(outcome is UpdateCheckOutcome.UpdateAvailable)
        assertEquals("1.4.0", (outcome as UpdateCheckOutcome.UpdateAvailable).info.versionName)

        val upToDateOutcome = checker.checkForUpdate(blobUrl, currentVersionCode = 5, currentVersionName = "1.4.0")
        assertTrue(upToDateOutcome is UpdateCheckOutcome.UpToDate)

        // Bilingual string parity check for update strings
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val enCtx = baseContext.withAppLanguage(AppLanguage.ENGLISH)
        val faCtx = baseContext.withAppLanguage(AppLanguage.PERSIAN)
        assertEquals("App Updates", enCtx.getString(R.string.section_app_updates))
        assertEquals("به‌روزرسانی برنامه", faCtx.getString(R.string.section_app_updates))
        assertEquals("Download Update", enCtx.getString(R.string.action_download_update))
        assertEquals("دانلود آپدیت", faCtx.getString(R.string.action_download_update))
    }

    @Test
    fun `jsonc singbox feeds with profile comments parse and broken 404 tuic sources migrate cleanly`() = runBlocking {
        // 1. sing-box JSONC feed with leading //profile-title comments (like PSG singbox/mix.json)
        val psgMixJsonWithComments = """
            //profile-title: base64:UFNHIHwgTUlY
            //profile-update-interval: 1
            //subscription-userinfo: upload=0; download=0; total=10737418240000000; expire=2546249531
            # another comment line
            {
              "log": {"level": "info"},
              "outbounds": [
                {"type": "selector", "tag": "select", "outbounds": ["auto"]},
                {"type": "vless", "tag": "dummy", "server": "127.0.0.1", "server_port": 443, "uuid": "00000000-0000-0000-0000-000000000000"},
                {
                  "type": "vless",
                  "tag": "US-Node-1",
                  "server": "146.75.59.186",
                  "server_port": 443,
                  "uuid": "72881b3f-76f7-4cae-912d-e95e602a5ca4",
                  "tls": {"enabled": true, "server_name": "cdn.example.com"},
                  "transport": {"type": "ws", "path": "/"}
                }
              ]
            }
        """.trimIndent()
        val (parsedSb, rejectedSb) = ConfigParserAndValidator.parseAllConfigs(psgMixJsonWithComments, "PSG Sing-Box (Mix JSON)")
        assertEquals(0, rejectedSb)
        assertEquals(1, parsedSb.size)
        assertEquals("SINGBOX_JSON", parsedSb.first().protocol)
        assertEquals("US-Node-1", parsedSb.first().name)

        val singleCheckSb = ConfigParserAndValidator.checkConfig(psgMixJsonWithComments, "Manual")
        assertTrue(singleCheckSb.isValid)
        assertEquals("SINGBOX_JSON", singleCheckSb.config!!.protocol)

        // 2. HTML-encoded &amp; inside single TUIC URI parses cleanly
        val encodedTuic = "tuic://2c01eae6-0b6a-11ee-a058-f23c91369f2d:pw123@tuic.example.org:443?congestion_control=bbr&amp;udp_relay_mode=native&amp;alpn=h3&amp;sni=tuic.example.org#CollectorTUIC"
        val tuicCheck = ConfigParserAndValidator.checkConfig(encodedTuic, "Manual")
        assertTrue(tuicCheck.isValid)
        assertEquals("TUIC", tuicCheck.config!!.protocol)

        // 3. Migrate old 404 TUIC URL and errored PSG Sing-Box source inside Room DB
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            dao.insertSources(
                listOf(
                    SubscriptionSourceEntity(
                        name = "TUIC Curated (QUIC Fast)",
                        url = "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/tuic.txt",
                        description = "Old 404 feed",
                        isEnabled = true,
                        lastError = "HTTP 404"
                    ),
                    SubscriptionSourceEntity(
                        name = "PSG Sing-Box (Mix JSON)",
                        url = "https://raw.githubusercontent.com/itsyebekhe/PSG/main/lite/subscriptions/singbox/mix.json",
                        description = "Sing-box",
                        isEnabled = true,
                        lastError = "No valid encrypted configs found"
                    )
                )
            )

            val fetcher = SubscriptionFetcher(dao)
            fetcher.ensureDefaultSourcesSeeded()

            val migrated = dao.getSourcesOnce()
            val tuicSrc = migrated.first { it.name == "TUIC Curated (QUIC Fast)" }
            assertEquals("https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/tuic.txt", tuicSrc.url)
            assertEquals(null, tuicSrc.lastError)

            val sbSrc = migrated.first { it.name == "PSG Sing-Box (Mix JSON)" }
            assertEquals(null, sbSrc.lastError)

            val tuicMirrors = fetcher.buildCandidateUrls(tuicSrc.url)
            assertTrue(tuicMirrors.any { it.contains("0xRadikal/Free-v2ray-Configs/main/protocols/tuic.txt") })
            assertTrue(tuicMirrors.any { it.contains("MohammadBahemmat/V2ray-Collector/main/servers/tuic_servers.txt") })
            assertFalse(tuicMirrors.any { it.contains("MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/tuic.txt") })

            val sbMirrors = fetcher.buildCandidateUrls(sbSrc.url)
            assertTrue(sbMirrors.any { it.contains("0xRadikal/Free-v2ray-Configs/main/verified/singbox.json") })

            // 4. Legacy proxy feeds (zakky8, hookzof, @iMTProto) migrate cleanly to live feeds
            val proxyFetcher = TelegramProxyFetcher(dao)
            dao.insertProxySources(
                listOf(
                    com.example.data.local.ProxySourceEntity(
                        name = "MTProto Pro Anti-DPI (jsDelivr)",
                        url = "https://cdn.jsdelivr.net/gh/zakky8/mtproto-proxy-pro@main/censorship_resistant.txt",
                        description = "404 old",
                        lastError = "HTTP 404"
                    ),
                    com.example.data.local.ProxySourceEntity(
                        name = "Hookzof MTProto (jsDelivr JSON)",
                        url = "https://cdn.jsdelivr.net/gh/hookzof/socks5_list@master/tg/mtproto.json",
                        description = "dead placeholder",
                        lastError = "No valid proxies found in feed"
                    ),
                    com.example.data.local.ProxySourceEntity(
                        name = "@iMTProto",
                        url = "https://t.me/s/iMTProto",
                        description = "empty",
                        lastError = "No proxy links found"
                    )
                )
            )
            proxyFetcher.ensureDefaultProxySourcesSeeded()
            val migratedProxies = dao.getProxySourcesOnce()
            assertFalse(migratedProxies.any { it.url.contains("zakky8") || it.url.contains("hookzof") || it.url.endsWith("/iMTProto") })
            assertTrue(migratedProxies.any { it.url.contains("faketls/tg.txt") && it.lastError == null })
            assertTrue(migratedProxies.any { it.url.contains("tgproxypink/telegram-proxy-list") && it.lastError == null })
            assertTrue(migratedProxies.any { it.url == "https://t.me/s/ProxyMTProto" && it.lastError == null })
        } finally {
            db.close()
        }
    }

    @Test
    fun `freakconfig and oneclickvpnkeys rss bridge fetches vpn-free without trailing html tag artifacts`() = runBlocking {
        // 1. Escaped RSS <description> with &lt;code&gt; and &amp; must strip tags cleanly before entity checks
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>FreakConfig</title>
                <item>
                  <description>&lt;code&gt;vless://11111111-1111-1111-1111-111111111111@freak.example.com:443?security=reality&amp;amp;pbk=key123&amp;amp;type=tcp#FreakNode&lt;/code&gt;&lt;br/&gt;&lt;code&gt;tuic://22222222-2222-2222-2222-222222222222:pw@one.example.com:8443?sni=one.example.com#OneClickNode&lt;/code&gt;</description>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val (parsed, rejected) = ConfigParserAndValidator.parseAllConfigs(rssXml, "@FreakConfig")
        assertEquals(0, rejected)
        assertEquals(2, parsed.size)
        assertEquals("FreakNode", parsed[0].name)
        assertFalse(parsed[0].rawUri.contains("<"))
        assertFalse(parsed[0].rawUri.contains("&amp;"))
        assertTrue(parsed[0].rawUri.contains("&pbk=key123&type=tcp#FreakNode"))
        assertEquals("OneClickNode", parsed[1].name)
        assertEquals("TUIC", parsed[1].protocol)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    if (url.startsWith("https://tg.i-c-a.su/rss/FreakConfig")) {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(rssXml.toResponseBody("application/rss+xml".toMediaType()))
                            .build()
                    } else {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
                            .message("Blocked without VPN")
                            .body("Blocked".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
                .build()

            val offlineFetcher = SubscriptionFetcher(dao, mockClient) { 0 }
            val freakOfflineCandidates = offlineFetcher.buildCandidateUrls("https://t.me/s/FreakConfig")
            assertEquals("https://tg.i-c-a.su/rss/FreakConfig?limit=30", freakOfflineCandidates.first())
            val oneClickOfflineCandidates = offlineFetcher.buildCandidateUrls("https://t.me/s/oneclickvpnkeys")
            assertEquals("https://tg.i-c-a.su/rss/oneclickvpnkeys?limit=30", oneClickOfflineCandidates.first())

            val vpnOnFetcher = SubscriptionFetcher(dao, mockClient) { 18080 }
            val freakVpnOnCandidates = vpnOnFetcher.buildCandidateUrls("https://t.me/s/FreakConfig")
            assertEquals("https://t.me/s/FreakConfig", freakVpnOnCandidates.first())
            val fetcher = offlineFetcher

            val freakSource = SubscriptionSourceEntity(
                id = 77L,
                name = "@FreakConfig (Official)",
                url = "https://t.me/s/FreakConfig",
                description = "tg",
                isEnabled = true,
                lastError = "Telegram blocked without active VPN — enable VPN once or retry"
            )
            dao.insertSources(listOf(freakSource))
            fetcher.ensureDefaultSourcesSeeded()
            val seededFreak = dao.getSourcesOnce().first { it.id == 77L }
            assertEquals(null, seededFreak.lastError)

            val (added, errCount) = fetcher.fetchSingleSource(seededFreak) {}
            assertEquals(2, added)
            assertEquals(0, errCount)
            val updatedFreak = dao.getSourcesOnce().first { it.id == 77L }
            assertEquals("https://t.me/s/FreakConfig", updatedFreak.url)
            assertEquals(null, updatedFreak.lastError)
            assertEquals(2, updatedFreak.configCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun `singbox builder splits dns bypass rules, normalizes relative ws path, and hardens singbox json outbounds`() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@cdn.example.com:443?security=tls&type=ws&fp=auto&path=ws#RelPath"
        val entity = ConfigParserAndValidator.checkConfig(uri).config!!
        val settings = UserSettings(routingMode = RoutingMode.BYPASS_IRAN, useIranRuleSets = true)

        val root = JSONObject(
            SingBoxConfigBuilder.buildConfig(
                config = entity,
                settings = settings,
                geoipRuleSetPath = "/tmp/geoip-ir.srs",
                geositeRuleSetPath = "/tmp/geosite-ir.srs"
            )
        )
        val dnsRules = root.getJSONObject("dns").getJSONArray("rules")
        assertEquals(2, dnsRules.length())
        assertTrue(dnsRules.getJSONObject(0).has("domain_suffix"))
        assertFalse(dnsRules.getJSONObject(0).has("rule_set"))
        assertTrue(dnsRules.getJSONObject(1).has("rule_set"))
        assertFalse(dnsRules.getJSONObject(1).has("domain_suffix"))

        val outbound = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("/ws", outbound.getJSONObject("transport").getString("path"))
        assertEquals("chrome", outbound.getJSONObject("tls").getJSONObject("utls").getString("fingerprint"))

        // Verify validator rejects insecure=true, while SINGBOX_JSON builder strips lingering insecure field, converts string alpn -> array, and prefixes relative path
        val insecureSbJson = """
            {
              "outbounds": [
                {
                  "type": "trojan",
                  "tag": "insecure-trojan",
                  "server": "tr.example.com",
                  "server_port": 443,
                  "password": "pw",
                  "tls": { "enabled": true, "insecure": true }
                }
              ]
            }
        """.trimIndent()
        assertFalse(ConfigParserAndValidator.checkConfig(insecureSbJson, "JSON").isValid)

        val sbJson = """
            {
              "outbounds": [
                {
                  "type": "trojan",
                  "tag": "trojan-node",
                  "server": "tr.example.com",
                  "server_port": 443,
                  "password": "pw",
                  "tls": {
                    "enabled": true,
                    "insecure": false,
                    "server_name": "tr.example.com",
                    "alpn": "h2, http/1.1"
                  },
                  "transport": {
                    "type": "ws",
                    "path": "ws-endpoint"
                  }
                }
              ]
            }
        """.trimIndent()
        val sbEntity = ConfigParserAndValidator.checkConfig(sbJson, "JSON").config!!
        val builtSb = JSONObject(SingBoxConfigBuilder.buildConfig(sbEntity, UserSettings()))
        val sbOut = builtSb.getJSONArray("outbounds").getJSONObject(0)
        val sbTls = sbOut.getJSONObject("tls")
        assertFalse(sbTls.has("insecure"))
        assertEquals(2, sbTls.getJSONArray("alpn").length())
        assertEquals("h2", sbTls.getJSONArray("alpn").getString(0))
        assertEquals("/ws-endpoint", sbOut.getJSONObject("transport").getString("path"))
    }

    @Test
    fun `rule set manager validates SRS magic header and purges corrupt html rule files`() {
        val htmlSpoof = ("<html><body>404 Not Found</body></html>".repeat(12)).toByteArray(Charsets.UTF_8)
        assertFalse(RuleSetManager.isValidSrsBytes(htmlSpoof))

        val validSrs = ByteArray(128).apply {
            this[0] = 'S'.code.toByte()
            this[1] = 'R'.code.toByte()
            this[2] = 'S'.code.toByte()
            this[3] = 3
        }
        assertTrue(RuleSetManager.isValidSrsBytes(validSrs))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val rulesDir = File(context.filesDir, "rules").apply { mkdirs() }
        val geoipFile = File(rulesDir, "geoip-ir.srs")
        val geositeFile = File(rulesDir, "geosite-ir.srs")
        try {
            geoipFile.writeBytes(htmlSpoof)
            geositeFile.writeBytes(validSrs)

            val manager = RuleSetManager(context)
            val status = manager.getStatus()
            assertFalse(geoipFile.exists())
            assertEquals(null, status.geoipPath)
            assertEquals(geositeFile.absolutePath, status.geositePath)
            assertTrue(status.isReady)

            manager.clearRuleSets()
            assertFalse(geositeFile.exists())
        } finally {
            geoipFile.delete()
            geositeFile.delete()
        }
    }

    @Test
    fun `warp and wireguard uris and singbox endpoints feeds parse, preserve base64 plus, and normalize to outbound schema`() {
        // 1. Standard wireguard:// URI with unencoded '+' in private key & IPv4+IPv6 addresses + numeric reserved
        val wgUri = "wireguard://2PdIoQ+tmQ11bJCJey7+EcIw05fiNwSz8Z60DcXw/Xc=@188.114.96.76:1701?address=172.16.0.2/32,2606:4700:110:8ce3::1/128&mtu=1280&publickey=bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=&reserved=100,168,125#WARP-WG"
        val wgCheck = ConfigParserAndValidator.checkConfig(wgUri, "WARP & WireGuard (Curated)")
        assertTrue(wgCheck.isValid)
        val wgEntity = wgCheck.config!!
        assertEquals("WIREGUARD", wgEntity.protocol)

        val wgBuilt = JSONObject(SingBoxConfigBuilder.buildConfig(wgEntity, UserSettings()))
        val wgOut = wgBuilt.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("wireguard", wgOut.getString("type"))
        assertEquals("2PdIoQ+tmQ11bJCJey7+EcIw05fiNwSz8Z60DcXw/Xc=", wgOut.getString("private_key"))
        assertEquals("bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=", wgOut.getString("peer_public_key"))
        assertEquals(2, wgOut.getJSONArray("local_address").length())
        assertEquals(100, wgOut.getJSONArray("reserved").getInt(0))

        // 2. warp:// scheme URI support
        val warpSchemeUri = "warp://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=@162.159.192.1:2408?publickey=bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=&address=172.16.0.2/32#NorixWarpScheme"
        val warpCheck = ConfigParserAndValidator.checkConfig(warpSchemeUri)
        assertTrue(warpCheck.isValid)
        assertEquals("WIREGUARD", warpCheck.config!!.protocol)
        val warpBuilt = JSONObject(SingBoxConfigBuilder.buildConfig(warpCheck.config, UserSettings()))
        assertEquals("wireguard", warpBuilt.getJSONArray("outbounds").getJSONObject(0).getString("type"))

        // 3. sing-box 1.11+ endpoints WireGuard JSON normalizes to valid wireguard outbound (no peers/address keys)
        val endpointsJson = """
            {
              "endpoints": [
                {
                  "address": ["172.16.0.2/32", "2606:4700:110::2/128"],
                  "peers": [
                    {
                      "address": "188.114.97.5",
                      "allowed_ips": ["0.0.0.0/0", "::/0"],
                      "port": 8854,
                      "public_key": "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
                      "reserved": "MTIz"
                    }
                  ],
                  "private_key": "gBa8Ql2QL+MLbxuoLx/Ar/d4m7Bhk3pP2GwhsN4WOlE=",
                  "tag": "wg-endpoint-1",
                  "type": "wireguard"
                }
              ]
            }
        """.trimIndent()
        val (epParsed, epRejected) = ConfigParserAndValidator.parseAllConfigs(endpointsJson, "Au1rxx")
        assertEquals(0, epRejected)
        assertEquals(1, epParsed.size)
        val epCfg = epParsed.first()
        assertEquals("SINGBOX_JSON", epCfg.protocol)
        assertEquals("WIREGUARD", epCfg.transport)
        assertEquals("188.114.97.5", epCfg.serverHost)
        assertEquals(8854, epCfg.serverPort)

        val epBuilt = JSONObject(SingBoxConfigBuilder.buildConfig(epCfg, UserSettings()))
        val epOut = epBuilt.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("wireguard", epOut.getString("type"))
        assertEquals("188.114.97.5", epOut.getString("server"))
        assertEquals(8854, epOut.getInt("server_port"))
        assertEquals("bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=", epOut.getString("peer_public_key"))
        assertEquals(2, epOut.getJSONArray("local_address").length())
        assertEquals(49, epOut.getJSONArray("reserved").getInt(0)) // '1' = 49
        assertFalse(epOut.has("peers"))
        assertFalse(epOut.has("address"))
    }

    @Test
    fun `diagnostic report builder includes device settings and redacts secrets and uris`() {
        val cfg = ConfigParserAndValidator.checkConfig(
            "vless://11111111-1111-1111-1111-111111111111@secret.example.com:443?security=reality&pbk=secretPubKey&type=tcp#MyServer",
            "TestFeed"
        ).config!!
        val state = com.example.vpn.VpnConnectionState(
            status = com.example.vpn.TunnelStatus.ERROR,
            activeConfig = cfg,
            errorMessage = "Dial failed for vless://11111111-1111-1111-1111-111111111111@secret.example.com:443",
            exitCountry = "DE"
        )
        val logs = listOf(
            com.example.vpn.TunnelLogEntry(
                timestamp = "12:00:01",
                level = com.example.vpn.LogLevel.ERROR,
                tag = "VPN",
                message = "Failed uuid=11111111-1111-1111-1111-111111111111 on wg://privkey=@1.2.3.4:51820"
            )
        )
        val report = DiagnosticReportBuilder.buildReport(
            logs = logs,
            connectionState = state,
            settings = UserSettings(cloudflareCleanIp = "104.16.0.1"),
            ruleSetStatus = com.example.domain.RuleSetStatus(
                geoipPath = "/tmp/geoip-ir.srs",
                geositePath = "/tmp/geosite-ir.srs",
                geoipSizeKb = 12,
                geositeSizeKb = 45
            )
        )
        assertTrue(report.contains("=== Norix Diagnostic Report ==="))
        assertTrue(report.contains("VLESS / TCP / REALITY (port=443, source=TestFeed)"))
        assertTrue(report.contains("CF Clean IP Override: SET"))
        assertTrue(report.contains("vless://[REDACTED]"))
        assertTrue(report.contains("wg://[REDACTED]"))
        assertTrue(report.contains("uuid=[REDACTED]"))
        assertFalse(report.contains("secret.example.com"))
        assertFalse(report.contains("11111111-1111-1111-1111-111111111111"))
        assertFalse(report.contains("privkey"))
    }

    @Test
    fun `pending telegram refreshers only fetch empty enabled telegram channels and skip populated or non-telegram sources`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val requestedUrls = mutableListOf<String>()
            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.toString()
                    requestedUrls.add(url)
                    val body = when {
                        url.contains("FreakConfig", ignoreCase = true) -> """
                            <html><body><div class="tgme_widget_message_text">
                            <code>vless://11111111-1111-1111-1111-111111111111@tg-sub.example.com:443?security=reality&amp;pbk=abc123&amp;type=tcp#TG-Sub</code>
                            </div></body></html>
                        """.trimIndent()
                        url.contains("ProxyMTProto", ignoreCase = true) -> """
                            <html><body><div class="tgme_widget_message_text">
                            https://t.me/proxy?server=198.51.100.55&amp;port=443&amp;secret=ee112233445566778899aabbccddeeff007777772e676f6f676c652e636f6d
                            </div></body></html>
                        """.trimIndent()
                        else -> ""
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("text/html".toMediaType()))
                        .build()
                }
                .build()

            val subFetcher = SubscriptionFetcher(dao, mockClient, socksPortProvider = { 0 })
            subFetcher.ensureDefaultSourcesSeeded()
            // Mark @oneclickvpnkeys as already having configs, disable non-target sources, and keep @FreakConfig empty
            val sources = dao.getSourcesOnce()
            sources.forEach { src ->
                when {
                    src.url.contains("FreakConfig", ignoreCase = true) -> {
                        dao.updateSource(src.copy(isEnabled = true, configCount = 0, lastError = "Timeout"))
                    }
                    src.url.contains("oneclickvpnkeys", ignoreCase = true) -> {
                        dao.updateSource(src.copy(isEnabled = true, configCount = 5, lastError = null))
                    }
                    else -> {
                        dao.updateSource(src.copy(isEnabled = false, configCount = 0))
                    }
                }
            }

            val subSummary = subFetcher.fetchPendingTelegramSources {}
            assertEquals(1, subSummary.totalAdded)
            assertEquals(1, subSummary.succeededSources)
            assertTrue(requestedUrls.any { it.contains("FreakConfig", ignoreCase = true) })
            assertFalse(requestedUrls.any { it.contains("oneclickvpnkeys", ignoreCase = true) })
            assertEquals(1, dao.getAllConfigsOnce().size)

            requestedUrls.clear()
            val proxyFetcher = TelegramProxyFetcher(dao, mockClient, socksPortProvider = { 0 })
            proxyFetcher.ensureDefaultProxySourcesSeeded()
            dao.getProxySourcesOnce().forEach { pSrc ->
                when {
                    pSrc.url.contains("ProxyMTProto", ignoreCase = true) -> {
                        dao.updateProxySource(pSrc.copy(isEnabled = true, proxyCount = 0, lastError = "Timeout"))
                    }
                    pSrc.url.contains("iRoProxy", ignoreCase = true) -> {
                        dao.updateProxySource(pSrc.copy(isEnabled = true, proxyCount = 4, lastError = null))
                    }
                    else -> {
                        dao.updateProxySource(pSrc.copy(isEnabled = false, proxyCount = 0))
                    }
                }
            }

            val proxySummary = proxyFetcher.fetchPendingTelegramProxySources {}
            assertEquals(1, proxySummary.totalAdded)
            assertEquals(1, proxySummary.succeededSources)
            assertTrue(requestedUrls.any { it.contains("ProxyMTProto", ignoreCase = true) })
            assertFalse(requestedUrls.any { it.contains("iRoProxy", ignoreCase = true) })
            assertEquals(1, dao.getAllProxiesOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `managed feed sync decrypts aes-gcm envelope, stores under hidden source, and preserves user configs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SeparDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.vpnDao()
            val userCfg = ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@user.example.com:443?security=reality&pbk=abc123&type=tcp#UserNode",
                "UserSub"
            ).config!!
            dao.insertConfigs(listOf(userCfg))

            val secretKey = "SuperSecretNorixKey2026"
            val innerJson = JSONObject().apply {
                put(
                    "configs",
                    org.json.JSONArray()
                        .put("vless://22222222-2222-2222-2222-222222222222@managed1.example.com:443?security=reality&pbk=xyz789&type=tcp#HiddenNode1")
                        .put("hy2://pass@managed2.example.com:8443?sni=managed2.example.com#HiddenHy2")
                )
            }.toString()
            val (ivB64, payloadB64) = ManagedFeedSync.encryptForTest(innerJson, secretKey)
            val envelopeJson = JSONObject().apply {
                put("format", "norix-managed-v1")
                put("encrypted", true)
                put("updatedAt", 1733480000L)
                put("count", 2)
                put("iv", ivB64)
                put("payload", payloadB64)
            }.toString()

            val mockClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(envelopeJson.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()

            val sync = ManagedFeedSync(dao, mockClient)
            val outcome = sync.syncManagedFeed(
                configuredUrl = "https://raw.githubusercontent.com/user/repo/main/managed-feed/managed_configs.json",
                configuredKey = secretKey
            )
            assertTrue(outcome is ManagedSyncOutcome.Synced)
            assertEquals(2, (outcome as ManagedSyncOutcome.Synced).count)

            val all = dao.getAllConfigsOnce()
            assertEquals(3, all.size)
            val visibleOnly = all.filterNot { ManagedFeedSync.isManagedConfig(it) }
            val managedOnly = all.filter { ManagedFeedSync.isManagedConfig(it) }
            assertEquals(1, visibleOnly.size)
            assertEquals("UserNode", visibleOnly.first().name)
            assertEquals(2, managedOnly.size)
            assertTrue(managedOnly.all { it.sourceName == ManagedFeedSync.MANAGED_SOURCE_NAME })

            val report = DiagnosticReportBuilder.buildReport(
                logs = emptyList(),
                connectionState = com.example.vpn.VpnConnectionState(activeConfig = managedOnly.first()),
                settings = UserSettings()
            )
            assertTrue(report.contains("source=ManagedCore"))
            assertFalse(report.contains(ManagedFeedSync.MANAGED_SOURCE_NAME))
        } finally {
            db.close()
        }
    }

    @Test
    fun `builder handles custom doh ports, type_raw reality flow, shadowsocks urlencoded pass, and wireguard string address`() {
        // 1. Custom DoH URL with uppercase scheme & explicit port
        val vlessRaw = "vless://11111111-1111-1111-1111-111111111111@raw.example.com:443?security=reality&pbk=abc123&flow=xtls-rprx-vision&type=raw#RawReality"
        val parsedRaw = ConfigParserAndValidator.checkConfig(vlessRaw)
        assertTrue(parsedRaw.isValid)
        assertEquals("TCP", parsedRaw.config!!.transport)

        val builtRaw = JSONObject(
            SingBoxConfigBuilder.buildConfig(
                config = parsedRaw.config,
                settings = UserSettings(dnsServer = "HTTPS://DNS.EXAMPLE.COM:8443/custom-dns")
            )
        )
        val dns0 = builtRaw.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("https", dns0.getString("type"))
        assertEquals("DNS.EXAMPLE.COM", dns0.getString("server"))
        assertEquals(8443, dns0.getInt("server_port"))
        assertEquals("/custom-dns", dns0.getString("path"))

        val proxy0 = builtRaw.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("xtls-rprx-vision", proxy0.getString("flow"))

        // 2. Shadowsocks SIP002 URL-encoded password containing special chars
        val ssUri = "ss://aes-256-gcm:p%40ss%3A123%21@ss.example.com:8388#EncodedSS"
        val parsedSs = ConfigParserAndValidator.checkConfig(ssUri)
        assertTrue(parsedSs.isValid)
        val builtSs = JSONObject(SingBoxConfigBuilder.buildConfig(parsedSs.config!!, UserSettings()))
        val ssOut = builtSs.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("aes-256-gcm", ssOut.getString("method"))
        assertEquals("p@ss:123!", ssOut.getString("password"))

        // 3. WireGuard JSON with String "address" lacking CIDR suffix
        val wgStringAddrJson = """
            {
              "outbounds": [
                {
                  "type": "wireguard",
                  "tag": "wg-str-addr",
                  "address": "172.16.0.2, 2606:4700:110::2",
                  "private_key": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                  "peers": [
                    {
                      "address": "188.114.97.5",
                      "port": 2408,
                      "public_key": "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsedWg = ConfigParserAndValidator.checkConfig(wgStringAddrJson, "WG")
        assertTrue(parsedWg.isValid)
        val builtWg = JSONObject(SingBoxConfigBuilder.buildConfig(parsedWg.config!!, UserSettings()))
        val wgOut = builtWg.getJSONArray("outbounds").getJSONObject(0)
        val localAddrs = wgOut.getJSONArray("local_address")
        assertEquals("172.16.0.2/32", localAddrs.getString(0))
        assertEquals("2606:4700:110::2/128", localAddrs.getString(1))
        assertFalse(wgOut.has("address"))
        assertFalse(wgOut.has("peers"))
    }

    @Test
    fun `validator rejects ipv6 ula and link-local trap hosts and tunnel log entries get unique monotonic ids`() {
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@[fe80::1]:443?security=tls&type=tcp#LinkLocalV6"
            ).isValid
        )
        assertFalse(
            ConfigParserAndValidator.checkConfig(
                "vless://11111111-1111-1111-1111-111111111111@[fd12:3456:789a::1]:443?security=tls&type=tcp#UlaV6"
            ).isValid
        )

        val e1 = com.example.vpn.TunnelLogEntry(timestamp = "00:00:01", level = com.example.vpn.LogLevel.INFO, tag = "T", message = "A")
        val e2 = com.example.vpn.TunnelLogEntry(timestamp = "00:00:01", level = com.example.vpn.LogLevel.INFO, tag = "T", message = "A")
        assertTrue(e2.id > e1.id)
    }
}

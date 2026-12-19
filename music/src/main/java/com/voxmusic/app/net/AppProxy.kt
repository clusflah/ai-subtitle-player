package com.voxmusic.app.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.webkit.HttpAuthHandler
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory

/** 代理类型 */
enum class ProxyType(val label: String) {
    OFF("不使用"),
    HTTP("HTTP"),
    HTTPS("HTTPS"),
    SOCKS("SOCKS5"),
}

/**
 * 应用内代理（便于走局域网或公网加密代理）。
 * 启动时装一个全局 ProxySelector：OkHttp、HttpURLConnection、播放器的网络请求都会经过它，
 * 改设置后立即生效，不用重建客户端。本机和局域网地址始终直连（本地媒体转发、内网 WebDAV 等）。
 */
object AppProxy {
    @Volatile private var proxy: Proxy = Proxy.NO_PROXY
    @Volatile private var activeType: ProxyType = ProxyType.OFF
    @Volatile private var activeHost: String = ""
    @Volatile private var activePort: Int = 0
    @Volatile private var proxyUsername: String = ""
    @Volatile private var proxyPassword: String = ""
    @Volatile private var bypassCn: Boolean = true
    @Volatile private var httpsBridge: HttpsProxyBridge? = null
    @Volatile private var javaAuthenticatorInstalled: Boolean = false
    private val system: ProxySelector? = ProxySelector.getDefault()
    internal var systemSelectorForTest: ProxySelector? = null
    internal var httpsProxySslForTest: Pair<SSLSocketFactory, HostnameVerifier>? = null
    private val testAuthOverride = ThreadLocal<Pair<String, String>?>()

    private val webViewAuthLock = Any()
    private var lastWebViewAuthKey: String = ""
    private var webViewAuthBurstStartMs: Long = 0L
    private var webViewAuthBurstCount: Int = 0

    val selector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host
            // 本机与局域网地址始终直连，不受应用内代理或系统代理影响
            if (isLocal(host)) return listOf(Proxy.NO_PROXY)
            val p = proxy
            // 仅在启用应用内代理时按开关旁路国内站点与大陆 IP；应用代理为「不使用」时完全遵循系统网络/系统代理（如 Clash 规则），避免拆散 115 等同源直链 IP
            if (p != Proxy.NO_PROXY) {
                if (bypassCn && CnNetworkBypass.shouldBypass(host)) return listOf(Proxy.NO_PROXY)
                return listOf(p, Proxy.NO_PROXY)
            }
            return (systemSelectorForTest ?: system)?.select(uri) ?: listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            (systemSelectorForTest ?: system)?.connectFailed(uri, sa, ioe)
        }
    }

    @Volatile
    private var defaultLanSslPair: Pair<SSLSocketFactory, javax.net.ssl.X509TrustManager>? = null

    private fun lanSslPair(): Pair<SSLSocketFactory, javax.net.ssl.X509TrustManager>? {
        compatSslPair?.let { return it }
        defaultLanSslPair?.let { return it }
        return synchronized(this) {
            compatSslPair ?: defaultLanSslPair ?: runCatching {
                LanTlsSupport.sslPair()
            }.getOrNull()?.also { defaultLanSslPair = it }
        }
    }

    private fun credentialsOf(username: String, password: String): Pair<String, String>? {
        val u = username.trim()
        return if (u.isEmpty() && password.isEmpty()) null else u to password
    }

    fun currentProxyCredentials(): Pair<String, String>? = credentialsOf(proxyUsername, proxyPassword)

    /** 构建 OkHttp 代理认证器：支持 HTTP / HTTPS 代理的 407 Basic 鉴权。 */
    fun proxyAuthenticator(
        credentialsProvider: () -> Pair<String, String>? = ::currentProxyCredentials,
    ): okhttp3.Authenticator = okhttp3.Authenticator { _, response ->
        val (user, pass) = credentialsProvider() ?: return@Authenticator null
        val credential = Credentials.basic(user, pass, Charsets.UTF_8)
        if (response.request.header("Proxy-Authorization") == credential) return@Authenticator null
        response.request.newBuilder()
            .header("Proxy-Authorization", credential)
            .build()
    }

    private fun isActiveProxyHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trim('[', ']') ?: return false
        if (h.isEmpty()) return false
        if (activeType == ProxyType.HTTPS && (h == "127.0.0.1" || h == "localhost")) return true
        val configured = activeHost.trim().lowercase().trim('[', ']')
        return configured.isNotEmpty() && h == configured
    }

    private fun ensureJavaAuthenticator() {
        if (javaAuthenticatorInstalled) return
        synchronized(this) {
            if (javaAuthenticatorInstalled) return
            runCatching {
                System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "")
                System.setProperty("jdk.http.auth.proxying.disabledSchemes", "")
            }
            runCatching {
                Authenticator.setDefault(object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication? {
                        val isProxyAuth = requestorType == RequestorType.PROXY ||
                            requestingProtocol.equals("SOCKS5", ignoreCase = true)
                        if (!isProxyAuth) return null
                        testAuthOverride.get()?.let { (u, p) ->
                            return PasswordAuthentication(u, p.toCharArray())
                        }
                        if (proxy == Proxy.NO_PROXY) return null
                        val host = requestingHost
                        if (!host.isNullOrBlank() && !isActiveProxyHost(host)) return null
                        val (u, p) = currentProxyCredentials() ?: return null
                        return PasswordAuthentication(u, p.toCharArray())
                    }
                })
            }
            javaAuthenticatorInstalled = true
        }
    }

    private fun httpsProxySocketFactory(): SSLSocketFactory {
        httpsProxySslForTest?.first?.let { return it }
        compatSslPair?.first?.let { return it }
        val defaultSf = SSLContext.getDefault().socketFactory
        val lanSf = lanSslPair()?.first ?: return defaultSf
        return runCatching {
            LanTlsSupport.routingSocketFactory(defaultSf, lanSf)
        }.getOrDefault(defaultSf)
    }

    private fun httpsProxyHostnameVerifier(): HostnameVerifier {
        httpsProxySslForTest?.second?.let { return it }
        return LanTlsSupport.hostnameVerifier()
    }

    /** 应用里的 OkHttp 都从这里建：直接用 [selector]，不受系统改默认 ProxySelector 的影响 */
    fun builder(): OkHttpClient.Builder {
        val b = OkHttpClient.Builder()
            .proxySelector(selector)
            .proxyAuthenticator(proxyAuthenticator())
            .hostnameVerifier(LanTlsSupport.hostnameVerifier())
        lanSslPair()?.let { (sf, tm) ->
            val defaultSf = SSLContext.getDefault().socketFactory
            val routedSf = if (compatSslPair != null) sf else runCatching {
                LanTlsSupport.routingSocketFactory(defaultSf, sf)
            }.getOrDefault(defaultSf)
            b.sslSocketFactory(routedSf, tm)
        }
        return b
    }

    @Volatile
    private var compatSslPair: Pair<SSLSocketFactory, javax.net.ssl.X509TrustManager>? = null

    /** Android 6/7 兼容：安装 Conscrypt TLS 1.3 并追加现代公共根证书，同时设为全局默认 SSLSocketFactory。 */
    fun initCompatTls(context: Context) {
        if (android.os.Build.VERSION.SDK_INT > android.os.Build.VERSION_CODES.N_MR1) return
        if (compatSslPair != null) return
        synchronized(this) {
            if (compatSslPair != null) return
            runCatching {
                val newProvider = org.conscrypt.Conscrypt.newProvider()
                val provider = java.security.Security.getProvider(newProvider.name) ?: newProvider.also {
                    java.security.Security.insertProviderAt(it, 1)
                }
                val cf = java.security.cert.CertificateFactory.getInstance("X.509")
                val certs = context.resources.openRawResource(com.voxmusic.app.R.raw.compat_ca_roots).use { ins ->
                    cf.generateCertificates(ins).filterIsInstance<java.security.cert.X509Certificate>()
                }
                val hb = okhttp3.tls.HandshakeCertificates.Builder().addPlatformTrustedCertificates()
                for (cert in certs) hb.addTrustedCertificate(cert)
                val certificates = hb.build()
                val wrappedTm = LanTlsSupport.wrapTrustManager(certificates.trustManager)
                val sslContext = SSLContext.getInstance("TLS", provider).apply {
                    init(arrayOf(certificates.keyManager), arrayOf(wrappedTm), java.security.SecureRandom())
                }
                SSLContext.setDefault(sslContext)
                javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(sslContext.socketFactory)
                compatSslPair = sslContext.socketFactory to wrappedTm
            }.onFailure { android.util.Log.w("VoxMusic", "初始化兼容 TLS 失败", it) }
        }
    }

    fun compatSsl(): Pair<SSLSocketFactory, javax.net.ssl.X509TrustManager>? = compatSslPair

    fun currentProxy(): Proxy? = proxy.takeIf { it != Proxy.NO_PROXY }

    fun effectiveProxyEndpoint(): Triple<ProxyType, String, Int>? {
        if (proxy == Proxy.NO_PROXY) return null
        val bridge = httpsBridge
        return if (activeType == ProxyType.HTTPS && bridge != null && !bridge.isClosed) {
            Triple(ProxyType.HTTP, "127.0.0.1", bridge.localPort)
        } else {
            Triple(activeType, activeHost, activePort)
        }
    }

    /** 供内置 WebView 的 `onReceivedHttpAuthRequest` 调用，自动响应代理 407 鉴权。 */
    fun handleWebViewHttpAuth(handler: HttpAuthHandler, host: String?): Boolean {
        if (proxy == Proxy.NO_PROXY) return false
        val (user, pass) = currentProxyCredentials() ?: return false
        if (!isActiveProxyHost(host)) return false
        val key = "${host?.lowercase().orEmpty()}|$user|$pass"
        val now = System.currentTimeMillis()
        val tooManyAttempts = synchronized(webViewAuthLock) {
            if (key != lastWebViewAuthKey || now - webViewAuthBurstStartMs > 2_000L) {
                lastWebViewAuthKey = key
                webViewAuthBurstStartMs = now
                webViewAuthBurstCount = 1
                false
            } else {
                webViewAuthBurstCount++
                webViewAuthBurstCount > 10
            }
        }
        if (tooManyAttempts) {
            handler.cancel()
        } else {
            handler.proceed(user, pass)
        }
        return true
    }

    /** 兼容 API 23 的默认网络变化监听：统一加 NET_CAPABILITY_INTERNET 与异常保护。 */
    fun observeDefaultNetwork(context: Context, callback: ConnectivityManager.NetworkCallback) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                val req = android.net.NetworkRequest.Builder()
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(req, callback)
            }
        }
    }

    fun install(context: Context) {
        val origHttpsFactory = javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory()
        initCompatTls(context)
        val baseFactory = compatSslPair?.first ?: origHttpsFactory
        lanSslPair()?.let { (lanSf, _) ->
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(
                LanTlsSupport.routingSocketFactory(baseFactory, lanSf),
            )
        }
        javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier(
            LanTlsSupport.hostnameVerifier(javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()),
        )
        ensureJavaAuthenticator()
        ProxySelector.setDefault(selector)
        // 网络切换（WiFi ↔ 移动数据）、系统代理变化时，系统会把每个进程的默认 ProxySelector 换回它自己的
        // （android.net.Proxy.setHttpProxyConfiguration），之后新建的连接就不走这里的代理了。收到变化后装回来；
        // 系统那边也是在主线程上换，先后不定，所以稍后再补两次
        val main = Handler(Looper.getMainLooper())
        val reinstall = Runnable { if (ProxySelector.getDefault() !== selector) ProxySelector.setDefault(selector) }
        fun later() {
            main.post(reinstall)
            main.postDelayed(reinstall, 1000)
            main.postDelayed(reinstall, 5000)
        }
        observeDefaultNetwork(context, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = later()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = later()
        })
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = later()
        }, IntentFilter(android.net.Proxy.PROXY_CHANGE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun apply(
        context: Context,
        type: ProxyType,
        host: String,
        port: Int,
        bypassCn: Boolean = true,
        username: String = "",
        password: String = "",
    ) {
        ensureJavaAuthenticator()
        val h = host.trim()
        val u = username.trim()
        val on = type != ProxyType.OFF && h.isNotEmpty() && port in 1..65535
        val webViewRule: String?
        synchronized(this) {
            this.bypassCn = bypassCn
            this.proxyUsername = u
            this.proxyPassword = password
            synchronized(webViewAuthLock) {
                lastWebViewAuthKey = ""
                webViewAuthBurstCount = 0
            }
            if (!on) {
                httpsBridge?.close()
                httpsBridge = null
                activeType = ProxyType.OFF
                activeHost = ""
                activePort = 0
                proxy = Proxy.NO_PROXY
                webViewRule = null
            } else if (type == ProxyType.HTTPS) {
                val existing = httpsBridge
                val bridge = if (existing != null && !existing.isClosed && existing.targetHost == h && existing.targetPort == port) {
                    existing
                } else {
                    existing?.close()
                    HttpsProxyBridge(
                        targetHost = h,
                        targetPort = port,
                        sslSocketFactory = ::httpsProxySocketFactory,
                        hostnameVerifier = ::httpsProxyHostnameVerifier,
                    ).also { httpsBridge = it }
                }
                activeType = ProxyType.HTTPS
                activeHost = h
                activePort = port
                proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", bridge.localPort))
                webViewRule = "http://127.0.0.1:${bridge.localPort}"
            } else {
                httpsBridge?.close()
                httpsBridge = null
                activeType = type
                activeHost = h
                activePort = port
                proxy = Proxy(
                    if (type == ProxyType.SOCKS) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                    InetSocketAddress.createUnresolved(h, port),
                )
                val scheme = if (type == ProxyType.SOCKS) "socks5" else "http"
                webViewRule = "$scheme://$h:$port"
            }
        }
        // 内置浏览器（WebView）单独设置
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            val exec = ContextCompat.getMainExecutor(context)
            runCatching {
                if (webViewRule != null) {
                    val builder = ProxyConfig.Builder().addProxyRule(webViewRule).bypassSimpleHostnames()
                        .addBypassRule("127.0.0.1").addBypassRule("localhost")
                        .addBypassRule("10.*").addBypassRule("192.168.*").addBypassRule("172.16.*")
                    if (bypassCn) {
                        for (rule in CnNetworkBypass.webViewBypassRules) {
                            builder.addBypassRule(rule)
                        }
                    }
                    ProxyController.getInstance().setProxyOverride(builder.build(), exec) {}
                } else {
                    ProxyController.getInstance().clearProxyOverride(exec) {}
                }
            }
        }
    }

    /**
     * 设置页的「测试连接」：先看代理端口连不连得上（HTTPS 会验证 TLS 握手与证书），
     * 再通过代理访问一次 Google 和 GitHub。阻塞调用。
     * 返回「连接成功…」或说明哪一步不通。
     */
    fun test(
        type: ProxyType,
        host: String,
        port: Int,
        username: String = "",
        password: String = "",
    ): String {
        val h = host.trim()
        if (type == ProxyType.OFF) return "没有使用代理"
        if (h.isEmpty() || port !in 1..65535) return "请先填写代理地址和端口"
        try {
            Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(h, port), 5000) }
        } catch (e: IOException) {
            return "连接失败：连不上代理 $h:$port（${e.message ?: e.javaClass.simpleName}）。" +
                "请确认代理服务已启动、地址和端口正确，并已放行防火墙/局域网连接"
        }
        val cred = credentialsOf(username, password)
        var tempBridge: HttpsProxyBridge? = null
        if (type == ProxyType.HTTPS) {
            try {
                HttpsProxyBridge.verifyTlsHandshake(
                    host = h,
                    port = port,
                    sslSocketFactory = httpsProxySocketFactory(),
                    hostnameVerifier = httpsProxyHostnameVerifier(),
                    connectTimeoutMs = 8_000,
                )
            } catch (e: IOException) {
                return "连接失败：代理端口能连上，但 HTTPS/TLS 握手失败（${e.message ?: e.javaClass.simpleName}）。" +
                    "请确认服务端已配置有效 TLS 证书，且代理主机填写的是与证书匹配的域名"
            }
            tempBridge = HttpsProxyBridge(
                targetHost = h,
                targetPort = port,
                sslSocketFactory = ::httpsProxySocketFactory,
                hostnameVerifier = ::httpsProxyHostnameVerifier,
            )
        }
        return try {
            val p = when (type) {
                ProxyType.HTTPS -> Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", tempBridge!!.localPort))
                ProxyType.SOCKS -> Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(h, port))
                else -> Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(h, port))
            }
            if (type == ProxyType.SOCKS && cred != null) {
                ensureJavaAuthenticator()
                testAuthOverride.set(cred)
            }
            val http = builder().proxy(p)
                .proxyAuthenticator(proxyAuthenticator { cred })
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
            val results = listOf("Google" to "https://www.google.com/generate_204", "GitHub" to "https://api.github.com/zen").map { (name, url) ->
                val start = System.currentTimeMillis()
                name to runCatching {
                    http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
                        if (resp.code == 407) throw IOException("Failed to authenticate with proxy (407)")
                        resp.code
                    }
                    System.currentTimeMillis() - start
                }
            }
            val failed = results.filter { it.second.isFailure }
            if (failed.isEmpty()) {
                "连接成功：" + results.joinToString("，") { (n, r) -> "$n ${r.getOrNull()} 毫秒" }
            } else {
                val errMsg = failed.first().second.exceptionOrNull()?.message ?: "未知错误"
                val hint = formatProxyFailureHint(type, errMsg, hasCredentials = cred != null)
                "连接失败：代理端口能连上，但通过它访问 ${failed.joinToString("、") { it.first }} 失败（$errMsg）。$hint"
            }
        } finally {
            testAuthOverride.remove()
            runCatching { tempBridge?.close() }
        }
    }

    private fun formatProxyFailureHint(type: ProxyType, errMsg: String, hasCredentials: Boolean): String {
        val low = errMsg.lowercase()
        if ("authenticate with proxy" in low || "407" in low || "socks: authentication failed" in low || "authentication" in low) {
            return if (hasCredentials) "代理认证失败，请检查用户名和密码是否正确"
            else "代理开启了鉴权，请填写代理用户名和密码"
        }
        if ("connect: 400" in low) {
            return when (type) {
                ProxyType.HTTPS -> "若通过 Nginx 暴露 Clash，请使用 stream（四层 TCP+TLS）转发，不要用 http 七层反向代理"
                ProxyType.HTTP -> "若代理端口启用了 HTTPS/TLS，请将代理类型切换为 HTTPS；若用 Nginx 转发 Clash，请使用 stream 四层转发"
                else -> "请检查代理类型（HTTP / HTTPS / SOCKS5）是否选对、节点是否可用"
            }
        }
        return "检查代理类型（HTTP / HTTPS / SOCKS5）是否选对、鉴权信息与代理软件里的节点是否可用"
    }

    internal fun isPrivateOrLocalHost(host: String?): Boolean = isLocal(host)

    private fun isLocal(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']')?.substringBefore('%') ?: return true
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") ||
            h == "::1" || (!h.contains('.') && !h.contains(':'))
        ) return true
        if (':' in h) {
            val firstHextet = h.substringBefore(':')
            if (firstHextet.length == 4 &&
                (firstHextet.startsWith("fc") || firstHextet.startsWith("fd") || firstHextet in "fe80".."febf")
            ) return true
        }
        // Plex 的「192-168-1-5.<编号>.plex.direct」就是局域网地址
        if (h.endsWith(".plex.direct")) h.substringBefore('.').takeIf { Regex("""\d+(-\d+){3}""").matches(it) }?.let { return isLocal(it.replace('-', '.')) }
        val p = h.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 127 || p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }
}

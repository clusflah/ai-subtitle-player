package com.aisub.player.net

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 本地回环 HTTPS（TLS）代理桥接：
 * 在 `127.0.0.1` 监听临时端口，将本地客户端（OkHttp、HttpURLConnection、WebView、TDLib 等）发来的
 * 标准 HTTP 代理流量原样封装进与上游 HTTPS 代理服务器的 TLS 连接中转发。
 *
 * 这样无需在 SSLSocket 之上二次套壳 SSLSocket，完整保留 Conscrypt / HTTP/2 / TLS 1.3 兼容性，
 * 同时兼容 407 Proxy-Authorization 鉴权与各类原生客户端。
 */
internal class HttpsProxyBridge(
    val targetHost: String,
    val targetPort: Int,
    private val sslSocketFactory: () -> SSLSocketFactory,
    private val hostnameVerifier: () -> HostnameVerifier,
    private val connectTimeoutMs: Int = 10_000,
) : Closeable {

    private val closed = AtomicBoolean(false)
    private val activeSockets = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val serverSocket = ServerSocket(0, 64, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))

    val localPort: Int = serverSocket.localPort
    val isClosed: Boolean get() = closed.get() || serverSocket.isClosed

    private val acceptThread = Thread({ acceptLoop() }, "HttpsProxyBridge-accept-$localPort").apply {
        isDaemon = true
        start()
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: IOException) {
                break
            }
            if (closed.get()) {
                runCatching { client.close() }
                break
            }
            ioPool.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        activeSockets.add(client)
        var upstream: SSLSocket? = null
        try {
            client.tcpNoDelay = true
            upstream = openUpstreamSocket(
                host = targetHost,
                port = targetPort,
                sslSocketFactory = sslSocketFactory(),
                hostnameVerifier = hostnameVerifier(),
                connectTimeoutMs = connectTimeoutMs,
            )
            activeSockets.add(upstream)
            relay(client, upstream)
        } catch (_: IOException) {
            // 上游断连、TLS 握手失败或客户端主动中止，直接收尾关闭
        } finally {
            activeSockets.remove(client)
            runCatching { client.close() }
            if (upstream != null) {
                activeSockets.remove(upstream)
                runCatching { upstream.close() }
            }
        }
    }

    private fun relay(client: Socket, upstream: SSLSocket) {
        val done = CountDownLatch(1)
        ioPool.execute {
            try {
                copyStream(client.getInputStream(), upstream.getOutputStream())
                // SSLSocket 不支持 shutdownOutput；给上游留短超时以排空可能的尾包，避免空闲保活永久挂起
                runCatching { upstream.soTimeout = 2_000 }
            } catch (_: IOException) {
                runCatching { upstream.close() }
            } finally {
                done.countDown()
            }
        }
        try {
            copyStream(upstream.getInputStream(), client.getOutputStream())
            runCatching { client.shutdownOutput() }
        } catch (_: IOException) {
            runCatching { client.close() }
        } finally {
            // 先关闭上游让上行转发退出，短暂等待客户端收完响应并正常关闭，避免提前 RST 截断 407 等短响应
            runCatching { upstream.close() }
            runCatching { done.await(500, TimeUnit.MILLISECONDS) }
            runCatching { client.close() }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket.close() }
        val snapshot = activeSockets.toList()
        activeSockets.clear()
        for (s in snapshot) {
            runCatching { s.close() }
        }
        acceptThread.interrupt()
    }

    companion object {
        private val threadSeq = AtomicInteger(1)
        private val ioPool = Executors.newCachedThreadPool { r ->
            Thread(r, "HttpsProxyBridge-io-${threadSeq.getAndIncrement()}").apply {
                isDaemon = true
            }
        }

        private fun copyStream(src: java.io.InputStream, dst: java.io.OutputStream) {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                if (n > 0) {
                    dst.write(buf, 0, n)
                    dst.flush()
                }
            }
        }

        @Throws(IOException::class)
        fun openUpstreamSocket(
            host: String,
            port: Int,
            sslSocketFactory: SSLSocketFactory,
            hostnameVerifier: HostnameVerifier,
            connectTimeoutMs: Int = 10_000,
        ): SSLSocket {
            val raw = Socket(Proxy.NO_PROXY)
            var ssl: SSLSocket? = null
            try {
                raw.tcpNoDelay = true
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                ssl = sslSocketFactory.createSocket(raw, host, port, true) as SSLSocket
                ssl.soTimeout = connectTimeoutMs
                ssl.startHandshake()
                if (!hostnameVerifier.verify(host, ssl.session)) {
                    throw SSLPeerUnverifiedException("HTTPS 代理证书域名与 $host 不匹配")
                }
                ssl.soTimeout = 0
                return ssl
            } catch (t: Throwable) {
                runCatching { ssl?.close() }
                runCatching { raw.close() }
                if (t is IOException) throw t
                throw IOException(t.message ?: t.javaClass.simpleName, t)
            }
        }

        @Throws(IOException::class)
        fun verifyTlsHandshake(
            host: String,
            port: Int,
            sslSocketFactory: SSLSocketFactory,
            hostnameVerifier: HostnameVerifier,
            connectTimeoutMs: Int = 8_000,
        ) {
            openUpstreamSocket(host, port, sslSocketFactory, hostnameVerifier, connectTimeoutMs).use { }
        }
    }
}

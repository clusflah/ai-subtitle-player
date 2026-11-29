package com.voxmusic.app.net

import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.internal.tls.OkHostnameVerifier
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket

class HttpsProxyAndAuthTest {

    private fun buildCerts(hostIp: String = "127.0.0.1"): Pair<HandshakeCertificates, HandshakeCertificates> {
        val ca = HeldCertificate.Builder()
            .certificateAuthority(0)
            .commonName("Test Proxy CA")
            .build()
        val serverCert = HeldCertificate.Builder()
            .signedBy(ca)
            .commonName(hostIp)
            .addSubjectAlternativeName(hostIp)
            .build()
        val serverHold = HandshakeCertificates.Builder()
            .heldCertificate(serverCert, ca.certificate)
            .build()
        val clientTrust = HandshakeCertificates.Builder()
            .addTrustedCertificate(ca.certificate)
            .build()
        return serverHold to clientTrust
    }

    private fun sunJsseContext(certs: HandshakeCertificates): javax.net.ssl.SSLContext {
        return javax.net.ssl.SSLContext.getInstance("TLS", "SunJSSE").apply {
            init(arrayOf(certs.keyManager), arrayOf(certs.trustManager), java.security.SecureRandom())
        }
    }

    @Test
    fun httpsProxyBridgeRelaysHttpAndHandles407BasicAuthOverTls() {
        val (serverHold, clientTrust) = buildCerts("127.0.0.1")
        val serverCtx = sunJsseContext(serverHold)
        val clientCtx = sunJsseContext(clientTrust)
        val expectedAuth = Credentials.basic("alice", "s3cr3t!", Charsets.UTF_8)
        val challengeCount = AtomicInteger(0)
        val authedCount = AtomicInteger(0)

        val tlsServer = (serverCtx.serverSocketFactory.createServerSocket(
            0,
            16,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket)

        val serverThread = Thread {
            while (!tlsServer.isClosed) {
                val sock = try {
                    tlsServer.accept()
                } catch (_: IOException) {
                    break
                }
                Thread {
                    try {
                        sock.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                            val requestLine = reader.readLine() ?: return@use
                            var authHeader: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Proxy-Authorization:", ignoreCase = true)) {
                                    authHeader = line.substringAfter(':').trim()
                                }
                            }
                            val out = s.getOutputStream()
                            if (authHeader != expectedAuth) {
                                challengeCount.incrementAndGet()
                                val body = "proxy auth required"
                                val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                    "Proxy-Authenticate: Basic realm=\"Clash\"\r\n" +
                                    "Content-Length: ${body.length}\r\n" +
                                    "Connection: close\r\n\r\n$body"
                                out.write(resp.toByteArray(Charsets.ISO_8859_1))
                                out.flush()
                            } else {
                                authedCount.incrementAndGet()
                                val body = "proxied:$requestLine"
                                val resp = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/plain\r\n" +
                                    "Content-Length: ${body.length}\r\n" +
                                    "Connection: close\r\n\r\n$body"
                                out.write(resp.toByteArray(Charsets.ISO_8859_1))
                                out.flush()
                            }
                        }
                    } catch (e: Throwable) {
                        System.err.println("TEST SERVER ERROR: $e")
                        e.printStackTrace()
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            // 1. 合法证书握手通过
            HttpsProxyBridge.verifyTlsHandshake(
                host = "127.0.0.1",
                port = tlsServer.localPort,
                sslSocketFactory = clientCtx.socketFactory,
                hostnameVerifier = OkHostnameVerifier,
            )

            // 2. 通过本地 TLS 桥接发送请求：首次收到 407，OkHttp 自动带 Basic 凭据重试成功
            HttpsProxyBridge(
                targetHost = "127.0.0.1",
                targetPort = tlsServer.localPort,
                sslSocketFactory = { clientCtx.socketFactory },
                hostnameVerifier = { OkHostnameVerifier },
            ).use { bridge ->
                val client = OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", bridge.localPort)))
                    .proxyAuthenticator(AppProxy.proxyAuthenticator { "alice" to "s3cr3t!" })
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()

                client.newCall(Request.Builder().url("http://example.org/hello").build()).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertEquals("proxied:GET http://example.org/hello HTTP/1.1", resp.body?.string())
                }
                assertTrue(challengeCount.get() >= 1)
                assertEquals(1, authedCount.get())

                // 3. 密码错误时不应死循环，应干净返回 407
                val wrongClient = OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", bridge.localPort)))
                    .proxyAuthenticator(AppProxy.proxyAuthenticator { "alice" to "wrong-pass" })
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()

                val wrongResp = runCatching {
                    wrongClient.newCall(Request.Builder().url("http://example.org/hello").build()).execute().use { it.code }
                }
                if (wrongResp.isFailure) {
                    throw AssertionError("wrongClient failed after challengeCount=${challengeCount.get()} authedCount=${authedCount.get()}", wrongResp.exceptionOrNull())
                }
                assertEquals(407, wrongResp.getOrNull())
            }
        } finally {
            runCatching { tlsServer.close() }
            serverThread.interrupt()
        }
    }

    @Test
    fun verifyTlsHandshakeRejectsUntrustedCertAndHostnameMismatch() {
        val (serverHold, clientTrust) = buildCerts("127.0.0.1")
        val otherCa = HeldCertificate.Builder()
            .certificateAuthority(0)
            .commonName("Other Untrusted CA")
            .build()
        val untrustedClient = HandshakeCertificates.Builder()
            .addTrustedCertificate(otherCa.certificate)
            .build()

        val serverCtx = sunJsseContext(serverHold)
        val clientCtx = sunJsseContext(clientTrust)
        val untrustedCtx = sunJsseContext(untrustedClient)

        val tlsServer = (serverCtx.serverSocketFactory.createServerSocket(
            0,
            8,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket)

        val serverThread = Thread {
            while (!tlsServer.isClosed) {
                val sock = try {
                    tlsServer.accept()
                } catch (_: IOException) {
                    break
                }
                Thread {
                    sock.use { s -> runCatching { s.getInputStream().read() } }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            // 未信任的 CA 应触发 SSLHandshakeException
            assertThrows(SSLHandshakeException::class.java) {
                HttpsProxyBridge.verifyTlsHandshake(
                    host = "127.0.0.1",
                    port = tlsServer.localPort,
                    sslSocketFactory = untrustedCtx.socketFactory,
                    hostnameVerifier = OkHostnameVerifier,
                )
            }
            // 主机名校验不通过应触发 SSLPeerUnverifiedException
            assertThrows(SSLPeerUnverifiedException::class.java) {
                HttpsProxyBridge.verifyTlsHandshake(
                    host = "127.0.0.1",
                    port = tlsServer.localPort,
                    sslSocketFactory = clientCtx.socketFactory,
                    hostnameVerifier = { _, _ -> false },
                )
            }
        } finally {
            runCatching { tlsServer.close() }
            serverThread.interrupt()
        }
    }
}

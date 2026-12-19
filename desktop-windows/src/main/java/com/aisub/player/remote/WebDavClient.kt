package com.aisub.player.remote

import android.net.Uri
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 最小 WebDAV 客户端：PROPFIND Depth:1 列目录。 */
class WebDavClient(private val server: Server) : RemoteClient {

    private val http = com.aisub.player.net.AppProxy.builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 内网 / 外网地址里当前能用的那个；会联网探测，只在 IO 线程里用 */
    private val base get() = Endpoints.base(server)

    override suspend fun list(path: String): List<RemoteItem> = withContext(Dispatchers.IO) {
        val base = base
        val dirPath = if (path.endsWith('/')) path else "$path/"
        val request = Request.Builder()
            .url(base + encodePath(dirPath))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .apply { server.basicAuthHeader()?.let { header("Authorization", it) } }
            .build()
        val xml = http.newCall(request).execute().use { resp ->
            when {
                resp.code == 401 -> throw IOException("用户名或密码错误")
                !resp.isSuccessful -> throw IOException("WebDAV 请求失败 HTTP ${resp.code}")
            }
            resp.body?.string().orEmpty()
        }
        parse(xml, base).filter { it.name.isNotEmpty() && it.path.trimEnd('/') != dirPath.trimEnd('/') }
            .sortedWith { a, b ->
                if (a.isDir != b.isDir) if (a.isDir) -1 else 1
                else com.aisub.player.manga.NaturalOrder.compare(a.name, b.name)
            }
    }

    override suspend fun rename(parent: String, item: RemoteItem, newName: String) = withContext(Dispatchers.IO) {
        val name = checkName(newName)
        val src = item.path.trimEnd('/')
        val dst = src.substringBeforeLast('/') + "/" + name
        val suffix = if (item.isDir) "/" else ""
        val base = base
        send(
            request(src + suffix, base).method("MOVE", null)
                .header("Destination", base + encodePath(dst + suffix))
                .header("Overwrite", "F"),
        )
    }

    override suspend fun delete(parent: String, items: List<RemoteItem>) = withContext(Dispatchers.IO) {
        for (item in items) send(request(item.path.trimEnd('/') + if (item.isDir) "/" else "").delete())
    }

    override suspend fun mkdir(parent: String, name: String) = withContext(Dispatchers.IO) {
        send(request(joinPath(parent.ifEmpty { "/" }, checkName(name)) + "/").method("MKCOL", null))
    }

    private fun request(path: String, base: String = this.base) = Request.Builder().url(base + encodePath(path))
        .apply { server.basicAuthHeader()?.let { header("Authorization", it) } }

    private fun send(builder: Request.Builder) {
        http.newCall(builder.build()).execute().use { resp ->
            when {
                resp.isSuccessful -> Unit
                resp.code == 401 -> throw IOException("用户名或密码错误")
                resp.code == 403 -> throw IOException("服务器不允许这个操作（没有写入权限）")
                resp.code == 405 || resp.code == 412 -> throw IOException("已存在同名文件或文件夹")
                resp.code == 409 -> throw IOException("上级目录不存在")
                else -> throw IOException("WebDAV 操作失败 HTTP ${resp.code}")
            }
        }
    }

    private fun parse(xml: String, base: String): List<RemoteItem> {
        val origin = Uri.parse(base).let { "${it.scheme}://${it.encodedAuthority}" }
        val basePath = Uri.parse(base).path.orEmpty().trimEnd('/')
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(xml.reader())

        val items = ArrayList<RemoteItem>()
        var href = ""
        var isDir = false
        var size = 0L
        var inResponse = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "response" -> {
                        inResponse = true; href = ""; isDir = false; size = 0
                    }
                    "href" -> if (inResponse) href = parser.nextText().trim()
                    "collection" -> isDir = true
                    "getcontentlength" -> size = parser.nextText().trim().toLongOrNull() ?: 0
                }
                XmlPullParser.END_TAG -> if (parser.name == "response" && inResponse) {
                    inResponse = false
                    toItem(href, isDir, size, origin, basePath)?.let(items::add)
                }
            }
            event = parser.next()
        }
        return items
    }

    private fun toItem(href: String, isDir: Boolean, size: Long, origin: String, basePath: String): RemoteItem? {
        if (href.isEmpty()) return null
        // href 可能是完整 URL，也可能只是路径
        val rawPath = if (href.startsWith("http")) Uri.parse(href).encodedPath.orEmpty() else href
        val decoded = Uri.decode(rawPath)
        val path = decoded.removePrefix(basePath).ifEmpty { "/" }
        val name = path.trimEnd('/').substringAfterLast('/')
        if (name.isEmpty()) return RemoteItem("", path, true)
        val playUrl = if (isDir) null else origin + rawPath
        return RemoteItem(name, path, isDir, size, playUrl)
    }

    companion object {
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getcontenttype/></d:prop></d:propfind>"""
    }
}

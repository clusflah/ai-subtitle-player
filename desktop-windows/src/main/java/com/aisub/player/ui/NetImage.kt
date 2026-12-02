package com.aisub.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aisub.player.media.RemoteFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * 简单的图片加载：海报、网盘里的图片、TMDB 图片。
 * 按显示尺寸降采样后放进内存缓存；同时最多 4 个下载，避免网盘接口被刷。
 */
object ImageLoader {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    /** 加载失败的地址 → 失败时间。一段时间内不重复请求，过后（比如网络恢复了）再试 */
    private val failed = HashMap<String, Long>()
    private val gate = Semaphore(4)

    fun cached(url: String, maxSize: Int): ImageBitmap? = cache.get("$maxSize|$url")

    /** 同步命中内存中任意尺寸的已加载位图（优先取最高分辨率），供点击列表歌曲时首帧立显封面 */
    fun cachedAnyBitmap(url: String): Bitmap? {
        val suffix = "|$url"
        var best: ImageBitmap? = null
        var bestPx = 0
        for ((k, v) in cache.snapshot()) {
            if (k.endsWith(suffix)) {
                val px = v.width * v.height
                if (px > bestPx) {
                    bestPx = px
                    best = v
                }
            }
        }
        return best?.asAndroidBitmap()
    }

    /** 读取磁盘缓存中的原始图片字节，避免播放器封面发起二次网络请求 */
    fun cachedBytes(context: Context, url: String): ByteArray? {
        if (!isPublicHttpImage(url)) return null
        val f = runCatching { diskFileFor(context, url) }.getOrNull() ?: return null
        return if (f.isFile && f.length() > 0L) runCatching { f.readBytes() }.getOrNull() else null
    }

    suspend fun load(context: Context, url: String, maxSize: Int): ImageBitmap? {
        val key = "$maxSize|$url"
        cache.get(key)?.let { return it }
        val failedAt = synchronized(failed) { failed[key] }
        if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_MS) return null
        val cacheable = isPublicHttpImage(url)
        return gate.withPermit {
            cache.get(key) ?: withContext(Dispatchers.IO) {
                val diskFile = if (cacheable) runCatching { diskFileFor(context, url) }.getOrNull() else null
                if (diskFile != null && diskFile.isFile && diskFile.length() > 0L) {
                    val cachedBmp = runCatching { decode(diskFile.readBytes(), maxSize) }.getOrNull()
                    if (cachedBmp != null) {
                        runCatching { diskFile.setLastModified(System.currentTimeMillis()) }
                        return@withContext cachedBmp.asImageBitmap()
                    }
                    runCatching { diskFile.delete() }
                }
                runCatching {
                    val bytes = RemoteFiles.read(context, url, MAX_BYTES)
                    val bmp = decode(bytes, maxSize) ?: return@runCatching null
                    if (diskFile != null && bytes.isNotEmpty()) {
                        runCatching {
                            val tmp = File(diskFile.parentFile, "${diskFile.name}.tmp")
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(diskFile)) {
                                tmp.copyTo(diskFile, overwrite = true)
                                tmp.delete()
                            }
                            diskFile.parentFile?.let(::pruneDiskCacheIfNeeded)
                        }
                    }
                    bmp
                }.getOrNull()?.asImageBitmap()
            }?.also { cache.put(key, it) } ?: run {
                synchronized(failed) { failed[key] = System.currentTimeMillis() }
                null
            }
        }
    }

    private fun isPublicHttpImage(url: String): Boolean =
        (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) &&
            !com.aisub.player.remote.cloud.CloudRegistry.isCloud(url)

    private fun diskFileFor(context: Context, url: String): File {
        val dir = File(context.cacheDir, "net_images")
        if (!dir.exists()) dir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.img")
    }

    private fun pruneDiskCacheIfNeeded(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
        if (files.size <= 260) return
        files.sortBy { it.lastModified() }
        val removeCount = files.size - 200
        for (i in 0 until removeCount) {
            files[i].delete()
        }
    }

    /** 降采样解码，最长边不超过 maxSize；Android 9+ 用 ImageDecoder，支持 HEIC 并自动按 EXIF 旋转。 */
    fun decode(bytes: ByteArray, maxSize: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > maxSize) decoder.setTargetSampleSize(sampleSize(longest, maxSize))
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(maxOf(bounds.outWidth, bounds.outHeight), maxSize) }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val rotation = runCatching {
            when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        if (rotation == 0f) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation) }, true)
    }

    private fun sampleSize(longest: Int, maxSize: Int): Int {
        var s = 1
        while (longest / (s * 2) >= maxSize) s *= 2
        return s
    }

    private const val MAX_BYTES = 40 * 1024 * 1024
    private const val RETRY_MS = 2 * 60_000L
}

/**
 * 网络图片。url 可以是 http(s)、网盘 cloud://、content://；加载失败或没有地址时显示 fallback 图标。
 * maxSize 是解码后最长边的像素数，列表里的小图用小一点的值省内存。
 */
@Composable
fun NetImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxSize: Int = 600,
    fallback: ImageVector? = AppIcons.Movie,
    /** 加载前和失败时显示灰底；透明图片（标题图）叠在别的图上时关掉 */
    background: Boolean = true,
    /** 地址为空或加载失败时调用（海报墙用来改查在线海报） */
    onError: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var image by remember(url, maxSize) {
        mutableStateOf(url?.let { ImageLoader.cached(it, maxSize) })
    }
    LaunchedEffect(url, maxSize) {
        if (url != null && image == null) image = ImageLoader.load(context, url, maxSize)
        if (image == null) onError?.invoke()
    }
    Box(if (background) modifier.background(MaterialTheme.colorScheme.surfaceVariant) else modifier, contentAlignment = Alignment.Center) {
        val img = image
        if (img != null) {
            Image(img, contentDescription = null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
        } else if (fallback != null) {
            Icon(fallback, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(32.dp))
        }
    }
}

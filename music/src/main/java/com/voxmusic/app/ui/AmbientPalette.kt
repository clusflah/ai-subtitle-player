package com.voxmusic.app.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 全局唯一的动态主强调色（默认柔和月光暖白/流光色，随当前播放封面动态流转）。
 */
val LocalPlayerAccentColor = compositionLocalOf { Color(0xFFD8E4FF) }

/**
 * 从当前专辑封面提取的双态极光色板：
 * - 深色模式：[aurora1] / [aurora2] / [aurora3] 明度收敛在 15%–22% 区间，[accent] 保持 64%–78% 明度清晰发光；
 * - 浅色模式：[aurora1] / [aurora2] / [aurora3] 明度收敛在 82%–90% 区间呈柔雾冰川光斑，[accent] 收敛至 36%–48% 明度确保高对比度可读。
 */
data class AmbientPalette(
    val aurora1: Color,
    val aurora2: Color,
    val aurora3: Color,
    val accent: Color,
)

object AmbientPalettes {
    val DefaultDark = AmbientPalette(
        aurora1 = Color(0xFF1E293B),
        aurora2 = Color(0xFF282138),
        aurora3 = Color(0xFF1A2E2E),
        accent = Color(0xFFA8C5FF),
    )

    val DefaultLight = AmbientPalette(
        aurora1 = Color(0xFFD8E6F8),
        aurora2 = Color(0xFFE7DFF5),
        aurora3 = Color(0xFFD6ECEB),
        accent = Color(0xFF2F64C8),
    )

    val Default: AmbientPalette get() = DefaultDark

    fun defaultFor(dark: Boolean): AmbientPalette = if (dark) DefaultDark else DefaultLight

    /**
     * 将任意 RGB 色彩按 HSL 规则收敛到目标明度区间 [minLightness, maxLightness] 和饱和度区间，
     * 保证极光弥散光斑深邃高级、绝不发灰也绝不过曝。
     */
    internal fun tuneHsl(
        argb: Int,
        minLightness: Float,
        maxLightness: Float,
        minSaturation: Float,
        maxSaturation: Float,
    ): Color {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val l = (maxC + minC) / 2f
        val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
        val h = when {
            delta == 0f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val targetL = l.coerceIn(minLightness, maxLightness)
        val targetS = if (s < 0.05f) s else s.coerceIn(minSaturation, maxSaturation)
        return hslToColor(h, targetS, targetL)
    }

    internal fun hslToColor(h: Float, s: Float, l: Float): Color {
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }

    /**
     * 纯算法版：从 ARGB 采样像素数组中分桶提取 3 个主色调并生成适配深色/浅色模式的极光色板（方便单测且无 Android 依赖）。
     */
    internal fun extractFromPixels(
        pixels: IntArray,
        dark: Boolean = true,
        fallback: AmbientPalette = defaultFor(dark),
    ): AmbientPalette {
        if (pixels.isEmpty()) return fallback
        // 将色相分为 12 个桶，优先挑饱和度高、权重大的主色调，同时保持色相差拉开层次
        val bucketWeight = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)
        var fallbackR = 0f
        var fallbackG = 0f
        var fallbackB = 0f
        var totalCount = 0

        for (p in pixels) {
            val a = (p ushr 24) and 0xFF
            if (a < 128) continue
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            fallbackR += r
            fallbackG += g
            fallbackB += b
            totalCount++

            val rf = r / 255f
            val gf = g / 255f
            val bf = b / 255f
            val maxC = max(rf, max(gf, bf))
            val minC = min(rf, min(gf, bf))
            val delta = maxC - minC
            val l = (maxC + minC) / 2f
            val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
            // 忽略过暗/过亮噪点，给高饱和色彩更高权重
            if (l < 0.08f || l > 0.94f) continue
            val h = when {
                delta == 0f -> 0f
                maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
                maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
                else -> 60f * (((rf - gf) / delta) + 4f)
            }.let { if (it < 0f) it + 360f else it }
            val idx = ((h / 30f).toInt()).coerceIn(0, 11)
            val w = 0.25f + s * s * 2.2f
            bucketWeight[idx] += w
            bucketR[idx] += r * w
            bucketG[idx] += g * w
            bucketB[idx] += b * w
        }

        if (totalCount == 0) return fallback

        val ranked = (0 until 12)
            .filter { bucketWeight[it] > 0f }
            .sortedByDescending { bucketWeight[it] }

        val picked = mutableListOf<Int>()
        for (idx in ranked) {
            if (picked.size >= 3) break
            // 尽量挑选色相间隔 >= 2 个桶（60°）的颜色，让极光层次丰富
            if (picked.none { dist -> val d = abs(dist - idx); min(d, 12 - d) <= 1 }) {
                picked += idx
            }
        }
        // 不足 3 个色相桶时，按权重补齐
        for (idx in ranked) {
            if (picked.size >= 3) break
            if (idx !in picked) picked += idx
        }

        fun bucketArgb(i: Int): Int {
            val w = bucketWeight[i].coerceAtLeast(1e-4f)
            val r = (bucketR[i] / w).toInt().coerceIn(0, 255)
            val g = (bucketG[i] / w).toInt().coerceIn(0, 255)
            val b = (bucketB[i] / w).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val avgArgb = (0xFF shl 24) or
            ((fallbackR / totalCount).toInt().coerceIn(0, 255) shl 16) or
            ((fallbackG / totalCount).toInt().coerceIn(0, 255) shl 8) or
            (fallbackB / totalCount).toInt().coerceIn(0, 255)

        val c1Raw = picked.getOrNull(0)?.let(::bucketArgb) ?: avgArgb
        val c2Raw = picked.getOrNull(1)?.let(::bucketArgb) ?: shiftHue(c1Raw, 42f)
        val c3Raw = picked.getOrNull(2)?.let(::bucketArgb) ?: shiftHue(c1Raw, -38f)

        return if (dark) {
            AmbientPalette(
                aurora1 = tuneHsl(c1Raw, minLightness = 0.16f, maxLightness = 0.22f, minSaturation = 0.30f, maxSaturation = 0.68f),
                aurora2 = tuneHsl(c2Raw, minLightness = 0.15f, maxLightness = 0.21f, minSaturation = 0.28f, maxSaturation = 0.64f),
                aurora3 = tuneHsl(c3Raw, minLightness = 0.15f, maxLightness = 0.20f, minSaturation = 0.26f, maxSaturation = 0.58f),
                accent = tuneHsl(c1Raw, minLightness = 0.64f, maxLightness = 0.78f, minSaturation = 0.38f, maxSaturation = 0.72f),
            )
        } else {
            AmbientPalette(
                aurora1 = tuneHsl(c1Raw, minLightness = 0.82f, maxLightness = 0.88f, minSaturation = 0.32f, maxSaturation = 0.62f),
                aurora2 = tuneHsl(c2Raw, minLightness = 0.84f, maxLightness = 0.90f, minSaturation = 0.28f, maxSaturation = 0.58f),
                aurora3 = tuneHsl(c3Raw, minLightness = 0.83f, maxLightness = 0.89f, minSaturation = 0.26f, maxSaturation = 0.54f),
                accent = tuneHsl(c1Raw, minLightness = 0.36f, maxLightness = 0.48f, minSaturation = 0.45f, maxSaturation = 0.78f),
            )
        }
    }

    private fun shiftHue(argb: Int, deg: Float): Int {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val l = (maxC + minC) / 2f
        val s = if (delta == 0f) 0.35f else delta / (1f - abs(2f * l - 1f))
        val h = when {
            delta == 0f -> 210f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { ((it + deg) % 360f + 360f) % 360f }
        return hslToColor(h, s.coerceIn(0.25f, 0.7f), l.coerceIn(0.2f, 0.5f)).toArgb()
    }

    /**
     * 安全地从 Android Bitmap 采样提取适配深色/浅色模式的极光色板（兼容 HARDWARE 位图防崩溃）。
     */
    fun extract(
        bmp: Bitmap?,
        dark: Boolean = true,
        fallback: AmbientPalette = defaultFor(dark),
    ): AmbientPalette {
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return fallback
        return runCatching {
            val safeBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.config == Bitmap.Config.HARDWARE) {
                bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return fallback
            } else {
                bmp
            }
            val scaled = Bitmap.createScaledBitmap(safeBmp, 20, 20, true)
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            if (scaled !== safeBmp) scaled.recycle()
            if (safeBmp !== bmp) safeBmp.recycle()
            extractFromPixels(pixels, dark = dark, fallback = fallback)
        }.getOrDefault(fallback)
    }

    /**
     * 仿 Apple Music 流体色彩调优 + 3 遍对称高斯级盒式模糊（纯算法，无平台依赖）：
     * 适度提升封面色彩饱和度并将过曝高光收敛至沉浸区间，使多层旋转晕染既浓郁饱满又始终保证白色控件与歌词清晰可读。
     */
    internal fun blurAndTunePixels(
        src: IntArray,
        width: Int,
        height: Int,
        radius: Int = 9,
    ): IntArray {
        if (width <= 0 || height <= 0 || src.size < width * height) return IntArray(0)
        val n = width * height
        val bufA = IntArray(n)
        val bufB = IntArray(n)
        for (i in 0 until n) {
            val p = src[i]
            val rf = ((p ushr 16) and 0xFF) / 255f
            val gf = ((p ushr 8) and 0xFF) / 255f
            val bf = (p and 0xFF) / 255f
            val maxC = max(rf, max(gf, bf))
            val minC = min(rf, min(gf, bf))
            val delta = maxC - minC
            val l = (maxC + minC) / 2f
            val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))
            val h = when {
                delta == 0f -> 0f
                maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
                maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
                else -> 60f * (((rf - gf) / delta) + 4f)
            }.let { if (it < 0f) it + 360f else it }

            val tunedS = if (s < 0.04f) s else (s * 1.32f + 0.06f).coerceIn(0.14f, 0.86f)
            val tunedL = (0.12f + l * 0.44f).coerceIn(0.12f, 0.56f)
            bufA[i] = hslToColor(h, tunedS, tunedL).toArgb()
        }
        val safeR = radius.coerceIn(1, max(1, min(width, height) / 2))
        repeat(3) {
            boxBlurHorizontal(bufA, bufB, width, height, safeR)
            boxBlurVertical(bufB, bufA, width, height, safeR)
        }
        return bufA
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val p = src[row + k.coerceIn(0, w - 1)]
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val remP = src[row + (x - r).coerceIn(0, w - 1)]
                val addP = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sumR += ((addP ushr 16) and 0xFF) - ((remP ushr 16) and 0xFF)
                sumG += ((addP ushr 8) and 0xFF) - ((remP ushr 8) and 0xFF)
                sumB += (addP and 0xFF) - (remP and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val p = src[k.coerceIn(0, h - 1) * w + x]
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val remP = src[(y - r).coerceIn(0, h - 1) * w + x]
                val addP = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sumR += ((addP ushr 16) and 0xFF) - ((remP ushr 16) and 0xFF)
                sumG += ((addP ushr 8) and 0xFF) - ((remP ushr 8) and 0xFF)
                sumB += (addP and 0xFF) - (remP and 0xFF)
            }
        }
    }

    /**
     * 从封面位图构建仿 Apple Music 流体动态背景贴图（64x64 色彩调优高阶模糊贴图，全系统版本零色带流畅渲染）。
     */
    fun buildFluidBackdropBitmap(bmp: Bitmap?, size: Int = 64, radius: Int = 9): Bitmap? {
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        return runCatching {
            val safeBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.config == Bitmap.Config.HARDWARE) {
                bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else {
                bmp
            }
            val scaled = Bitmap.createScaledBitmap(safeBmp, size, size, true)
            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            if (scaled !== safeBmp) scaled.recycle()
            if (safeBmp !== bmp) safeBmp.recycle()
            val blurred = blurAndTunePixels(pixels, size, size, radius)
            Bitmap.createBitmap(blurred, size, size, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
}

/**
 * 音乐主界面（发现 / 歌曲 / 乐库）统一的深/浅双态前景与容器语义色板，彻底消除硬编码白字导致的浅色模式缺失。
 */
data class PlayerSurfaceTokens(
    val isDark: Boolean,
    val baseBg: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val pillBg: Color,
    val pillSelectedBg: Color,
    val focusRing: Color,
    val playBtnBg: Color,
    val playBtnActiveBg: Color,
    val borderTop: Color,
    val borderMid: Color,
    val borderBottom: Color,
    val seekTrackBg: Color,
    val seekTrackDragBg: Color,
    val miniBarBg: Color,
    val miniBarShadowAmbient: Color,
    val miniBarShadowSpot: Color,
    val lyricGlowColor: Color,
)

private val DarkPlayerSurfaceTokens = PlayerSurfaceTokens(
    isDark = true,
    baseBg = Color(0xFF0A0C10),
    inkPrimary = Color.White,
    inkSecondary = Color(0x9EFFFFFF),
    inkMuted = Color(0x6EFFFFFF),
    pillBg = Color(0x14FFFFFF),
    pillSelectedBg = Color(0x21FFFFFF),
    focusRing = Color.White,
    playBtnBg = Color(0x14FFFFFF),
    playBtnActiveBg = Color(0x1CFFFFFF),
    borderTop = Color(0x5EFFFFFF),
    borderMid = Color(0x16FFFFFF),
    borderBottom = Color(0x0AFFFFFF),
    seekTrackBg = Color(0x24FFFFFF),
    seekTrackDragBg = Color(0x38FFFFFF),
    miniBarBg = Color(0xCC11151E),
    miniBarShadowAmbient = Color(0x66000000),
    miniBarShadowSpot = Color(0x88000000),
    lyricGlowColor = Color(0x6BFFFFFF),
)

private val LightPlayerSurfaceTokens = PlayerSurfaceTokens(
    isDark = false,
    baseBg = Color(0xFFF3F5FA),
    inkPrimary = Color(0xFF14171F),
    inkSecondary = Color(0xFF525866),
    inkMuted = Color(0xFF848C9C),
    pillBg = Color(0x1214171F),
    pillSelectedBg = Color(0xC8FFFFFF),
    focusRing = Color(0xFF14171F),
    playBtnBg = Color(0x9EFFFFFF),
    playBtnActiveBg = Color(0xCCFFFFFF),
    borderTop = Color(0xEBFFFFFF),
    borderMid = Color(0x2214171F),
    borderBottom = Color(0x1A14171F),
    seekTrackBg = Color(0x1C14171F),
    seekTrackDragBg = Color(0x2E14171F),
    miniBarBg = Color(0xE6FFFFFF),
    miniBarShadowAmbient = Color(0x240F172A),
    miniBarShadowSpot = Color(0x330F172A),
    lyricGlowColor = Color(0x2814171F),
)

val ImmersiveAppleMusicTokens = PlayerSurfaceTokens(
    isDark = true,
    baseBg = Color(0xFF0E1016),
    inkPrimary = Color.White,
    inkSecondary = Color(0xBAFFFFFF),
    inkMuted = Color(0x80FFFFFF),
    pillBg = Color(0x22FFFFFF),
    pillSelectedBg = Color(0x36FFFFFF),
    focusRing = Color.White,
    playBtnBg = Color(0x24FFFFFF),
    playBtnActiveBg = Color(0x30FFFFFF),
    borderTop = Color(0x66FFFFFF),
    borderMid = Color(0x22FFFFFF),
    borderBottom = Color(0x12FFFFFF),
    seekTrackBg = Color(0x30FFFFFF),
    seekTrackDragBg = Color(0x48FFFFFF),
    miniBarBg = Color(0xCC11151E),
    miniBarShadowAmbient = Color(0x66000000),
    miniBarShadowSpot = Color(0x88000000),
    lyricGlowColor = Color(0x75FFFFFF),
)

val LocalPlayerSurfaceTokens = compositionLocalOf { DarkPlayerSurfaceTokens }

fun playerSurfaceTokens(isDark: Boolean): PlayerSurfaceTokens =
    if (isDark) DarkPlayerSurfaceTokens else LightPlayerSurfaceTokens

fun lerpPlayerSurfaceTokens(
    start: PlayerSurfaceTokens,
    stop: PlayerSurfaceTokens,
    fraction: Float,
): PlayerSurfaceTokens {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0.001f) return start
    if (t >= 0.999f) return stop
    return PlayerSurfaceTokens(
        isDark = if (t >= 0.5f) stop.isDark else start.isDark,
        baseBg = lerp(start.baseBg, stop.baseBg, t),
        inkPrimary = lerp(start.inkPrimary, stop.inkPrimary, t),
        inkSecondary = lerp(start.inkSecondary, stop.inkSecondary, t),
        inkMuted = lerp(start.inkMuted, stop.inkMuted, t),
        pillBg = lerp(start.pillBg, stop.pillBg, t),
        pillSelectedBg = lerp(start.pillSelectedBg, stop.pillSelectedBg, t),
        focusRing = lerp(start.focusRing, stop.focusRing, t),
        playBtnBg = lerp(start.playBtnBg, stop.playBtnBg, t),
        playBtnActiveBg = lerp(start.playBtnActiveBg, stop.playBtnActiveBg, t),
        borderTop = lerp(start.borderTop, stop.borderTop, t),
        borderMid = lerp(start.borderMid, stop.borderMid, t),
        borderBottom = lerp(start.borderBottom, stop.borderBottom, t),
        seekTrackBg = lerp(start.seekTrackBg, stop.seekTrackBg, t),
        seekTrackDragBg = lerp(start.seekTrackDragBg, stop.seekTrackDragBg, t),
        miniBarBg = lerp(start.miniBarBg, stop.miniBarBg, t),
        miniBarShadowAmbient = lerp(start.miniBarShadowAmbient, stop.miniBarShadowAmbient, t),
        miniBarShadowSpot = lerp(start.miniBarShadowSpot, stop.miniBarShadowSpot, t),
        lyricGlowColor = lerp(start.lyricGlowColor, stop.lyricGlowColor, t),
    )
}

/**
 * 顶部与底部滚动渐隐遮罩（Edge Fade Mask）：
 * 让列表和歌词滑过顶栏或底栏时像穿过雾气一样自然消隐，取代生硬的边缘裁切。
 */
fun Modifier.verticalEdgeFade(
    topFade: Dp = 28.dp,
    bottomFade: Dp = 0.dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val h = size.height
        if (h <= 1f) return@drawWithContent
        val topPx = topFade.toPx().coerceIn(0f, h * 0.45f)
        val bottomPx = bottomFade.toPx().coerceIn(0f, h * 0.45f)
        if (topPx <= 0f && bottomPx <= 0f) return@drawWithContent
        val topStop = (topPx / h).coerceIn(0f, 0.45f)
        val bottomStop = (1f - bottomPx / h).coerceIn(0.55f, 1f)
        val stops = buildList {
            if (topStop > 0f) {
                add(0f to Color.Transparent)
                add(topStop to Color.Black)
            } else {
                add(0f to Color.Black)
            }
            if (bottomStop < 1f) {
                add(bottomStop to Color.Black)
                add(1f to Color.Transparent)
            } else {
                add(1f to Color.Black)
            }
        }.toTypedArray()
        drawRect(
            brush = Brush.verticalGradient(*stops),
            blendMode = BlendMode.DstIn,
        )
    }

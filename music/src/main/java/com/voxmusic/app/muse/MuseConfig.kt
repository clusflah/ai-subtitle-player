package com.voxmusic.app.muse

import android.content.Context
import java.security.SecureRandom

/**
 * VoxMusic × Meta Muse 云端桥接设置：
 * - Worker 服务地址、自动同步开关与同步水位保存在独立 SharedPreferences；
 * - 访问密钥（Bearer Token）经 Android Keystore AES-256-GCM 加密存储。
 */
object MuseConfig {
    private const val FILE = "voxmusic_muse_prefs"
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun url(ctx: Context): String = sp(ctx).getString("museBridgeUrl", "") ?: ""

    fun setUrl(ctx: Context, raw: String) {
        sp(ctx).edit().putString("museBridgeUrl", MuseSyncCodec.normalizeBaseUrl(raw)).apply()
    }

    fun token(ctx: Context): String =
        MuseSecretCrypto.decrypt(sp(ctx).getString("museBridgeToken", ""))

    fun setToken(ctx: Context, raw: String) {
        val clean = raw.trim()
        val enc = if (clean.isEmpty()) "" else MuseSecretCrypto.encrypt(clean)
        sp(ctx).edit().putString("museBridgeToken", enc).apply()
    }

    fun autoSync(ctx: Context): Boolean = sp(ctx).getBoolean("museAutoSync", true)

    fun setAutoSync(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("museAutoSync", on).apply()
    }

    fun configured(ctx: Context): Boolean = url(ctx).isNotBlank() && token(ctx).isNotBlank()

    fun lastSeq(ctx: Context): Long = sp(ctx).getLong("museLastSeq", 0L)
    fun setLastSeq(ctx: Context, seq: Long) = sp(ctx).edit().putLong("museLastSeq", seq).apply()

    fun lastAt(ctx: Context): Long = sp(ctx).getLong("museLastAt", 0L)
    fun lastError(ctx: Context): String = sp(ctx).getString("museLastError", "") ?: ""
    fun lastSummary(ctx: Context): String = sp(ctx).getString("museLastSummary", "") ?: ""

    fun recordSuccess(ctx: Context, seq: Long, summary: String) {
        sp(ctx).edit()
            .putLong("museLastSeq", seq)
            .putLong("museLastAt", System.currentTimeMillis())
            .putString("museLastError", "")
            .putString("museLastSummary", summary)
            .apply()
    }

    fun recordError(ctx: Context, error: String) {
        sp(ctx).edit()
            .putString("museLastError", error)
            .apply()
    }

    fun resetCursor(ctx: Context) {
        sp(ctx).edit()
            .putLong("museLastSeq", 0L)
            .putString("museLastSummary", "")
            .apply()
    }

    /** 生成高强度随机 Bearer Token（同时填进 Cloudflare BRIDGE_TOKEN 与 Meta Muse 安全凭据框） */
    fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "voxmusic_$hex"
    }
}

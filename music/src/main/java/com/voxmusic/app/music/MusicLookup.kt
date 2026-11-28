package com.voxmusic.app.music

import com.voxmusic.app.net.musicHttp
import com.voxmusic.app.translate.ChineseScript
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** 在线搜到的一首歌。lyrics 不为空表示搜索结果里已经带了歌词（LRCLIB）。 */
data class SongCandidate(
    val source: String,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String? = null,
    val lyrics: String? = null,
    val synced: Boolean = false,
)

/**
 * 在线找歌词和封面。都是阻塞调用，放在 IO 线程里用。
 * - 歌词：LRCLIB（开放接口，按歌名、歌手、时长匹配）→ 网易云音乐（非官方接口，中文歌多）
 * - 封面：网易云音乐 → iTunes Search API
 */
object MusicLookup {
    private const val UA = "VoxMusic (https://github.com/clusflah/ai-subtitle-player)"
    private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

    const val LRCLIB = "LRCLIB"
    const val NETEASE = "网易云音乐"
    const val ITUNES = "iTunes"

    private fun get(url: String, referer: String? = null, ua: String = UA): String? {
        val req = Request.Builder().url(url).header("User-Agent", ua).apply { referer?.let { header("Referer", it) } }.build()
        return runCatching { musicHttp.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull()
    }

    fun download(url: String): ByteArray? {
        val req = Request.Builder().url(url).header("User-Agent", BROWSER_UA).build()
        return runCatching { musicHttp.newCall(req).execute().use { if (it.isSuccessful) it.body?.bytes() else null } }.getOrNull()
    }

    // ---------------- 自动匹配 ----------------

    /** 自动找最匹配的歌词；找不到返回 null。 */
    fun bestLyrics(tags: TrackTags): Lyrics? {
        lrclibGet(tags)?.let { c -> lyricsOf(c)?.let { return it } }
        val primaryRaw = lrclibSearchWithFallback(tags.title, tags.artist) + neteaseSearch(tags.title, tags.artist)
        val candidates = primaryRaw
            .map { it to score(it, tags) }.filter { it.second >= MIN_SCORE }.sortedByDescending { it.second }
        for ((c, _) in candidates.take(4)) lyricsOf(c)?.let { return it }

        // 二级容错：当歌手名识别错误/中英文别名不一致，或「中文歌名 - 英文副标题」被误拆成歌手与歌名时，
        // 依靠歌名（或被错放到歌手栏的真实歌名）+ 精准时长指纹自动补全歌词
        if (!tags.artist.isNullOrBlank()) {
            val cleanTitle = cleanTitleForFallback(tags.title)
            val fallbackPool = buildList {
                addAll(primaryRaw)
                addAll(neteaseSearch(cleanTitle, null))
                addAll(lrclibSearch(cleanTitle, null))
            }.distinctBy { "${it.source}:${it.id}" }
            val fallbackCandidates = fallbackPool
                .map { it to fallbackScore(it, tags) }
                .filter { it.second >= MIN_FALLBACK_SCORE }
                .sortedByDescending { it.second }
            for ((c, _) in fallbackCandidates.take(4)) lyricsOf(c)?.let { return it }
        }
        return null
    }

    /** 自动找最匹配的封面图片；找不到返回 null。 */
    fun bestCover(tags: TrackTags): ByteArray? {
        val candidates = (neteaseSearch(tags.title, tags.artist) + itunesSearch(tags.title, tags.artist))
            .filter { it.coverUrl != null }.map { it to score(it, tags) }.filter { it.second >= MIN_SCORE }.sortedByDescending { it.second }
        for ((c, _) in candidates.take(3)) download(c.coverUrl!!)?.takeIf { it.size > 1024 }?.let { return it }
        return null
    }

    // ---------------- 手动搜索 ----------------

    /** 手动搜歌词：两个来源的结果合在一起，最像的排前面。 */
    fun searchLyrics(title: String, artist: String?, durationMs: Long): List<SongCandidate> {
        val tags = TrackTags(title, artist, durationMs = durationMs)
        return (lrclibSearchWithFallback(title, artist) + neteaseSearch(title, artist)).sortedByDescending { score(it, tags) }
    }

    /** 编辑歌曲信息时的在线匹配：歌名、歌手、专辑、时长，三个来源合在一起，去重后最像的排前面。 */
    fun searchSongs(title: String, artist: String?, durationMs: Long): List<SongCandidate> {
        val tags = TrackTags(title, artist, durationMs = durationMs)
        return (neteaseSearch(title, artist) + itunesSearch(title, artist) + lrclibSearch(title, artist))
            .filter { it.title.isNotBlank() }
            .distinctBy { norm(it.title) + "|" + norm(it.artist) + "|" + norm(it.album) }
            .sortedByDescending { score(it, tags) }
    }

    /** 手动换封面：带封面的结果。 */
    fun searchCovers(title: String, artist: String?): List<SongCandidate> {
        val tags = TrackTags(title, artist)
        return (neteaseSearch(title, artist) + itunesSearch(title, artist)).filter { it.coverUrl != null }
            .distinctBy { it.coverUrl }.sortedByDescending { score(it, tags) }
    }

    /** 取候选的歌词（LRCLIB 的结果自带，网易云要再请求一次）。 */
    fun lyricsOf(c: SongCandidate): Lyrics? = when (c.source) {
        LRCLIB -> c.lyrics?.let { Lyrics.parse(it, LRCLIB) }
        NETEASE -> neteaseLyrics(c.id)?.let { Lyrics.parse(it, NETEASE) }
        else -> null
    }

    // ---------------- LRCLIB ----------------

    private fun lrclibGet(tags: TrackTags): SongCandidate? {
        val artist = tags.artist ?: return null
        val url = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", tags.title)
            .addQueryParameter("artist_name", artist)
            .apply {
                tags.album?.let { addQueryParameter("album_name", it) }
                if (tags.durationMs > 0) addQueryParameter("duration", (tags.durationMs / 1000).toString())
            }.build().toString()
        return get(url)?.let { runCatching { lrclibItem(JSONObject(it)) }.getOrNull() }
    }

    private fun lrclibSearchWithFallback(title: String, artist: String?): List<SongCandidate> {
        val exact = lrclibSearch(title, artist)
        if (exact.isNotEmpty()) return exact
        val cleanTitle = cleanTitleForFallback(title)
        val primaryArtist = primaryArtistForFallback(artist)
        if (cleanTitle != title.trim() || primaryArtist != artist?.trim()) {
            val relaxed = lrclibSearch(cleanTitle, primaryArtist)
            if (relaxed.isNotEmpty()) return relaxed
            if (cleanTitle != title.trim() && primaryArtist != artist?.trim()) {
                val titleOnlyRelaxed = lrclibSearch(cleanTitle, artist)
                if (titleOnlyRelaxed.isNotEmpty()) return titleOnlyRelaxed
            }
        }
        return emptyList()
    }

    private fun lrclibSearch(title: String, artist: String?): List<SongCandidate> {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .apply { artist?.let { addQueryParameter("artist_name", it) } }
            .build().toString()
        val arr = get(url)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return arr.objects().mapNotNull(::lrclibItem).take(10)
    }

    private fun lrclibItem(o: JSONObject): SongCandidate? {
        val synced = o.optString("syncedLyrics").takeIf { !o.isNull("syncedLyrics") && it.isNotBlank() }
        val plain = o.optString("plainLyrics").takeIf { !o.isNull("plainLyrics") && it.isNotBlank() }
        val lyrics = synced ?: plain ?: return null
        return SongCandidate(
            LRCLIB, o.optString("id"), o.optString("trackName"), o.optString("artistName"), o.optString("albumName"),
            (o.optDouble("duration", 0.0) * 1000).toLong(), lyrics = lyrics, synced = synced != null,
        )
    }

    // ---------------- 网易云音乐 ----------------

    private fun neteaseSearch(title: String, artist: String?): List<SongCandidate> {
        val url = "https://music.163.com/api/cloudsearch/pc".toHttpUrl().newBuilder()
            .addQueryParameter("s", listOfNotNull(title, artist).joinToString(" "))
            .addQueryParameter("type", "1")
            .addQueryParameter("limit", "10")
            .build().toString()
        val json = get(url, "https://music.163.com/", BROWSER_UA)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyList()
        return json.optJSONObject("result")?.optJSONArray("songs").objects().map { s ->
            val al = s.optJSONObject("al")
            SongCandidate(
                NETEASE, s.optLong("id").toString(), s.optString("name"),
                s.optJSONArray("ar").objects().joinToString(" / ") { it.optString("name") },
                al?.optString("name").orEmpty(), s.optLong("dt"),
                coverUrl = al?.optString("picUrl")?.takeIf { it.startsWith("http") }?.let { it.replace("http://", "https://") + "?param=800y800" },
            )
        }
    }

    private fun neteaseLyrics(id: String): String? {
        val url = "https://music.163.com/api/song/lyric?id=$id&lv=1&kv=1&tv=-1"
        val json = get(url, "https://music.163.com/", BROWSER_UA)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return json.optJSONObject("lrc")?.optString("lyric")?.takeIf { it.isNotBlank() }
    }

    // ---------------- iTunes ----------------

    private fun itunesSearch(title: String, artist: String?): List<SongCandidate> {
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", listOfNotNull(artist, title).joinToString(" "))
            .addQueryParameter("media", "music")
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "10")
            // 默认的美区搜不到大多数华语歌，台区有
            .apply { if (hasHan(title) || artist?.let(::hasHan) == true) addQueryParameter("country", "tw") }
            .build().toString()
        val json = get(url)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyList()
        return json.optJSONArray("results").objects().map { r ->
            SongCandidate(
                ITUNES, r.optLong("trackId").toString(), r.optString("trackName"), r.optString("artistName"),
                r.optString("collectionName"), r.optLong("trackTimeMillis"),
                coverUrl = r.optString("artworkUrl100").takeIf { it.startsWith("http") }?.replace("100x100bb", "800x800bb"),
            )
        }
    }

    // ---------------- 匹配打分 ----------------

    private const val MIN_SCORE = 3
    private const val MIN_FALLBACK_SCORE = 5

    /**
     * 歌手名缺失/错误/中英文别名不符，或双语歌名（如「假貴族 - The Guilt」）被拆错时的二级兜底打分：
     * 必须同时满足「歌名（或被错拆进歌手栏的真歌名）精确命中」且「时长紧密吻合（<= 4s，双语拆分放宽至 <= 5s）」，
     * 既能自动找回歌词又防止抓到同名不同曲。
     */
    internal fun fallbackScore(c: SongCandidate, tags: TrackTags): Int {
        val cTitle = norm(c.title)
        val wantTitle = norm(tags.title)
        val wantArtist = tags.artist?.let(::norm).orEmpty()
        if (cTitle.isEmpty()) return 0

        val diff = if (tags.durationMs > 0L && c.durationMs > 0L) abs(tags.durationMs - c.durationMs) else Long.MAX_VALUE

        // 情形 1：双语标题「假貴族 - The Guilt」被误拆成 artist="假貴族"、title="The Guilt"，
        // 候选歌名命中被错放进歌手栏的真实歌名（如「假贵族」或「假贵族（The Guilt）」）
        val rawTitleNorm = ChineseScript.toSimplified(c.title).lowercase().replace(Regex("""[\s\p{P}\p{S}]"""), "")
        val bothInCandidateTitle = wantArtist.length >= 2 && wantTitle.length >= 2 &&
            rawTitleNorm.contains(wantArtist) && rawTitleNorm.contains(wantTitle)
        val swappedTitleHit = wantArtist.length >= 2 && (cTitle == wantArtist || bothInCandidateTitle)
        if (swappedTitleHit) {
            if (bothInCandidateTitle || diff <= 5_000L) {
                var s = if (bothInCandidateTitle) 7 else 5
                if (diff <= 3_000L) s += 2 else if (diff <= 5_000L) s += 1
                if (c.synced) s += 1
                return s
            }
            return 0
        }

        // 情形 2：歌手名错误或跨语种别名（如 Jay Chou vs 周杰伦），依靠「精准歌名 + 严格时长（<= 4s）」唯一锁定
        if (wantTitle.length >= 2 && cTitle == wantTitle && diff <= 4_000L) {
            var s = 5
            if (diff <= 2_000L) s += 2
            if (c.synced) s += 1
            return s
        }
        return 0
    }

    /** 歌名对得上是前提；歌手、时长对得上加分，时长差太多或歌手完全不匹配扣分。 */
    internal fun score(c: SongCandidate, tags: TrackTags): Int {
        val t1 = norm(c.title)
        val t2 = norm(tags.title)
        if (t1.isEmpty() || t2.isEmpty()) return 0
        var s = when {
            t1 == t2 -> 3
            t1.contains(t2) || t2.contains(t1) -> 2
            else -> return 0
        }
        tags.artist?.let { a ->
            val want = norm(a)
            val got = norm(c.artist)
            if (want.isNotEmpty() && got.isNotEmpty()) {
                val directMatch = got == want || got.contains(want) || want.contains(got)
                val tokenMatch = directMatch || artistTokens(a).any { it in artistTokens(c.artist) }
                s += if (tokenMatch) 2 else -4
            }
        }
        if (tags.durationMs > 0 && c.durationMs > 0) {
            val diff = abs(tags.durationMs - c.durationMs)
            s += when {
                diff <= 3000 -> 2
                diff <= 10_000 -> 1
                diff > 30_000 -> -2
                else -> 0
            }
        }
        if (c.synced) s += 1
        return s
    }

    /** 去掉歌名括号内的混音/版本/影视后缀，用于精确搜索无结果时的放宽回退。 */
    internal fun cleanTitleForFallback(title: String): String {
        val cleaned = title
            .replace(Regex("""\s*[(（\[【].*?[)）\]】]\s*"""), " ")
            .replace(Regex("""\s+-\s+(?i)(?:remix|remaster(?:ed)?|live|radio\s*edit|acoustic|version|ver\.?|instrumental|edit|mix|ost).*$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return cleaned.ifEmpty { title.trim() }
    }

    /** 提取主歌手（拆分 `&`、`/`、`,`、`feat.` 等合作署名），用于精确搜索无结果时的放宽回退。 */
    internal fun primaryArtistForFallback(artist: String?): String? {
        val raw = artist?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raw.split(Regex("""\s*(?:[&,，、/×]|(?i)\b(?:feat\.?|ft\.?|with)\b)\s*"""))
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: raw
    }

    private fun artistTokens(artist: String): Set<String> =
        artist.split(Regex("""\s*(?:[&,，、/×]|(?i)\b(?:feat\.?|ft\.?|with)\b)\s*"""))
            .map(::norm)
            .filter { it.isNotEmpty() }
            .toSet()

    /** 去掉括号里的版本说明、空白和标点，转小写，繁体转简体（「周杰倫」和「周杰伦」算同一个）。 */
    private fun norm(s: String): String = ChineseScript.toSimplified(s).lowercase()
        .replace(Regex("""[(（\[【].*?[)）\]】]"""), "")
        .replace(Regex("""[\s\p{P}\p{S}]"""), "")

    internal fun hasHan(s: String) = com.voxmusic.app.util.UnicodeCompat.containsHan(s)

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else List(length()) { optJSONObject(it) }.filterNotNull()
}

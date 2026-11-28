package com.voxmusic.app.music

import com.voxmusic.app.media.CatalogItem
import com.voxmusic.app.meta.DiscoverItem
import com.voxmusic.app.translate.ChineseScript
import kotlin.math.abs

/**
 * 跨平台搜歌与播放状态核验器：
 * - 防止 Spotify / Apple Music / YouTube Music 搜索不到目标曲目时盲取无关首条结果导致“播放曲目与界面显示不一致”；
 * - 兼容繁简体（`老張的三個女兒 ↔ 老張的三个女儿`）、版本后缀（`(Live)` / `(feat. ...)`）、合作歌手拆分、
 *   以及同歌手跨语言译名（如 `派對學問` ↔ `Partyology`）；
 * - 供 [SpotifyAppRemoteBridge] 核验 Spotify 跨区 Track Relinking，拦截冷启动/切歌残留的无关曲目。
 */
internal object TrackMatchVerifier {

    private val PUNCT_REGEX = Regex("[\\s\\p{Punct}（）()【】\\[\\]《》「」『』·•—–\\-`'\"!?！？.,，。:：/\\\\]+")
    private val PAREN_DECOR_REGEX = Regex(
        "(?i)\\s*[\\(（\\[【]\\s*(feat\\.?|ft\\.?|live|remix|ver\\.?|version|remaster(?:ed)?|acoustic|explicit|clean|deluxe|radio\\s*edit|dj[^\\)）\\]】]*|伴奏|纯音乐|完整版|现场版|音源|動態歌詞|动态歌词|歌詞|歌词|official\\s*(?:audio|video|mv|lyric)?).*?[\\)）\\]】]",
    )
    private val TRAILING_DECOR_REGEX = Regex(
        "(?i)\\s*[-–—]\\s*(live|remix|remaster(?:ed)?|acoustic|single|ep|instrumental|dj.*|.*版|伴奏)$",
    )
    private val BRACKET_PREFIX_REGEX = Regex("^[【\\[](?:歌詞|歌词|動態歌詞|动态歌词|mv|纯享|现场|live|official)[】\\]]\\s*", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT_REGEX = Regex("(?i)\\s*(?:&|/|、|,|，|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bwith\\b|\\s+[x×]\\s+)\\s*")
    private val DERIVED_VERSION_REGEX = Regex("(?i)(?:伴奏|instrumental|karaoke|消音|dj.{0,6}mix|electro\\s*mix|remix|cover|翻唱)")

    // Android 10+ 优先走系统 ICU 完整繁简转换；低版本或纯 JVM 单测兜底常见曲库繁体字映射
    private val FALLBACK_TRAD_TO_SIMP = mapOf(
        '刪' to '删', '嗎' to '吗', '機' to '机', '關' to '关', '於' to '于', '們' to '们',
        '裝' to '装', '貨' to '货', '謙' to '谦', '歐' to '欧', '陽' to '阳', '張' to '张',
        '個' to '个', '兒' to '儿', '僕' to '仆', '說' to '说', '對' to '对', '學' to '学',
        '問' to '问', '羅' to '罗', '漢' to '汉', '陳' to '陈', '軼' to '轶', '倫' to '伦',
        '龍' to '龙', '蝦' to '虾', '門' to '门', '貴' to '贵', '詞' to '词',
        '愛' to '爱', '夢' to '梦', '樂' to '乐', '聲' to '声', '風' to '风', '雲' to '云',
        '聽' to '听', '見' to '见', '來' to '来', '時' to '时', '間' to '间', '無' to '无',
        '為' to '为', '這' to '这', '與' to '与', '點' to '点', '開' to '开', '後' to '后',
        '裡' to '里', '還' to '还', '動' to '动', '態' to '态', '劃' to '划', '計' to '计',
        '緣' to '缘', '國' to '国', '華' to '华', '語' to '语', '純' to '纯', '靜' to '静',
        '響' to '响', '戀' to '恋', '歲' to '岁', '舊' to '旧', '離' to '离', '別' to '别',
        '過' to '过', '錯' to '错', '誰' to '谁', '讓' to '让', '給' to '给', '從' to '从',
        '當' to '当', '總' to '总', '會' to '会', '覺' to '觉', '現' to '现', '實' to '实',
        '經' to '经', '變' to '变', '遠' to '远', '邊' to '边', '長' to '长', '陰' to '阴',
        '紅' to '红', '藍' to '蓝', '綠' to '绿', '書' to '书', '畫' to '画', '電' to '电',
        '話' to '话', '號' to '号', '線' to '线', '網' to '网', '頁' to '页', '頭' to '头',
        '臉' to '脸', '淚' to '泪', '傷' to '伤', '歡' to '欢', '獨' to '独', '單' to '单',
        '雙' to '双', '萬' to '万', '億' to '亿', '節' to '节', '聖' to '圣', '誕' to '诞',
        '願' to '愿', '飛' to '飞', '鳥' to '鸟', '魚' to '鱼', '貓' to '猫', '馬' to '马',
        '車' to '车', '鐵' to '铁', '銀' to '银', '鑽' to '钻', '鐘' to '钟', '鏡' to '镜',
        '燈' to '灯', '煙' to '烟', '燒' to '烧', '熱' to '热', '溫' to '温', '涼' to '凉',
        '濕' to '湿', '滿' to '满', '潔' to '洁', '漸' to '渐', '淺' to '浅', '淵' to '渊',
        '漁' to '渔', '濟' to '济', '濤' to '涛', '灣' to '湾', '灘' to '滩', '靈' to '灵',
        '燦' to '灿', '爛' to '烂', '爾' to '尔', '牆' to '墙', '獲' to '获', '環' to '环',
        '瓊' to '琼', '產' to '产', '畢' to '毕', '異' to '异', '發' to '发', '盡' to '尽',
        '盤' to '盘', '盧' to '卢', '眾' to '众', '睜' to '睁', '瞞' to '瞒', '瞭' to '了',
        '碼' to '码', '禮' to '礼', '禱' to '祷', '種' to '种', '稱' to '称', '穩' to '稳',
        '窮' to '穷', '競' to '竞', '筆' to '笔', '築' to '筑', '範' to '范', '簡' to '简',
        '簫' to '箫', '簽' to '签', '籌' to '筹', '籃' to '篮', '類' to '类', '約' to '约',
        '紀' to '纪', '紙' to '纸', '級' to '级', '紛' to '纷', '細' to '细', '終' to '终',
        '組' to '组', '結' to '结', '絕' to '绝', '絡' to '络', '統' to '统', '絲' to '丝',
        '綜' to '综', '維' to '维', '綱' to '纲', '綿' to '绵', '緊' to '紧', '緒' to '绪',
        '編' to '编', '緩' to '缓', '練' to '练', '縛' to '缚', '縣' to '县', '縫' to '缝',
        '縮' to '缩', '縱' to '纵', '績' to '绩', '織' to '织', '繞' to '绕', '繪' to '绘',
        '繼' to '继', '續' to '续', '纖' to '纤', '纜' to '缆', '罰' to '罚', '罵' to '骂',
        '罷' to '罢', '義' to '义', '習' to '习', '翹' to '翘', '聯' to '联', '聰' to '聪',
        '職' to '职', '肅' to '肃', '勝' to '胜', '脫' to '脱', '腦' to '脑', '腳' to '脚',
        '臨' to '临', '舉' to '举', '興' to '兴', '艙' to '舱', '艦' to '舰', '艱' to '艰',
        '艷' to '艳', '藝' to '艺', '蘇' to '苏', '蘋' to '苹', '荊' to '荆', '莊' to '庄',
        '葉' to '叶', '著' to '着', '蔥' to '葱', '蓋' to '盖', '蓮' to '莲', '蒼' to '苍',
        '藏' to '藏', '藥' to '药', '蘭' to '兰', '處' to '处', '虛' to '虚', '虧' to '亏',
        '蟲' to '虫', '蝕' to '蚀', '蟬' to '蝉', '蠟' to '蜡', '蠻' to '蛮', '衛' to '卫',
        '衝' to '冲', '補' to '补', '製' to '制', '複' to '复', '褲' to '裤', '襲' to '袭',
        '規' to '规', '視' to '视', '親' to '亲', '覽' to '览', '觀' to '观', '觸' to '触',
        '訂' to '订', '訊' to '讯', '討' to '讨', '訓' to '训', '託' to '托', '記' to '记',
        '訪' to '访', '設' to '设', '許' to '许', '訴' to '诉', '評' to '评', '試' to '试',
        '詩' to '诗', '該' to '该', '詳' to '详', '誤' to '误', '課' to '课', '調' to '调',
        '談' to '谈', '請' to '请', '論' to '论', '諦' to '谛', '謎' to '谜', '謝' to '谢',
        '謠' to '谣', '謹' to '谨', '證' to '证', '識' to '识', '譜' to '谱', '譯' to '译',
        '議' to '议', '護' to '护', '譽' to '誉', '讀' to '读', '讚' to '赞', '豐' to '丰',
        '貝' to '贝', '貞' to '贞', '負' to '负', '財' to '财', '貢' to '贡', '貧' to '贫',
        '販' to '贩', '貪' to '贪', '貫' to '贯', '責' to '责', '買' to '买', '費' to '费',
        '貼' to '贴', '賀' to '贺', '資' to '资', '賈' to '贾', '賊' to '贼', '賓' to '宾',
        '賞' to '赏', '賢' to '贤', '賣' to '卖', '質' to '质', '賴' to '赖', '賺' to '赚',
        '賽' to '赛', '贊' to '赞', '贈' to '赠', '贏' to '赢', '贖' to '赎', '趙' to '赵',
        '趕' to '赶', '趨' to '趋', '躍' to '跃', '蹤' to '踪', '跡' to '迹', '軀' to '躯',
        '軌' to '轨', '軍' to '军', '軒' to '轩', '軟' to '软', '較' to '较', '載' to '载',
        '輔' to '辅', '輕' to '轻', '輛' to '辆', '輝' to '辉', '輩' to '辈', '輪' to '轮',
        '輯' to '辑', '輸' to '输', '轉' to '转', '轟' to '轰', '辭' to '辞', '辯' to '辩',
        '農' to '农', '運' to '运', '達' to '达', '違' to '违', '遙' to '遥', '適' to '适',
        '遲' to '迟', '遷' to '迁', '選' to '选', '遺' to '遗', '邁' to '迈', '邏' to '逻',
        '鄉' to '乡', '鄭' to '郑', '鄰' to '邻', '醫' to '医', '釋' to '释', '針' to '针',
        '釣' to '钓', '鈴' to '铃', '銷' to '销', '鎖' to '锁', '錦' to '锦', '鍵' to '键',
        '鍾' to '钟', '鎮' to '镇', '鑒' to '鉴', '閃' to '闪', '閉' to '闭', '閒' to '闲',
        '悶' to '闷', '聞' to '闻', '閣' to '阁', '閱' to '阅', '闊' to '阔', '闖' to '闯',
        '闡' to '阐', '陣' to '阵', '階' to '阶', '際' to '际', '陸' to '陆', '險' to '险',
        '隨' to '随', '隱' to '隐', '隻' to '只', '雖' to '虽', '雜' to '杂', '雞' to '鸡',
        '難' to '难', '霧' to '雾', '頂' to '顶', '項' to '项', '順' to '顺', '須' to '须',
        '預' to '预', '頑' to '顽', '頓' to '顿', '領' to '领', '頻' to '频', '顆' to '颗',
        '題' to '题', '額' to '额', '顏' to '颜', '顧' to '顾', '顯' to '显', '飄' to '飘',
        '飯' to '饭', '飲' to '饮', '飾' to '饰', '飽' to '饱', '餅' to '饼', '養' to '养',
        '餘' to '余', '館' to '馆', '駐' to '驻', '駕' to '驾', '駛' to '驶', '駝' to '驼',
        '騎' to '骑', '騙' to '骗', '騷' to '骚', '驅' to '驱', '驕' to '骄', '驗' to '验',
        '驚' to '惊', '驟' to '骤', '體' to '体', '髮' to '发', '鬆' to '松', '鬧' to '闹',
        '鬱' to '郁', '魯' to '鲁', '鮮' to '鲜', '鯨' to '鲸', '鳴' to '鸣', '鳳' to '凤',
        '鴉' to '鸦', '鴨' to '鸭', '鴻' to '鸿', '鴿' to '鸽', '鵝' to '鹅', '鶴' to '鹤',
        '鷹' to '鹰', '鹽' to '盐', '麗' to '丽', '麥' to '麦', '麵' to '面', '黃' to '黄',
        '黨' to '党', '齊' to '齐', '齋' to '斋', '齒' to '齿', '齡' to '龄', '龜' to '龟',
    )

    internal fun simplify(raw: String?): String {
        val trimmed = raw.orEmpty().trim()
        if (trimmed.isEmpty()) return ""
        val icu = ChineseScript.toSimplified(trimmed)
        if (icu != trimmed) return icu
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            sb.append(FALLBACK_TRAD_TO_SIMP[ch] ?: ch)
        }
        return sb.toString()
    }

    internal fun normalizeFull(raw: String?): String =
        simplify(raw).lowercase().replace(PUNCT_REGEX, "")

    internal fun stripDecorations(raw: String?): String {
        var s = simplify(raw)
        s = s.replace(BRACKET_PREFIX_REGEX, "")
        s = s.replace(PAREN_DECOR_REGEX, "")
        s = s.replace(TRAILING_DECOR_REGEX, "")
        return s.trim()
    }

    internal fun normalizeCoreTitle(raw: String?): String {
        val stripped = stripDecorations(raw).lowercase().replace(PUNCT_REGEX, "")
        return stripped.ifEmpty { normalizeFull(raw) }
    }

    internal fun artistTokens(raw: String?): List<String> {
        val simplified = simplify(raw)
        if (simplified.isEmpty()) return emptyList()
        return simplified
            .split(ARTIST_SPLIT_REGEX)
            .map { it.lowercase().replace(PUNCT_REGEX, "") }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    internal fun buildSearchQueries(title: String, artist: String): List<String> {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        val full = listOfNotNull(cleanTitle, cleanArtist.takeIf { it.isNotEmpty() }).joinToString(" ")
        out += full
        val simpTitle = simplify(cleanTitle)
        val simpArtist = simplify(cleanArtist)
        val simpFull = listOfNotNull(simpTitle, simpArtist.takeIf { it.isNotEmpty() }).joinToString(" ")
        if (simpFull.isNotEmpty()) out += simpFull
        val coreTitle = stripDecorations(cleanTitle)
        val primaryArtist = simplify(cleanArtist).split(ARTIST_SPLIT_REGEX).firstOrNull()?.trim().orEmpty()
        if (coreTitle.isNotEmpty() && (coreTitle != simpTitle || primaryArtist != simpArtist)) {
            out += listOfNotNull(coreTitle, primaryArtist.takeIf { it.isNotEmpty() }).joinToString(" ")
        }
        return out.toList()
    }

    private enum class ScriptFamily { CJK, LATIN, OTHER }

    private fun dominantScript(norm: String): ScriptFamily {
        var cjk = 0
        var latin = 0
        var other = 0
        for (ch in norm) {
            when {
                Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN ||
                    ch in '\u3040'..'\u30FF' ||
                    ch in '\uAC00'..'\uD7AF' -> cjk++
                ch in 'a'..'z' -> latin++
                ch.isLetter() -> other++
            }
        }
        return when {
            cjk > 0 && cjk >= latin -> ScriptFamily.CJK
            latin > 0 -> ScriptFamily.LATIN
            else -> ScriptFamily.OTHER
        }
    }

    private fun hasCjk(s: String): Boolean = s.any { ch ->
        Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN ||
            ch in '\u3040'..'\u30FF' ||
            ch in '\uAC00'..'\uD7AF'
    }

    private fun artistTokenMatches(wantTok: String, candTok: String): Boolean {
        if (wantTok.isEmpty() || candTok.isEmpty()) return false
        if (wantTok == candTok) return true
        val shorter = if (wantTok.length <= candTok.length) wantTok else candTok
        val longer = if (wantTok.length <= candTok.length) candTok else wantTok
        if (!longer.contains(shorter)) return false
        // 中文/日韩歌手名至少 2 字，英文/数字歌手名至少 4 字符才允许包含匹配，防止 "lil" 误蹭 "lilmilk"
        val minLen = if (hasCjk(shorter)) 2 else 4
        return shorter.length >= minLen
    }

    private fun evaluateArtistMatch(
        wantArtist: String,
        candArtist: String,
        candTitleNorm: String,
    ): Int {
        val wantToks = artistTokens(wantArtist)
        if (wantToks.isEmpty()) return 1 // 未提供目标歌手，不作为否决条件
        val candToks = artistTokens(candArtist)
        if (candToks.any { ct -> wantToks.any { wt -> artistTokenMatches(wt, ct) } }) {
            return 2
        }
        // YouTube Music 等平台的歌词搬运视频常把真实歌手写在标题里（如「王毅 - 可以刪了你的微信嗎」）
        if (candTitleNorm.isNotEmpty() && wantToks.any { wt ->
                val minLen = if (hasCjk(wt)) 2 else 4
                wt.length >= minLen && candTitleNorm.contains(wt)
            }
        ) {
            return 2
        }
        return if (candToks.isEmpty()) 1 else 0
    }

    private fun charOverlapRatio(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val shorter = if (a.length <= b.length) a else b
        val longerSet = (if (a.length <= b.length) b else a).toHashSet()
        var hit = 0
        for (ch in shorter) {
            if (ch in longerSet) hit++
        }
        return hit.toDouble() / shorter.length.toDouble()
    }

    /**
     * 对单条候选曲目进行相关性打分：
     * - 返回 `<= 0` 表示明确不匹配，必须拒绝；
     * - 返回正数表示可信匹配，分值越高越优先。
     */
    internal fun scoreCandidate(
        wantTitle: String,
        wantArtist: String = "",
        wantDurationMs: Long = 0L,
        candTitle: String,
        candArtist: String = "",
        candDurationMs: Long = 0L,
    ): Int {
        val wantFull = normalizeFull(wantTitle)
        val wantCore = normalizeCoreTitle(wantTitle)
        val candFull = normalizeFull(candTitle)
        val candCore = normalizeCoreTitle(candTitle)
        if (wantCore.isEmpty() || candCore.isEmpty()) return 0

        val artistMatch = evaluateArtistMatch(wantArtist, candArtist, candFull)

        val titleLevel = when {
            wantFull == candFull || wantCore == candCore -> 3
            run {
                val shorter = if (wantCore.length <= candCore.length) wantCore else candCore
                val longer = if (wantCore.length <= candCore.length) candCore else wantCore
                val minSub = if (hasCjk(shorter)) 2 else 4
                shorter.length >= minSub && longer.contains(shorter) &&
                    (shorter.length * 2 >= longer.length || candFull.contains(wantCore))
            } -> 2
            artistMatch == 2 && dominantScript(wantCore) == ScriptFamily.CJK && dominantScript(candCore) == ScriptFamily.CJK &&
                minOf(wantCore.length, candCore.length) >= 3 &&
                charOverlapRatio(wantCore, candCore) >= 0.42 -> 2
            run {
                val shorter = if (wantCore.length <= candCore.length) wantCore else candCore
                val longer = if (wantCore.length <= candCore.length) candCore else wantCore
                val minSub = if (hasCjk(shorter)) 2 else 4
                shorter.length >= minSub && longer.contains(shorter)
            } -> 1
            else -> 0
        }

        val wantIsDerived = DERIVED_VERSION_REGEX.containsMatchIn(wantTitle)
        val candIsDerived = DERIVED_VERSION_REGEX.containsMatchIn(candTitle)
        val derivedPenalty = if (!wantIsDerived && candIsDerived) 35 else 0

        val durDiff = if (wantDurationMs > 10_000L && candDurationMs > 10_000L) {
            abs(wantDurationMs - candDurationMs)
        } else {
            -1L
        }
        val durBonus = when {
            durDiff < 0L -> 0
            durDiff <= 4_000L -> 25
            durDiff <= 10_000L -> 10
            durDiff > 60_000L -> -20
            else -> 0
        }

        val accepted = when (titleLevel) {
            3 -> when {
                artistMatch >= 1 -> true
                !wantIsDerived && candIsDerived -> false
                durDiff in 0L..8_000L -> true
                wantCore.length >= 3 && (durDiff < 0L || durDiff <= 25_000L) -> true
                else -> false
            }
            2 -> when {
                artistMatch == 2 -> true
                artistMatch == 1 && !(!wantIsDerived && candIsDerived) -> true
                else -> false
            }
            1 -> artistMatch == 2 && !(!wantIsDerived && candIsDerived)
            else -> {
                // 标题无直接重合时，仅在「歌手精确命中 + 跨语种译名（如 派對學問 ↔ Partyology）」且时长未严重冲突时放行；
                // 同语种且歌名完全不同（例如同歌手的另一首歌）一律拒绝！
                artistMatch == 2 &&
                    !(!wantIsDerived && candIsDerived) &&
                    dominantScript(wantCore) != dominantScript(candCore) &&
                    (durDiff < 0L || durDiff <= 12_000L)
            }
        }
        if (!accepted) return 0

        val base = when (titleLevel) {
            3 -> 120
            2 -> 85
            1 -> 55
            else -> 35
        }
        val artistBonus = when (artistMatch) {
            2 -> 60
            1 -> 15
            else -> 0
        }
        val exactFullBonus = if (wantFull == candFull) 15 else 0
        return (base + artistBonus + exactFullBonus + durBonus - derivedPenalty).coerceAtLeast(1)
    }

    internal fun selectBestCatalogTrack(
        candidates: List<CatalogItem>,
        wantTitle: String,
        wantArtist: String = "",
        wantDurationMs: Long = 0L,
    ): CatalogItem? {
        if (wantTitle.isBlank()) return candidates.firstOrNull { it.type == "track" && it.ratingKey.isNotBlank() }
        var best: CatalogItem? = null
        var bestScore = 0
        for (item in candidates) {
            if (item.type != "track" || item.ratingKey.isBlank()) continue
            val sc = scoreCandidate(
                wantTitle = wantTitle,
                wantArtist = wantArtist,
                wantDurationMs = wantDurationMs,
                candTitle = item.title,
                candArtist = item.grandparentTitle.orEmpty(),
                candDurationMs = item.durationMs,
            )
            if (sc > bestScore) {
                bestScore = sc
                best = item
            }
        }
        return best
    }

    internal fun selectBestDiscoverTrack(
        candidates: List<DiscoverItem>,
        wantTitle: String,
        wantArtist: String = "",
        wantDurationMs: Long = 0L,
    ): DiscoverItem? {
        if (wantTitle.isBlank()) return candidates.firstOrNull()
        var best: DiscoverItem? = null
        var bestScore = 0
        for (item in candidates) {
            val sc = scoreCandidate(
                wantTitle = wantTitle,
                wantArtist = wantArtist,
                wantDurationMs = wantDurationMs,
                candTitle = item.title,
                candArtist = item.artist,
                candDurationMs = item.durationMs,
            )
            if (sc > bestScore) {
                bestScore = sc
                best = item
            }
        }
        return best
    }

    /**
     * 判断 SpotifyAppRemote 上报的另一条 track URI 是否属于同一首歌的跨区重链（Track Relinking）：
     * 若未指定预期歌名则放行；否则必须通过相关性校验，防止冷启动或残留旧曲目劫持 `targetTrackUri`。
     */
    internal fun isLikelyTrackRelink(
        expectedTitle: String,
        expectedArtist: String,
        reportedTitle: String,
        reportedArtist: String,
    ): Boolean {
        if (expectedTitle.isBlank()) return true
        if (reportedTitle.isBlank()) return false
        return scoreCandidate(
            wantTitle = expectedTitle,
            wantArtist = expectedArtist,
            candTitle = reportedTitle,
            candArtist = reportedArtist,
        ) > 0
    }
}

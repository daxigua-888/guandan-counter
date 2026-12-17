package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * 🔴 11-30 用户定稿：出牌区点数模板改「与起手牌完全同款口径」。
 *   13 点数模板仍来自 assets/play_tpl_13_rgba.bin（由出牌区 54 张原始 44x92 整牌模板
 *   按同点数 4 花色逐像素平均派生），但在加载后按起手 rankTpl 口径再加工：
 *     去浅灰底置白 + 墨迹染单一纯红 [0.786,0.278,0.272]（灰度<0.70），不左移。
 *   因此不再有 rankBlack 深灰分支：黑红一律用同一套纯红点数模板，花色只负责定族。
 *   花色模板 = 花色区 44x34，同花色 13 点数 RGB 平均（彩色，与起手 suitTplGlobal 同款）。
 *   识别 = 颜色距离 subDist：双方均值>=0.92 的白像素跳过，其余三通道|差|均值。
 *   置信门槛与起手一致：bestD<0.32 且 margin>=0.004，拒识返回 null（宁可不认不能认错）。
 *   王/逢人配/级牌由上游分支拦截，不走这里。
 */
object Play13Recognizer {
    const val PW = 44
    const val PH = 56
    const val SW = 44
    const val SH = 34
    const val WHITE = 0.92f

    // 🔴 11-30 起手同款「去底染红」：与 Tpl54Recognizer.WHITERED_* 逐值一致。
    private const val WHITERED_INK_TH = 0.70f
    private val WHITERED_RED = floatArrayOf(0.786f, 0.278f, 0.272f)
    /** 与起手 RANK_CONF_* 同值：点数最小距上限 + 次小-最小 margin 下限。 */
    private const val RANK_CONF_MAX_D = 0.32f
    private const val RANK_CONF_MIN_MARGIN = 0.004f

    /**
     * rank: 13 点数模板（已按起手口径去底染纯红，不分黑红）；suit: 4 彩色花色模板；
     * suitShape: S/C 尖头二值模板（40×40，来自 hand54/suit4），仅黑族复核用。
     * 🔴 11-30 方案C：jokerDw/jokerXw = 出牌区王整牌 94×124 RGBA 模板（play_tpl_jokers.bin），
     *   替代旧白底投影 bh/bw/颜色判据；固定槽位整牌比对，真王召回15/15、零误报。
     * 🔴 11-30 09:49 用户令「切左边1/3或像普通牌切一块比对，可能4王一起出/三带二」：
     *   加 jokerDwL44/jokerXwL44 = 王左44角标带 44×124（play_tpl_jokers_l44.bin）。
     *   多王叠放/王混普通牌时整牌94宽对不上（看到的是两牌拼接），逐格左44每格切一张王
     *   露出的左43px角标，天然逐张认出。全库50016普通牌格位最小d=0.128、TH0.10零误报。
     */
    data class Proto(
        val rank: Map<String, FloatArray>,
        val suit: Map<String, FloatArray>,
        val suitShape: Map<String, BooleanArray>,
        val jokerDw: FloatArray? = null,
        val jokerXw: FloatArray? = null,
        val jokerDwL44: FloatArray? = null,
        val jokerXwL44: FloatArray? = null
    )

    /** assets/play_tpl_13_rgba.bin，格式 GD1B（见 gd_play13_rgba_export.py）。 */
    fun load(ctx: Context): Proto? {
        val b = try {
            ctx.assets.open("play_tpl_13_rgba.bin").use { it.readBytes() }
        } catch (e: Exception) { return null }
        if (b.size < 8 || String(b, 0, 4, Charsets.US_ASCII) != "GD1B") return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(4)
        val nr = bb.short.toInt() and 0xffff
        val ns = bb.short.toInt() and 0xffff
        fun readCls(n: Int): Pair<String, FloatArray> {
            val nl = bb.get().toInt() and 0xff
            val name = String(b, bb.position(), nl, Charsets.UTF_8); bb.position(bb.position() + nl)
            val f = FloatArray(n)
            for (i in f.indices) f[i] = bb.float
            return name to f
        }
        val rankRaw = LinkedHashMap<String, FloatArray>()
        repeat(nr) { val (k, v) = readCls(PW * PH * 3); rankRaw[k] = v }
        val suit = LinkedHashMap<String, FloatArray>()
        repeat(ns) { val (k, v) = readCls(SW * SH * 3); suit[k] = v }
        // 🔴 11-30 用户定稿：点数模板按起手 Tpl54Recognizer 同口径「去底置白+墨迹染纯红」。
        //   灰度<0.70 染单一纯红，其余（含浅灰牌面底）一律置白；不左移。
        //   精确复刻离线 gd_play_whitered_ab.py::whitered（A/B 620格：黑族 margin 0.028→0.076）。
        val rank = LinkedHashMap<String, FloatArray>(rankRaw.size)
        for ((k, v) in rankRaw) rank[k] = whitered(v)
        // 🔴 11-28 S/C 尖头二值模板：hand54/suit4/{S,C}.png，40×40，灰度>100。
        val suitShape = HashMap<String, BooleanArray>(2)
        for (k in listOf("S", "C")) {
            try {
                val bmp = BitmapFactory.decodeStream(ctx.assets.open("hand54/suit4/$k.png")) ?: continue
                val px = IntArray(SYM_SIG * SYM_SIG)
                bmp.getPixels(px, 0, SYM_SIG, 0, 0, SYM_SIG, SYM_SIG)
                suitShape[k] = BooleanArray(SYM_SIG * SYM_SIG) { i -> (px[i] and 0xFF) > 100 }
                bmp.recycle()
            } catch (e: Exception) { /* 载入失败则该族不做尖头复核，退回彩色花色判据 */ }
        }
        // 🔴 11-30 方案C：王整牌模板 play_tpl_jokers.bin (GD1B, nr=2 dw/xw, 94×124)。
        //   与点数模板同一张 Proto 携带，避免改 scanFrame 签名/4处调用点。加载失败则 joker*=null，
        //   detectJokerCards 自动回退旧白底投影链路（宁可漏、绝不认错）。
        var jDw: FloatArray? = null
        var jXw: FloatArray? = null
        try {
            val jb = ctx.assets.open("play_tpl_jokers.bin").use { it.readBytes() }
            if (jb.size >= 8 && String(jb, 0, 4, Charsets.US_ASCII) == "GD1B") {
                val jbb = ByteBuffer.wrap(jb).order(ByteOrder.LITTLE_ENDIAN)
                jbb.position(4)
                val jnr = jbb.short.toInt() and 0xffff
                val jns = jbb.short.toInt() and 0xffff
                val jmap = LinkedHashMap<String, FloatArray>()
                fun jRead(n: Int): Pair<String, FloatArray> {
                    val nl = jbb.get().toInt() and 0xff
                    val name = String(jb, jbb.position(), nl, Charsets.UTF_8); jbb.position(jbb.position() + nl)
                    val f = FloatArray(n); for (i in f.indices) f[i] = jbb.float
                    return name to f
                }
                repeat(jnr) { val (k, v) = jRead(JW * JH * 3); jmap[k] = v }
                repeat(jns) { val (k, v) = jRead(JW * JH * 3); jmap[k] = v }
                jDw = jmap["dw"]; jXw = jmap["xw"]
            }
        } catch (e: Exception) { /* 王模板缺失 → 回退旧链路 */ }
        // 🔴 11-30 09:49：王左44角标带模板 play_tpl_jokers_l44.bin (GD1B, nr=2 dw/xw, 44×124)。
        //   多王叠放/王混普通牌逐格比对用。加载失败则该链路跳过（宁可漏、绝不认错）。
        var jDw44: FloatArray? = null
        var jXw44: FloatArray? = null
        try {
            val lb = ctx.assets.open("play_tpl_jokers_l44.bin").use { it.readBytes() }
            if (lb.size >= 8 && String(lb, 0, 4, Charsets.US_ASCII) == "GD1B") {
                val lbb = ByteBuffer.wrap(lb).order(ByteOrder.LITTLE_ENDIAN)
                lbb.position(4)
                val lnr = lbb.short.toInt() and 0xffff
                val lns = lbb.short.toInt() and 0xffff
                val lmap = LinkedHashMap<String, FloatArray>()
                fun lRead(n: Int): Pair<String, FloatArray> {
                    val nl = lbb.get().toInt() and 0xff
                    val name = String(lb, lbb.position(), nl, Charsets.UTF_8); lbb.position(lbb.position() + nl)
                    val f = FloatArray(n); for (i in f.indices) f[i] = lbb.float
                    return name to f
                }
                repeat(lnr) { val (k, v) = lRead(JW44 * JH44 * 3); lmap[k] = v }
                repeat(lns) { val (k, v) = lRead(JW44 * JH44 * 3); lmap[k] = v }
                jDw44 = lmap["dw"]; jXw44 = lmap["xw"]
            }
        } catch (e: Exception) { /* 左44王模板缺失 → 逐格王比对跳过 */ }
        return Proto(rank, suit, suitShape, jDw, jXw, jDw44, jXw44)
    }

    /** 🔴 11-30 方案C：王整牌模板窗口 94×124（2400基准，与导出脚本 gd_joker_tpl_export.py 一致）。 */
    const val JW = 94
    const val JH = 124
    /** 🔴 11-30 09:49：王左44角标带窗口 44×124（多王叠放逐格比对，与 gd_joker_l44_export.py 一致）。 */
    const val JW44 = 44
    const val JH44 = 124
    /** 王整牌比对命中阈值：真王 d≈0.01~0.085、非王不命中；0.10 留足裕度。 */
    const val JOKER_TH = 0.10f

    private const val SYM_SIG = 40

    /** 🔴 11-30 起手同款去底染红：g<0.70 染纯红，其余（含浅灰底）置白。 */
    private fun whitered(t: FloatArray): FloatArray {
        val o = FloatArray(t.size) { 1f }
        var i = 0
        while (i < t.size) {
            if ((t[i] + t[i + 1] + t[i + 2]) / 3f < WHITERED_INK_TH) {
                o[i] = WHITERED_RED[0]; o[i + 1] = WHITERED_RED[1]; o[i + 2] = WHITERED_RED[2]
            }
            i += 3
        }
        return o
    }

    /** 与起手 rankConfident 同门槛：点数可信才扣，否则宁可不认。 */
    fun rankConfident(bestD: Float, margin: Float): Boolean =
        bestD < RANK_CONF_MAX_D && margin >= RANK_CONF_MIN_MARGIN

    /** packed RGB IntArray(srcW*srcH) → 归一化 RGB FloatArray(w*h*3，交错)，BILINEAR 缩放。 */
    fun rgbFeat(px: IntArray, srcW: Int, srcH: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h * 3)
        for (j in 0 until h) {
            val sy = (j + 0.5f) * srcH / h - 0.5f
            val iy0 = floor(sy).toInt(); val fy = sy - iy0
            val y0 = (iy0.coerceIn(0, srcH - 1)); val y1 = ((iy0 + 1).coerceIn(0, srcH - 1))
            for (i in 0 until w) {
                val sx = (i + 0.5f) * srcW / w - 0.5f
                val ix0 = floor(sx).toInt(); val fx = sx - ix0
                val x0 = ix0.coerceIn(0, srcW - 1); val x1 = (ix0 + 1).coerceIn(0, srcW - 1)
                val p00 = px[y0 * srcW + x0]; val p10 = px[y0 * srcW + x1]
                val p01 = px[y1 * srcW + x0]; val p11 = px[y1 * srcW + x1]
                for (c in 0..2) {
                    val sh = 16 - 8 * c
                    val a = ((p00 shr sh) and 0xff).toFloat()
                    val bb = ((p10 shr sh) and 0xff).toFloat()
                    val cc = ((p01 shr sh) and 0xff).toFloat()
                    val dd = ((p11 shr sh) and 0xff).toFloat()
                    out[(j * w + i) * 3 + c] = (a * (1 - fx) * (1 - fy) + bb * fx * (1 - fy) +
                            cc * (1 - fx) * fy + dd * fx * fy) / 255f
                }
            }
        }
        return out
    }

    /** 颜色距离：双方均值>=WHITE 的白像素跳过，其余三通道|差|均值。 */
    fun subDist(f: FloatArray, t: FloatArray): Float {
        var sum = 0f; var n = 0
        var i = 0
        while (i < f.size) {
            val am = (f[i] + f[i + 1] + f[i + 2]) / 3f
            val bm = (t[i] + t[i + 1] + t[i + 2]) / 3f
            if (am >= WHITE && bm >= WHITE) { i += 3; continue }
            sum += (kotlin.math.abs(f[i] - t[i]) + kotlin.math.abs(f[i + 1] - t[i + 1]) +
                    kotlin.math.abs(f[i + 2] - t[i + 2])) / 3f
            n++
            i += 3
        }
        return if (n == 0) 0f else sum / n
    }

    /**
     * 🔴 11-30 方案C：在固定槽位 (x0,y0) 切 94×124 整牌窗口，与 dw/xw 整牌模板比对。
     * @return Triple(key, dist, 次近距离)；key="dw"/"xw"/null（null=两个模板都超阈值）。
     *   模板缺失返回 null。窗口越界返回 null。
     */
    fun matchJokerAt(frame: Bitmap, x0: Int, y0: Int, p: Proto): Triple<String?, Float, Float>? {
        val jd = p.jokerDw ?: return null
        val jx = p.jokerXw ?: return null
        if (x0 < 0 || y0 < 0 || x0 + JW > frame.width || y0 + JH > frame.height) return null
        val px = IntArray(JW * JH)
        frame.getPixels(px, 0, JW, x0, y0, JW, JH)
        val f = rgbFeat(px, JW, JH, JW, JH)
        val dd = subDist(f, jd)
        val dx = subDist(f, jx)
        val key = when {
            dd < JOKER_TH && dd <= dx -> "dw"
            dx < JOKER_TH && dx < dd -> "xw"
            else -> null
        }
        return Triple(key, if (key == "xw") dx else dd, kotlin.math.max(dd, dx))
    }

    /**
     * 🔴 11-30 09:49：在格位 (x0,y0) 切 44×124 左角标带窗口，与 dw/xw 左44模板比对。
     *   用于多王叠放/王混普通牌——整牌94宽对不上时，每张牌只露左边≈43px（含JOKER字母）。
     * @return "dw"/"xw"/null（null=两个模板都超阈值或模板缺失）。y0=王牌顶（对家200/上363/下363）。
     */
    fun matchJokerL44At(frame: Bitmap, x0: Int, y0: Int, p: Proto): String? {
        val jd = p.jokerDwL44 ?: return null
        val jx = p.jokerXwL44 ?: return null
        if (x0 < 0 || y0 < 0 || x0 + JW44 > frame.width || y0 + JH44 > frame.height) return null
        val px = IntArray(JW44 * JH44)
        frame.getPixels(px, 0, JW44, x0, y0, JW44, JH44)
        val f = rgbFeat(px, JW44, JH44, JW44, JH44)
        val dd = subDist(f, jd)
        val dx = subDist(f, jx)
        return when {
            dd < JOKER_TH && dd <= dx -> "dw"
            dx < JOKER_TH && dx < dd -> "xw"
            else -> null
        }
    }

    /**
     * 🔴 12-01 14:35 用户令「左44辨认王放到原来单张王前边」：左44升级为 ±8 搜 x 口径。
     *   固定 cx0 切左44 只有 7/16 召回（对家偏-3px/下家偏+5px/上家小王偏+1px）；
     *   逐格 ±8 搜 x 后 16/16 全过，单张普通牌 21 样本最小 d=0.164>TH0.10 零误报。
     * @return Pair(key, bestX) —— key="dw"/"xw"，bestX=命中时的最优左缘；null=没认出。
     */
    fun matchJokerL44Search(frame: Bitmap, x0: Int, y0: Int, p: Proto,
                            span: Int = 8): Pair<String, Int>? {
        val jd = p.jokerDwL44 ?: return null
        val jx = p.jokerXwL44 ?: return null
        var bestKey: String? = null
        var bestD = Float.MAX_VALUE
        var bestX = x0
        for (dx in -span..span) {
            val x = x0 + dx
            if (x < 0 || y0 < 0 || x + JW44 > frame.width || y0 + JH44 > frame.height) continue
            val px = IntArray(JW44 * JH44)
            frame.getPixels(px, 0, JW44, x, y0, JW44, JH44)
            val f = rgbFeat(px, JW44, JH44, JW44, JH44)
            val dd = subDist(f, jd)
            val dxw = subDist(f, jx)
            val k = when {
                dd < JOKER_TH && dd <= dxw -> "dw"
                dxw < JOKER_TH && dxw < dd -> "xw"
                else -> null
            }
            if (k != null) {
                val d = if (k == "xw") dxw else dd
                if (d < bestD) { bestD = d; bestKey = k; bestX = x }
            }
        }
        return bestKey?.let { it to bestX }
    }

    fun classifyRank(f: FloatArray, p: Proto): Pair<String, Float> {
        var best = ""; var bd = Float.MAX_VALUE
        for ((k, t) in p.rank) { val d = subDist(f, t); if (d < bd) { bd = d; best = k } }
        return best to bd
    }

    fun classifySuit(f: FloatArray, p: Proto): Pair<String, Float> {
        var best = "?"; var bd = Float.MAX_VALUE
        for ((k, t) in p.suit) { val d = subDist(f, t); if (d < bd) { bd = d; best = k } }
        return best to bd
    }

    /** 用指定点数模板集判点数（11-30 起手口径：黑红共用同一套纯红 rank）。 */
    fun classifyRankFrom(f: FloatArray, rankMap: Map<String, FloatArray>): Pair<String, Float> {
        var best = ""; var bd = Float.MAX_VALUE
        for ((k, t) in rankMap) { val d = subDist(f, t); if (d < bd) { bd = d; best = k } }
        return best to bd
    }

    /** 与起手 recognizeSplitDetailed 同款：返回 (点数, 最小距, 次小-最小 margin)。 */
    fun classifyRankDetailed(f: FloatArray, rankMap: Map<String, FloatArray>): Triple<String, Float, Float> {
        var best = ""; var bd = Float.MAX_VALUE; var second = Float.MAX_VALUE
        for ((k, t) in rankMap) {
            val d = subDist(f, t)
            if (d < bd) { second = bd; bd = d; best = k }
            else if (d < second) { second = d }
        }
        return Triple(best, bd, second - bd)
    }

    /**
     * 🔴 11-28 3/8 二次判据：整点数模板下真机细笔画 3 与粗实心模板 3/8 距离并列
     *   （实测 f137 黑桃3：全模板 d3=0.229 / d8=0.231，险被判 8）。
     *   字形差异集中在点数区左半：3 左侧开口、8 左侧闭合；上半/右半反而 3 像 8。
     *   故只用左半列 (x 0..PW/2, y 全场) 算 subDist，仅在 "3" / "8" 两者间重判。
     *   离线 A/B：左半下真3 d3=0.218/d8=0.265、真8 d8 明显更小，12/13 格零误伤。
     */
    fun subDistLeft(f: FloatArray, t: FloatArray): Float {
        var sum = 0f; var n = 0
        for (y in 0 until PH) {
            for (x in 0 until PW / 2) {
                val i = (y * PW + x) * 3
                val am = (f[i] + f[i + 1] + f[i + 2]) / 3f
                val bm = (t[i] + t[i + 1] + t[i + 2]) / 3f
                if (am >= WHITE && bm >= WHITE) continue
                sum += (kotlin.math.abs(f[i] - t[i]) + kotlin.math.abs(f[i + 1] - t[i + 1]) +
                        kotlin.math.abs(f[i + 2] - t[i + 2])) / 3f
                n++
            }
        }
        return if (n == 0) 0f else sum / n
    }

    /** 只在 3/8 间用左半特征重判，返回 '3'/'8'；模板缺失返回 null（维持原判）。 */
    fun classify38Half(f: FloatArray, rankMap: Map<String, FloatArray>): String? {
        val t3 = rankMap["3"] ?: return null
        val t8 = rankMap["8"] ?: return null
        val d3 = subDistLeft(f, t3)
        val d8 = subDistLeft(f, t8)
        return if (d3 < d8) "3" else "8"
    }

    /**
     * 🔴 11-28 黑族尖头汉明复核（离线 shape_sc）：花色区特征 fs(SW×SH RGBA) 的红色/暗色像素
     * 占比定族 → 该族掩码 bbox → 双线性缩放到 40×40 二值 → 与 suitShape 的 S/C 模板汉明，取最小。
     * 只在彩色花色已判 S 或 C 时调用；返回 'S'/'C'，无法判定返回 null（维持原判）。
     */
    fun shapeSc(fs: FloatArray, suitShape: Map<String, BooleanArray>): Char? {
        if (suitShape.size < 2) return null
        // fs 布局: 交错 RGB，共 SW*SH 像素。与离线 shape_sc：红像素 r>0.47 & r-g>0.18 & r-b>0.18；
        // 暗像素 r<0.43 & g<0.43 & b<0.43。
        var nr = 0; var nd = 0
        for (i in 0 until SW * SH) {
            val r = fs[i * 3]; val g = fs[i * 3 + 1]; val b = fs[i * 3 + 2]
            if (r > 0.47f && r - g > 0.18f && r - b > 0.18f) nr++
            if (r < 0.43f && g < 0.43f && b < 0.43f) nd++
        }
        val famRed = nr > nd
        val mask = BooleanArray(SW * SH)
        for (i in 0 until SW * SH) {
            val r = fs[i * 3]; val g = fs[i * 3 + 1]; val b = fs[i * 3 + 2]
            mask[i] = if (famRed) (r > 0.47f && r - g > 0.18f && r - b > 0.18f)
                      else (r < 0.43f && g < 0.43f && b < 0.43f)
        }
        var y0 = SH; var y1 = -1; var x0 = SW; var x1 = -1; var cnt = 0
        for (yy in 0 until SH) for (xx in 0 until SW) {
            if (!mask[yy * SW + xx]) continue
            cnt++
            if (yy < y0) y0 = yy; if (yy > y1) y1 = yy
            if (xx < x0) x0 = xx; if (xx > x1) x1 = xx
        }
        if (cnt < 15 || y1 - y0 < 3 || x1 - x0 < 3) return null
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        val bin = IntArray(bw * bh)
        for (yy in 0 until bh) for (xx in 0 until bw)
            bin[yy * bw + xx] = if (mask[(y0 + yy) * SW + (x0 + xx)]) Color.WHITE else Color.BLACK
        val small = Bitmap.createBitmap(bin, bw, bh, Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(small, SYM_SIG, SYM_SIG, true)
        val px = IntArray(SYM_SIG * SYM_SIG)
        scaled.getPixels(px, 0, SYM_SIG, 0, 0, SYM_SIG, SYM_SIG)
        small.recycle(); scaled.recycle()
        val sig = BooleanArray(SYM_SIG * SYM_SIG) { i -> (px[i] and 0xFF) > 100 }
        var best = '?'; var bd = Float.MAX_VALUE
        for (k in listOf('S', 'C')) {
            val t = suitShape[k.toString()] ?: continue
            var d = 0
            for (i in sig.indices) if (sig[i] != t[i]) d++
            val dd = d.toFloat() / sig.size
            if (dd < bd) { bd = dd; best = k }
        }
        return if (best == 'S' || best == 'C') best else null
    }
}

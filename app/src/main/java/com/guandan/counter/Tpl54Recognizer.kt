package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlin.math.abs

/**
 * 🔴 54 整图模板识别器（2026-11-26 接入真机起手链路）。
 *
 * 为什么必须有它：旧链路 HandGridRecognizer 用 rank16 二值点数模板（只有数字笔画、
 * 无花色白边），真机 RGBA_8888 帧上 6/8 笔画被二值阈值吃掉 ⇒ 系统性误认成 3
 * （真机 20261126_174347 账本 3扣7张、6/8扣0；同一批保存的 JPEG 帧离线识别却基本正确）。
 * 用户定稿「起手必须用54模板」＝用完整彩色牌（点数+花色+白边）整图做颜色距离匹配，
 * 与离线 run_all_sessions_hand54.py / verify_tpl54_history.py 完全同源。
 *
 * 口径（与离线逐像素一致）：
 *  · 模板 assets/hand54/tpl54/{code}.png，54 张，102×80 RGB；
 *  · crop=(cx-56, y-10, cx+46, y+70) = 102×80（2400 基准，sx/sy 缩放）；
 *  · 缩放 51×40 双线性，RGB/255 归一化；
 *  · 距离 = 仅在 (a.mean<0.92 | b.mean<0.92) 的非白像素上算 |a-b| 三通道均值；
 *  · 取最小距离模板 → code（如 3H）→ 点数 3 + 花色 H。
 */
object Tpl54Recognizer {
    private const val TAG = "GdTpl54"
    const val SIZE_W = 51
    const val SIZE_H = 40
    const val NPX = SIZE_W * SIZE_H
    const val WHITE_MEAN = 0.92f

    // 🔴 11-28 起手点数模板「去底染红」常量（复刻出牌区单一纯红口径，离线 gd_hand_whitered_tpl.py）。
    private const val WHITERED_INK_TH = 0.70f
    private const val WHITERED_RED_R = 0.786f
    private const val WHITERED_RED_G = 0.278f
    private const val WHITERED_RED_B = 0.272f

    // crop 窗口（2400 基准）
    // 🔴 11-27：-56 → -58。真机裁图 x 起点偏右1~2px，把 8/9 字形推过 8/3 字形临界，
    //   起手点数归错（8/9→3）的真因。离线全量 A/B：-58 起手27张点数全对。
    private const val CX0 = -58f
    private const val CY0 = -10f
    private const val CX1 = 46f
    private const val CY1 = 70f

    // 🔴 11-27 花色符号区二值判据（黑桃♠/梅花♣都是黑色，整图颜色距离只差0.03，分不开）。
    //   与历史 gd_tpl54_engine4.py 同口径：在 102×80 裁图的符号区 [y16:64, x50:98] 取
    //   灰度<0.60 的二值图，同点数内算汉明距离；hd 差≥0.018 用符号判，否则整图 dist 兜底。
    //   离线全量：这套融合在起手27张上点数+花色 27/27 全对。
    private const val SUIT_X0 = 50
    private const val SUIT_X1 = 98
    private const val SUIT_Y0 = 16
    private const val SUIT_Y1 = 64
    private const val SUIT_BIN_TH = 0.60f
    private const val SUIT_GAP_TH = 0.018f
    private const val SUIT_SRC_W = 102
    private const val SUIT_SRC_H = 80

    val POINTS: List<String> = listOf("2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K", "A")
    val SUITS: List<String> = listOf("H", "D", "S", "C")
    val CODES: List<String> = POINTS.flatMap { p -> SUITS.map { s -> p + s } } + listOf("xw", "dw")

    // 🔴 11-27 双区识别（用户定稿：13点数二值模板 + 4花色二值模板，分区判）。
    //   离线两局人工真值 52/54（当前整图54仅46/54），点数两局54/54全对。
    //   点数区 = 51×40 特征 x[0:25] y[0:40]（原图左半）；花色区 = x[25:49] y[8:32]（符号区）。
    //   二值 = 灰度<0.60；点数模板 = 同点数4花色二值取多数(>=2/4)；花色模板 = 同花色13点数取多数(>=7/13)。
    private const val PX0 = 0
    private const val PX1 = 25
    private const val PY0 = 0
    private const val PY1 = 40
    /** 🔴 12-01 竖切复核宽度：点数区左半 x[0:13]。3/8 字形差异集中在左半，
     *  全区 margin 塌陷时用它拉开；全库6局60张不置信张实测零翻点。 */
    private const val HALF_X = 13
    private const val SX0 = 25
    private const val SX1 = 49
    private const val SY0 = 8
    private const val SY1 = 32
    private const val SPLIT_BIN = 0.60f

    /** 每张模板 = 51*40*3 归一化 RGB，顺序 R,G,B 交错。 */
    private var templates: Map<String, FloatArray>? = null
    /** 🔴 11-27 RGBA 彩色模板取代二值多数模板：13 点数模板 = 同点数4花色 RGB 逐像素平均。
     *  二值版 x=0 列被红桃/方块牌框投票写入假黑边(4/5/A 中招)，把 5/3 margin 从 0.052 压到
     *  0.010，真机 Skia BILINEAR 与 PIL BILINEAR 亚像素差即把边界牌 5 翻成 3 ⇒ 账本 3=3/5=0。
     *  RGBA 彩色模板无阈值、无假边线，两核实测 margin≈0.022 都判 5。 */
    private var rankTpl: Map<String, FloatArray>? = null
    /** 🔴 11-27 RGBA 彩色模板：4 花色模板 = 同花色13点数 RGB 逐像素平均。 */
    private var suitTplGlobal: Map<String, FloatArray>? = null
    /** 花色符号区二值模板：code → (y16:64,x50:98) 灰度<0.60 的 boolean（仅黑牌 S/C 用到）。 */
    private var suitTpl54: Map<String, BooleanArray>? = null

    fun load(ctx: Context): Map<String, FloatArray> {
        templates?.let { return it }
        val out = HashMap<String, FloatArray>(CODES.size)
        var loaded = 0
        for (code in CODES) {
            try {
                val bmp = BitmapFactory.decodeStream(ctx.assets.open("hand54/tpl54/$code.png"))
                    ?: continue
                out[code] = feat(bmp)
                loaded++
                bmp.recycle()
            } catch (e: Exception) {
                Log.w(TAG, "模板 $code 载入失败 ${e.message}")
            }
        }
        Log.d(TAG, "54模板载入 $loaded/${CODES.size}")
        templates = out
        // 同步载入黑牌(S/C)的花色符号区二值模板
        val sout = HashMap<String, BooleanArray>(26)
        for (code in CODES) {
            if (!code.endsWith('S') && !code.endsWith('C')) continue
            val bmp = BitmapFactory.decodeStream(ctx.assets.open("hand54/tpl54/$code.png"))
                ?: continue
            suitBinaryOf(bmp)?.let { sout[code] = it }
            bmp.recycle()
        }
        suitTpl54 = sout
        Log.d(TAG, "花色符号区二值模板载入 ${sout.size}/26")
        // 🔴 11-27 RGBA 彩色双区模板：从已载入的54整图 RGB 特征派生（逐像素平均，不二值投票）。
        //   点数区 = 同点数4花色 RGB 平均；花色区 = 同花色13点数 RGB 平均。
        //   无灰度阈值 ⇒ 不会把牌框二值化成假黑边；识别用 dist() 颜色距离（白像素跳过）。
        val rankOut = HashMap<String, FloatArray>(13)
        for (p in POINTS) {
            val acc = FloatArray((PX1 - PX0) * (PY1 - PY0) * 3)
            var n = 0
            for (s in SUITS) {
                val f = out[p + s] ?: continue
                var k = 0
                for (yy in PY0 until PY1) for (xx in PX0 until PX1) {
                    val i = (yy * SIZE_W + xx) * 3
                    acc[k++] += f[i]; acc[k++] += f[i + 1]; acc[k++] += f[i + 2]
                }
                n++
            }
            if (n > 0) for (k in acc.indices) acc[k] = acc[k] / n.toFloat()
            // 🔴 11-28 15:3x 用户定稿：起手点数模板改成出牌区口径——去浅灰底(置白)+墨迹染单一纯红，
            //   且「不左移」。精确复刻离线 gd_hand_whitered_tpl.py::whitered：
            //   对4花色平均后的点数区逐像素求灰度 g=(r+g+b)/3；g<0.70 染纯红[0.786,0.278,0.272]，
            //   其余（含浅灰牌面底）一律置白[1,1,1]。替代此前「3左移2px」方案——后者治了偏左真8
            //   却坑了偏右真3（143639 4张真3全错）。新口径 143639 27/27全对(含4真3+3真8)，
            //   ink_th 0.60~0.80 全稳、屏蔽假边列仍27/27。仅改点数区 rankTpl；花色区/整图/王/
            //   符号二值模板一律不动（花色走独立 suitTplGlobal/suitTpl54 链路，不受影响）。
            var k = 0
            while (k < acc.size) {
                val g = (acc[k] + acc[k + 1] + acc[k + 2]) / 3f
                if (g < WHITERED_INK_TH) {
                    acc[k] = WHITERED_RED_R; acc[k + 1] = WHITERED_RED_G; acc[k + 2] = WHITERED_RED_B
                } else {
                    acc[k] = 1f; acc[k + 1] = 1f; acc[k + 2] = 1f
                }
                k += 3
            }
            rankOut[p] = acc
        }
        rankTpl = rankOut
        val suitOut = HashMap<String, FloatArray>(4)
        for (s in SUITS) {
            val acc = FloatArray((SX1 - SX0) * (SY1 - SY0) * 3)
            var n = 0
            for (p in POINTS) {
                val f = out[p + s] ?: continue
                var k = 0
                for (yy in SY0 until SY1) for (xx in SX0 until SX1) {
                    val i = (yy * SIZE_W + xx) * 3
                    acc[k++] += f[i]; acc[k++] += f[i + 1]; acc[k++] += f[i + 2]
                }
                n++
            }
            if (n > 0) for (k in acc.indices) acc[k] = acc[k] / n.toFloat()
            suitOut[s] = acc
        }
        suitTplGlobal = suitOut
        Log.d(TAG, "RGBA双区模板派生 点数${rankOut.size}/13 花色${suitOut.size}/4")
        return out
    }

    /**
     * 🔴 11-28 点数模板整体左移 dx 像素（dx>0=内容左移），右侧补白 [1,1,1]。
     * 精确复刻离线 gd_hand_tpl3_shift2_official.py::shift_tpl：
     *   out[:, :w-dx, :] = t[:, dx:, :]；其余列 = np.ones_like(t)。
     * t 为点数区紧凑 FloatArray，布局 k=((yy-PY0)*w+(xx-PX0))*3+c，w=PX1-PX0。
     */
    private fun shiftRankLeft(t: FloatArray, dx: Int): FloatArray {
        val w = PX1 - PX0
        val h = PY1 - PY0
        val out = FloatArray(t.size) { 1f }  // 先全白，右侧自然补白
        for (yy in 0 until h) {
            for (xx in 0 until w - dx) {
                val di = (yy * w + xx) * 3
                val si = (yy * w + xx + dx) * 3
                out[di] = t[si]; out[di + 1] = t[si + 1]; out[di + 2] = t[si + 2]
            }
        }
        return out
    }

    /** 51×40 归一化RGB特征 → 指定矩形区灰度<0.60 的二值 bool。 */
    private fun binarize(f: FloatArray, x0: Int, x1: Int, y0: Int, y1: Int): BooleanArray {
        val out = BooleanArray((x1 - x0) * (y1 - y0))
        var k = 0
        for (yy in y0 until y1) {
            for (xx in x0 until x1) {
                val i = yy * SIZE_W + xx
                val g = (f[i * 3] + f[i * 3 + 1] + f[i * 3 + 2]) / 3f
                out[k++] = g < SPLIT_BIN
            }
        }
        return out
    }

    /** 102×80 裁图 → 花色符号区 [y16:64,x50:98] 灰度归一化<0.60 的二值 bool。 */
    private fun suitBinaryOf(bmp: Bitmap): BooleanArray? {
        val s = if (bmp.width == SUIT_SRC_W && bmp.height == SUIT_SRC_H)
            bmp else Bitmap.createScaledBitmap(bmp, SUIT_SRC_W, SUIT_SRC_H, true)
        val px = IntArray(SUIT_SRC_W * SUIT_SRC_H)
        s.getPixels(px, 0, SUIT_SRC_W, 0, 0, SUIT_SRC_W, SUIT_SRC_H)
        if (s !== bmp) s.recycle()
        val out = BooleanArray((SUIT_Y1 - SUIT_Y0) * (SUIT_X1 - SUIT_X0))
        var k = 0
        for (yy in SUIT_Y0 until SUIT_Y1) {
            for (xx in SUIT_X0 until SUIT_X1) {
                val c = px[yy * SUIT_SRC_W + xx]
                val mean = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / (3f * 255f)
                out[k++] = mean < SUIT_BIN_TH
            }
        }
        return out
    }

    /** 待识别 slot 的花色符号区二值特征（从原始帧 crop 102×80 再取符号区）。 */
    fun slotSuitBinary(frame: Bitmap, cx: Int, y: Int, sx: Float, sy: Float): BooleanArray? {
        val x0 = (cx + CX0 * sx).toInt()
        val x1 = (cx + CX1 * sx).toInt()
        val y0 = (y + CY0 * sy).toInt()
        val y1 = (y + CY1 * sy).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4 || x0 < 0 || y0 < 0 || x1 > frame.width || y1 > frame.height)
            return null
        val crop = Bitmap.createBitmap(frame, x0, y0, w, h)
        val f = suitBinaryOf(crop)
        crop.recycle()
        return f
    }

    private fun hamming(a: BooleanArray, b: BooleanArray): Float {
        var d = 0
        for (i in a.indices) if (a[i] != b[i]) d++
        return d.toFloat() / a.size
    }

    /**
     * 🔴 花色重判：整图 code 点数可信、但黑桃♠/梅花♣ 花色不可信（整图 dist 分不开）。
     * 红牌(H/D)和王不动；黑牌用符号区二值 hd 在同点数 S/C 间判，hd 差<0.018 时
     * 用整图 dist 兜底（治梅花4这类符号渲染模糊的牌）。
     * @param f 该 slot 的 51×40 整图特征（已有，避免重算）
     */
    fun refineSuit(
        frame: Bitmap, cx: Int, y: Int, sx: Float, sy: Float,
        code: String, f: FloatArray, tpl: Map<String, FloatArray>
    ): String {
        if (code.length < 3) return code  // xw/dw
        val last = code[code.length - 1]
        if (last != 'S' && last != 'C') return code  // 红牌/王：整图 dist 已可靠
        val st = suitTpl54 ?: return code
        val bin = slotSuitBinary(frame, cx, y, sx, sy) ?: return code
        val point = code.dropLast(1)
        val ts = st[point + "S"] ?: return code
        val tc = st[point + "C"] ?: return code
        val hS = hamming(bin, ts)
        val hC = hamming(bin, tc)
        if (abs(hS - hC) >= SUIT_GAP_TH) return point + if (hS < hC) 'S' else 'C'
        // 低置信兜底：整图 dist 在 S/C 间判
        val ds = dist(f, tpl[point + "S"] ?: return code)
        val dc = dist(f, tpl[point + "C"] ?: return code)
        return point + if (ds < dc) 'S' else 'C'
    }

    /** Bitmap → 51×40 归一化 RGB FloatArray（与离线 feat 一致：BILINEAR + /255）。 */
    private fun feat(bmp: Bitmap): FloatArray {
        val scaled = if (bmp.width == SIZE_W && bmp.height == SIZE_H)
            bmp else Bitmap.createScaledBitmap(bmp, SIZE_W, SIZE_H, true)
        val px = IntArray(NPX)
        scaled.getPixels(px, 0, SIZE_W, 0, 0, SIZE_W, SIZE_H)
        if (scaled !== bmp) scaled.recycle()
        val out = FloatArray(NPX * 3)
        for (i in 0 until NPX) {
            val c = px[i]
            out[i * 3] = ((c shr 16) and 0xFF) / 255f
            out[i * 3 + 1] = ((c shr 8) and 0xFF) / 255f
            out[i * 3 + 2] = (c and 0xFF) / 255f
        }
        return out
    }

    /** 待识别帧的一个 slot → feature；失败返回 null。 */
    fun slotFeature(
        frame: Bitmap,
        cx: Int,
        y: Int,
        sx: Float,
        sy: Float
    ): FloatArray? {
        val x0 = (cx + CX0 * sx).toInt()
        val x1 = (cx + CX1 * sx).toInt()
        val y0 = (y + CY0 * sy).toInt()
        val y1 = (y + CY1 * sy).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4 || x0 < 0 || y0 < 0 || x1 > frame.width || y1 > frame.height)
            return null
        val crop = Bitmap.createBitmap(frame, x0, y0, w, h)
        val f = feat(crop)
        crop.recycle()
        return f
    }

    /** 与离线 dist 一致：mask=(a.mean<0.92|b.mean<0.92)，只在 mask 上算 |a-b| 三通道均值。 */
    private fun dist(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until NPX) {
            val am = (a[i * 3] + a[i * 3 + 1] + a[i * 3 + 2]) / 3f
            val bm = (b[i * 3] + b[i * 3 + 1] + b[i * 3 + 2]) / 3f
            if (am >= WHITE_MEAN && bm >= WHITE_MEAN) continue
            sum += (abs(a[i * 3] - b[i * 3]) +
                    abs(a[i * 3 + 1] - b[i * 3 + 1]) +
                    abs(a[i * 3 + 2] - b[i * 3 + 2])) / 3f
            n++
        }
        return if (n == 0) 0f else sum / n
    }

    /** 识别一个 slot。返回 bestCode（如 "3H"/"xw"）与 bestDist。 */
    fun recognize(
        f: FloatArray,
        tpl: Map<String, FloatArray>
    ): Pair<String, Float> {
        var bestCode = ""
        var bestD = Float.MAX_VALUE
        for (code in CODES) {
            val t = tpl[code] ?: continue
            val d = dist(f, t)
            if (d < bestD) { bestD = d; bestCode = code }
        }
        return bestCode to bestD
    }

    /**
     * 🔴 11-27 RGBA 彩色子区颜色距离：f=完整51×40特征，t=紧凑子区模板。
     * 与 dist() 同口径：双方都白的像素跳过，否则三通道|差|均值。
     */
    private fun subDist(f: FloatArray, t: FloatArray, x0: Int, x1: Int, y0: Int, y1: Int): Float {
        var sum = 0f
        var n = 0
        var k = 0
        for (yy in y0 until y1) for (xx in x0 until x1) {
            val i = (yy * SIZE_W + xx) * 3
            val am = (f[i] + f[i + 1] + f[i + 2]) / 3f
            val bm = (t[k] + t[k + 1] + t[k + 2]) / 3f
            k += 3
            if (am >= WHITE_MEAN && bm >= WHITE_MEAN) continue
            sum += (abs(f[i] - t[k - 3]) + abs(f[i + 1] - t[k - 2]) + abs(f[i + 2] - t[k - 1])) / 3f
            n++
        }
        return if (n == 0) 0f else sum / n
    }

    /**
     * 🔴 11-27 双区 RGBA 彩色识别：点数区13模板 + 花色区4模板，两区独立判，颜色距离最小。
     * 王不走双区（无点数花色），沿用整图dist判定的 code。
     * @param baseCode 整图dist识别的 code（仅用于王判定）
     * @return 最终 code（如 "3H"/"xw"）
     */
    fun recognizeSplit(f: FloatArray, baseCode: String): String =
        recognizeSplitDetailed(f, baseCode).first

    /**
     * 🔴 11-28 用户定稿「认全 27 张才扣牌」围栏：同 recognizeSplit，但额外返回点数识别
     * 最佳距离 bestD 与次小-最小的 margin，供上层判断这张牌是否真的认准。
     * 王(xw/dw)走整图 dist、不走双区，视为可信 (bestD=0, margin=1)。
     * @return (code, bestD, margin)
     */
    fun recognizeSplitDetailed(f: FloatArray, baseCode: String): Triple<String, Float, Float> {
        if (baseCode == "xw" || baseCode == "dw") return Triple(baseCode, 0f, 1f)
        val rk = rankTpl ?: return Triple(baseCode, 0f, 1f)  // 模板未就绪：不挡（上游 tpl54==null 已判废）
        val st = suitTplGlobal ?: return Triple(baseCode, 0f, 1f)
        // 点数区：13点数 RGBA 模板，颜色距离最小；同时记录次小距离算 margin
        var point = POINTS[0]
        var secondPoint = POINTS[1]
        var bestD = Float.MAX_VALUE
        var secondD = Float.MAX_VALUE
        for (p in POINTS) {
            val t = rk[p] ?: continue
            val d = subDist(f, t, PX0, PX1, PY0, PY1)
            if (d < bestD) { secondD = bestD; secondPoint = point; bestD = d; point = p }
            else if (d < secondD) { secondD = d; secondPoint = p }
        }
        var margin = secondD - bestD
        // 🔴 12-01 用户定稿「margin<0.004 竖切半区复核」→ 12-02 方案2 升级为左右两半一致。
        //   全区两张点数模板贴太近时（典型 3/8，margin 仅 0.001~0.002），把 best/second
        //   两张模板按左半 x[0:13] + 右半 x[13:25] 分别再比（详见下方方案2）。
        if (margin < RANK_CONF_MIN_MARGIN) {
            val tBest = rk[point]
            val tSecond = rk[secondPoint]
            if (tBest != null && tSecond != null) {
                // 🔴 12-02 方案2「左右两半一致才翻点」：旧版只取左半 x[0:13]，在
                //   「真值全 3」样本上 tune，天然偏 3。真 8（margin 塌陷）被 Skia/PIL
                //   亚像素差在左半翻成 3，再经起手列内多数投票把整列 8 带成 3C/3H/3S
                //   （103628 f9 三张真 8，i=17 全区 margin=0.0034 触发）。左半+右半
                //   x[13:25] 都指向 second 才翻点；真 8 右半仍判 8 ⇒ 不翻。
                //   可信度仍取两半区较大 margin（任一半拉开即采纳），不退化成「不认」。
                //   全库 A/B 22 局 363 张：仅 1 张翻点差异（184314 #9 真值 7♥，
                //   旧版左半误翻 3、方案2 保持 7 = 纠错），可信→不可信 0。
                val hBest = subDist(f, tBest, PX0, HALF_X, PY0, PY1)
                val hSecond = subDist(f, tSecond, PX0, HALF_X, PY0, PY1)
                val hMargin = kotlin.math.abs(hSecond - hBest)
                val qBest = subDist(f, tBest, HALF_X, PX1, PY0, PY1)
                val qSecond = subDist(f, tSecond, HALF_X, PX1, PY0, PY1)
                val qMargin = kotlin.math.abs(qSecond - qBest)
                if (hMargin >= RANK_CONF_MIN_MARGIN &&
                    hSecond < hBest && qSecond < qBest) {
                    point = secondPoint                    // 左右一致指向 second 才翻点
                }
                val bestHalfMargin = maxOf(hMargin, qMargin)
                if (bestHalfMargin >= RANK_CONF_MIN_MARGIN) {
                    bestD = minOf(hBest, hSecond, qBest, qSecond)
                    margin = bestHalfMargin                 // 点数保持全区(或一致翻转)，判可信
                }
            }
        }
        // 🔴🔴 12-12 用户令：2/8 拓扑终裁（在模板+左右半区复核之后、花色识别之前）。
        //   仅当 best 点数∈{2,8} 时按封闭洞数裁决；0洞=2、≥2洞=8、1洞不动。
        //   纠正时把 margin 提到可信档，确保不被 rankConfident 挡成「认不满27张」。
        val resolved = resolve2vs8(f, point)
        if (resolved.second) {
            Log.d(TAG, "2/8拓扑纠错 ${point}→${resolved.first} 洞数裁决(模板margin=$margin)")
            point = resolved.first
            margin = maxOf(margin, RANK_CONF_MIN_MARGIN * 2)
        }
        // 花色区：4花色 RGBA 模板，颜色距离最小
        var suit = SUITS[0]
        var bestDs = Float.MAX_VALUE
        for (s in SUITS) {
            val t = st[s] ?: continue
            val d = subDist(f, t, SX0, SX1, SY0, SY1)
            if (d < bestDs) { bestDs = d; suit = s }
        }
        // 用复核后的点数/margin 返回（未触发复核时 margin 仍=secondD-bestD，行为不变）
        return Triple(point + suit, bestD, margin)
    }

    // 🔴🔴 12-12 用户令：起手 2/8 进阶拓扑分辨，根治「2♦(级牌)被认成8」。
    //   病因：2 与 8 的点数模板颜色距离只差 0.006（d2=0.1642/d8=0.1704），
    //   真机 RGBA 帧与离线 JPEG 帧差 1px 即翻判；再叠列内多数投票整列带错 ⇒ 漏7张。
    //   拓扑特征：2=开口(0 个封闭洞)、8=上下两个封闭环(2 洞)。这是字形本质差异，
    //   不受 1px 偏移/帧源/Skia 插值影响。
    //   标定性证据（_hole_calib.py / _hole_full_verify.py，存档于 152844 局目录）：
    //    · 墨迹阈值 0.45~0.85 全域：真2 恒 0 洞、真8 恒 2 洞；
    //    · 全库 148 局起手帧：判2 的 206 格全 0 洞、判8 的 170 格全 2 洞，零冲突；
    //    · 4 个「账本3」格字形实为 8（2 洞），洞数判 8 是真纠错（账本 3 才是历史误认）。
    private const val HOLE_INK_TH = 0.70f       // 点数区墨迹阈值（灰度<此=笔画）
    private const val HOLE_MIN_AREA = 15        // 洞最小面积(px)，滤掉抗锯齿噪点；真洞 40~86px

    /**
     * 点数区 x[0:25] y[0:40] 的封闭洞数：0=开口数字(2/3/5/7)，1=单环(9/6/10/4/A)，
     * 2=双环(8)。用四邻域 flood fill 先标外部白区，再数内部封闭白连通块。
     * 仅用点数区，不碰花色区，零连锁。
     */
    private fun rankHoles(f: FloatArray): Int {
        val w = PX1 - PX0
        val h = PY1 - PY0
        val ink = BooleanArray(w * h)
        for (yy in PY0 until PY1) {
            for (xx in PX0 until PX1) {
                val i = (yy * SIZE_W + xx) * 3
                val g = (f[i] + f[i + 1] + f[i + 2]) / 3f
                ink[(yy - PY0) * w + (xx - PX0)] = g < HOLE_INK_TH
            }
        }
        val ext = BooleanArray(w * h)          // 与外部连通的白区
        val dq = java.util.ArrayDeque<Int>()
        // 四边白像素入队作外部种子
        for (x in 0 until w) {
            for (yy in intArrayOf(0, h - 1)) {
                val id = yy * w + x
                if (!ink[id] && !ext[id]) { ext[id] = true; dq.add(id) }
            }
        }
        for (y in 0 until h) {
            for (xx in listOf(0, w - 1)) {
                val id = y * w + xx
                if (!ink[id] && !ext[id]) { ext[id] = true; dq.add(id) }
            }
        }
        while (!dq.isEmpty()) {
            val id = dq.removeFirst()
            val x = id % w; val y = id / w
            if (x > 0) { val n = id - 1; if (!ink[n] && !ext[n]) { ext[n] = true; dq.add(n) } }
            if (x < w - 1) { val n = id + 1; if (!ink[n] && !ext[n]) { ext[n] = true; dq.add(n) } }
            if (y > 0) { val n = id - w; if (!ink[n] && !ext[n]) { ext[n] = true; dq.add(n) } }
            if (y < h - 1) { val n = id + w; if (!ink[n] && !ext[n]) { ext[n] = true; dq.add(n) } }
        }
        // 非墨迹、非外部、未访问 = 封闭洞；按面积过滤噪点
        val seen = BooleanArray(w * h)
        var holes = 0
        for (y in 0 until h) for (x in 0 until w) {
            val id = y * w + x
            if (!ink[id] && !ext[id] && !seen[id]) {
                var area = 0
                seen[id] = true; dq.add(id)
                while (!dq.isEmpty()) {
                    val cur = dq.removeFirst()
                    val cx = cur % w; val cy = cur / w
                    area++
                    if (cx > 0) { val n = cur - 1; if (!ink[n] && !ext[n] && !seen[n]) { seen[n] = true; dq.add(n) } }
                    if (cx < w - 1) { val n = cur + 1; if (!ink[n] && !ext[n] && !seen[n]) { seen[n] = true; dq.add(n) } }
                    if (cy > 0) { val n = cur - w; if (!ink[n] && !ext[n] && !seen[n]) { seen[n] = true; dq.add(n) } }
                    if (cy < h - 1) { val n = cur + w; if (!ink[n] && !ext[n] && !seen[n]) { seen[n] = true; dq.add(n) } }
                }
                if (area >= HOLE_MIN_AREA) holes++
            }
        }
        return holes
    }

    /** 🔴 12-12 用户令：只在模板点数 best∈{2,8} 时用封闭洞数裁决 2/8：
     *  0 洞→2、≥2 洞→8、恰好 1 洞(歧义/遮挡)保持模板原判。
     *  洞数与模板一致时不动；不一致（典型：真2♦被认成8）才纠正，并把 margin 提到可信
     *  档避免被 rankConfident 挡下。其它点数、花色、点数账一律不碰（零连锁）。
     * @return 裁决后的点数 + 是否发生了纠正
     */
    private fun resolve2vs8(f: FloatArray, point: String): Pair<String, Boolean> {
        if (point != "2" && point != "8") return point to false
        val holes = rankHoles(f)
        val topo = when {
            holes == 0 -> "2"
            holes >= 2 -> "8"
            else -> point          // 1 洞歧义：保持模板原判，不冒险
        }
        return topo to (topo != point)
    }

    /** 起手点数可信门槛：正常牌 bestD≈0.13~0.23、margin≥0.009；3/8混淆 margin≈0.0018。
     *  取宽松档留足真机色偏余量，正常帧全过、认错帧被挡。 */
    private const val RANK_CONF_MAX_D = 0.32f
    private const val RANK_CONF_MIN_MARGIN = 0.004f
    fun rankConfident(bestD: Float, margin: Float): Boolean =
        bestD < RANK_CONF_MAX_D && margin >= RANK_CONF_MIN_MARGIN

    /** code → 点数（去掉花色后缀）或王标记。 */
    fun toPoint(code: String): String = when (code) {
        "xw", "dw" -> code
        else -> code.dropLast(1)
    }
}

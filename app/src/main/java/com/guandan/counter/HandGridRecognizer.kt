package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v2.3.9 起手 27 张「白底牌面网格」识别器（独立于旧的角标连通域链路）。
 *
 * 为什么换算法：旧链路靠「暗像素角标连通域」数张数，逢人配是橙色角标带黄标签、
 * 大小王是完整白底 JOKER 扑克牌，都过不了暗像素判据 ⇒ 每局系统性少 1~3 张，
 * 这正是历史记录里 Σ=24~26、以及「666...612」假账的根因。
 * 本识别器改数「白底牌 vs 深绿桌布」的水平边：每张牌露出一条白边，
 * 所有牌一视同仁；离线 15 局 / 405 张留一局交叉验证逐张 100%、15vec 15/15 全对。
 *
 * 坐标系（11-12 用 4 张 1920x864 真机截图实测厘清）：
 *  ScreenCapturer 用 getRealSize 建 VirtualDisplay（真机横屏 2400x1080），
 *  SessionRecorder.scaled() 等比缩到录屏帧 1200x540（严格 0.5 倍），
 *  用户系统截图 1920x864 也是同一画面的等比 0.8 倍 —— 三者宽高比恒为 20:9。
 *  ⇒ sx=W/2400 与 sy=H/1080 必须相等；不等即抓帧坐标系错位，直接判废，
 *    绝不按 x/y 各自拉伸出一份看似合理、实则逐格错位的假账。
 *  （4 张独立截图缩到 1200x540 后列距仍为 63.5，网格 Σ=27、逐张 27/27、15vec 4/4 全对。）
 *
 * 铁律：
 *  · Σ牌位 != 27 → 直接判废，绝不摊牌、绝不凑数；
 *  · 列内点数严重不一致（>=3 列）→ 判为残局/非手牌形态，拒绝（排除假阳性）；
 *  · keys 恒为 27 个逐张点数，交给 CardState 分账。
 */
object HandGridRecognizer {
    private const val TAG = "GdHandGrid"
    private const val REF_W = 2400f
    private const val REF_H = 1080f

    // 2400×1080 唯一基准（2026-11-14 由原 1200 基准整体 ×2 等价换算，实际像素不变）
    private const val BOTTOM = 804f
    private const val LAYER_STEP = 74f
    private const val COL_STEP = 127f
    // 🔴 11-25 宽度定列距：实测库 F:/GuandanRecords/gd_hand_width_db.py（2400基准）
    //   n列总宽 W=(n-1)*x+131，牌宽131恒定。8~15列 x=127；16列大满贯(局160147)
    //   W=1647 ⇒ x=(1647-131)/15≈101。13列W=1655、16列W=1647仅差8px，
    //   ⇒ 量宽度按最近实测W(容差±2px)直接定 n 与 step，一次算成，不试两次。
    private const val COL_STEP_COMPACT = 101f
    private const val HAND_W_16 = 1647   // 16列实测总宽(2400基准)
    private const val HAND_W_TOL = 2     // 宽度匹配容差±2px
    private const val CROP_X0 = -56f
    private const val CROP_X1 = 16f
    private const val CROP_Y0 = 4f
    private const val CROP_Y1 = 80f
    private const val WHITE_MIN = 0.45f
    private const val WHITE_HW = 20f
    private const val WHITE_HH = 14f
    private const val SHIFT = 6f
    /** 🔴 11-15 逢人配（红桃级牌）橙黄标签/橙色角标的面积占比阈值。
     *  真机 20261115_080001 f040/f050/f060/f070 离线逐 slot 实测：
     *  配牌 slot 角标窗口 0.069~0.070、下方黄标窗口 0.078~0.081；
     *  其余 26 个 slot 两个窗口**全部 0.000** ⇒ 0.02 有 3.5 倍以上裕度。
     *  🔴 11:50 修正：判据改为「角标 AND 黄标」双窗口同时命中（见下方注释），
     *  单看黄标会被 JOKER 牌上的黄色圆形 UI 图标骗到（label=0.039、corner=0.000）。
     *  只用来数「我起手拿了几张配」，绝不改 27 张逐张点数，不破坏识别率。 */
    private const val WILD_ORANGE_MIN = 0.02f
    /** 🔴 11-19：相对判据的噪声底。逢人配角标全场最强(录屏0.07)，真机色偏后按比例仍 >> 此值；
     *  无配局全场角标恒 0 < 此值 ⇒ 不误报。黄标同门槛配合角标相对 gate 做 AND。 */
    private const val WILD_ORANGE_REL_MIN = 0.006f
    private const val WILD_LABEL_Y0 = 80f
    private const val WILD_LABEL_Y1 = 170f

    // 🔴 11-23 起手花色识别（用户定稿：所有认的牌都记点数+花色，花色暂不进账本）。
    // 方案经最近5局离线验证：红/黑族用角标窗口红色占比（红牌0.2~0.3，黑牌恰好0，100%分离）；
    // 同族两花用花色符号连通块的行宽形状描述子，阈值落在数据空隙、跨帧27/27稳定。
    private const val SUIT_RED_RATIO = 0.05f      // 红色占比>此值判红族(♥♦)，否则黑族(♠♣)
    private const val SUIT_RED_TOPMID = 0.73f     // 红族 top/mid>此值判♥(心形顶部两瓣宽)，否则♦
    private const val SUIT_BLACK_BOTMID = 0.775f  // 黑族 bot/mid>此值判♠(底部柄最宽)，否则♣
    private const val SUIT_COMP_MIN = 8           // 花色符号连通块最小面积(px)

    // 🔴 11-25 起手普通牌花色改「符号区模板匹配」（用户死命令：起手54模板）。
    //   旧 suitOf 用窄窗口 cx-56..cx+16，花色符号实际在 cx+55..88 ⇒ 大半被裁，
    //   红黑族对但同族两花(♠/♣、♥/♦)误判。新法用宽角标 cx-56..cx+46，取符号区
    //   x54:96 → bbox → 缩放40x40 → 与4个符号模板算汉明距离。
    //   🔴 逢人配(橙牌)/王不走这里：逢人配 wildFlags 强制♥、王走 xw/dw 类型（沿用老办法）。
    //   与离线 suit_match.py 完全同源；157样本4种插值零分歧。
    private const val SYM_X0 = 54f                // 符号区在宽角标窗口内的 x 起点(2400基准)
    private const val SYM_X1 = 96f                // x 终点
    private const val SYM_SIG = 40                // 符号归一化尺寸
    private const val WIDE_X0 = -56f              // 宽角标窗口(含数字+花色)
    private const val WIDE_X1 = 46f
    private const val WIDE_Y0 = 2f
    private const val WIDE_Y1 = 82f

    /** 🔴 11-25 载入 4 张花色符号模板（hand54/suit4/{H,D,S,C}.png，40x40 二值）。
     *  与离线 suit_match.py 的 TPL 逐像素一致（存盘/内存 4 花色差异 0/1600）。 */
    fun loadSuitTemplates(ctx: Context): Map<String, BooleanArray> {
        val out = HashMap<String, BooleanArray>(4)
        for (k in listOf("H", "D", "S", "C")) {
            var bmp: Bitmap? = null
            try {
                bmp = BitmapFactory.decodeStream(ctx.assets.open("hand54/suit4/$k.png")) ?: continue
                val px = IntArray(SYM_SIG * SYM_SIG)
                bmp.getPixels(px, 0, SYM_SIG, 0, 0, SYM_SIG, SYM_SIG)
                // 符号模板存盘是 0/255 二值；(>100) 与离线 Python 口径一致。
                out[k] = BooleanArray(SYM_SIG * SYM_SIG) { i -> (px[i] and 0xFF) > 100 }
            } catch (e: Exception) {
                Log.w(TAG, "花色符号模板 $k 载入失败: ${e.message}")
            } finally {
                bmp?.recycle()
            }
        }
        return out
    }

    private class Mask(val x0: Int, val y0: Int, val w: Int, val h: Int, val v: BooleanArray) {
        fun at(x: Int, y: Int): Boolean {
            val lx = x - x0
            val ly = y - y0
            return lx >= 0 && lx < w && ly >= 0 && ly < h && v[ly * w + lx]
        }
        fun ratio(cx: Int, cy: Int, hw: Int, hh: Int): Float {
            var n = 0
            var t = 0
            for (y in cy - hh..cy + hh) {
                for (x in cx - hw..cx + hw) {
                    t++
                    if (at(x, y)) n++
                }
            }
            return if (t == 0) 0f else n.toFloat() / t
        }
    }

    private data class Slot(val col: Int, val layer: Int, val cx: Int, val y: Int)

    private fun fail(reason: String) = HandScan(emptyList(), emptyList(), 0, false, reason, 0)

    /** 🔴 11-27 用户定稿：起手点数唯一走【54整图模板颜色距离】（tpl54），rank16 二值点数
     *  已彻底删除（真机 6/8/9 笔画被二值吃掉认成 3 的根因）。tpl54 不足 54 张即判废不扣，
     *  绝不回退、绝不静默凑数。
     *  花色：54 整图 code 自带花色；suitTpl 仅作 code 无花色时的符号匹配兜底。 */
    fun scan(
        frame: Bitmap,
        tpl54: Map<String, FloatArray>,
        suitTpl: Map<String, BooleanArray>? = null,
        wildKey: String = ""
    ): HandScan {
        if (tpl54.size < 54) return fail("54模板不全(${tpl54.size}/54)")
        val W = frame.width
        val H = frame.height
        if (W < 200 || H < 200) return fail("帧尺寸异常 ${W}x$H")
        val sx = W / REF_W
        val sy = H / REF_H
        // 抓帧与录制帧只差等比缩放；非等比 = 坐标系错位（旧版竖屏/窗口尺寸混用），
        // 此时所有几何常量失效，宁可判废也绝不拉伸出一份假账。
        if (sx <= 0f || sy <= 0f || abs(sx - sy) / maxOf(sx, sy) > 0.05f)
            return fail("抓帧宽高比异常 ${W}x$H sx=$sx sy=$sy")
        return try {
            scanInner(frame, suitTpl, W, H, sx, sy, tpl54, wildKey)
        } catch (e: Exception) {
            Log.e(TAG, "scan EXCEPTION ${e.message}")
            fail("白底网格异常 ${e.message}")
        }
    }

    private fun buildMask(frame: Bitmap, W: Int, H: Int): Mask {
        val x0 = (0.035f * W).toInt()
        val x1 = (0.965f * W).toInt()
        // 🔴 11-25 鲁棒性：两副牌同一点数最多8张(用户实测见过7张一列)，必须覆盖到第8层。
        //   第8层牌位 y=BOTTOM-7*STEP=286，采样窗上沿=286-14=272(2400基准) ⇒ y0 必须<=272。
        //   旧值 0.35H(=378) 把第7/8层(k=6,7)判成「非白」直接砍掉 ⇒ 一列8张只数到6张。
        //   改 0.18H(=194) 覆盖到 k=8(第9张,y=212) 留1张余量；handXRange 在 cy=804 扫白段不受影响。
        val y0 = (0.18f * H).toInt()
        val y1 = (0.90f * H).toInt()
        val w = x1 - x0
        val h = y1 - y0
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, x0, y0, w, h)
        val v = BooleanArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            v[i] = r > 165 && g > 165 && b > 155 && (mx - mn) < 60
        }
        return Mask(x0, y0, w, h, v)
    }

    /** 底层牌所在的白色横带 → 手牌整体 x 范围；排除白色弹窗/结算页。 */
    private fun handXRange(m: Mask, W: Int, sx: Float, sy: Float): IntArray? {
        val cy = (BOTTOM * sy).toInt()
        val hh = (16f * sy).toInt().coerceAtLeast(3)
        val white = BooleanArray(W)
        for (x in 0 until W) white[x] = m.ratio(x, cy, 0, hh) > WHITE_MIN
        val gap = (12f * sx).toInt().coerceAtLeast(2)
        val segs = ArrayList<IntArray>()
        var st = -1
        for (x in 0 until W) {
            if (white[x]) {
                if (st < 0) st = x
            } else if (st >= 0) {
                segs.add(intArrayOf(st, x - 1)); st = -1
            }
        }
        if (st >= 0) segs.add(intArrayOf(st, W - 1))
        val merged = ArrayList<IntArray>()
        for (s in segs) {
            val last = merged.lastOrNull()
            if (last != null && s[0] - last[1] <= gap) last[1] = s[1]
            else merged.add(intArrayOf(s[0], s[1]))
        }
        val minLen = (80f * sx).toInt()
        val best = merged.filter { it[1] - it[0] >= minLen }.maxByOrNull { it[1] - it[0] }
            ?: return null
        val width = best[1] - best[0]
        // 🔴 11-29 用户实测起手最少 8 列（不是 9 列）：8列宽 W=(8-1)*127+131=1022。
        //   旧下限 0.50f*W=1200 把 8列(1022)/9列(1148) 起手全挡掉 ⇒ 整局 27 张不扣
        //   （093848 九列1148 实测被挡）。改 0.40f*W=960：8列1022>960>7列残局894，
        //   容 8~15 列合法起手、仍挡 7列出牌残局；后面 slots.size==27 + 列内分裂兜底。
        if (width < (0.40f * W).toInt() || width > (0.834f * W).toInt()) return null
        return best
    }

    /**
     * 🔴 11-15：统计一个牌位裁图窗口里的「橙黄」像素占比。
     * 逢人配（红桃级牌）的角标是橙色、牌左侧还有橙黄「逢人配」竖标签；
     * 普通红桃/方块角标 g 通道很低，深绿桌布与白牌面也不满足，故判据极干净。
     * 与离线 gd_wild_color_probe_20261115.py 完全同源。
     */
    private fun orangeRatio(
        frame: Bitmap, cx: Int, y: Int, sx: Float, sy: Float, dy0: Float, dy1: Float
    ): Float {
        val x0 = (cx + CROP_X0 * sx).toInt()
        val x1 = (cx + CROP_X1 * sx).toInt()
        val y0 = (y + dy0 * sy).toInt()
        val y1 = (y + dy1 * sy).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4 || x0 < 0 || y0 < 0 || x1 > frame.width || y1 > frame.height)
            return 0f
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, x0, y0, w, h)
        var n = 0
        for (c in px) {
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            // 🔴 11-19 真机色偏根治②：角标真机原始色是饱和橙 #FF8C1A=(255,140,26)，
            //   (r-g)=115；旧上限 (r-g)<100 只在「拉回 JPEG 压缩成黄橙(220,150,80,r-g=70)」
            //   时命中，真机原始 Bitmap 上被误排 ⇒ 离线认1、真机「配 持0」。放宽到 135
            //   同时覆盖饱和橙(115)与黄橙(70)；普通红牌 g<100 已被 g>100 排除，不误报。
            //   全量历史局 JPEG 帧 A/B：<100 与 <135 零差异（历史基线零回退）。
            if (r > 165 && g > 100 && g < 220 && b < 135 &&
                (r - g) < 135 && (g - b) > 50) n++
        }
        return n.toFloat() / px.size
    }

    /** 🔴 11-23 起手单张花色识别。返回 ♠/♥/♣/♦ 或 "?"（王由点数链路单独判，不走这里）。
     *  与离线 gd_hand_suit_recog / gd_suit_desc_verify 完全同源：
     *  · 红/黑族＝角标窗口红色像素占比（红桃方块点数字符本身也是红的，黑桃梅花恰为0）；
     *  · 同族两花＝最右侧连通块(花色符号)的行宽描述子 top/mid、bot/mid。
     *  只记录花色，不改点数 pred、不动 15 列分账。 */
    private fun suitOf(frame: Bitmap, cx: Int, y: Int, sx: Float, sy: Float): String {
        val x0 = (cx + CROP_X0 * sx).toInt()
        val x1 = (cx + CROP_X1 * sx).toInt()
        val y0 = (y + CROP_Y0 * sy).toInt()
        val y1 = (y + CROP_Y1 * sy).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4 || x0 < 0 || y0 < 0 || x1 > frame.width || y1 > frame.height) return "?"
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, x0, y0, w, h)
        // 红像素掩码：r>120 且 r 压过 g/b 45 以上
        val redMask = BooleanArray(w * h)
        var redCnt = 0
        for (i in px.indices) {
            val r = Color.red(px[i]); val g = Color.green(px[i]); val b = Color.blue(px[i])
            val isRed = r > 120 && r - g > 45 && r - b > 45
            redMask[i] = isRed
            if (isRed) redCnt++
        }
        val famRed = redCnt.toFloat() / px.size > SUIT_RED_RATIO
        // 当前族的符号掩码：红族用红像素；黑族用暗像素(lum<120)，避开桌布/白底
        val sym = BooleanArray(w * h)
        for (i in px.indices) {
            val r = Color.red(px[i]); val g = Color.green(px[i]); val b = Color.blue(px[i])
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            sym[i] = if (famRed) redMask[i] else lum < 120
        }
        // 8-连通 BFS 求所有连通块，取最右一块（花色符号在点数字符右侧）
        // 并查集(Union-Find)求 8-连通块：纯下标合并，跨语言零歧义（BFS 队列顺序会致块形状差异）
        val par = IntArray(w * h) { it }
        fun find(x: Int): Int {
            var r = x
            while (par[r] != r) r = par[r]
            var c = x
            while (par[c] != c) { val nx = par[c]; par[c] = r; c = nx }
            return r
        }
        for (y in 0 until h) for (x in 0 until w) {
            if (!sym[y * w + x]) continue
            val i = y * w + x
            for (dy in -1..1) for (dx in -1..1) {
                if (dy == 0 && dx == 0) continue
                val ny = y + dy; val nx = x + dx
                if (ny < 0 || ny >= h || nx < 0 || nx >= w) continue
                if (sym[ny * w + nx]) {
                    val ra = find(i); val rb = find(ny * w + nx)
                    if (ra != rb) par[rb] = ra
                }
            }
        }
        val groups = HashMap<Int, ArrayList<Int>>()
        for (y in 0 until h) for (x in 0 until w) {
            if (sym[y * w + x]) groups.getOrPut(find(y * w + x)) { ArrayList() }.add(y * w + x)
        }
        var bestPts: List<Int>? = null
        var bestCx = -1L
        for ((_, g) in groups) {
            if (g.size < SUIT_COMP_MIN) continue
            var sumX = 0L
            for (p in g) sumX += (p % w).toLong()
            val cxMean = sumX / g.size.toLong()
            if (cxMean > bestCx) { bestCx = cxMean; bestPts = g }
        }
        val pts = bestPts ?: return "?"
        var yMin = h; var yMax = -1; var xMin = w; var xMax = -1
        for (p in pts) {
            val py = p / w; val px2 = p % w
            if (py < yMin) yMin = py; if (py > yMax) yMax = py
            if (px2 < xMin) xMin = px2; if (px2 > xMax) xMax = px2
        }
        if (yMax < yMin) return "?"
        val bh = yMax - yMin + 1
        // 与离线 Python 完全同源：统计 bbox 矩形内所有 sym 像素的行宽（非仅连通块成员）
        val rowW = IntArray(bh)
        for (yy in yMin..yMax) {
            var cnt = 0
            for (xx in xMin..xMax) if (sym[yy * w + xx]) cnt++
            rowW[yy - yMin] = cnt
        }
        val t = max(1, bh / 3)
        var topSum = 0; var midSum = 0; var botSum = 0
        for (yy in 0 until bh) {
            if (yy < t) topSum += rowW[yy]
            else if (yy < 2 * t) midSum += rowW[yy]
            else botSum += rowW[yy]
        }
        // 🔴 必须用各段「均值」之比，不是总和之比：bot 段常比 mid 段多1行，
        //   若用 botSum/midSum 会多出 (行数比) 因子（离线实测 0.721→0.787，误把♣判成♠）。
        val midRows = t
        val botRows = bh - 2 * t
        val midAvg = midSum.toFloat() / max(1, midRows)
        val topMid = (topSum.toFloat() / max(1, midRows)) / midAvg
        val botMid = (botSum.toFloat() / max(1, botRows)) / midAvg
        return if (famRed) {
            if (topMid > SUIT_RED_TOPMID) "♥" else "♦"
        } else {
            if (botMid > SUIT_BLACK_BOTMID) "♠" else "♣"
        }
    }

    /**
     * 🔴 11-25 起手普通牌花色新判据：宽角标 → 符号区(x54:96) → 二值 → bbox → 40x40 → 汉明距离。
     * 与离线 suit_match.py::classify 完全同源；157 样本 4 种插值零分歧。
     * 返回 ♠/♥/♣/♦ 或 "?"。只服务普通牌；逢人配(橙)/王由调用方沿用老办法，不进这里。
     */
    private fun suitOfSym(
        frame: Bitmap, cx: Int, y: Int, sx: Float, sy: Float,
        suitTpl: Map<String, BooleanArray>?
    ): String {
        if (suitTpl == null || suitTpl.size < 4) return "?"
        // 宽角标窗口 cx-56..cx+46, y+2..y+82（2400 基准，sx=1 时用原像素）
        val x0 = (cx + WIDE_X0 * sx).toInt()
        val x1 = (cx + WIDE_X1 * sx).toInt()
        val y0 = (y + WIDE_Y0 * sy).toInt()
        val y1 = (y + WIDE_Y1 * sy).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w < 4 || h < 4 || x0 < 0 || y0 < 0 || x1 > frame.width || y1 > frame.height) return "?"
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, x0, y0, w, h)
        // 颜色族：符号区 x[54:96] 里红像素 vs 暗像素（与 suit_match.fam_of 同源）
        val sa = (SYM_X0 * sx).toInt().coerceIn(0, w)
        val sb = (SYM_X1 * sx).toInt().coerceIn(sa, w)
        var nr = 0
        var nd = 0
        for (yy in 0 until h) for (xx in sa until sb) {
            val c = px[yy * w + xx]
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            if (r > 120 && r - g > 45 && r - b > 45) nr++
            if (r < 110 && g < 110 && b < 110) nd++
        }
        val famRed = nr > nd
        // 符号掩码：红族用红像素，黑族用暗像素（只在符号区取）
        val mask = BooleanArray(w * h)
        for (yy in 0 until h) for (xx in sa until sb) {
            val c = px[yy * w + xx]
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            mask[yy * w + xx] = if (famRed) (r > 120 && r - g > 45 && r - b > 45)
                                else (r < 110 && g < 110 && b < 110)
        }
        // bbox（符号区内掩码的 min/max）
        var yMin = h; var yMax = -1; var xMin = w; var xMax = -1
        var cnt = 0
        for (yy in 0 until h) for (xx in sa until sb) {
            if (!mask[yy * w + xx]) continue
            cnt++
            if (yy < yMin) yMin = yy; if (yy > yMax) yMax = yy
            if (xx < xMin) xMin = xx; if (xx > xMax) xMax = xx
        }
        if (cnt < 20 || yMax < yMin) return "?"   // 与离线 len(ys)<20 同源
        // 裁 bbox → 二值 IntArray → 双线性缩放到 40x40 → >100
        val bw = xMax - xMin + 1
        val bh = yMax - yMin + 1
        val bin = IntArray(bw * bh)
        for (yy in 0 until bh) for (xx in 0 until bw) {
            bin[yy * bw + xx] = if (mask[(yMin + yy) * w + (xMin + xx)]) Color.WHITE else Color.BLACK
        }
        val small = Bitmap.createBitmap(bin, bw, bh, Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(small, SYM_SIG, SYM_SIG, true)
        val op = IntArray(SYM_SIG * SYM_SIG)
        scaled.getPixels(op, 0, SYM_SIG, 0, 0, SYM_SIG, SYM_SIG)
        small.recycle(); scaled.recycle()
        val sig = BooleanArray(SYM_SIG * SYM_SIG) { i -> (op[i] and 0xFF) > 100 }
        // 同族两候选算汉明距离，取最小（与离线 classify 同源）
        val cand = if (famRed) listOf("H", "D") else listOf("S", "C")
        var best = '?'
        var bestD = Float.MAX_VALUE
        for (k in cand) {
            val t = suitTpl[k] ?: continue
            var d = 0
            for (i in sig.indices) if (sig[i] != t[i]) d++
            val dd = d.toFloat() / sig.size
            if (dd < bestD) { bestD = dd; best = k[0] }
        }
        return when (best) {
            'H' -> "♥"; 'D' -> "♦"; 'S' -> "♠"; 'C' -> "♣"; else -> "?"
        }
    }

    private fun scanInner(
        frame: Bitmap, suitTpl: Map<String, BooleanArray>?,
        W: Int, H: Int, sx: Float, sy: Float, tpl54: Map<String, FloatArray>,
        wildKey: String
    ): HandScan {
        val m = buildMask(frame, W, H)
        val xr = handXRange(m, W, sx, sy) ?: return fail("未找到手牌白色牌面范围")

        val first = xr[0] + (54f * sx).toInt()
        val bottom = (BOTTOM * sy).toInt()
        val lstep = LAYER_STEP * sy
        val hw = (WHITE_HW * sx).toInt().coerceAtLeast(3)
        val hh = (WHITE_HH * sy).toInt().coerceAtLeast(3)

        // 🔴 11-25 宽度一次判定列距（不试两次）：xr 是屏幕像素，先换算回 2400 基准再查实测库。
        //   唯一 x≠127 的是16列大满贯(W=1647→x=101)；13列W=1655与之仅差8px，容差±2px 不重叠。
        //   宽度命中1647±2 ⇒ step=101(判16列)；其余 ⇒ step=127(8~15列恒定)。
        val widthBase = (xr[1] - xr[0]) / sx
        val compact = abs(widthBase - HAND_W_16) <= HAND_W_TOL
        val step = (if (compact) COL_STEP_COMPACT else COL_STEP) * sx
        val nCol = ((xr[1] - xr[0]) / step).roundToInt().coerceIn(1, 18)
        val slots = ArrayList<Slot>(32)
        val perCol = ArrayList<Int>(nCol)
        for (c in 0 until nCol) {
            val cx = (first + c * step).toInt()
            var n = 0
            // 🔴 11-25 鲁棒性：两副牌同点数最多8张，上限从6提到9(8张+1余量)。
            //   break 遇非白即停：真实只有4张的列仍数到4，不会虚增。
            for (k in 0 until 9) {
                val y = (bottom - k * lstep).toInt()
                if (m.ratio(cx, y, hw, hh) >= WHITE_MIN) n++ else break
            }
            perCol.add(n)
            for (k in 0 until n) slots.add(Slot(c, k, cx, (bottom - k * lstep).toInt()))
        }
        // 🔴 硬门槛：牌位必须恰好27，绝不摊牌、绝不凑数
        if (slots.size != Constants.HAND_PER_SEAT)
            return fail("白底牌位${slots.size}≠27（宽=${widthBase.toInt()} step=${(if (compact) 101 else 127)} 列=${nCol}）")

        val rawPred = ArrayList<String>(27)
        // 🔴 12-13 A方案（用户定稿「两套都算·整图为准」精准版）：逐格另存整图点数，
        //   供列内投票时判「双区分裂+整图一致」用（治184155真3整列被投票成2）。
        //   全库1267列验证仅命中2列、零误伤（gd_ascheme_verify.py）。
        val rawWhole = ArrayList<String>(27)
        // 🔴 11-26：54整图识别时同步保存每个 slot 的 code（含花色），花色段直接取用。
        val rawCodes = ArrayList<String>(27)
        // 🔴 11-28「认全27张才扣牌」围栏：逐张点数识别可信度，任一张认不准 ⇒ 整手不扣。
        var allConfident = true
        // ===== 54 整图模板颜色距离（唯一链路，rank16 二值已彻底删除）=====
        for (s in slots) {
                val f = Tpl54Recognizer.slotFeature(frame, s.cx, s.y, sx, sy)
                    ?: return fail("54模板牌位裁图越界 C${s.col}/L${s.layer}")
                var (code, d1) = Tpl54Recognizer.recognize(f, tpl54)
                // 低置信复核：±3px 平移取最小距离（与旧二值复核同思路，治单张边缘）
                if (d1 >= 0.0f) {
                    var bestD = d1
                    for (dx in listOf(-SHIFT, 0f, SHIFT)) {
                        for (dy in listOf(-SHIFT, 0f, SHIFT)) {
                            if (dx == 0f && dy == 0f) continue
                            val vf = Tpl54Recognizer.slotFeature(
                                frame, (s.cx + dx * sx).toInt(), (s.y + dy * sy).toInt(), sx, sy)
                                ?: continue
                            val (c2, d2) = Tpl54Recognizer.recognize(vf, tpl54)
                            if (d2 < bestD) { bestD = d2; code = c2 }
                        }
                    }
                }
                // 🔴 12-13 A方案：在双区覆盖前，先存整图点数（±3px复核后的 code）。
                rawWhole.add(Tpl54Recognizer.toPoint(code))
                // 🔴 11-27 双区识别（用户定稿）：点数13二值模板 + 花色4二值模板，两区独立判。
                //   离线两局人工真值 52/54（整图54仅46/54），点数两局54/54全对。
                //   双区特征用原始 f（与验证脚本一致）；九点复核后的 code 仅用于王判定。
                //   黑桃♠/梅花♣靠花色符号区二值分开；红桃/方块靠符号区形状。
                // 🔴 11-28：detailed 版额外给点数 bestD/margin，累计可信度（认全27张才扣牌围栏）。
                val (codeSplit, bestD, marginD) = Tpl54Recognizer.recognizeSplitDetailed(f, code)
                code = codeSplit
                if (!Tpl54Recognizer.rankConfident(bestD, marginD)) allConfident = false
                // 🔴 11-27 黑牌花色形状复核（用户定稿：先判黑红，黑的用顶部轮廓）。
                //   ♠/♣ 同为黑色近形符号，RGBA 颜色距离 margin 仅 0.0009(实测 #21 8♠→8C)。
                //   suitOfSym 先按红/黑像素占比分族、再按符号区 bbox→40x40 二值汉明在同族内
                //   选(♠ vs ♣)，顶部尖/三圆差异明显；离线三局黑牌 39/39 全对(RGBA 38/39)。
                //   仅当双区判黑族(S/C)才复核；红族(H/D)RGBA margin 均>0.038，不在此动。
                // 🔴 11-27 修复：旧判据 code.length==3 只覆盖两位数点数("10S")，
                //   单位数("3C"/"8S" 长度2)全部跳过复核 —— 真机 141555 #27 黑桃3仍写3C。
                //   改为看末位花色字符；点数部分用 dropLast(1) 取（"3"/"10" 都对）。
                val c0 = code.lastOrNull()
                if (c0 == 'S' || c0 == 'C') {
                    val shape = suitOfSym(frame, s.cx, s.y, sx, sy, suitTpl)
                    if (shape == "♠" || shape == "♣") {
                        val prefix = code.dropLast(1)
                        code = prefix + (if (shape == "♠") "S" else "C")
                    }
                }
                rawCodes.add(code)
                // 王：54整图 code 直接是 xw/dw；其余取点数（去花色后缀）。
                val point = Tpl54Recognizer.toPoint(code)
                rawPred.add(point)
            }

        // 列内一致性：>=3 列点数严重分裂 ⇒ 不是「同点数摞成列」的起手形态（残局假阳性）
        var badCols = 0
        for (c in 0 until nCol) {
            val vs = slots.mapIndexedNotNull { i, s -> if (s.col == c) rawPred[i] else null }
            if (vs.size < 2) continue
            val top = vs.groupingBy { it }.eachCount().values.maxOf { it }
            if (top.toFloat() / vs.size < 0.6f) badCols++
        }
        // ⚠ Kotlin 里中文字符可作标识符一部分，$badCols列 会被解析成变量「badCols列」，
        //   必须写 ${badCols}列（11-12 首次编译据此报 Unresolved reference: badCols）。
        if (badCols >= 3) return fail("列内点数严重分裂(${badCols}列)，疑似残局/非手牌形态")

        // 列内多数投票纠错（大小王常相邻进同一列且各 1 张 ⇒ 该列保留逐张结果）
        // 🔴 12-13 A方案（用户「两套都算·整图为准」）：同一点数摞成一列，若双区点数
        //   分裂成≥2种、而整图点数整列完全一致(1种)，说明双区点数对该列系统性失灵
        //   （184155 真3粗胖字形：整图全3、双区9/2/9/6→投票众数2钉死整列），此时
        //   **整列点数以整图为准**。判据只在「双区分裂+整图一致」同时成立时触发：
        //   全库1267列验证仅命中2列——184155(纠错4格)、183959(整图8=落盘真值8、零改动)。
        //   其余列整图偶发错(整8/双3等)因「整图不一致/双区不分裂」不触发，零回退。
        //   只改点数 pred、花色 rawCodes 与守恒账全程不动。
        val pred = ArrayList<String>(27)
        for (c in 0 until nCol) {
            val idx = slots.mapIndexedNotNull { i, s -> if (s.col == c) i else null }
            val vs = idx.map { rawPred[it] }
            val ws = idx.map { rawWhole[it] }
            val wholeUniform = ws.distinct().size == 1
            val splitDivided = vs.distinct().size >= 2
            if (wholeUniform && splitDivided && ws[0] != "xw" && ws[0] != "dw") {
                Log.d(TAG, "★A方案整图纠正 列$c 整图=${ws[0]} 双区=$vs → 整列取${ws[0]}★")
                for (i in idx) pred.add(ws[0])
                continue
            }
            val maj = if (vs.any { it == "xw" || it == "dw" }) null
                      else vs.groupingBy { it }.eachCount().entries.maxByOrNull { it.value }?.key
            for (i in idx) pred.add(maj ?: rawPred[i])
        }

        // 🔴 11-15：数起手 27 张里的逢人配（红桃级牌）。橙色角标 + 牌左侧橙黄
        // 「逢人配」竖标签是它的独有特征；逐 slot 判定，命中数＝我持有的配数。
        // 🔴 11-27 用户定稿：逢人配先判、判准即"排出去"——命中 slot 的 code 在下方
        //   强制成 级牌+♥（不在双区点数/花色识别里认它），故本段不再"只统计不改"。
        // 🔴 11-19 11:50 真机色偏根治：原先「双窗口各 >=0.02 绝对阈值」在真机原始
        //   Bitmap 帧上因色偏整体压低，录屏 JPEG 帧 corner=0.071 真机帧可能 <0.02 ⇒
        //   起手配漏检（局 20261118_173721 小字「配 持0」）。改为**相对全场最强**：
        //   逢人配是全手唯一角标窗口有橙黄的牌（其余 26 张角标橙黄恒 0，见离线
        //   gd_wild_color_probe 全量实测），只要某 slot 角标橙黄 >= 全场最大值*0.6
        //   且 >= 低噪声底 0.006，且黄标同时命中（AND，排 JOKER 黄图标误报），即判配。
        //   JOKER 角标恒 0 ⇒ 相对判据天然排除；真机整体色偏时按相对比例仍命中。
        val corners = FloatArray(slots.size)
        val labels = FloatArray(slots.size)
        for (i in slots.indices) {
            val s = slots[i]
            corners[i] = orangeRatio(frame, s.cx, s.y, sx, sy, CROP_Y0, CROP_Y1)
            labels[i] = orangeRatio(frame, s.cx, s.y, sx, sy, WILD_LABEL_Y0, WILD_LABEL_Y1)
        }
        val maxCorner = (0 until slots.size).maxOfOrNull { corners[it] } ?: 0f
        // 相对判据门槛：全场最强角标的一半（下限 0.006 噪声底），避免无配局全 0 误触发。
        val cornerGate = maxOf(maxCorner * 0.6f, WILD_ORANGE_REL_MIN)
        val wildFlags = BooleanArray(slots.size)
        for (i in slots.indices) {
            wildFlags[i] = corners[i] >= cornerGate && labels[i] >= WILD_ORANGE_REL_MIN
        }
        val wildCount = wildFlags.count { it }
        // 🔴 11-27 用户定稿：逢人配先判、判准即"排出去"。
        //   级牌唯一权威来源=左上角图标扫描(FloatingService.iconLevel)，经 wildKey 传入。
        //   绝不再从手牌反推级牌点数 —— 起手无配时该推断必然失效。
        //   wildKey 为空(级牌图标未锁定)时：宁可不排、保留双区原码，绝不猜点数。
        // 🔴 排出去实现：逢人配命中 slot 的 code 强制 = wildKey + "H"（红桃级牌）。
        //   点数=级牌(wildKey)、花色=H 均由权威来源给定，不再走双区识别——
        //   双区把橙牌点数认成 9D/花色认成 D 的问题从根上排除。
        //   护栏：命中数>2 判为出牌动画橙黄误报，整批不排（宁可不认不能认错）。
        if (wildKey.isNotEmpty() && wildCount in 1..2) {
            val forced = wildKey + "H"
            for (i in slots.indices) {
                if (wildFlags[i] && rawCodes[i] != forced) {
                    Log.d(TAG, "逢人配先判 slot$i ${rawCodes[i]}→$forced（点数同=$wildKey，不动列/守恒）")
                    rawCodes[i] = forced
                    // rawPred/pred 点数已是 wildKey（同点数摞列），理论上不动；
                    // 若双区把这张橙牌的点数认错，则以级牌为准纠正，保证进级牌列。
                    if (rawPred[i] != wildKey) rawPred[i] = wildKey
                    if (i < pred.size && pred[i] != wildKey) pred[i] = wildKey
                }
            }
        }

        // 🔴 11-23：逐 slot 判花色（顺序同 slots/pred：按列、层）。
        //  王的点数链路判为 xw/dw，花色直接沿用王类型本身，不再走红黑/形状判据。
        // 🔴 11-23：逢人配（红桃级牌）恒为 ♥，橙色填色会把心形 top/mid 描述子
        //   压到 SUIT_RED_TOPMID(0.73) 以下（实测三张橙配 K/6/J 全被误判成 ♦）。
        //   逢人配按铁律必是红桃⇒wildFlags[i] 命中时花色直接给 ♥，不走形状判据。
        //   非逢人配红牌 ♦ 的 tm 实测最大仅 0.5、与阈值 0.73 分隔干净，零误伤。
        val suits = ArrayList<String>(27)
        for (i in slots.indices) {
            val s = slots[i]
            val p = pred.getOrNull(i)
            // 🔴 54整图：花色直接取识别 code 的后缀（整图已含花色，最稳）；逢人配仍强制红桃。
            val code54 = rawCodes.getOrNull(i) ?: ""
            val suitFromCode = when (code54.lastOrNull()) {
                'H' -> "♥"; 'D' -> "♦"; 'S' -> "♠"; 'C' -> "♣"; else -> "?"
            }
            suits.add(
                if (p == "xw" || p == "dw") (p ?: "?")            // 王：沿用类型本身
                else if (wildFlags[i]) "♥"                         // 逢人配橙牌：强制红桃
                else if (suitFromCode != "?") suitFromCode  // 54整图花色（唯一链路）
                else if (suitTpl != null) suitOfSym(frame, s.cx, s.y, sx, sy, suitTpl)  // 旧符号匹配
                else suitOf(frame, s.cx, s.y, sx, sy)               // 离线旧签名回退
            )
        }
        val cols = ArrayList<HandColumn>(nCol)
        for (c in 0 until nCol) {
            val n = perCol[c]
            if (n == 0) continue
            val idx = slots.mapIndexedNotNull { i, s -> if (s.col == c) i else null }
            val key = pred[idx[0]]
            val cx = slots[idx[0]].cx
            val half = (27f * sx).toInt()
            val colSuits = idx.map { suits.getOrNull(it) ?: "?" }
            cols.add(HandColumn(cx - half, cx + half, key, n,
                idx.any { wildFlags[it] }, key == "xw" || key == "dw", 0f, colSuits))
        }
        val reason = "白底网格逐张27（${cols.size}列 xr=${xr[0]}..${xr[1]}）"
        // 🔴 12-12 用户令：打印起手实测坐标，用于区分「帧源像素差异」与「cx 差1px」病因。
        //   此处已过 slots.size==27 检查，slots[1] 必存在；xr/first 为手算/实测同源口径。
        Log.d(TAG, "xr=${xr[0]} first=$first cx=${slots[1].cx}")
        Log.d(TAG, "$reason keys=${pred.sorted()} 逢人配=${wildCount}张/${wildKey.ifEmpty { "无" }} 花色=${suits.toList()} 全可信=$allConfident")
        return HandScan(cols, pred, 0, true, reason, 27, wildCount, wildKey, suits.toList(), allConfident)
    }
}

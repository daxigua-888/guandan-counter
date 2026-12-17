package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log
import kotlin.math.abs

/** 级牌读取结果：最优、次优及各自差异，供 UI 显示「推测值 + 次选候选」。 */
data class LevelGuess(val key: String, val diff: Float, val runnerUp: String, val runnerUpDiff: Float)

/**
 * 单张牌的识别明细。v2.0 新增「高度」属性：
 *  glyphH      = 实测点数字符连通块高度（px）
 *  heightRatio = glyphH / frameH（唯一参与判据的量，相对化、跨分辨率可用）
 *  scale       = 由 heightRatio 判定的**离散枚举标签**（10=手牌大字 / 8=出牌区小字 / 0=无效）
 * 注意：10 与 8 只是标签，**绝不参与任何阈值或比例运算**。阈值一律用 heightRatio。
 */
data class CardHit(
    val x0: Int, val x1: Int,
    val key: String, val diff: Float,
    val runnerUp: String, val runnerUpDiff: Float,
    val jokerRed: Float = -1f,
    val glyphH: Int = 0,
    val heightRatio: Float = 0f,
    val scale: Int = 0,
    /** 🔴 v2.3.2 出牌区逢人配标记：角标橙黄（逢人配独有）。大小王(jokers)恒 false。 */
    val wild: Boolean = false,
    /** 🔴 11-27 出牌花色（备用，不进记账）：S/H/C/D 字母，王=xw/dw，分不出="?"。
     *  点数 key 才是进浮窗/账本的唯一依据；suit 仅写 events 供离线核对。 */
    val suit: String = ""
)

/**
 * v2.3 起手牌「一竖列」。
 * 用户 2026-11-09 定稿：一个竖列肯定是相同点数的牌；列内每张牌露一个角标，
 * 故 count＝该列角标块数＝该列张数。wild＝逢人配（红桃级牌，橙色角标）。
 */
data class HandColumn(
    val x0: Int, val x1: Int,
    val key: String?,          // null＝没认出点数（转 unknown，上层按容量比例摊回 15 列）
    val count: Int,            // 该列张数
    val wild: Boolean,         // 逢人配列
    val joker: Boolean,        // 大小王列
    val orange: Float,
    /** 🔴 11-23：该列逐层花色（♠♥♣♦ / xw/dw / ?）。只记录、不参与 15 列计数。 */
    val suits: List<String> = emptyList()
)

/** v2.3 起手整手扫描结果。ok=false 时不采纳逐张结果，由上层按容量比例估算摊进 15 列。 */
data class HandScan(
    val columns: List<HandColumn>,
    val keys: List<String>,    // 已确定点数的牌（含重复），交给 CardState 分账
    val unknown: Int,          // 认出是手牌但点数没认出的张数
    val ok: Boolean,
    val reason: String,
    /** 手牌 ROI 内、y 带过滤后识别到的角标块总数；用于「手牌是否在场」判定（>=18 即视为满手）。 */
    val blockCount: Int = 0,
    /** 🔴 11-15：起手 27 张里「逢人配（红桃级牌）」的张数，以及它归并到的级牌点数。
     *  v4 白底网格识别器用橙黄标签/角标颜色统计；旧链路仍可用 columns.wild 兜底。
     *  这两个值只用于浮窗状态行「配 持N/打M/剩X」的起手扣除，不参与 15 列分账。 */
    val wildCount: Int = 0,
    val wildKey: String = "",
    /** 🔴 11-23：起手逐张花色（27 张，顺序同 columns 内逐列逐层），♠♥♣♦/xw/dw/?。
     *  用户定稿：所有认的牌都记「点数 + 花色」，目前点数进账本、花色待新浮窗格式，
     *  故此项只记录、不参与 15 列分账。 */
    val cardSuits: List<String> = emptyList(),
    /** 🔴 11-28 用户定稿「认全27张才扣牌」围栏：27 张点数是否全部识别可信
     *  (每张 bestD<0.32 且 margin>=0.004)。false ⇒ 有认错风险，整手不扣、保持108。 */
    val allConfident: Boolean = false
)

/** 一次识别的完整结果（手动/采集模板路径仍用）。 */
data class RecogResult(
    val hits: List<CardHit>,
    val segments: List<Pair<Int, Int>>,
    val whiteCols: Int,
    val roiW: Int, val roiH: Int
) {
    fun keys(): List<String> = hits.map { it.key }
}

/** 🔴 11-30 逐格诊断：花色代码转中文，供 events.cellDiag 人眼直读（不参与识别）。 */
private fun diagSuitCn(s: String): String = when (s) {
    "S" -> "黑桃"; "H" -> "红桃"; "C" -> "梅花"; "D" -> "方片"
    "xw" -> "小王"; "dw" -> "大王"; else -> s
}

/** 自动记牌一帧的结果：按 ROI 分组的牌点列表 + 各 ROI 逢人配数 + 全部命中明细（供浮窗诊断显示）。 */
data class ScanResult(
    val byRoi: List<List<String>>,
    val hits: List<CardHit>,
    val byRoiWild: List<Int> = emptyList(),  // 🔴 v2.3.2 各出牌 ROI 的逢人配(橙黄)张数
    /** 🔴 2026-11-15 整帧合集优选：与 byRoi 一一对应的逐牌模板距离(bestD)。
     *  王牌由确定性检测器给出，记 0f；值越小该帧牌面越清晰。
     *  窗口内用它挑「牌无遮挡能辨认准确」的那一整帧。 */
    val byRoiConf: List<List<Float>> = emptyList(),
    /** 🔴 11-27 出牌逐张花色（备用，不进记账）：与 byRoi 一一对应，S/H/C/D/xw/dw/?。
     *  点数 byRoi 进浮窗，花色只写 events 供离线核对。 */
    val byRoiSuits: List<List<String>> = emptyList(),
    /** 🔴 11-30 用户令「每帧出一个结果，直接对照 jpg 查因」：三家逐格诊断串。
     *  与 byRoi 三家同序，每家一段，形如
     *  「4格|k1:逢人配10(橙.22白.62黄.24)|k2:方片10(距.107)|k3:不认识(距.34>0.32)|k4:红桃10(距.086)」
     *  纯旁路记录，绝不参与识别/扣牌；只是把当帧每个分支实际发生的事写进 events。 */
    val byRoiDiag: List<String> = emptyList()
) {
    fun count(): Map<String, Int> = byRoi.flatten().groupingBy { it }.eachCount()
}

/** 一个点数字符连通块的像素包围盒（绝对屏幕坐标，闭区间）。 */
private data class GlyphBox(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

/** 余牌框数字连通块：包围盒 + **该块自己的像素点集**（不能用矩形内全部 mask 像素，
 *  否则白色外框碎片会污染字符特征——v2.1 真机读不到余牌框的根因）。 */
private data class DigitBox(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val pts: IntArray)

/**
 * 牌面识别（v2，2026-11-07 重写）：
 * 1) ROI 内先算「白牌掩膜」（高亮且近中性），只在白牌列上做投影切分，
 *    排除绿色桌面 —— 旧版用暗像素投影，绿色桌面灰度约 100~130 会被当成牌，
 *    导致整片背景被切成一段，这是「识别有问题」的主因。
 * 2) 每个牌段生成 4 类角标候选：常规角标两种比例 + 暗字符包围盒自适应 + JOKER 竖长标。
 * 3) 与 15 个模板（含大小王）比对：统一做**二值化 + 字符包围盒对齐**再比形状。
 *    实测（4 张真机桌面单牌）：直接比灰度时所有模板 diff 挤在 0.15~0.20、top1/次选只差 0.004，
 *    4 张只认对 2 张；改二值对齐后 4/4 全对，真值 0.065~0.132、次选 ≥0.198。
 * 4) 命中王牌时，按该牌 JOKER 字母区红色像素占比区分：彩色大王 vs 黑白小王。
 *
 * 所有关键中间量均输出到 logcat tag `GdRecog`，真机跟踪用
 * `adb logcat -s GdRecog:V` 即可看到每次识别的切段、每张牌的匹配分与判定。
 */
object Recognizer {

    const val TAG = "GdRecog"

    /**
     * 🔴 2026-11-15 上家漏牌修复 A：余牌框「单位数 6」专用字模。
     * v2 字模的 6 取自两位数「26」的个位（小号窄字），与单独居中显示的大号 6 不同源；
     * 真机 20261115_080001/f00161 的 10→6 被读成 10→9（与字模 6 距离 0.396、
     * 与字模 9 只有 0.281）⇒ Δ 算成 1 ⇒ 4 张 K 只切 1 格、漏 3 张。
     * 6_alt.png 从真机该帧重建，用保留键 16 存入字模表，**只参与单位数候选**的裁决；
     * 两位数候选一律不碰（否则 19 的个位 9 会被抢成 6，全量回归实测 12 格误读）。
     */
    private const val SEAT_ALT6_KEY = 16
    private const val SEAT_ALT6_MARGIN = 0.08f

    /**
     * 🔴 2026-11-15 修复 D：余牌框「两位数个位 6」专用字模（16 被读成 19）。
     * v2 的 6 取自旧局对家「26」个位；新局下家「16」的个位与字模 6 距离 0.291、
     * 与字模 9 距离 0.285，被读成 19 ⇒ f170/f174 的 Δ 张数 5/2 互换。
     * 6_two.png 从真机 f00170 个位重建，保留键 17 存表，**只在两位数候选**上启用，
     * 且必须三重门控同时成立：① best=9 ② raw>=0.20 ③ 与 6_two 距离<=0.06。
     * 全局塞字模会把真 15 改坏（15 个位与 6_two 距离仅 0.15，低于 5 的 0.169），
     * 也会把真 19 改坏；严格裁决两局 436 帧回归只修正 12 格真 16，其余零变化。
     */
    private const val SEAT_ALT6_TWO_KEY = 17
    private const val SEAT_ALT6_TWO_RAW9_MIN = 0.20f
    private const val SEAT_ALT6_TWO_MAX = 0.06f

    /**
     * 🔴 11-15 12:10 修复 E：对家余牌框「16」的第二套个位 6 字模（键 18）。
     * 新局 20261115_113412 f050~f066 的对家余牌框显示 16，其个位与 6_two(下家源)
     * 距离 0.094 > 0.06 门控 ⇒ 仍被读成 19，f050/f067 的 Δ 5/2 互换、切格数全错。
     * 6_two_0.png 从该帧对家个位重建；裁决改为「两套字模取最小距离」。
     * 三局 2055 格全量回归：只变化 17 格，全是真 16 的 19→16 纠正，其余零变化。
     */
    private const val SEAT_ALT6_TWO0_KEY = 18

    private const val GLYPH_W = 32
    private const val GLYPH_H = 40

    // ===== 🔴 11-23 54整牌模板点数+花色联合识别（修正竖向窗口）=====
    // 模板与出牌格逐行墨迹标定：点数区含顶部绿边(整行暗线)，与模板口径一致。
    // 2400×1080 基准绝对 y：(点数y0,y1, 花色y0,y1)
    //   对家：绿边末 y=198 → 点数 198..254、花色 256..290
    //   上/下家：绿边 y=360 → 点数 360..416、花色 418..452
    private val WIN54 = arrayOf(
        intArrayOf(198, 254, 256, 290),   // seat0 对家
        intArrayOf(360, 416, 418, 452),   // seat1 上家
        intArrayOf(360, 416, 418, 452)    // seat2 下家
    )
    /** 切格左缘自适应搜索半径（±px）。出牌区 13+4 RGBA 模板沿用此范围。 */
    private const val TPL54_SEARCH = 8
    /** 🔴 12-01 尾牌拒识阈值：末手态 dr 超此值宁可漏、绝不认。正常期不启用。
     *  11-29 定 0.30；12-01 放宽到 0.32 —— 已有「牌下缘白边落稳围栏(handBottomWhiteOk)
     *  + 整手白框围栏(handAllWhiteFrame)」挡住空桌布/倒计时/动画未落稳帧，假牌不再靠 dr 门槛兜底；
     *  0.305 级真牌(181211 上家末手第3张A)不再被误杀。正常期 rankConfident 本就是 bestD<0.32，口径统一。 */
    private const val TAIL_DR_MAX = 0.32f
    /** 二值形状差异阈值（0~1，不同像素占比）。真值实测 0.065~0.132、次选 ≥0.198。 */
    private const val MATCH_THRESHOLD = 0.17f
    /** JOKER 竖标红色占比 >= 此值判「彩色大王」，否则「黑白小王」。大王实测 0.319。 */
    private const val JOKER_RED_THRESHOLD = 0.12f
    /** 大小王模板匹配归一化锚尺寸（与 assets/templates/joker_col.png 一致）。 */
    private const val JT_W = 40
    private const val JT_H = 160
    /** 王牌模板 IoU 命中阈值（基于 joker_col.png 模板匹配）。离线原型合成大王/小王实测 0.85。 */
    private const val JOKER_IOU_MIN = 0.40f
    /** 王牌候选白牌环带阈值（参考图背景非纯白 → 放宽到 0.45，与离线原型一致）。 */
    private const val JOKER_WHITE_RING_MIN = 0.45f

    // ===== v2.0 科学分档常量（2026-11-08 三张真机截图实测，1920×864 / 1080×486 同为 20:9）=====
    // 点数字符连通块高度 / 屏高：
    //   起手牌大字     43~49px → 0.050~0.057H
    //   三家出牌区小字 32~36px → 0.037~0.042H
    //   花色小图标     20~28px → 0.023~0.032H  ← 必须滤掉
    // 用户曾举例「我的牌高度 10、别人出的高度 8」，那只是枚举标签；真实倍率 45/32 = 1.41x，
    // 故判据一律用相对量 heightRatio，不写死像素、不用 10/8 做算术。
    private const val H_RATIO_PLAY_MIN = 0.033f   // >= 才是「牌点数字符」，滤掉花色图标
    private const val H_RATIO_PLAY_MAX = 0.062f   // <= 才是常规点数字符
    private const val H_RATIO_HAND_MIN = 0.044f   // >= 判 scale=10（手牌大字档）
    /** v2.3.5 放宽：真机 2400×1080 缩略帧里 JOKER 竖标实测高约 0.06H，
     *  旧下限 0.065 把偏矮的王整张滤掉，是「打牌时大小王一张没认出」的原因之一。 */
    private const val H_RATIO_JOKER_MIN = 0.055f  // 竖长 JOKER 标（实测 72~74px = 0.083H）
    /**
     * 🔴 v2.3.7（真机 20261110_174506 实证，**勿再改回 0.110**）：
     * 起手帧 f00036 里红色竖排 JOKER 大王标是 12×60px（4 邻域连通）、
     * ratio = 60/540 = **0.111**，恰好被旧上限 0.110 卡掉 ⇒ findGlyphBlocks
     * 入口就丢了王列，后面 joker_col 模板 IoU / 王列指派全部无从谈起，
     * 整局 xw/dw 恒 0。放宽到 0.150 后该帧角标块 26 → **27**（正好 27 张手牌）。
     * 只影响 findGlyphBlocks 的 slim joker 分支；normal 分支仍由
     * H_RATIO_PLAY_MAX=0.062 约束，不会放进花色/UI 噪声。
     */
    private const val H_RATIO_MAX = 0.150f
    /** 字符块模板匹配阈值：离线实测正确命中 diff 0.078~0.255，误检 ≥0.26 且次选贴近。 */
    private const val MATCH_THRESHOLD_GLYPH = 0.270f
    /** 最优与次优至少拉开这么多，否则判「不可分辨」丢弃（防字体相近误判）。 */
    private const val MIN_RUNNER_GAP = 0.025f
    /**
     * 🔴 11-20「宁可不认也不能认错」：0.20→0.12。
     * 全库严格验证(gd_strict_verify_20261120.py, 完全复用 match_play_cell 含闸门)：
     * dist∈[0.12,0.20] 的软低置信格认错率 92.3%(24/26)，几乎全是"8"模板吸铁石
     * (把 4/5/3/6/A/7 误认成 8)。阈值收到 0.12 后：认错率 7.7%→3.8%、
     * 挡下 65 个垃圾格，误伤仅 4 格(可恢复漏张，状态机等下一帧清晰帧兜底)。
     * 0.10 误伤升到 9，故 0.12 是最优拐点。门控(8x/Qx/9x/2x/7x ≤0.12)仍生效。
     * NOTE: 多策略兜底/主策略/最终判定共用本常量，改一处全局生效。
     */
    private const val MATCH_THRESHOLD_PLAY = 0.12f
    /** 🔴 11-20 Bug3/Bug5：新补的 f141 真机 Q/8 字模（Qx/8x）与 f222 真机 7 字模（7x）
     *  只有强匹配且原判为易混点数时才采纳，挡掉低置信误匹配。全量 37 处改善 0 回退（gd_gate_v2_ab）。 */
    private const val NEW_TPL_GATE_DIST = 0.10f
    /** 8x 误伤真 3 防护：8x 距离须 ≤0.075 且比原 3 模板近 ≥0.005（f222 真3 的 8x=0.080 被挡）。 */
    private const val NEW_8_GATE_DIST = 0.075f
    private const val NEW_8_GATE_MARGIN = 0.005f
    /** 🔴 11-20 v3（gd_gate_v3_ab 全量 58 处改善 0 回退）：
     *  9x(f65 真9被Qx抢)：Qx 门控生效时，9x≤0.12 且比 Qx 更近 → 9；
     *  8y(f65 真梅花8被3抢)：与 8x 并存取最近者；
     *  2x(f214/历史 真黑桃2/红桃2被3抢)：2x≤0.10 且比原3近≥0.005 → 2。 */
    private const val NEW_9_GATE_DIST = 0.12f
    private const val NEW_8Y_GATE_DIST = 0.10f
    private const val NEW_2_GATE_DIST = 0.10f
    /** 🔴 11-16 7→J 门控：真 J 全 ≤0.10、7 误认全 ≥0.15，中间天然空白。 */
    private const val J7_GATE_DIST = 0.10f
    private const val J7_GATE_GAP = 0.02f

    // ===== 出牌区 gap 门控（combo，2026-11-14 定稿）=====
    // 歧义秩（实测误读对：7/6、4/A、7/J、8/6）：22px 宽格下这些秩形状相近，
    // 顶部50%截断后更难分。gap 门控：仅对家(seat==0)且 best/2nd 落在歧义秩集合、
    // 且 (2nd-best)<GAP_PLAY 时拒识（漏张=可接受警告，绝无误读）。上/下家 100% 正确不收门槛。
    private const val GAP_PLAY = 0.08f
    // 🔴 2026-11-15 对家 100% 攻关：该 seat0 专用护栏已证伪，置空禁用。
    // 真机 2400 帧逐格实测：对家 7 手有 5 手被它整手拒识（A/4/5/J 的 best 或 second
    // 落在歧义集且 sgap<0.08），基线只有 2/18。补齐对家专属真机模板 + 几何改
    // gyTop=190/cellH=100 后 18/18，且上/下家不受影响（护栏原本只对 seat0 生效）。
    // 保留空集合与门控结构，便于回溯，不再触发任何拒识。
    private val AMB_RANKS_PLAY = emptySet<String>()

    // ===== v2.1.2 「10」漏检修复常量（2026-11-09 离线复刻 22 张 2400×1080 真机截图实测）=====
    // 根因：binFeature 会把任意字符包围盒拉伸填满 32×40，**抹掉宽度信息**，
    // 两位数「10」归一化后反而最像 J（diff 0.266~0.361），旧 10.png 模板里「1」还被裁掉大半，
    // 所以真 10 要么被认成 J（错记），要么 diff>0.270 被整手丢弃。放宽阈值只会把 10 错记成 J。
    /** 牌点字符必须位于白牌上：块外扩 8px 环带的近白像素占比下限。
     *  实测真字符 0.70~1.00（67 个），UI 绿色斜条/余牌框碎片 0.00~0.03（4 个）。
     *  阈值 0.20~0.50 均可 4/4 滤噪、0/67 误杀，取 0.60 留足余量。 */
    private const val WHITE_RING_MIN = 0.60f
    private const val WHITE_RING_PAD = 8

    /** 🔴 11-30 整手白框围栏：每格 nominal±8 取最大四边带白框、整手取最小，低于此值整手舍弃。
     *  离线全库247手：假手14手 min≤0.31（闹钟0.16/空桌布0.00/半手污染0.31），真手最低0.595，
     *  间隙0.283；取 0.45 居中。王格0.72~0.74不误伤。 */
    private const val PLAY_WHITE_EDGE_MIN = 0.45f

    /** 🔴 12-12 用户定稿「遮挡帧作废」：整手各格白占比**均值** >= 此值 ⇒ 牌面还在牌面上。
     *  实测 123313：牌在 0.745~0.855（含 f615 单格被小鸡遮）、牌撤走 0.000~0.122，
     *  取 0.35 居中，两侧各留 2 倍以上间隙。详见 handCardsPresentAvg 注释。 */
    const val PLAY_CARDS_PRESENT_MIN = 0.35f

    /** 🔴 12-03 用户令「半透明覆盖任一张牌即舍弃整手」：气泡"打得也太好了"等白色半透明
     *  聊天浮层盖在出牌区空位时，白底与白牌融为一体骗过白框/下缘白边围栏，黑色气泡文字
     *  被字模匹配成「7」（161825 f545 三张假7D ⇒ cap 超额整手回滚漏5张）。
     *  判据：每格点数区（真牌必有深色数字笔画）深色像素占比，全库 476 正常格最低 0.1575、
     *  median 0.36，唯一气泡伪造格 = 0.0000（纯白无笔画）。取 0.08 干净分离，零误伤。
     *  任一家任一格低于此值 ⇒ 该格是气泡/浮层假牌 ⇒ 整手舍弃，下一帧干净再认。 */
    private const val PLAY_GHOST_DARK_MIN = 0.08f
    /** 四边带宽度（2400基准px）：上/下各8、左/右各6，随缩放系数 sx 调整。 */
    private const val PLAY_EDGE_H = 8
    private const val PLAY_EDGE_V = 6

    /** 🔴 12-01 用户定稿「牌下缘白边落稳判据」（一举两得：挡闹钟/空桌布 + 挡动画未落稳帧）。
     *  原理：牌真正落稳时，牌下缘那条白边落在固定绝对坐标；牌还在下落动画中(如 f189 上移79px)
     *  或压根是闹钟/空桌布时，该坐标露出绿桌布、白占比≈0。
     *  三家采样点各不相同（用户指定）：
     *    上家 idx1 = 左数第一张(k=1, 左缘钉死 a=404 → x=404)；
     *    下家 idx2 = 右数第一张(k=Δ, 右缘钉死 → x=1982-44(Δ+1)+43(Δ-1))；
     *    对家 idx0 = 中间格下边(中心锚定 mid=1192-44=1148, 与Δ无关)。
     *  y 牌下缘带(2400基准)：上/下家 446..470，对家 282..308（花色窗下缘之下）。
     *  离线全库357手阈值0.45：挡21手全是假手/动画帧(f189)，真手336手零误伤。
     *  与 handAllWhiteFrame 并存，取"都过"最保险。 */
    private const val PLAY_BOTTOM_WHITE_MIN = 0.45f
    private val PLAY_BOTTOM_BAND = arrayOf(
        intArrayOf(282, 308),   // seat0 对家：中间格牌下缘
        intArrayOf(446, 470),   // seat1 上家：左数第一张牌下缘
        intArrayOf(446, 470)    // seat2 下家：右数第一张牌下缘
    )
    /** 宽/高 >= 判「两位数块」。实测 10 为 0.81~0.88，单字符 0.53~0.76，分离清晰。 */
    private const val TWO_DIGIT_RATIO = 0.78f
    /** 两位数块里若 best.diff < 此值，说明是「宽 A」这类高置信单字符，不改判成 10。
     *  实测宽 A diff 0.079/0.111，真 10 对最佳单字符模板 diff 0.266~0.361。 */
    private const val TWO_DIGIT_SINGLE_CONF = 0.15f

    // ===== v2.3.1 闭合孔拓扑判据（2026-11-09 起手真机图 + 录屏帧离线实证）=====
    // 根因：模板库里 3 与 8 的二值形状 diff 仅 0.245、8 与 9 仅 0.170，
    // 都小于 MATCH_THRESHOLD_GLYPH=0.270；起手图第 8 列三张真 8 的 best 全是 3
    // （diff 0.170~0.177），而 8 模板 diff 0.188~0.242 ⇒ 纯形状匹配分不开。
    // 改用拓扑：闭合孔（字符笔画围出的、不接触裁切边界的亮背景连通块）。
    //   0 孔：2 3 5 7 J K 大小王      1 孔：4 6 9 A Q 10
    //   2 孔且面积相近：8（唯一）     Q 的 2 孔一大一小（26/384）归 1 类
    // 12 列起手图 + 4 帧录屏共 30+ 个真实角标实证：只有被误认成 3 的那一列矛盾。
    /** 孔面积下限（占裁切块面积比），滤掉抗锯齿噪点。 */
    private const val HOLE_MIN_AREA_RATIO = 0.008f
    /** 两孔面积比 >= 此值才判「双孔 8」，否则归单孔类（Q 的尾巴小孔）。 */
    private const val HOLE_TWIN_RATIO = 0.35f
    /** mergeFragments：参与合并的块必须各自的宽/高 <= 此值（只粘裂开的窄块）。
     *  实测「10」裂块 0.39/0.54、相邻牌角标 0.62~0.65，取 0.58 分离清晰。 */
    private const val MERGE_SLIM_RATIO = 0.58f
    /** mergeFragments：允许「1」「0」包围盒小幅重叠（实测 -2px），但禁大幅 x 倒退
     *  （旧 bug 是 -113 / -70px 的负间隙把前两张牌吞掉）。 */
    private const val MERGE_OVERLAP_RATIO = 0.002f
    /** mergeFragments：合并后整体宽/高上限（真 10 实测 0.81~0.88）。 */
    private const val MERGE_MAX_WH = 1.0f

    // 🔴 v2.3.5 C 项：普通角标模板匹配**绝不把大小王当候选**。
    // 真机 20261110_140638 的 events.tsv 里出现 `2:214:xw:273` —— 普通「2」的次优
    // 候选竟是小王模板；一旦 top1 抖动就会把普通牌记成王。大小王只走 JOKER 竖标
    // 专用通道（detectJokers + matchGlyph 的 slim 分支），不参与 13 个普通点数模板比对。
    private val JOKER_KEYS = setOf("xw", "dw")
    private val NON_JOKER_KEYS = setOf("2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K", "A")
    private val HOLE0_KEYS = setOf("2", "3", "5", "7", "J", "K")
    private val HOLE1_KEYS = setOf("4", "6", "9", "A", "Q", "10")
    private val HOLE2_KEYS = setOf("8")

    // ===== v2.3.5 A 项：起手「降序先验 DP 列指派」代价参数（离线 4 帧实证）=====
    private const val HAND_DP_UNKNOWN_COST = 0.38f   // 该列对某点数完全无分的兜底代价
    private const val HAND_HOLE_PENALTY = 0.10f      // 块孔类与该点数不符的惩罚
    private const val HAND_HOLE2_BONUS = -0.15f      // 2 孔是 8 的唯一拓扑特征，给 8 奖励

    /** 常规角标候选：x起点, y起点, 宽比例, 高比例（相对切出的牌段）。 */
    private val CROPS = arrayOf(
        floatArrayOf(0.05f, 0.04f, 0.60f, 0.40f),
        floatArrayOf(0.02f, 0.02f, 0.78f, 0.50f),
        floatArrayOf(0.10f, 0.06f, 0.50f, 0.34f),
        // JOKER 是竖排长字母，占牌左侧整高，必须单独给一类候选
        floatArrayOf(0.02f, 0.05f, 0.34f, 0.90f)
    )

    /**
     * 主入口：返回结构化结果（含每张牌的诊断明细）。
     */
    fun recognize(frame: Bitmap, roi: Rect, templates: Map<String, Bitmap>): RecogResult {
        Log.d(TAG, "=== recognize START === frame=${frame.width}x${frame.height} " +
                "roi=(${roi.left},${roi.top},${roi.right},${roi.bottom}) templates=${templates.size}")
        if (templates.isEmpty()) { Log.w(TAG, "ABORT: 模板为空"); return RecogResult(emptyList(), emptyList(), 0, 0, 0) }
        if (roi.left < 0 || roi.top < 0 ||
            roi.right > frame.width || roi.bottom > frame.height ||
            roi.width() <= 0 || roi.height() <= 0
        ) {
            Log.w(TAG, "ABORT: ROI 越界 frame=${frame.width}x${frame.height} roi=$roi")
            return RecogResult(emptyList(), emptyList(), 0, 0, 0)
        }

        return try {
            val roiBmp = Bitmap.createBitmap(frame, roi.left, roi.top, roi.width(), roi.height())
            val w = roiBmp.width
            val h = roiBmp.height
            val px = IntArray(w * h)
            roiBmp.getPixels(px, 0, w, 0, 0, w, h)

            // ---- 第一层：白牌掩膜列投影 ----
            // 只看 ROI 上半 65%（牌角所在带），下半常有按钮/木纹，容易污染
            val scanH = (h * 0.65f).toInt().coerceAtLeast(1)
            val colWhite = IntArray(w)
            var whiteCols = 0
            for (x in 0 until w) {
                var c = 0
                for (y in 0 until scanH) {
                    val p = px[y * w + x]
                    val r = (p shr 16) and 0xff
                    val g = (p shr 8) and 0xff
                    val b = p and 0xff
                    val mx = maxOf(r, g, b)
                    val mn = minOf(r, g, b)
                    if (mn > 165 && mx - mn < 55) c++
                }
                colWhite[x] = c
                if (c > scanH * 0.15f) whiteCols++
            }
            Log.d(TAG, "whiteMask: scanH=$scanH whiteCols=$whiteCols/$w " +
                    "maxCol=${colWhite.maxOrNull() ?: 0} avg=${colWhite.average().toInt()}")

            val minGap = (w * 0.008f).toInt().coerceAtLeast(2)
            val minCardW = (w * 0.012f).toInt().coerceAtLeast(6)
            val needWhite = (scanH * 0.15f).toInt().coerceAtLeast(2)
            val segs = mutableListOf<Pair<Int, Int>>()
            var start = -1
            for (x in 0 until w) {
                val isCard = colWhite[x] > needWhite
                if (isCard && start < 0) start = x
                if (!isCard && start >= 0) { segs.add(start to x - 1); start = -1 }
            }
            if (start >= 0) segs.add(start to w - 1)

            val merged = mutableListOf<Pair<Int, Int>>()
            for (s in segs) {
                if (merged.isNotEmpty() && s.first - merged.last().second <= minGap) {
                    merged[merged.lastIndex] = merged.last().first to s.second
                } else merged.add(s)
            }
            val valid = merged.filter { it.second - it.first + 1 >= minCardW }
            Log.d(TAG, "segments: raw=${segs.size} merged=${merged.size} valid=${valid.size} " +
                    "minGap=$minGap minCardW=$minCardW needWhite=$needWhite " +
                    "list=${valid.joinToString(" ") { "${it.first}-${it.second}" }}")

            // ---- 第二层：逐段生成角标候选并匹配 ----
            // 模板与候选统一转成「二值 + 对齐」的形状特征（白底不再稀释差异）
            val tplFeature = templates.mapValues { (_, tpl) ->
                binFeature(toGray(Bitmap.createScaledBitmap(tpl, GLYPH_W, GLYPH_H, true)))
            }
            val hits = mutableListOf<CardHit>()
            for ((idx, seg) in valid.withIndex()) {
                val x0 = seg.first; val x1 = seg.second
                val cw = x1 - x0 + 1
                val card = Bitmap.createBitmap(roiBmp, x0, 0, cw, h)
                val candidates = glyphCandidates(card).map { binFeature(it) }
                val best = bestTwo(candidates, tplFeature)
                if (best == null) {
                    Log.d(TAG, "seg[$idx] x=$x0-$x1 w=$cw candidates=${candidates.size} -> 无候选")
                    continue
                }
                var key = best.key
                var jokerRed = -1f
                if (key == "xw" || key == "dw") {
                    jokerRed = redRatio(card)
                    key = if (jokerRed >= JOKER_RED_THRESHOLD) "dw" else "xw"
                }
                Log.d(TAG, "seg[$idx] x=$x0-$x1 w=$cw cand=${candidates.size} " +
                        "best=$key diff=${"%.3f".format(best.diff)} " +
                        "runner=${best.runnerUp}/${"%.3f".format(best.runnerUpDiff)} " +
                        "jokerRed=${"%.3f".format(jokerRed)}")
                if (best.diff <= MATCH_THRESHOLD) hits.add(
                    CardHit(x0, x1, key, best.diff, best.runnerUp, best.runnerUpDiff, jokerRed)
                ) else {
                    Log.d(TAG, "seg[$idx] REJECT diff=${"%.3f".format(best.diff)} > $MATCH_THRESHOLD")
                }
            }
            Log.d(TAG, "=== recognize END === hit=${hits.size} keys=${hits.map { it.key }}")
            RecogResult(hits, valid, whiteCols, w, h)
        } catch (e: Exception) {
            Log.e(TAG, "recognize EXCEPTION ${e.javaClass.simpleName}: ${e.message}", e)
            RecogResult(emptyList(), emptyList(), 0, 0, 0)
        }
    }

    /**
     * v2.0 自动记牌主入口：只扫三家出牌框，逐张识别**点数字符连通块**。
     *
     * 废弃 v1.x 的「白牌列投影切段」：叠放的牌白区连成一片，7 张 / 5 张只会切成 1 段，
     * 整叠牌被当成一张去匹配模板。2026-11-08 用三张真机截图离线复刻实测：
     * 最优 diff 全在 0.396~0.534，阈值 0.17 下命中恒为 0 —— 这正是「历代版本从来没
     * 成功记过牌」的根因（不是按钮、不是授权、不是模板缺失）。
     * 新法：ROI 内找红/黑点数字符连通块 → 按 heightRatio 科学分档滤掉花色图标 →
     * 合并同带碎片（"10" 的「1」「0」）→ 归一化 32×40 二值形状匹配 → 按 ROI 分组返回，
     * 由 CardState 按「出牌事件」记账（不再靠可见张数增量，避免后手张数变少时漏记）。
     */
    // ===== 余牌框数字特征：**2400×1080 唯一基准**（2026-11-14 用户定稿，忘掉 1200）=====
    // 48×64 紧裁特征，对应 assets/digits_real_2400_v2/（由真实 2400 帧目视真值重建）。
    // 旧的 24×32（DIGIT_W/H）仅供已停用的 v2.4 连通块路径 digitFeatureLocal 使用。
    private const val SEAT_DW = 48
    private const val SEAT_DH = 64

    // ===== 🔴 11-17 橙态识别 v2（纯黄掩膜 + 12 样本模板，移植自
    //   gd_orange_recog_v2_module.py，已在 30 局回放验证 99.3%）。
    //   v1 暖亮掩膜抓到发光光晕，f171 橙2 读成 3/1/1 错乱；v2 纯黄掩膜只留字形，
    //   稳定读 2。真机必须用 v2 才能认出「橙态下降」。
    private const val V2_DW = 64
    private const val V2_DH = 72
    private const val V2_PX = V2_DW * V2_DH      // 4608
    // 🔴 12-17 收紧（20261216_212100 漏2张假象根因）：0.05→0.035。
    //   f1240 上家余牌框真值13被"同花顺"火焰光晕染橙，v2 字形残缺却以 d=0.039 落进
    //   [35,50] 灰区被采纳成 1 ⇒ 丢首位补正把 13 补成 11、单调门控卡死 ⇒ 假漏2张恒挂。
    //   全库取证：采纳的橙态读数 43 个，v2d 最大正常值 30（其余全≤30），仅 f1240=39 是
    //   离群误读；33~55 灰区全场仅 f450(54,已断流-1) 和 f1240(39)。收紧到 0.035 精准挡
    //   f1240（→low_conf 断流-1，下一帧真值13回补），其余42个采纳读数零回退。
    private const val V2_MAX_D = 0.035f          // 最佳汉明距门限（原0.05，12-17收紧挡灰区误读）
    private const val V2_MIN_PX = 80             // 掩膜前景最少像素(旧外扩)
    /** v2 模板集：digit -> 该数字的多个形态模板（每个 V2_PX 位）。 */
    class OrangeV2Tpls(val byDigit: Map<Int, List<BooleanArray>>) {
        fun isEmpty() = byDigit.isEmpty()
    }

    private const val DIGIT_W = 24
    private const val DIGIT_H = 32
    /** 离线验证：真值 diff 0.165~0.246，次选 gap ≥0.085。 */
    private const val DIGIT_MAX_DIFF = 0.42f
    private const val DIGIT_MIN_GAP = 0.020f
    /** 数字前景亮度阈值：电脑 244 帧真实 2400 帧实测 190 目视真值 13/13、全读 95.0%。 */
    private const val SEAT_LUM_TH = 190

    // ===== 🔴 2026-11-16 橙态余牌框（用户亲述：剩余 <5 时整框变橙色）=====
    // 橙字是发光加粗版，白字细体字模汉明距 0.31~0.45 全部失配；且 readSeatV3 的
    // warm/nz>0.35 护栏会把橙态一律判 -1 ⇒ 余牌框再也不降，对家/下家全部漏记。
    // 修法：整框色偏 R-B>12 判橙态 → 暖亮掩膜 + 去环 + 紧裁 → 与橙字专用字模匹配。
    // 字模 digits_orange_2400/ 由真机橙态帧重建（2/5 为真值帧中位合成，其余为白字膨胀版）。
    private const val ORANGE_RB_TH = 12f
    private const val ORANGE_LUM_TH = 175
    private const val ORANGE_MAX_DIFF = 0.35f
    private const val ORANGE_MIN_GAP = 0.015f

    /**
     * 🔴 2400 基准字模：由真实 2400×1080 帧的目视真值帧重建（gd_build_digit_tpl_2400_20261114.py）。
     * 直接把 1200 字模 ×2 会与真机 2400 笔画差 30%，造成 26→20、0→6；禁止回退。
     */
    fun loadDigitTemplates(ctx: android.content.Context): Map<Int, BooleanArray> {
        val out = mutableMapOf<Int, BooleanArray>()
        for (n in 0..9) {
            try {
                ctx.assets.open("digits_real_2400_v2/$n.png").use { ins ->
                    val bmp = android.graphics.BitmapFactory.decodeStream(ins) ?: return@use
                    val scaled = Bitmap.createScaledBitmap(bmp, SEAT_DW, SEAT_DH, true)
                    val px = IntArray(SEAT_DW * SEAT_DH)
                    scaled.getPixels(px, 0, SEAT_DW, 0, 0, SEAT_DW, SEAT_DH)
                    out[n] = BooleanArray(SEAT_DW * SEAT_DH) { i ->
                        val p = px[i]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        (r * 299 + g * 587 + b * 114) / 1000 < 128
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            } catch (_: Exception) { }
        }
        // 2026-11-15 修复 A：单位数 6 专用字模（只由 matchSeatDigit 的 allowAlt6 路径使用）。
        try {
            ctx.assets.open("digits_real_2400_v2/6_alt.png").use { ins ->
                val bmp = android.graphics.BitmapFactory.decodeStream(ins)
                if (bmp != null) {
                    val scaled = Bitmap.createScaledBitmap(bmp, SEAT_DW, SEAT_DH, true)
                    val px = IntArray(SEAT_DW * SEAT_DH)
                    scaled.getPixels(px, 0, SEAT_DW, 0, 0, SEAT_DW, SEAT_DH)
                    out[SEAT_ALT6_KEY] = BooleanArray(SEAT_DW * SEAT_DH) { i ->
                        val p = px[i]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        (r * 299 + g * 587 + b * 114) / 1000 < 128
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            }
        } catch (_: Exception) { }
        // 2026-11-15 修复 D：两位数个位 6 专用字模（保留键 17，只由 matchSeatDigit 的
        // 非单位数候选严格裁决路径使用）。
        try {
            ctx.assets.open("digits_real_2400_v2/6_two.png").use { ins ->
                val bmp = android.graphics.BitmapFactory.decodeStream(ins)
                if (bmp != null) {
                    val scaled = Bitmap.createScaledBitmap(bmp, SEAT_DW, SEAT_DH, true)
                    val px = IntArray(SEAT_DW * SEAT_DH)
                    scaled.getPixels(px, 0, SEAT_DW, 0, 0, SEAT_DW, SEAT_DH)
                    out[SEAT_ALT6_TWO_KEY] = BooleanArray(SEAT_DW * SEAT_DH) { i ->
                        val p = px[i]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        (r * 299 + g * 587 + b * 114) / 1000 < 128
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            }
        } catch (_: Exception) { }
        // 11-15 12:10 修复 E：对家 16 个位 6 的第二套字模（保留键 18）。
        try {
            ctx.assets.open("digits_real_2400_v2/6_two_0.png").use { ins ->
                val bmp = android.graphics.BitmapFactory.decodeStream(ins)
                if (bmp != null) {
                    val scaled = Bitmap.createScaledBitmap(bmp, SEAT_DW, SEAT_DH, true)
                    val px = IntArray(SEAT_DW * SEAT_DH)
                    scaled.getPixels(px, 0, SEAT_DW, 0, 0, SEAT_DW, SEAT_DH)
                    out[SEAT_ALT6_TWO0_KEY] = BooleanArray(SEAT_DW * SEAT_DH) { i ->
                        val p = px[i]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        (r * 299 + g * 587 + b * 114) / 1000 < 128
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            }
        } catch (_: Exception) { }
        return out
    }

    /** 🔴 11-16 橙态余牌框专用字模（digits_orange_2400/0..9.png，48×64）。
     *  与白字字模分开加载，只在整框色偏判为橙态时启用，绝不污染白态读数。 */
    fun loadOrangeDigitTemplates(ctx: android.content.Context): Map<Int, BooleanArray> {
        val out = mutableMapOf<Int, BooleanArray>()
        for (n in 0..9) {
            try {
                ctx.assets.open("digits_orange_2400/$n.png").use { ins ->
                    val bmp = BitmapFactory.decodeStream(ins) ?: return@use
                    val scaled = Bitmap.createScaledBitmap(bmp, SEAT_DW, SEAT_DH, true)
                    val px = IntArray(SEAT_DW * SEAT_DH)
                    scaled.getPixels(px, 0, SEAT_DW, 0, 0, SEAT_DW, SEAT_DH)
                    out[n] = BooleanArray(SEAT_DW * SEAT_DH) { i ->
                        val p = px[i]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        (r * 299 + g * 587 + b * 114) / 1000 < 128
                    }
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                }
            } catch (_: Exception) { }
        }
        return out
    }

    /** 🔴 11-17 加载橙态识别 v2 模板（assets/digits_orange_v2.bin）。
     *  格式：magic "OV2T"(4) + count(4, little endian) + count×[digit(1) + 4608 bytes(0/1)]。
     *  与 Python gd_orange_recog_v2_module.load_templates() 逐字等价。 */
    fun loadOrangeV2Templates(ctx: android.content.Context): OrangeV2Tpls {
        val map = mutableMapOf<Int, MutableList<BooleanArray>>()
        try {
            ctx.assets.open("digits_orange_v2.bin").use { ins ->
                val all = ins.readBytes()
                if (all.size < 8 || String(all, 0, 4, Charsets.US_ASCII) != "OV2T") {
                    Log.e(TAG, "橙v2模板 magic 错误")
                    return OrangeV2Tpls(emptyMap())
                }
                val count = (all[4].toInt() and 0xff) or ((all[5].toInt() and 0xff) shl 8) or
                    ((all[6].toInt() and 0xff) shl 16) or ((all[7].toInt() and 0xff) shl 24)
                var off = 8
                for (i in 0 until count) {
                    if (off + 1 + V2_PX > all.size) break
                    val digit = all[off].toInt() and 0xff; off += 1
                    val feat = BooleanArray(V2_PX) { j -> all[off + j].toInt() == 1 }
                    off += V2_PX
                    map.getOrPut(digit) { mutableListOf() }.add(feat)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "橙v2模板加载失败: ${e.message}")
        }
        Log.d(TAG, "橙v2模板加载: ${map.map { "${it.key}:${it.value.size}" }}")
        return OrangeV2Tpls(map)
    }

    /** 纯黄掩膜提取字形 -> 72×64 居中 bool 画布，失败返回 null。
     *  逐字等价 Python glyph()：R>190 & G>190 & B<130，bbox 居中平移(不缩放)。
     *  px/w/h 为余牌框 ROI 像素（已含 SEAT_EXP 外扩）。 */
    /**
     * 🔴 11-26 方案②「收紧掩膜」：纯黄掩膜上做 4-连通域，剔除
     *   ①底部金色底座弧线(连通域中心 y > 0.72h)
     *   ②左侧竖杠(连通域宽度 < 14px)
     *   只保留数字本体的最大连通块 → bbox 居中到 64×72。
     *   配套模板 digits_orange_v2.bin 换成纯数字本体版(36形态)。
     *   全量 33 局 3199 橙态帧 A/B：旧对 1680 帧全保、零回退、救援 832 帧。
     *   逐字等价 Python cluster_unsupervised.py 的 digit_component()+canvas()。
     */
    private fun orangeV2Glyph(px: IntArray, w: Int, h: Int): BooleanArray? {
        val mask = BooleanArray(w * h)
        var cnt = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            if (r > 190 && g > 190 && b < 130) { mask[i] = true; cnt++ }
        }
        if (cnt < V2_MIN_PX) return null
        // 4-连通域标记（迭代式 BFS，等价 Python label()）
        val lab = IntArray(w * h)
        val sizes = ArrayList<Int>()
        val sumY = ArrayList<Int>()
        val minXs = ArrayList<Int>(); val maxXs = ArrayList<Int>()
        val minYs = ArrayList<Int>(); val maxYs = ArrayList<Int>()
        val queue = IntArray(w * h)
        var comp = 0
        for (seed in 0 until w * h) {
            if (!mask[seed] || lab[seed] != 0) continue
            comp++
            var head = 0; var tail = 0
            queue[tail++] = seed; lab[seed] = comp
            var n = 0; var sy = 0
            var mnx = w; var mxx = -1; var mny = h; var mxy = -1
            while (head < tail) {
                val idx = queue[head++]
                val cy = idx / w; val cx = idx - cy * w
                n++; sy += cy
                if (cx < mnx) mnx = cx; if (cx > mxx) mxx = cx
                if (cy < mny) mny = cy; if (cy > mxy) mxy = cy
                if (cx > 0) { val j = idx - 1; if (mask[j] && lab[j] == 0) { lab[j] = comp; queue[tail++] = j } }
                if (cx < w - 1) { val j = idx + 1; if (mask[j] && lab[j] == 0) { lab[j] = comp; queue[tail++] = j } }
                if (cy > 0) { val j = idx - w; if (mask[j] && lab[j] == 0) { lab[j] = comp; queue[tail++] = j } }
                if (cy < h - 1) { val j = idx + w; if (mask[j] && lab[j] == 0) { lab[j] = comp; queue[tail++] = j } }
            }
            sizes.add(n); sumY.add(sy)
            minXs.add(mnx); maxXs.add(mxx); minYs.add(mny); maxYs.add(mxy)
        }
        // 选「非底座、非窄竖杠」中面积最大的连通域
        var best = -1; var bestN = 0
        for (k in sizes.indices) {
            val n = sizes[k]
            if (n < 60) continue
            val meanY = sumY[k].toFloat() / n
            if (meanY > 0.72f * h) continue       // 底座弧线
            if (maxXs[k] - minXs[k] + 1 < 14) continue // 左竖杠
            if (n > bestN) { bestN = n; best = k }
        }
        if (best < 0) return null
        val compId = best + 1
        val minX = minXs[best]; val maxX = maxXs[best]
        val minY = minYs[best]; val maxY = maxYs[best]
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw < 8 || bh < 10) return null
        val canvas = BooleanArray(V2_PX) { false }
        val cx0 = (V2_DW - bw) / 2
        val cy0 = (V2_DH - bh) / 2
        val sy0 = maxOf(0, -cy0); val sx0 = maxOf(0, -cx0)
        val dy0 = maxOf(0, cy0); val dx0 = maxOf(0, cx0)
        val hh = minOf(bh - sy0, V2_DH - dy0)
        val ww = minOf(bw - sx0, V2_DW - dx0)
        for (ry in 0 until hh) for (rx in 0 until ww) {
            canvas[(dy0 + ry) * V2_DW + (dx0 + rx)] =
                lab[(minY + sy0 + ry) * w + (minX + sx0 + rx)] == compId
        }
        return canvas
    }

    /** 🔴 11-17 橙态 v2 识别：返回 (数字, 是否 ok)。-1/低置信 => ok=false。
     *  逐字等价 Python read_orange_v2()：最小汉明距 + V2_MAX_D 门控。
     *  🔴 11-26 diagOut：即使 low_conf/no_glyph 也把 raw 预测与 d 写出，供 events 定位真机断流根因。
     *     diagOut[0]=raw预测(可能-1=无字形), diagOut[1]=d*1000取整(9.0=999表示无字形)。 */
    private fun readSeatOrangeV2(px: IntArray, w: Int, h: Int, tpls: OrangeV2Tpls,
                                  diagOut: IntArray? = null): Pair<Int, Boolean> {
        val ft = orangeV2Glyph(px, w, h)
        if (ft == null) {
            if (diagOut != null && diagOut.size >= 2) { diagOut[0] = -1; diagOut[1] = 999 }
            return Pair(-1, false)
        }
        var bestD = Float.MAX_VALUE
        var bestDigit = -1
        for ((digit, tmpls) in tpls.byDigit) {
            for (tm in tmpls) {
                var diff = 0
                for (i in 0 until V2_PX) if (ft[i] != tm[i]) diff++
                val d = diff.toFloat() / V2_PX
                if (d < bestD) { bestD = d; bestDigit = digit }
            }
        }
        if (diagOut != null && diagOut.size >= 2) {
            diagOut[0] = bestDigit
            diagOut[1] = (bestD * 1000f).toInt().coerceAtMost(999)
        }
        if (bestDigit < 0 || bestD > V2_MAX_D) return Pair(-1, false)
        return Pair(bestDigit, true)
    }

    /**
     * 🔴 11-17 级牌图标专用字模（assets/digits_level/，13 种粗圆体点数）：
     * 左上角「级牌X」图标的字体与牌角衬线体不同源，必须用专用字模匹配。
     * detectLevel() 用灰度绝对差比对，这里 decode 后不缩放（bestTwoGray 内部会 resize 到 GLYPH_W×GLYPH_H）。
     */
    fun loadLevelTemplates(ctx: android.content.Context): Map<String, android.graphics.Bitmap> {
        val out = mutableMapOf<String, android.graphics.Bitmap>()
        for (key in LEVEL_RANKS) {
            try {
                ctx.assets.open("digits_level/$key.png").use { ins ->
                    BitmapFactory.decodeStream(ins)?.let { out[key] = it }
                }
            } catch (_: Exception) { }
        }
        return out
    }

    /** 级牌图标可能出现的 13 种点数（与 assets/digits_level/ 一致）。 */
    val LEVEL_RANKS = listOf("2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K", "A")

    /**
     * 读三家余牌框里的剩余张数，返回 intArrayOf(对家, 上家, 下家)，**-1 = 本帧读不到**。
     * 与 PLAY_ROIS 同序。读不到时调用方必须保留上一次有效值，绝不能当 0 参与守恒校验。
     *
     * 🔴 v2.4（11-13 用户定稿）：**读取与颜色无关，白色/橙色/米黄字一律按形状读**。
     *   旧版用 warm||yellow 掩膜按色相分流，是历史包袱：实测蓝白帧与橙态帧的亮度分布
     *   几乎一致（Otsu 165~167、P90 208~238），仅色相不同；且两路径 A/B 在 3108 次读取中
     *   **不一致 = 0 次**，证明颜色项纯属冗余，门控反而屏蔽了橙态帧。
     *   两条互补的纯几何路径（共用同一 lum>=190 掩膜，无任何 r-b / warm / yellow 判据）：
     *    - 路径1 连通块：4 邻域连通块 → 尺寸过滤 → 匹配（擅长橙态整框发亮、数字被光晕焊住时）。
     *    - 路径2 列投影：去环 → 条带清理 → 列投影分割 → 超宽组切开 → 匹配（擅长蓝白字）。
     *   路径1 优先，失败无条件交给路径2；无颜色门控。
     */
    // ===== 余牌框读取：**2400×1080 唯一基准**（2026-11-14 定稿；无缩放、无 1200）=====
    /** 扩 ROI 外扩像素（2400 基准）。 */
    private const val SEAT_EXP = 20
    /** 框检测失败时回退的固定框（扩 ROI 内坐标，2400 基准）。 */
    private val SEAT_FIXED = arrayOf(
        intArrayOf(24, 36, 72, 98),    // 对家
        intArrayOf(28, 30, 76, 94),    // 上家
        intArrayOf(30, 32, 78, 94)     // 下家
    )
    /** 环类 {0,3,5,6,8,9} 用满先验权重；1/2/4/7 用 1/5，防细笔画「2」被误推成 7。 */
    private val PRIOR_FULL = booleanArrayOf(true, false, false, true, false, true, true, false, true, true)
    private const val PRIOR_W = 0.05f
    private const val PRIOR_SIGMA = 48f
    private const val SEAT_THR = 0.42f
    /** 🔴 12-04 用户定稿：白态余牌框字模距拒识门槛。
     *  特效帧（f590/f591 淡金光斑染淡数字笔画）识读 8→4/2 时 bd=0.348/0.379，
     *  远超正常读数 0.15~0.17；旧版 thr=0.42 全放行 ⇒ 假读数污染状态机 need 置 6，
     *  f592 干净帧牌面只剩 5 张却按 6 格切 ⇒ 整手舍弃、5 张真牌永久漏。
     *  bd>0.30 直接断流-1，下一帧读回真值重建 Δ，绝不猜点数（宁可不认不能认错）。
     *  离线 10 局预扫 3736 有效读数仅命中 1 帧（f591），零误伤。 */
    private const val SEAT_BD_MAX = 0.30f
    /** 🔴 12-04 对家余牌框外圈暖斑动画帧阈值（区间下限/上限）：
     *  干净帧恒 0；淡金粉特效帧 f589=125/f590=146/f591=164 ⇒ 下限 100。
     *  上限 400 排除火焰帧 f488=492（该帧余牌框读数正确，误伤会回退 151849 自愈）；
     *  更重的特效帧 f588=1779/f599=1433/f600=577/f601=835 由 detectSeatFx 紫/黄判据接管。 */
    private const val SEAT_RING_WARM_MIN = 100
    private const val SEAT_RING_WARM_MAX = 400
    private const val SEAT_THR_FALLBACK = 0.30f
    private const val SEAT_GAP_TH = 0.015f
    /** 🔴 2400 基准：数字「1」紧裁宽 12px、宽字符 9/8 为 21px ⇒ rr=0.57。
     *  1200 时代的 0.60 下限会把正确候选 19/18 全拒掉，只剩一位数「1」⇒ 19→1。 */
    private const val SEAT_RR_LO = 0.50f
    private const val SEAT_RR_HI = 1.60f

    /** 🔴 12-03 用户铁律：白态余牌框必须「蓝(青绿桌布)+白(数字)」占比 ≥ 该门槛才认。
     *  全库 6251 有效读数帧 p1=0.895、median=0.933；污染帧 f490=0.445(16误读19)、
     *  f489=0.142(火焰)、f616=0.127。取 0.60：挡住所有重度污染帧，放行数字清楚的
     *  真下降帧 f487=0.752/f488=0.843（占比低仅因火焰舔框边，数字本身正确）。
     *  低于即断流(-1)，「要么认对，要么断流」，绝不猜点数；断流帧邻帧会读回真值补建Δ。 */
    private const val SEAT_BW_MIN = 0.60f
    /** 蓝白判定：青绿底 g-r>=18 且 b-r>=8 且 g>=60；白字 lum>=170 且三通道两两差<40。 */
    private fun isSeatBlueWhite(r: Int, g: Int, b: Int): Boolean {
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        val teal = g - r >= 18 && b - r >= 8 && g >= 60
        val white = lum >= 170 && abs(r - g) < 40 && abs(g - b) < 40
        return teal || white
    }
    /** 精确 ROI（不含外扩）的蓝白占比；<SEAT_BW_MIN ⇒ 脏帧，一律断流。 */
    private fun seatBlueWhiteOk(px: IntArray, w: Int, h: Int): Boolean {
        val e = SEAT_EXP
        val x0 = e; val x1 = w - e; val y0 = e; val y1 = h - e
        if (x1 <= x0 || y1 <= y0) return false
        var clean = 0; var tot = 0
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                val p = px[row + x]
                if (isSeatBlueWhite((p shr 16) and 0xff, (p shr 8) and 0xff, p and 0xff)) clean++
                tot++
            }
        }
        return tot > 0 && clean.toFloat() / tot >= SEAT_BW_MIN
    }

    /** 形状先验中心直接从 2400 字模实测（48×64 特征 y=26..39、左 x=0..17），懒缓存。 */
    @Volatile private var seatMuCache: Map<Int, FloatArray>? = null
    private fun seatMus(tpls: Map<Int, BooleanArray>): Map<Int, FloatArray> {
        seatMuCache?.let { return it }
        val mu = mutableMapOf<Int, FloatArray>()
        for ((n, t) in tpls) {
            var mid = 0f; var left = 0f
            for (y in 26 until 40) {
                for (x in 0 until SEAT_DW) if (t[y * SEAT_DW + x]) mid++
                for (x in 0 until 18) if (t[y * SEAT_DW + x]) left++
            }
            mu[n] = floatArrayOf(mid, left)
        }
        seatMuCache = mu
        return mu
    }

    private data class SeatDigit(val digit: Int, val raw: Float, val gap: Float)

    /**
     * 读三家余牌框剩余张数，返回 intArrayOf(对家, 上家, 下家)，**-1 = 本帧读不到**。
     * 读不到时调用方必须保留上一次有效值，绝不能当 0 参与守恒校验。
     *
     * 🔴 v3 相对 v2.4 的三处根治（离线 32 局 + 135 格目视真值验证）：
     *  1. 字模换成 `digits_real/`（真机白色空心描边细体），旧实心粗黑体是 19→10/6→0/9→-1 的根因。
     *  2. 扩 ROI + **白框竖柱自适应上下界**（跨局 y 会漂移 7px），不再用 `band=h*22%`
     *     清掉 ROI 底部——旧法把数字下半部一起抹了。
     *  3. 紧裁切字 + 多切点 + **平均字符距离**择优（旧法一位/两位距离量纲不等，一位恒赢）；
     *     回退固定框时收紧门槛，并加前景占比 / 暖色遮挡护栏，道具图标一律判 -1 不误读。
     */
    fun readSeatRemain(frame: Bitmap, tpls: Map<Int, BooleanArray>,
                       orangeTpls: Map<Int, BooleanArray> = emptyMap(),
                       orangeV2: OrangeV2Tpls? = null,
                       orangeOkOut: BooleanArray? = null,
                       diagRaw: IntArray? = null,
                       diagD: IntArray? = null): IntArray {
        val res = IntArray(3) { -1 }
        if (orangeOkOut != null) for (i in orangeOkOut.indices) orangeOkOut[i] = false
        // 🔴 11-26 诊断：非橙态帧把 raw/d 置哨兵，避免沿用上帧值污染 events。
        if (diagRaw != null) for (i in diagRaw.indices) diagRaw[i] = -99
        if (diagD != null) for (i in diagD.indices) diagD[i] = -99
        if (tpls.isEmpty()) return res
        // 🔴 2026-11-14 用户定稿：**2400×1080 唯一基准，不缩放、不提 1200**。
        // 电脑上用 244 帧真实 2400 帧验证：13 帧目视真值 13/13、全帧对局态 95.0%。
        val W = frame.width
        val H = frame.height
        if (W != 2400 || H != 1080) {
            Log.w(TAG, "非2400帧 $W×$H，余牌框跳过")
            return res
        }
        for ((idx, base) in Constants.seatRemainRoisPx(W, H).withIndex()) {
            if (idx > 2) break
            val roi = Rect(base.left - SEAT_EXP, base.top - SEAT_EXP,
                base.right + SEAT_EXP, base.bottom + SEAT_EXP)
            if (roi.left < 0 || roi.top < 0 || roi.right > W || roi.bottom > H) continue
            val w = roi.width()
            val h = roi.height()
            if (w <= 0 || h <= 0) continue
            try {
                val px = IntArray(w * h)
                frame.getPixels(px, 0, w, roi.left, roi.top, w, h)
                val isOrange = orangeTpls.isNotEmpty() && {
                    var rb = 0L
                    for (p in px) rb += ((p shr 16) and 0xff) - (p and 0xff)
                    rb.toFloat() / px.size > ORANGE_RB_TH
                }()
                if (isOrange && orangeV2 != null && !orangeV2.isEmpty()) {
                    // 🔴 11-18 v2 优先：纯黄掩膜读准橙2（v1 读成 3/1/1）
                    // 🔴 11-26 诊断：传 diagOut 拿 raw 预测+d值（即使 low_conf 也记），定位真机断流。
                    val dg = IntArray(2) { -1 }
                    val (v2v, v2ok) = readSeatOrangeV2(px, w, h, orangeV2, dg)
                    if (diagRaw != null && idx < diagRaw.size) diagRaw[idx] = dg[0]
                    if (diagD != null && idx < diagD.size) diagD[idx] = dg[1]
                    if (v2ok && v2v in 0..Constants.HAND_PER_SEAT) {
                        res[idx] = v2v
                        if (orangeOkOut != null) orangeOkOut[idx] = true
                    }
                    // 🔴 11-18 关键修正：v2 低置信 → 直接断流(-1)，**绝不降级 v1**。
                    //   Python 回放 read_ui_full 在 v2 low_conf 时降级「白态读数」，橙态帧上读 -1。
                    //   旧版降级 v1 会把 f169/f172 读成 4/1/1 错乱值污染众数窗口 ⇒ 与回放不等价、
                    //   可产生假 Δ。res[idx] 保持 -1 与回放逐字等价，交由 stabilizeUi 众数窗口+
                    //   tail_edge 兜底（宁可断流不可错读）。
                } else {
                    val v = readSeatV3(px, w, h, idx, tpls, orangeTpls)
                    if (v in 0..Constants.HAND_PER_SEAT) res[idx] = v
                }
            } catch (e: Exception) {
                Log.e(TAG, "seatRemain[$idx] EXCEPTION ${e.message}")
            }
        }
        Log.d(TAG, "seatRemain[对/上/下]=${res.toList()}")
        return res
    }

    /** 🔴 12-03 特效帧检测（20261203_103458 漏2张根因·自愈规则被特效误读反噬）：
     *  出牌动画的紫/粉光斑、黄光斑覆盖余牌框数字时，白态识别器会把真值 6 孤立读成 9/8，
     *  触发 102「部分回升」+103「继续下降」自愈规则把真Δ5 一路缩成 3，只认中间3张漏两端。
     *  判据（全库像素实测）：精确 ROI 内紫粉(r>150,b>150,g<130)>50 或 黄(r>180,g>140,b<110)>100；
     *  干净帧紫粉/黄恒为 0，特效帧 f600紫104/f601黄192/f599红火箭断流，完全可分。
     *  🔴 橙底帧必须排除：橙底本身就是黄/紫，628 例橙态帧全部误命中——用与识别器一致的
     *  r-b 均值 > ORANGE_RB_TH 判据跳过，橙态有自己的 v2d>40 护栏。
     *  返回三家是否命中；调用方只在「白态 + 读数有效正值 + lastUi 有效」时冻结该家读数。 */
    fun detectSeatFx(frame: Bitmap): BooleanArray {
        val out = BooleanArray(3) { false }
        if (frame.width != 2400 || frame.height != 1080) return out
        val rois = Constants.seatRemainRoisPx(frame.width, frame.height)
        for (i in 0..2) {
            val r = rois.getOrNull(i) ?: continue
            val w = r.width(); val h = r.height()
            if (w <= 0 || h <= 0) continue
            try {
                val px = IntArray(w * h)
                frame.getPixels(px, 0, w, r.left, r.top, w, h)
                var purple = 0; var yellow = 0; var rb = 0L
                for (p in px) {
                    val pr = (p shr 16) and 0xff
                    val pg = (p shr 8) and 0xff
                    val pb = p and 0xff
                    rb += pr.toLong() - pb
                    if (pr > 150 && pb > 150 && pg < 130) purple++
                    if (pr > 180 && pg > 140 && pb < 110) yellow++
                }
                val isOrange = rb.toFloat() / px.size > ORANGE_RB_TH
                if (!isOrange) out[i] = purple > 50 || yellow > 100
            } catch (e: Exception) {
                Log.e(TAG, "seatFx[$i] EXCEPTION ${e.message}")
            }
        }
        return out
    }

    /** 🔴 12-04 用户定稿：余牌框『动画帧』检测——光斑压在框边缘时呈淡金/粉色，
     *  精确 ROI 内紫粉仅 2/黄仅 1（175737 f590/f591），detectSeatFx 的紫/黄判据漏判 ⇒
     *  真值 8 被读成 4/2，污染状态机 need 置 6 ⇒ f592 干净帧 5 张牌被按 6 格切整手舍弃漏 5。
     *  判据：外扩 SEAT_EXP=20 的外圈 20px 统计暖斑（偏红黄粉、非青绿非白）。
     *  对家环带干净帧恒 0，特效帧 f588=1779/f589=125/f590=146/f591=164/f599=1433，
     *  阈值 SEAT_RING_WARM_MIN=100 完全可分。上/下家环带有固定 UI 基线(76/359)不适用，
     *  只判对家。橙态跳过（r-b 均值 > ORANGE_RB_TH）。
     *  🔴 命中后必须**断流-1**（不可冻结 lastUi）：f589 环带=125 也是真Δ帧(8)，
     *  若冻结 lastUi=13 会让 Δ=5 建立不起来。断流后 f592 干净帧读回 8 重建真Δ、认满 5 张。 */
    fun detectSeatRingFx(frame: Bitmap): BooleanArray {
        val out = BooleanArray(3) { false }
        if (frame.width != 2400 || frame.height != 1080) return out
        val rois = Constants.seatRemainRoisPx(frame.width, frame.height)
        val r = rois.getOrNull(0) ?: return out   // 只判对家
        val w = r.width(); val h = r.height()
        if (w <= 0 || h <= 0) return out
        try {
            val e = SEAT_EXP
            val ew = w + 2 * e; val eh = h + 2 * e
            val epx = IntArray(ew * eh)
            frame.getPixels(epx, 0, ew, r.left - e, r.top - e, ew, eh)
            // 橙态判定：用外扩区 r-b 均值，橙底跳过
            var rb = 0L
            for (p in epx) rb += ((p shr 16) and 0xff).toLong() - (p and 0xff).toLong()
            if (rb.toFloat() / epx.size <= ORANGE_RB_TH) {
                var ringWarm = 0
                for (y in 0 until eh) for (x in 0 until ew) {
                    if (x >= e && x < e + w && y >= e && y < e + h) continue  // 只统计外圈
                    val p = epx[y * ew + x]
                    val pr = (p shr 16) and 0xff
                    val pg = (p shr 8) and 0xff
                    val pb = p and 0xff
                    val lum = (pr * 299 + pg * 587 + pb * 114) / 1000
                    val teal = pg - pr >= 18 && pb - pr >= 8 && pg >= 60
                    val white = lum >= 170 && abs(pr - pg) < 40 && abs(pg - pb) < 40
                    if (pr > 150 && pg > 80 && pr - pb > 15 && !teal && !white) ringWarm++
                }
                out[0] = ringWarm in SEAT_RING_WARM_MIN until SEAT_RING_WARM_MAX
            }
        } catch (e: Exception) {
            Log.e(TAG, "seatRingFx EXCEPTION ${e.message}")
        }
        return out
    }

    /** 🔴 11-16 橙态余牌框专用读取（2400 基准，三家统一）。
     *  与 gd_seat_orange_20261116.py 逐字等价；离线 085129 局验证：
     *  f152~f156 稳定读 5、f159~f213 稳定读 2，白态帧不介入（由色偏判据隔离）。
     *  步骤：暖亮掩膜 → 去环(竖柱/横梁/上下条带) → 前景紧裁 → 48×64 归一化 →
     *  与橙字字模算汉明距，best + gap 双门控；失败一律 -1，绝不猜点数。 */
    private fun readSeatOrange(
        px: IntArray, w: Int, h: Int, orangeTpls: Map<Int, BooleanArray>
    ): Int {
        val mask = BooleanArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            mask[i] = lum >= ORANGE_LUM_TH && (r - g > 10 || r - b > 22)
        }
        // 去环：整列/整行亮像素占比过高的，视为橙框边柱/横梁，不参与数字特征
        val ringTh = maxOf(12, (h * 0.55f).toInt())
        val col = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) col[x]++
        for (x in 0 until w) if (col[x] >= ringTh) for (y in 0 until h) mask[y * w + x] = false
        val row = IntArray(h)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) row[y]++
        for (y in 0 until h) if (row[y] >= ringTh) for (x in 0 until w) mask[y * w + x] = false
        val band = maxOf(6, (h * 0.18f).toInt())
        for (y in 0 until band) for (x in 0 until w) mask[y * w + x] = false
        for (y in (h - band) until h) for (x in 0 until w) mask[y * w + x] = false
        // 前景包围盒
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        if (maxX < minX || maxY < minY) return -1
        // 紧裁归一化到 48×64（与 tightFeature 等价的中心采样）
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        if (bw < 5 || bh < 10) return -1
        val feat = BooleanArray(SEAT_DW * SEAT_DH) { i ->
            val dx = i % SEAT_DW
            val dy = i / SEAT_DW
            val sx = ((dx + 0.5f) * bw / SEAT_DW).toInt().coerceAtMost(bw - 1)
            val sy = ((dy + 0.5f) * bh / SEAT_DH).toInt().coerceAtMost(bh - 1)
            mask[(minY + sy) * w + (minX + sx)]
        }
        var best = -1; var bestD = 2f; var secondD = 2f
        for ((n, t) in orangeTpls) {
            // 🔴 11-17 用户亲述：橙态余牌框只可能是 1~5（剩余<5 才转橙），绝无 0/6/7/8/9。
            //   不设此约束时真值 3/4 曾被误配给 5/7，故橙态候选硬性限定 1..5。
            if (n < 1 || n > 5) continue
            if (t.size != feat.size) continue
            var diff = 0
            for (i in feat.indices) if (feat[i] != t[i]) diff++
            val d = diff.toFloat() / feat.size
            if (d < bestD) { secondD = bestD; bestD = d; best = n }
            else if (d < secondD) secondD = d
        }
        if (best < 0 || bestD > ORANGE_MAX_DIFF || secondD - bestD < ORANGE_MIN_GAP) return -1
        return best
    }

    /** 2400 基准单家读取。所有绝对像素量均为 2400×1080 实测值，无缩放因子。 */
    private fun readSeatV3(
        px: IntArray, w: Int, h: Int, seat: Int,
        tpls: Map<Int, BooleanArray>,
        orangeTpls: Map<Int, BooleanArray> = emptyMap(),
        forceOrange: Boolean = false
    ): Int {
        // 🔴 11-16 橙态优先：整框色偏 R-B 均值 >12 判橙态（白态约 -56，橙态 +22~+59）。
        // 橙字发光加粗、被光晕焊住，白字细体字模距离 0.31~0.45 全失配，且 warm 护栏
        // 会一律判 -1 ⇒ 必须先走橙态专用路径，否则余牌<5 时读数永久断流、三家全漏记。
        if (orangeTpls.isNotEmpty()) {
            var isOr = forceOrange
            if (!isOr) {
                var rbSum = 0L
                for (p in px) {
                    val r = (p shr 16) and 0xff
                    val b = p and 0xff
                    rbSum += (r - b).toLong()
                }
                isOr = rbSum.toFloat() / px.size > ORANGE_RB_TH
            }
            if (isOr) {
                return readSeatOrange(px, w, h, orangeTpls)
            }
        }
        // 🔴 12-03 用户铁律（白态，余牌≥6）：精确 ROI 蓝白占比 <0.60 ⇒ 火焰/道具/残光
        //   污染帧，直接断流-1，绝不进入字模匹配猜点数（f490 把 16 读成 19 的根因）。
        //   全库校准：污染帧 f490=0.445/f489=0.142 全挡；真下降帧 f487=0.752/f488=0.843
        //   （火焰舔框边但数字正确）放行，不断手。断流帧下一帧读回真值正常补建Δ。
        if (!seatBlueWhiteOk(px, w, h)) return -1
        val mask = BooleanArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            mask[i] = (r * 299 + g * 587 + b * 114) / 1000 >= SEAT_LUM_TH
        }
        // 1) 左右白框竖柱：列亮像素 >= 45% 高，选间距合理且最亮的一对
        val col = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) col[x]++
        val high = (h * 0.45f).toInt()
        val cand = mutableListOf<Int>()
        for (x in 0 until w) if (col[x] >= high) cand.add(x)
        val minGap = 40
        val maxGap = 60
        var left = 0; var right = 0; var pairScore = -1
        for (a in cand) for (b in cand) {
            val d = b - a
            if (d < minGap || d > maxGap) continue
            val sc = col[a] + col[b]
            if (sc > pairScore) { pairScore = sc; left = a; right = b }
        }
        if (pairScore < 0) {
            left = if (cand.isNotEmpty()) cand.first() else 16
            right = if (cand.isNotEmpty()) cand.last() else w - 18
        }
        // 2) 上下边界＝两根竖柱自身亮像素的最长连续段（天然自适应跨局 y 漂移）
        var runStart = -1; var runEnd = -1
        var bestStart = -1; var bestEnd = -1; var bestLen = 0
        for (y in 0 until h) {
            val on = (left in 0 until w && mask[y * w + left]) ||
                     (right in 0 until w && mask[y * w + right])
            if (on) {
                if (runStart < 0) runStart = y
                runEnd = y
            } else if (runStart >= 0) {
                if (runEnd - runStart > bestLen) {
                    bestLen = runEnd - runStart; bestStart = runStart; bestEnd = runEnd
                }
                runStart = -1
            }
        }
        if (runStart >= 0 && runEnd - runStart > bestLen) {
            bestLen = runEnd - runStart; bestStart = runStart; bestEnd = runEnd
        }
        var top = if (bestLen > 0) bestStart else -1
        var bot = if (bestLen > 0) bestEnd else -1
        val minH = 52
        val maxH = 76
        var fallback = false
        val valid = pairScore >= 0 && (right - left) in minGap..maxGap &&
                    top >= 0 && (bot - top) in minH..maxH
        if (!valid) {
            fallback = true
            val f = SEAT_FIXED[seat]
            left = f[0]; top = f[1]; right = f[2]; bot = f[3]
        }
        val pad = 4
        val x0 = left + pad; val x1 = right - pad
        val y0 = top + pad; val y1 = bot - pad
        if (x1 - x0 < 16 || y1 - y0 < 16) return -1
        // 3) 前景占比护栏 + 道具图标（红黄暖色）遮挡护栏
        var nz = 0; var warm = 0
        for (y in y0..y1) for (x in x0..x1) {
            val i = y * w + x
            if (!mask[i]) continue
            nz++
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            if (r - g > 45 || r - b > 70) warm++
        }
        val area = (x1 - x0 + 1) * (y1 - y0 + 1)
        val ratio = nz.toFloat() / area
        if (ratio < 0.035f || ratio > 0.40f) return -1
        if (nz > 0 && warm.toFloat() / nz > 0.35f) return -1
        // 4) 数字区列投影
        val cs = IntArray(x1 - x0 + 1)
        for (x in x0..x1) {
            var c = 0
            for (y in y0..y1) if (mask[y * w + x]) c++
            cs[x - x0] = c
        }
        val thr = if (fallback) minOf(SEAT_THR, SEAT_THR_FALLBACK) else SEAT_THR
        // 候选 floatArrayOf(平均raw, 值, 最大raw, 最小gap)
        val cands = mutableListOf<FloatArray>()
        val f1 = tightFeature(mask, w, x0, x1, y0, y1)
        if (f1 != null) {
            // 单位数候选：允许 6_alt 裁决；下面两位数切点的 fa/fb 一律不传（默认 false）。
            val d = matchSeatDigit(f1, tpls, allowAlt6 = true)
            if (d.digit >= 0 && d.raw <= thr && d.gap >= SEAT_GAP_TH) {
                cands.add(floatArrayOf(d.raw, d.digit.toFloat(), d.raw, d.gap))
            }
        }
        val lo = (cs.size * 0.28f).toInt()
        val hi = (cs.size * 0.72f).toInt()
        val cuts = mutableListOf<Int>()
        // 2400 基准：切点间隔 2、上限 12（1200 时代的间隔 1 在高分辨率下会把相邻列都当切点）。
        if (hi > lo) {
            val minCutGap = 2
            for (i in (lo until hi).sortedBy { cs[it] }) {
                if (cuts.all { abs(i - it) >= minCutGap }) cuts.add(i)
                if (cuts.size >= 12) break
            }
        }
        // 两位数几何护栏（2400 基准）：左右字符紧裁宽度比 [0.50,1.60]、宽 >=6、高 >=20。
        // 🔴 下限 0.50 是 2400 下「1」(12px) 配宽字符 9/8(21px) 的必需值；0.60 会漏掉 19/18。
        val minCharW = 6
        val minCharH = 20
        for (cut in cuts) {
            val wa = x0 + cut - 1
            val wb = x0 + cut
            val whA = bboxWh(mask, w, x0, wa, y0, y1)
            val whB = bboxWh(mask, w, wb, x1, y0, y1)
            if (whA[0] < minCharW || whB[0] < minCharW ||
                whA[1] < minCharH || whB[1] < minCharH) continue
            val rr = whA[0].toFloat() / whB[0].toFloat()
            if (rr < SEAT_RR_LO || rr > SEAT_RR_HI) continue
            val fa = tightFeature(mask, w, x0, wa, y0, y1) ?: continue
            val fb = tightFeature(mask, w, wb, x1, y0, y1) ?: continue
            val da = matchSeatDigit(fa, tpls)
            val db = matchSeatDigit(fb, tpls)
            if (da.digit > 0 && db.digit >= 0 &&
                da.raw <= thr && db.raw <= thr &&
                da.gap >= SEAT_GAP_TH && db.gap >= SEAT_GAP_TH) {
                val value = da.digit * 10 + db.digit
                if (value <= Constants.HAND_PER_SEAT) {
                    cands.add(floatArrayOf(
                        (da.raw + db.raw) / 2f, value.toFloat(),
                        maxOf(da.raw, db.raw), minOf(da.gap, db.gap)))
                }
            }
        }
        if (cands.isEmpty()) return -1
        val best = cands.minByOrNull { it[0] } ?: return -1
        // 🔴 12-04 白态字模距拒识：best[2]=该候选最大字模距(raw/bd)。
        //   特效污染帧 8→4/2 的 bd=0.348/0.379，正常读数 0.15~0.17；>0.30 直接断流-1，
        //   绝不把污染读数喂进状态机污染 need，等下一帧干净读数重建真 Δ。
        if (best[2] > SEAT_BD_MAX) return -1
        return best[1].toInt()
    }

    /** v5：指定窗口内前景包围盒的 [宽, 高]，无前景返回 [0,0]。 */
    private fun bboxWh(mask: BooleanArray, w: Int, a0: Int, a1: Int, y0: Int, y1: Int): IntArray {
        var minX = a1 + 1; var maxX = a0 - 1
        var minY = y1 + 1; var maxY = y0 - 1
        for (y in y0..y1) for (x in a0..a1) {
            if (!mask[y * w + x]) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        return if (maxX < minX) intArrayOf(0, 0)
               else intArrayOf(maxX - minX + 1, maxY - minY + 1)
    }

    /** 按前景包围盒紧裁（留 1px），再中心采样归一化到 48×64（2400 基准）。 */
    private fun tightFeature(
        mask: BooleanArray, w: Int, a0: Int, a1: Int, y0: Int, y1: Int
    ): BooleanArray? {
        if (a1 < a0 || y1 < y0) return null
        var minX = a1 + 1; var maxX = a0 - 1
        var minY = y1 + 1; var maxY = y0 - 1
        for (y in y0..y1) for (x in a0..a1) {
            if (mask[y * w + x]) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX) return null
        val ax = (minX - 1).coerceAtLeast(a0); val bx = (maxX + 1).coerceAtMost(a1)
        val ay = (minY - 1).coerceAtLeast(y0); val by = (maxY + 1).coerceAtMost(y1)
        val bw = bx - ax + 1; val bh = by - ay + 1
        if (bw < 6 || bh < 10) return null
        return BooleanArray(SEAT_DW * SEAT_DH) { i ->
            val dx = i % SEAT_DW
            val dy = i / SEAT_DW
            val sx = ((dx + 0.5f) * bw / SEAT_DW).toInt().coerceAtMost(bw - 1)
            val sy = ((dy + 0.5f) * bh / SEAT_DH).toInt().coerceAtMost(bh - 1)
            mask[(ay + sy) * w + (ax + sx)]
        }
    }

    /** 汉明距 + 双权重形状先验；先验中心从 2400 字模实测，gap 是加权分数的次选差。 */
    private fun matchSeatDigit(
        feat: BooleanArray, tpls: Map<Int, BooleanArray>, allowAlt6: Boolean = false
    ): SeatDigit {
        var mid = 0; var left = 0
        for (y in 26 until 40) {
            for (x in 0 until SEAT_DW) if (feat[y * SEAT_DW + x]) mid++
            for (x in 0 until 18) if (feat[y * SEAT_DW + x]) left++
        }
        val mu = seatMus(tpls)
        val ranked = mutableListOf<FloatArray>()   // [score, raw, digit]
        for ((n, t) in tpls) {
            if (n !in 0..9) continue             // 保留键 16/17(6_alt/6_two) 不进常规候选池
            var diff = 0
            for (i in feat.indices) if (feat[i] != t[i]) diff++
            val raw = diff.toFloat() / feat.size
            val wt = if (PRIOR_FULL[n]) PRIOR_W else PRIOR_W * 0.2f
            val m = mu[n] ?: floatArrayOf(0f, 0f)
            val dm = (mid - m[0]) / PRIOR_SIGMA
            val dl = (left - m[1]) / PRIOR_SIGMA
            ranked.add(floatArrayOf(raw + wt * (dm * dm + dl * dl), raw, n.toFloat()))
        }
        ranked.sortBy { it[0] }
        val b = ranked[0]
        val gap = if (ranked.size > 1) ranked[1][0] - b[0] else 9f
        val best = b[2].toInt()
        // 🔴 2026-11-15 修复 A：只在「单位数候选」上用 6_alt 裁决。
        // 两位数候选绝不能走：实测 19 的个位 9 与 6_alt 距离仅 0.16，会被误改成 16。
        if (allowAlt6 && (best == 5 || best == 8 || best == 9)) {
            val a = tpls[SEAT_ALT6_KEY]
            if (a != null) {
                var diff = 0
                for (i in feat.indices) if (feat[i] != a[i]) diff++
                val raw6 = diff.toFloat() / feat.size
                if (b[1] - raw6 > SEAT_ALT6_MARGIN) return SeatDigit(6, raw6, gap)
            }
        }
        // 🔴 11-15 12:10 修复 E：两位数个位「16 被读成 19」的严格裁决。
        // 两套真机 16 个位字模（下家 f170 源／对家 f050 源）取最小距离；
        // 只在非单位数候选、best=9、raw>=0.20、min 距离<=0.06 时改判 6。
        // 全局塞字模会把真 15/19 改坏，禁止。
        if (!allowAlt6 && best == 9 && b[1] >= SEAT_ALT6_TWO_RAW9_MIN) {
            var raw6t = Float.MAX_VALUE
            for (key in intArrayOf(SEAT_ALT6_TWO_KEY, SEAT_ALT6_TWO0_KEY)) {
                val a2 = tpls[key] ?: continue
                var diff2 = 0
                for (i in feat.indices) if (feat[i] != a2[i]) diff2++
                raw6t = minOf(raw6t, diff2.toFloat() / feat.size)
            }
            if (raw6t <= SEAT_ALT6_TWO_MAX) {
                val m6 = mu[6] ?: floatArrayOf(0f, 0f)
                val wt6 = if (PRIOR_FULL[6]) PRIOR_W else PRIOR_W * 0.2f
                val dm6 = (mid - m6[0]) / PRIOR_SIGMA
                val dl6 = (left - m6[1]) / PRIOR_SIGMA
                val s6 = raw6t + wt6 * (dm6 * dm6 + dl6 * dl6)
                val ranked2 = ranked.map { r ->
                    if (r[2].toInt() == 6) floatArrayOf(s6, raw6t, 6f) else r
                }.sortedBy { it[0] }
                if (ranked2[0][2].toInt() == 6) {
                    val gap2 = if (ranked2.size > 1) ranked2[1][0] - ranked2[0][0] else 9f
                    return SeatDigit(6, raw6t, gap2)
                }
            }
        }
        return SeatDigit(best, b[1], gap)
    }

    /** 路径1：纯亮度掩膜 + 4 邻域连通块。返回 -1 表示读不到。
     *  与路径2 共用 lum>=190，零颜色项。离线 gd_seat_v12_unified.py 全帧验证：
     *  th=190 只读出 9 帧真橙态帧、无假读数；th=200/220 会把余牌框环误读成
     *  294 个「6」/296 个「9」⇒ 阈值必须固定 SEAT_LUM_TH，不得抬高。 */
    private fun readCompSeat(px: IntArray, w: Int, h: Int, tpls: Map<Int, BooleanArray>): Int {
        val mask = BooleanArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            mask[i] = (r * 299 + g * 587 + b * 114) / 1000 >= SEAT_LUM_TH
        }
        val chars = mutableListOf<DigitBox>()
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val pts = mutableListOf<Int>()
        for (y in 0 until h) for (x in 0 until w) {
            val start = y * w + x
            if (!mask[start] || seen[start]) continue
            pts.clear()
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var minX = x; var maxX = x; var minY = y; var maxY = y
            while (sp > 0) {
                val cur = stack[--sp]
                pts.add(cur)                 // 只记录本块自己的像素
                val cx = cur % w
                val cy = cur / w
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0) { val n = cur - 1; if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                if (cx < w - 1) { val n = cur + 1; if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                if (cy > 0) { val n = cur - w; if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                if (cy < h - 1) { val n = cur + w; if (mask[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            // 与离线一致：面积/高/宽三条；旧版多加的 bw/bh<=1.2 会误杀部分数字。
            if (pts.size >= 60 && bh >= 16 && bw >= 5) {
                chars.add(DigitBox(minX, minY, maxX + 1, maxY + 1, pts.toIntArray()))
            }
        }
        if (chars.isEmpty() || chars.size > 2) return -1
        chars.sortBy { it.x0 }
        val sb = StringBuilder()
        for (c in chars) {
            val d = matchDigit(digitFeature(c, w), tpls)
            if (d < 0) return -1
            sb.append(d)
        }
        return sb.toString().toIntOrNull() ?: -1
    }

    /** 路径2：lum>=SEAT_LUM_TH 掩膜 → 去环（col/row>=比例阈值）→ 条带清残留 →
     *  列投影分割 → 超宽组切开 → 匹配。几何阈值按 ROI 尺寸比例取值，跨分辨率鲁棒
     *  （1920×864 蓝白截图 6/6 读对）。与路径1 共用同一亮度掩膜，零颜色项。 */
    private fun readLumSeat(px: IntArray, w: Int, h: Int, tpls: Map<Int, BooleanArray>): Int {
        val mask = BooleanArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            mask[i] = (r * 299 + g * 587 + b * 114) / 1000 >= SEAT_LUM_TH
        }
        val ringTh = maxOf(12, h * 55 / 100)
        val colth = maxOf(3, w * 7 / 100)
        val band = maxOf(6, h * 22 / 100)
        val hmin = maxOf(6, h * 22 / 100)
        val hmax = maxOf(14, h * 62 / 100)
        val wmax = maxOf(16, w * 55 / 100)
        // 去环竖柱
        val colsum = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) colsum[x]++
        for (x in 0 until w) if (colsum[x] >= ringTh) for (y in 0 until h) mask[y * w + x] = false
        // 去环横梁（重算 rowsum，避免把数字顶行误当环）
        val rowsum = IntArray(h)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) rowsum[y]++
        for (y in 0 until h) if (rowsum[y] >= ringTh) for (x in 0 until w) mask[y * w + x] = false
        // 清环角残留条带
        for (y in 0 until band) for (x in 0 until w) mask[y * w + x] = false
        for (y in (h - band) until h) for (x in 0 until w) mask[y * w + x] = false
        // 列投影分割
        val colsum2 = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) colsum2[x]++
        val groups = mutableListOf<IntArray>()
        var gx0 = -1; var gx1 = -1; var gap = 0
        for (x in 0 until w) {
            if (colsum2[x] >= colth) {
                if (gx0 < 0) { gx0 = x; gx1 = x }
                else if (gap <= 1) { gx1 = x }
                else { groups.add(intArrayOf(gx0, gx1)); gx0 = x; gx1 = x }
                gap = 0
            } else if (gx0 >= 0) gap++
        }
        if (gx0 >= 0) groups.add(intArrayOf(gx0, gx1))
        // v2.4 **超宽组自动切开**（11-13 全帧扫描发现）：两位数字只隔 1 列 JPEG 噪声空白时
        // 会被上面的 gap<=1 并成一格（实测下家「26」bw=23 超 wmax=18 → 整格拒识）。
        // 全帧 1036×3 座位扫描：切开后 下家 19.3%→23.6%、对家/上家不变、合计 20.8%→22.2%，
        // 是严格改进（不回退任何座位），故比调 gap 容差更稳。切点＝组内 colsum2 最低列。
        val splitGroups = mutableListOf<IntArray>()
        for (g in groups) {
            if (g[1] - g[0] + 1 > wmax) {
                var mid = g[0]; var mval = Int.MAX_VALUE
                for (x in g[0]..g[1]) if (colsum2[x] < mval) { mval = colsum2[x]; mid = x }
                splitGroups.add(intArrayOf(g[0], mid))
                splitGroups.add(intArrayOf(mid + 1, g[1]))
            } else splitGroups.add(g)
        }
        groups.clear(); groups.addAll(splitGroups)
        // 每列组取包围盒 + 识别
        val locals = mutableListOf<BooleanArray>()
        val sizes = mutableListOf<IntArray>()
        for (g in groups) {
            val a = g[0]; val b = g[1]
            var minY = h; var maxY = -1
            for (y in 0 until h) for (x in a..b) if (mask[y * w + x]) { if (y < minY) minY = y; if (y > maxY) maxY = y }
            if (maxY < 0) continue
            val bw = b - a + 1
            val bh = maxY - minY + 1
            if (bh < hmin || bh > hmax || bw < 4 || bw > wmax) continue
            val local = BooleanArray(bw * bh)
            for (y in minY..maxY) for (x in a..b) if (mask[y * w + x]) local[(y - minY) * bw + (x - a)] = true
            locals.add(local)
            sizes.add(intArrayOf(bw, bh))
        }
        if (locals.isEmpty() || locals.size > 2) return -1
        val sb = StringBuilder()
        for (k in locals.indices) {
            val feat = digitFeatureLocal(locals[k], sizes[k][0], sizes[k][1])
            val d = matchDigit(feat, tpls)
            if (d < 0) return -1
            sb.append(d)
        }
        return sb.toString().toIntOrNull() ?: -1
    }

    /** 0-9 模板匹配：返回 best；若 diff 超限或次选 gap 不足，返回 -1。 */
    private fun matchDigit(feat: BooleanArray, tpls: Map<Int, BooleanArray>): Int {
        var best = -1
        var bd = Float.MAX_VALUE
        var second = Float.MAX_VALUE
        for ((n, t) in tpls) {
            var diff = 0
            for (i in feat.indices) if (feat[i] != t[i]) diff++
            val d = diff.toFloat() / feat.size
            if (d < bd) { second = bd; bd = d; best = n }
            else if (d < second) second = d
        }
        if (best < 0 || bd > DIGIT_MAX_DIFF || second - bd < DIGIT_MIN_GAP) return -1
        return best
    }

    /** 用**该连通块自己的点集**重建字符二值图，再最近邻缩放到 24×32。
     *  旧版直接从整幅 mask 裁矩形，会把矩形内其它块（白框碎片）算进特征，导致 diff 0.4+。 */
    private fun digitFeature(c: DigitBox, roiW: Int): BooleanArray {
        val bw = c.x1 - c.x0
        val bh = c.y1 - c.y0
        val local = BooleanArray(bw * bh)
        for (p in c.pts) {
            val x = p % roiW - c.x0
            val y = p / roiW - c.y0
            if (x in 0 until bw && y in 0 until bh) local[y * bw + x] = true
        }
        return digitFeatureLocal(local, bw, bh)
    }

    /** 从已构造的局部二值图（bw×bh，行主序）最近邻缩放到 24×32。 */
    private fun digitFeatureLocal(local: BooleanArray, bw: Int, bh: Int): BooleanArray {
        return BooleanArray(DIGIT_W * DIGIT_H) { i ->
            val dx = i % DIGIT_W
            val dy = i / DIGIT_W
            // 与 PIL Image.resize(NEAREST) 一致：取目标像素中心对应的源像素。
            // 用 dx*bw/DW 的左对齐映射会让 22 张离线图里 3 张下家「26」读成 -1，
            // 中心采样后 22/22 与离线原逻辑完全一致。
            val sx = ((dx + 0.5f) * bw / DIGIT_W).toInt().coerceAtMost(bw - 1)
            val sy = ((dy + 0.5f) * bh / DIGIT_H).toInt().coerceAtMost(bh - 1)
            local[sy * bw + sx]
        }
    }

    /**
     * v2.3.5 C 项「大小王识别」——模板 IoU 匹配（用户 11-10：「打牌时大小王还认不清」）。
     *
     * 真机根因：出牌区里**数字牌中央花色点列**（5 个花色符号竖排、cy/h≈0.5 居中、
     * 填充率 0.48~0.61）与**大王 JOKER 竖标**（纯红 rr≈0.95、被字间空隙切成多段窄带）
     * 外形几乎一样，靠高度/宽窄/位置都分不出来——唯一稳的分法是**模板匹配(IoU)**。
     *
     * 算法（与离线原型 gd_v235_joker_knative.py 逐字等价、已交叉验证）：
     *  1. 暗像素掩膜 binarize_dark：黑/深灰/红/橙笔画；**排除蓝色 UI 与绿桌主导像素**
     *     （绿桌 46,132,78 亮度 85<120 会被当成暗，整张 ROI 淹没 → 旧版整局零检测的根因）。
     *  2. 列投影找「强竖笔画列」(need≈12%h)，合并相邻竖带恢复完整 JOKER 竖标（被字间空隙切开）。
     *  3. 候选归一化到 40×160 二值锚（最近邻），与 joker_col.png 模板算 IoU≥0.40 判王。
     *  4. 红占比 rr≥0.5 区分彩色大王 dw / 黑白小王 xw；单 ROI 最多一大一小两张王(NMS)。
     */
    private fun buildJokerOn(bmp: Bitmap): BooleanArray {
        val t = Bitmap.createScaledBitmap(bmp, JT_W, JT_H, true)
        val px = IntArray(JT_W * JT_H)
        t.getPixels(px, 0, JT_W, 0, 0, JT_W, JT_H)
        val on = BooleanArray(JT_W * JT_H)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
            // joker_col.png：笔画=白(255)、背景=黑(0)
            on[i] = (r + g + b) / 3 > 127
        }
        return on
    }

    private fun buildCandOn(dk: BooleanArray, w: Int, a0: Int, b0: Int, minY: Int, maxY: Int): BooleanArray {
        val rw = b0 - a0 + 1
        val span = maxY - minY + 1
        val on = BooleanArray(JT_W * JT_H)
        if (rw <= 1 || span <= 1) return on
        for (ty in 0 until JT_H) {
            val sy = minY + (ty * (span - 1)) / (JT_H - 1)
            for (tx in 0 until JT_W) {
                val sx = a0 + (tx * (rw - 1)) / (JT_W - 1)
                on[ty * JT_W + tx] = dk[sy * w + sx]
            }
        }
        return on
    }

    private fun iou(a: BooleanArray, b: BooleanArray): Float {
        var inter = 0; var union = 0
        for (i in a.indices) {
            if (a[i] && b[i]) inter++
            if (a[i] || b[i]) union++
        }
        return if (union == 0) 0f else inter.toFloat() / union
    }

    private fun detectJokers(frame: Bitmap, roi: Rect, frameW: Int, frameH: Int, jokerOn: BooleanArray?): List<CardHit> {
        if (jokerOn == null) return emptyList()
        val w = roi.width()
        val h = roi.height()
        if (w <= 0 || h <= 0) return emptyList()
        return try {
            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, roi.left, roi.top, w, h)
            val dk = BooleanArray(w * h)
            val red = BooleanArray(w * h)
            for (i in px.indices) {
                val p = px[i]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val lum = (r + g + b) / 3
                val isRed = r > 120 && r - g > 50 && r - b > 50
                val isBlack = lum < 120
                val isOrange = r > 170 && g > 90 && g < 215 && b < 140 && r - b > 70
                val blueUi = b > 135 && b - r > 55 && b - g > 25
                val greenish = g > r + 20 && g > b + 20
                val dark = (isRed || isBlack || isOrange) && !blueUi && !greenish
                dk[i] = dark
                red[i] = (isRed || isOrange) && !blueUi
            }
            val col = IntArray(w)
            for (x in 0 until w) {
                var c = 0
                for (y in 0 until h) if (dk[y * w + x]) c++
                col[x] = c
            }
            val need = maxOf((h * 0.12f).toInt(), 6)
            val runs = mutableListOf<Pair<Int, Int>>()
            var s = -1
            for (x in 0 until w) {
                if (col[x] >= need && s < 0) s = x
                if (col[x] < need && s >= 0) { runs.add(s to x - 1); s = -1 }
            }
            if (s >= 0) runs.add(s to w - 1)
            // 合并相邻强竖带（JOKER 各字母竖笔被字间空隙切开 → 并成一条）
            val gap = maxOf((w * 0.06f).toInt(), 3)
            val merged = mutableListOf<Pair<Int, Int>>()
            for ((a0, b0) in runs) {
                if (merged.isNotEmpty() && a0 - merged.last().second - 1 <= gap) {
                    merged[merged.lastIndex] = merged.last().first to b0
                } else merged.add(a0 to b0)
            }
            val margin = maxOf((w * 0.03f).toInt(), 6)
            val minW = maxOf((w * 0.006f).toInt(), 3)
            val maxW = (w * 0.25f).toInt()
            val out = mutableListOf<CardHit>()
            for ((a0, b0) in merged) {
                if (a0 < margin || b0 > w - 1 - margin) continue
                val rw = b0 - a0 + 1
                if (rw !in minW..maxW) continue
                var minY = h; var maxY = -1
                for (x in a0..b0) for (y in 0 until h) {
                    val i = y * w + x
                    if (dk[i]) { if (y < minY) minY = y; if (y > maxY) maxY = y }
                }
                if (maxY < 0) continue
                val span = maxY - minY + 1
                if (span < 0.52f * h) continue
                val box = GlyphBox(roi.left + a0, roi.top + minY, roi.left + b0, roi.top + maxY)
                if (whiteRingRatio(frame, box) < JOKER_WHITE_RING_MIN) continue
                val candOn = buildCandOn(dk, w, a0, b0, minY, maxY)
                val v = iou(jokerOn, candOn)
                if (v >= JOKER_IOU_MIN) {
                    var dc = 0; var rc = 0
                    for (x in a0..b0) for (y in minY..maxY) {
                        val i = y * w + x
                        if (dk[i]) { dc++; if (red[i]) rc++ }
                    }
                    val rr = if (dc > 0) rc.toFloat() / dc else 0f
                    val key = if (rr >= 0.5f) "dw" else "xw"
                    out.add(CardHit(box.x0, box.x1, key, 0f, "jokerTpl", 1f, rr, span, span.toFloat() / frameH, 8))
                }
            }
            // 非极大抑制：单 ROI 最多一大一小两张王（王炸）
            val kept = mutableListOf<CardHit>()
            val minGapX = maxOf((frameW * 0.04f).toInt(), 10)
            for (hit in out.sortedBy { it.x0 }) {
                if (kept.size >= 2) break
                if (kept.isEmpty() || hit.x0 - kept.last().x1 > minGapX) kept.add(hit)
            }
            if (kept.isNotEmpty()) Log.d(TAG, "joker ROI=$roi cands=${merged.size} hits=${kept.size} keys=${kept.map { it.key }}")
            kept
        } catch (e: Exception) {
            Log.e(TAG, "detectJokers EXCEPTION ${e.message}")
            emptyList()
        }
    }

    /**
     * 角标块内「橙黄」像素占比。逢人配＝红桃级牌，游戏把它印成橙黄色，
     * 实测真机 1920×864：逢人配 3♥ 角标 0.31，其余黑/红字角标一律 0.00。
     * 注意红桃/方块的**红色**字不满足 (r>190 && 110<g<205 && b<110)，不会被误判。
     */
    private fun orangeRatio(frame: Bitmap, box: GlyphBox): Float {
        return try {
            val w = (box.x1 - box.x0 + 1).coerceAtLeast(1)
            val h = (box.y1 - box.y0 + 1).coerceAtLeast(1)
            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, box.x0.coerceAtLeast(0), box.y0.coerceAtLeast(0), w, h)
            var c = 0
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                if (r > 170 && g > 90 && g < 215 && b < 140 && r - b > 70) c++
            }
            c.toFloat() / px.size
        } catch (e: Exception) { 0f }
    }

    /**
     * 🔴 v2.3 起手 27 张按「竖列」识别 —— 用户 2026-11-09 14:01 定稿规则。
     *
     * ① 只取牌左上角角标那条 y 带（HAND_GLYPH_Y_MIN..MAX）。真机实测：
     *    角标 y≈0.605H(上浮选中牌)/0.675H/0.744H，牌面中央大花色 y≈0.836H；
     *    旧版逐块扫描把大花色也当点数，39 块里混 12 块花色 → 分牌点根本不可靠。
     * ② 按 x 中心聚类成竖列（间距阈值 HAND_COL_GAP_RATIO），**一个竖列肯定是相同点数的牌**：
     *    同列多个角标投票定一个点数，列内块数＝该列张数；最多 HAND_MAX_COLUMNS=16 列。
     * ③ 逢人配（橙色角标列）位置铁律：左侧只能有大小王，右侧紧邻必须是正常级牌列。
     *    **逢人配的点数 = 右侧正常级牌列的点数**，两列合并计入同一个牌点 key，
     *    既不新开第 16 个浮窗列、也不记成大小王（用户「别统计错了」）。
     *    不依赖 CardState.level：级牌点数直接取右邻列识别结果，避免默认级牌 2 与真局不符。
     * ④ 每点数累计按 totalFor(k,108)（普通 8 张 / 王 2 张）**截断**，超出部分转 unknown
     *    （v2.3.4：不再一票否决整手）；总张数 20..29 才 ok=true。
     *    ok=false 时上层走全估算：27 张按容量比例**分摊进 15 列**，绝不瞎猜单点牌，
     *    也绝不让浮窗 15 列纹丝不动（旧版「只扣总数」假账已废止）。
     */
    fun scanHandColumns(frame: Bitmap, templates: Map<String, Bitmap>): HandScan {
        val W = frame.width
        val H = frame.height
        if (templates.isEmpty()) return HandScan(emptyList(), emptyList(), 0, false, "模板为空")
        val roi = Constants.handRoiPx(W, H)
        if (roi.left < 0 || roi.top < 0 || roi.right > W || roi.bottom > H ||
            roi.width() <= 0 || roi.height() <= 0)
            return HandScan(emptyList(), emptyList(), 0, false, "手牌ROI越界")
        return try {
            // 大小王 JOKER 竖标模板单独抽出做 IoU；tplFeature 只留 15 个点数模板。
            val jokerOn = templates["joker_col"]?.let { buildJokerOn(it) }
            val rankKeys = Constants.RANKS.map { it.key }.toSet()
            val tplFeature = templates.filterKeys { it in rankKeys }.mapValues { (_, tpl) ->
                binFeature(toGray(Bitmap.createScaledBitmap(tpl, GLYPH_W, GLYPH_H, true)))
            }
            val yMin = (Constants.HAND_GLYPH_Y_MIN * H).toInt()
            val yMax = (Constants.HAND_GLYPH_Y_MAX * H).toInt()
            val boxes = findGlyphBlocks(frame, roi, W, H)
                .filter { (it.y0 + it.y1) / 2 in yMin..yMax }
            val nBlocks = boxes.size
            if (boxes.isEmpty()) return HandScan(emptyList(), emptyList(), 0, false, "角标带无块", nBlocks)

            val gap = (W * Constants.HAND_COL_GAP_RATIO).toInt().coerceAtLeast(8)
            val sorted = boxes.sortedBy { (it.x0 + it.x1) / 2 }
            val groups = mutableListOf<MutableList<GlyphBox>>()
            for (b in sorted) {
                val cx = (b.x0 + b.x1) / 2
                val last = groups.lastOrNull()
                val lastCx = if (last == null) Int.MIN_VALUE
                             else (last.last().x0 + last.last().x1) / 2
                if (last != null && cx - lastCx <= gap) last.add(b)
                else groups.add(mutableListOf(b))
            }
            if (groups.size > Constants.HAND_MAX_COLUMNS)
                return HandScan(emptyList(), emptyList(), 0, false,
                    "列数${groups.size}>16，聚类异常", nBlocks)

            val jokers = detectJokers(frame, roi, W, H, jokerOn)
            val cols = mutableListOf<HandColumn>()
            val colCosts = mutableListOf<Map<String, Float>>()
            for ((colIdx, g) in groups.withIndex()) {
                val gx0 = g.minOf { it.x0 }
                val gx1 = g.maxOf { it.x1 }
                // 🔴 v2.3.5：不再「逐块投票取最多的点数」。真机列5 的 4 块里
                // 只有 1 块被 twoDigit 误判成 10、1 块匹成 6、2 块拒识，平票后
                // 整列投成 10×4。现改为保留**全量模板代价**，交给后面的降序 DP 定夺。
                val cost = columnScores(frame, g, tplFeature)
                colCosts.add(cost)
                val orange = g.maxOf { orangeRatio(frame, it) }
                // 🔴 v2.3.7：真机红色 JOKER 竖标就是「窄高块」（f00036 实测 12×60px，
                // slim=0.20、ratio=0.111）。H_RATIO_MAX 放宽后它已能过 findGlyphBlocks，
                // 直接按「窄高块 + 颜色」判王，不再依赖 joker_col 竖条模板 IoU
                // （该模板是合成的，真机整局从未命中 ⇒ 两局 xw/dw 恒 0）。
                val slimBox = g.firstOrNull { b ->
                    val bw = b.x1 - b.x0 + 1
                    val bh = b.y1 - b.y0 + 1
                    bw.toFloat() / bh.coerceAtLeast(1) < 0.30f &&
                        bh.toFloat() / H >= H_RATIO_JOKER_MIN
                }
                val slimKey = if (colIdx <= 1 && slimBox != null) {
                    val sub = cropSub(frame, slimBox)
                    val red = if (sub != null) redRatio(sub) else 0f
                    if (red >= JOKER_RED_THRESHOLD) "dw" else "xw"
                } else null
                // detectJokers（模板 IoU）只作兜底，不再作为唯一王判据。
                val jk = if (colIdx <= 1) jokers.firstOrNull { j ->
                    (j.x0 + j.x1) / 2 in gx0..gx1
                } else null
                val jokerKey = when {
                    slimKey != null && g.size <= Constants.totalFor(slimKey, Constants.DECK_GUANDAN) -> slimKey
                    jk != null && g.size <= Constants.totalFor(jk.key, Constants.DECK_GUANDAN) -> jk.key
                    else -> null
                }
                cols.add(HandColumn(gx0, gx1,
                    if (jokerKey != null) jokerKey else cost.minByOrNull { it.value }?.key,
                    g.size, orange >= Constants.WILD_ORANGE_MIN, jokerKey != null, orange))
            }

            // 相邻同点数列合并（v2.3.4 修「10 被拆成两列」）；全量代价按列块数加权同步。
            val mergedCols = mutableListOf<HandColumn>()
            val mergedCosts = mutableListOf<Map<String, Float>>()
            // 🔴 v2.3.7：只允许「边界真正紧挨」的相邻列合并（保留修「10 被拆成 1/0」
            // 的初衷）。真机 f00036 是 12~13 个牌点列、列心间距约 63px；旧逻辑只要
            // 相邻两列「局部最优 key」相同就合并，模板把 6/8/9 混淆时 12 列被并成
            // 7 列、单列 count 累加到 8 ⇒ 扣出「6×8 / A×6」这种荒唐向量。
            val maxAdjGap = (W * 0.006f).toInt().coerceAtLeast(6)
            for (i in cols.indices) {
                val c = cols[i]
                val last = mergedCols.lastOrNull()
                if (last != null && c.x0 - last.x1 <= maxAdjGap &&
                    !last.wild && !c.wild && !last.joker && !c.joker &&
                    last.key != null && last.key == c.key) {
                    val wa = last.count.toFloat(); val wb = c.count.toFloat()
                    val a = mergedCosts.last(); val b = colCosts[i]
                    mergedCosts[mergedCosts.lastIndex] = NON_JOKER_KEYS.associateWith { k ->
                        ((a[k] ?: HAND_DP_UNKNOWN_COST) * wa +
                                (b[k] ?: HAND_DP_UNKNOWN_COST) * wb) / (wa + wb)
                    }
                    mergedCols[mergedCols.lastIndex] =
                        last.copy(x1 = c.x1, count = last.count + c.count)
                } else { mergedCols.add(c); mergedCosts.add(colCosts[i]) }
            }

            // ===== 逢人配：橙黄列 + 位置冗余先验；点数并入右侧正常级牌列 =====
            val out = mergedCols.toMutableList()
            var wildIdx = out.indexOfFirst { it.wild }
            // 橙黄判据失效时的兜底：最左两列同点数 ⇒ 视为「逢人配 + 正常级牌」。
            if (wildIdx < 0 && out.size >= 2 && !out[0].joker && !out[1].joker &&
                out[0].key != null && out[0].key == out[1].key) {
                wildIdx = 0
                out[0] = out[0].copy(wild = true)
                Log.d(TAG, "橙色未命中，按位置先验把列0 判为逢人配")
            }
            var mergedKey: String? = null
            if (wildIdx >= 0 && wildIdx + 1 < out.size) {
                // 右邻列点数取全量代价的最优值（比逐块投票稳）；
                // 不再因位置/点数不合规直接 ok=false 整手作废 —— 那是旧版假账之源。
                mergedKey = mergedCosts[wildIdx + 1].minByOrNull { it.value }?.key
                    ?.takeIf { it in Constants.LEVELS }
                if (mergedKey != null) {
                    out[wildIdx] = out[wildIdx].copy(key = mergedKey)
                    out[wildIdx + 1] = out[wildIdx + 1].copy(key = mergedKey)
                    Log.d(TAG, "逢人配列 → 按右侧级牌列并入 $mergedKey")
                }
            }

            // ===== 普通点数区：降序先验 DP 指派（替代 LIS 踢列）=====
            // 理牌后普通点数从左到右严格降序（缺号跳号）；级牌/逢人配/大小王被提到最左。
            // 旧版逐列投票 + LIS 把「破坏降序」的列整列标 unknown，再由 spreadEstimate
            // 按容量比例摊回 15 列 ⇒ 制造 2/3/4 各 ±1 的次生偏差（两套账 Σ 都 81、
            // gap=0 全绿，逐列却错 12 张）。现在用全局最小代价的严格递减子序列指派：
            // 个别角标认错由左右列纠正，一列都不用作废，也就**没有任何估算摊回**。
            val skip = mutableSetOf<Int>()
            for (i in out.indices) if (out[i].joker) skip.add(i)
            if (wildIdx >= 0) { skip.add(wildIdx); skip.add(wildIdx + 1) }
            else skip.add(0)   // 无逢人配时，最左列通常是被提前的级牌列
            val cand = out.indices.filter { i -> i !in skip }
            if (cand.isNotEmpty()) {
                val assigned = assignDescending(cand.map { mergedCosts[it] })
                for (n in cand.indices) out[cand[n]] = out[cand[n]].copy(key = assigned[n])
                Log.d(TAG, "降序DP " + cand.indices.joinToString(" ") { n -> "列${cand[n]}=${assigned[n]}" })
            }

            val keys = mutableListOf<String>()
            var unknown = 0
            for (c in out) {
                if (c.key == null) unknown += c.count
                else for (i in 0 until c.count) keys.add(c.key!!)
            }
            // 🔴 v2.3.4：取消 over 一票否决（用户 11-10 实测「27 张根本没减」的直接死因）。
            // 旧版只要某点数超过牌库上限就 ok=false ⇒ 上层清空全部已认牌点、
            // 退化成「只扣总数 27」⇒ 浮窗 15 列一张不动。真机多检角标/王列误报造成的
            // 超限属于局部噪声，不该毁掉整手。现按牌库上限截断：超出部分转 unknown，
            // 由 CardState 摊回 15 列，账本仍严格守恒。
            val cappedKeys = mutableListOf<String>()
            val used = mutableMapOf<String, Int>()
            var overflow = 0
            for (k in keys) {
                val cap = Constants.totalFor(k, Constants.DECK_GUANDAN)
                val u = used.getOrDefault(k, 0)
                if (u < cap) { cappedKeys.add(k); used[k] = u + 1 } else overflow++
            }
            unknown += overflow
            // 🔴 v2.3.8（11-11 真机 20261111_112149 实证）：取消「块数 > 29 整手作废」。
            // 该局角标块 31 个 / 11 列本是正常摞牌（含 "10" 拆分、小花色、JOKER 竖标多检），
            // 旧判据 `total in MIN..(27+2)` 因 31>29 直接 ok=false ⇒ 上层拿不到任何逐张
            // ⇒ 宽限期到点后 startHandLump() 把 27 张均匀摊成 6,6,...,1,2 的假账
            // （用户实测「记录一开始又 6666666612，我只能重置」）。
            // 现在：多检只是局部噪声，裁到 27 张即可，绝不毁掉整手逐张结果。
            val safeKeys = cappedKeys.take(Constants.HAND_PER_SEAT)
            val dropped = cappedKeys.size - safeKeys.size
            unknown += dropped
            val total = safeKeys.size + unknown
            val ok = total >= MIN_HAND_ACCEPT && out.size in 2..Constants.HAND_MAX_COLUMNS
            val reason = "列${out.size} 张$total 逐张${safeKeys.size} 未知$unknown 裁$dropped" +
                    " 逢人配" + (if (wildIdx >= 0) "✓$mergedKey" else "无") + " | " +
                    out.joinToString(" ") { "${it.key ?: "?"}×${it.count}${if (it.wild) "*" else ""}" }
            Log.d(TAG, "scanHandColumns $reason ok=$ok blocks=$nBlocks overflow=$overflow")
            HandScan(out, if (ok) safeKeys else emptyList(), unknown, ok, reason, nBlocks)
        } catch (e: Exception) {
            Log.e(TAG, "scanHandColumns EXCEPTION ${e.message}")
            HandScan(emptyList(), emptyList(), 0, false, "异常:${e.message}")
        }
    }
    private const val MIN_HAND_ACCEPT = 20

    /** 兼容旧调用：只取已确定点数的牌点列表。 */
    fun scanHand(frame: Bitmap, templates: Map<String, Bitmap>): List<String> =
        scanHandColumns(frame, templates).keys

    /**
     * 🔴 v2.3.9 出牌区「大小王」检测（2026-11-13 真机正样本标定）。
     *
     * 旧 detectJokers 的真因：青绿桌布 (43,114,108) 的 lum=88<120 判 isBlack，
     * 而 greenish 判据 g>b+20 对 g≈b 的桌面不成立 ⇒ 整片桌布被当成暗笔画，
     * 列投影 246/252 列超阈、竖带从 x=0 连到 x=251，第一道 margin 就直接砍掉，
     * **连 joker_col 的 IoU 都没走到**。两局 480+218 条事件 xw/dw 恒 0。
     *
     * 新判据：王在出牌区是「完整白底竖牌」(参考系 46x62)，左侧竖排 JOKER 字母、
     * 右侧卡通人物。白底列投影找独立牌块（JOKER 字母把白底切碎，按 ≤24px 合并），
     * 再用配色分大小王：
     *   彩色大王 = 红色 JOKER 竖标 + 黄衣(gold>=0.10) + 高暗占比；
     *   蓝白小王 = 黑色 JOKER 竖标 + 蓝灰卡通(blueGray>=0.30)。
     * 验证：两局 89 个去重白底块逐格目视，6 个真王(4 小王+2 大王)全部命中，
     * 83 个非王(普通点数牌/广告/UI)零误报；覆盖 24 个含王 ROI。
     * 所有几何常量按 W/2400、H/1080 换算（2400×1080 唯一基准）。
     */
    private fun detectJokerCards(frame: Bitmap, roi: Rect, frameW: Int, frameH: Int,
                                 play13: Play13Recognizer.Proto? = null,
                                 seat: Int = -1): List<CardHit> {
        val w = roi.width()
        val h = roi.height()
        if (w <= 0 || h <= 0) return emptyList()
        // 🔴 11-30 方案C（用户定稿）：出牌区王改走「固定槽位整牌RGBA模板比对」。
        //   旧白底投影 bh/bw/颜色判据已废弃——它把相邻牌白边吞进 bh（f52 量成150，真值124），
        //   且「放宽 bh 上界到173」是治标错向。真机全库1042帧：三家王锚点固定(上403/下1889/对1151)、
        //   尺寸恒定94×124；整牌模板比对真王召回15/15、零误报、分离裕度0.119。
        //   双王(王炸)天然两槽位各比各的模板，无需旧 pair2 宽段猜测。
        if (play13 != null && play13.jokerDw != null && play13.jokerXw != null) {
            val sxT = frame.width.toFloat() / Constants.PLAY_REF_W
            val syT = frame.height.toFloat() / Constants.PLAY_REF_H
            val JWi = (Play13Recognizer.JW * sxT).toInt().coerceAtLeast(1)
            val JHi = (Play13Recognizer.JH * syT).toInt().coerceAtLeast(1)
            // 三家王整牌锚点左上（2400×1080 基准，来自16样本统计，全部一致）
            val anchors = arrayOf(
                intArrayOf(1151, 200),   // 对家
                intArrayOf(403, 363),    // 上家
                intArrayOf(1889, 363)    // 下家
            )
            val out = mutableListOf<CardHit>()
            // 🔴 只检查本家那一个固定槽位（seat=-1 时扫全部，兼容潜在调用）。
            val slots = if (seat in anchors.indices) listOf(seat) else anchors.indices.toList()
            for (s in slots) {
                val ax = (anchors[s][0] * sxT).toInt()
                val ay = (anchors[s][1] * syT).toInt()
                val m = Play13Recognizer.matchJokerAt(frame, ax, ay, play13) ?: continue
                val key = m.first ?: continue
                // 命中槽位即产 hit：x 覆盖整牌94px，下游按格中心归属（一张王落一格）。
                val hit = CardHit(ax, ax + JWi, key, m.second, "-", 1f, -1f, JHi, 0f, 8,
                    suit = key)
                out.add(hit)
                Log.d(TAG, "jokerTpl 槽$s key=$key d=${"%.3f".format(m.second)} x=[$ax,${ax + JWi}]")
            }
            if (out.isNotEmpty()) Log.d(TAG, "jokerTpl 命中=${out.map { it.key }}")
            return out
        }
        // ↓ 旧白底投影链路（仅王模板缺失时回退，正常不走到）
        return try {
            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, roi.left, roi.top, w, h)
            val white = BooleanArray(w * h)
            val dark = BooleanArray(w * h)
            val red = BooleanArray(w * h)
            val gold = BooleanArray(w * h)
            val blueGray = BooleanArray(w * h)
            val colorPx = BooleanArray(w * h)   // 🔴 11-18 叠放双王: 彩色(非灰)像素, 左侧竖排JOKER黑字母≈0
            for (i in px.indices) {
                val p = px[i]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val lum = (r + g + b) / 3
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                colorPx[i] = mx - mn > 45
                white[i] = mn > 175 && mx - mn < 45
                val isRed = r > 120 && r - g > 50 && r - b > 50
                val isBlack = lum < 120
                val isOrange = r > 170 && g > 90 && g < 215 && b < 140 && r - b > 70
                val blueUi = b > 135 && b - r > 55 && b - g > 25
                val greenish = g > r + 20 && g > b + 20
                dark[i] = (isRed || isBlack || isOrange) && !blueUi && !greenish
                red[i] = (isRed || isOrange) && !blueUi
                gold[i] = r > 150 && g > 95 && g < 220 && b < 150 && r - b > 55
                blueGray[i] = b > r + 8 && b > 100 && lum < 215
            }
            // 白底列投影：含王区白列峰值 62、非王区 <=20，分离干净
            val col = IntArray(w)
            for (x in 0 until w) {
                var c = 0
                for (y in 0 until h) if (white[y * w + x]) c++
                col[x] = c
            }
            val need = (h * 0.45f).toInt()
            val segs = mutableListOf<IntArray>()
            var s = -1
            for (x in 0 until w) {
                if (col[x] > need && s < 0) s = x
                if (col[x] <= need && s >= 0) { segs.add(intArrayOf(s, x - 1)); s = -1 }
            }
            if (s >= 0) segs.add(intArrayOf(s, w - 1))
            val joinGap = (frameW * 0.020f).toInt().coerceAtLeast(2)   // 24/1200：并回被 JOKER 字母切碎的白底
            val merged = mutableListOf<IntArray>()
            for (sg in segs) {
                if (merged.isNotEmpty() && sg[0] - merged.last()[1] - 1 <= joinGap) {
                    merged.last()[1] = sg[1]
                } else merged.add(intArrayOf(sg[0], sg[1]))
            }
            val bwMin = (frameW * 0.0233f).toInt()     // 28/1200
            val bwMax = (frameW * 0.0750f).toInt()     // 90/1200
            val okWMin = (frameW * 0.0333f).toInt()    // 40/1200
            val okWMax = (frameW * 0.0458f).toInt()    // 55/1200
            val okHMin = (frameH * 0.1019f).toInt()    // 55/540
            val okHMax = (frameH * 0.1296f).toInt()    // 70/540
            val minRows = (frameH * 0.0556f).toInt()   // 30/540
            val out = mutableListOf<CardHit>()
            for (mg in merged) {
                val a0 = mg[0]
                val b0 = mg[1]
                val bw = b0 - a0 + 1
                if (bw < bwMin || bw > bwMax) continue
                var y0 = h
                var y1 = -1
                var rowsOk = 0
                for (y in 0 until h) {
                    var c = 0
                    for (x in a0..b0) if (white[y * w + x]) c++
                    if (c > bw * 0.35f) {
                        rowsOk++
                        if (y < y0) y0 = y
                        if (y > y1) y1 = y
                    }
                }
                if (y1 < 0 || rowsOk < minRows) continue
                val bh = y1 - y0 + 1
                val lw = (bw * 0.40f).toInt().coerceAtLeast(1)
                val half = bh / 2
                var total = 0; var whiteN = 0; var darkN = 0
                var leftN = 0; var leftDarkN = 0; var leftRedN = 0; var leftColorN = 0
                var lowerN = 0; var lowerDarkN = 0
                var cartN = 0; var goldN = 0; var blueN = 0
                for (y in y0..y1) for (x in a0..b0) {
                    val i = y * w + x
                    total++
                    if (white[i]) whiteN++
                    if (dark[i]) darkN++
                    if (x - a0 < lw) {
                        leftN++
                        if (dark[i]) leftDarkN++
                        if (dark[i] && red[i]) leftRedN++
                        if (colorPx[i]) leftColorN++
                        if (y - y0 >= half) {
                            lowerN++
                            if (dark[i]) lowerDarkN++
                        }
                    } else {
                        cartN++
                        if (gold[i]) goldN++
                        if (blueGray[i]) blueN++
                    }
                }
                if (total == 0 || leftN == 0 || lowerN == 0 || cartN == 0) continue
                val fWhite = whiteN.toFloat() / total
                val fDark = darkN.toFloat() / total
                val fLeft = leftDarkN.toFloat() / leftN
                val fLower = lowerDarkN.toFloat() / lowerN
                val fRed = leftRedN.toFloat() / maxOf(1, leftDarkN)
                val fGold = goldN.toFloat() / cartN
                val fBlue = blueN.toFloat() / cartN
                val fLeftColor = leftColorN.toFloat() / leftN
                // 🔴 11-18 叠放双小王: 两王紧贴时白列连通成宽段(okWMax<bw<=2.2*okWMax),
                //   fBlue 被两牌稀释到 ~0.29。左侧竖排 JOKER 黑字母彩色率≈0.004，
                //   据此排除「AA/彩色牌叠放」误报（实测 AA 左半彩色率≈0.30）。
                val pair2 = fRed <= 0.12f && fBlue >= 0.22f && fWhite >= 0.60f && fWhite <= 0.85f &&
                    bw > okWMax && bw <= (2.2f * okWMax).toInt() && bh in okHMin..okHMax &&
                    fDark >= 0.035f && fLeftColor <= 0.10f
                if (pair2) {
                    val halfW = bw / 2
                    // 用 scale 字段编码 pairId，kept 去重时同一 pairId 允许留2张。
                    // +1000 避免与单牌的固定 scale=8 冲突。
                    val pid = a0 + 1000
                    out.add(CardHit(roi.left + a0, roi.left + a0 + halfW, "xw", 0f, "jokerV4", 1f,
                        fRed, bh, bh.toFloat() / frameH, pid))
                    out.add(CardHit(roi.left + a0 + halfW + 1, roi.left + b0, "xw", 0f, "jokerV4", 1f,
                        fRed, bh, bh.toFloat() / frameH, pid))
                    Log.d(TAG, "叠放双小王 ROI=$roi bw=$bw fBlue=${fBlue} fLC=${fLeftColor} pairId=$pid")
                    continue
                }
                val key = when {
                    fRed >= 0.75f && fGold >= 0.10f && fDark >= 0.18f -> "dw"
                    fRed <= 0.10f && fBlue >= 0.30f && fWhite >= 0.65f && fWhite <= 0.82f -> "xw"
                    else -> null
                }
                if (key == null) continue
                // 🔴 11-30 大王高diff认成J修复：真机 194300 f52 上家红色JOKER(大王)的
                //   白底段 bh=150 (> okHMax=139) 被宽高门槛挡掉 → detectJokerCards 返回空 →
                //   落到点模板认成 J(diff 0.314 硬认) → 该扣dw却扣J、dw全对局没扣。
                //   dw 的颜色判据(fRed>=0.75 && fGold>=0.10 && fDark>=0.18)极严，
                //   全库1042帧A/B：bh上界139→173 仅新增2处命中(194300 f51/f52 同一张真大王)、零假阳性。
                //   dw 单独放宽 bh 上界到 okHMax*1.25，xw 分支门槛不变。
                val bhMaxFor = if (key == "dw") (okHMax * 1.25f).toInt() else okHMax
                if (bw !in okWMin..okWMax || bh !in okHMin..bhMaxFor) continue
                // 下界留余量：1200x540 缩略帧放大 2x 做双线性插值时 dark 0.065→0.047、
                // leftDark 0.120→0.098，真机原生帧更锐利，两道下界按放大后的最差值留量。
                if (fDark < 0.035f || fWhite < 0.50f || fLeft < 0.08f || fLower < 0.06f) continue
                out.add(CardHit(roi.left + a0, roi.left + b0, key, 0f, "jokerV4", 1f,
                    fRed, bh, bh.toFloat() / frameH, 8))
            }
            val kept = mutableListOf<CardHit>()
            val minGapX = (frameW * 0.012f).toInt().coerceAtLeast(16)
            for (hit in out.sortedBy { it.x0 }) {
                if (kept.size >= 2) break
                if (hit.scale > 1000) {
                    // 叠放双王拆出的2张：同一 pairId 免间距去重、最多留2张
                    val same = kept.count { it.scale == hit.scale }
                    if (same < 2) { kept.add(hit); continue }
                }
                if (kept.isEmpty() || hit.x0 - kept.last().x1 > minGapX) kept.add(hit)
            }
            if (kept.isNotEmpty()) {
                Log.d(TAG, "jokerV4 ROI=$roi blocks=${merged.size} hits=${kept.size} keys=${kept.map { it.key }}")
            }
            kept
        } catch (e: Exception) {
            Log.e(TAG, "detectJokerCards EXCEPTION ${e.message}")
            emptyList()
        }
    }

    /**
     * 🔴 11-27 统一 83 张模板(play_templates)已删除。无参版保留仅为兼容旧签名，指向分座位 S0（Constants.PLAY_TPL_DIR）。
     * 真机出牌区主识别走 13点数+4花色 RGBA 模板(Play13Recognizer)；S0/S12 仅作回退。
     */
    fun loadPlayTemplates(ctx: Context): List<Pair<String, IntArray>> =
        loadPlayTemplates(ctx, Constants.PLAY_TPL_DIR)

    /**
     * 🔴 11-20 三家出牌区 15 张模板：按目录加载（对家 S0 / 上下家 S12）。
     * 与离线全量回放 gd_v15_fullreplay_verify 同一份资产，逐 feature 校验一致。
     * @param dir assets 下的模板目录名（play_tpl_s0 / play_tpl_s12）。
     */
    fun loadPlayTemplates(ctx: Context, dir: String): List<Pair<String, IntArray>> {
        val labels = mutableMapOf<String, String>()
        ctx.assets.open("$dir/labels.json").use { ins ->
            val txt = ins.bufferedReader(Charsets.UTF_8).readText()
            val obj = org.json.JSONObject(txt)
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                labels[k] = obj.getString(k)
            }
        }
        val out = mutableListOf<Pair<String, IntArray>>()
        for (name in labels.keys.sorted()) {
            val bmp = runCatching {
                ctx.assets.open("$dir/$name.png").use { ins ->
                    BitmapFactory.decodeStream(ins)
                }
            }.getOrNull() ?: continue
            val scaled = Bitmap.createScaledBitmap(bmp, GLYPH_W, GLYPH_H, true)
            out.add(labels[name]!! to binFeature(toGray(scaled)))
        }
        return out
    }

    /**
     * 出牌区单格点数识别（忠实移植 gd_play_reco.py::match_play_cell，combo 门控）。
     * 裁掉下方花色、只取顶部 50% 点数区 -> 32x40 binFeature -> 43 模板 Hamming 最优；
     * <=MATCH_THRESHOLD_PLAY 接受，否则拒识（漏张=可接受警告，非误读）。
     * combo：仅对家(seat==0)且 best/2nd 落在歧义秩集合 且 (2nd-best)<gap 时拒识。
     * @return (rank, bestDiff) 或 null（拒识/无效格）。
     */
    private fun matchPlayCellFull(
        frame: Bitmap, cx0: Int, gyTop: Int, cx1: Int, gyBot: Int,
        playTpl: List<Pair<String, IntArray>>, gap: Float, seat: Int
    ): Pair<String, Float>? {
        val x0 = maxOf(cx0, 0); val y0 = maxOf(gyTop, 0)
        val x1 = minOf(cx1, frame.width); val y1 = minOf(gyBot, frame.height)
        if (x1 <= x0 || y1 <= y0) return null
        val w = x1 - x0; val h = y1 - y0
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, x0, y0, w, h)
        val lum = IntArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
            lum[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        // 🔴 2026-11-18「来狠的」：单格 bbox 提取多策略取最优。
        // 根因（164131 实时日志证实）：真机原始帧上 top50% bbox 提取会偏，
        // 同一张牌 top50% 距离>0.20 拒识、full-height 却 <0.10 干净命中（bbox 串入相邻牌）。
        // 录屏 JPEG 帧无此问题，故离线回放全对、真机漏格。这里对每格试 3 种 bbox
        // 策略（top50% / top65% / full），取匹配距离最小的一个；某策略已很干净(<=0.10)
        // 则提前收敛。只在多策略间取更优，绝不放宽 MATCH_THRESHOLD_PLAY=0.12。
        data class BBox(val x0: Int, val x1: Int, val y0: Int, val y1: Int, val n: Int)
        fun extract(rows: Int): BBox? {
            var bx0 = w; var bx1 = -1; var by0 = h; var by1 = -1; var n = 0
            for (y in 0 until rows) for (x in 0 until w) {
                if (lum[y * w + x] < 150) {
                    n++
                    if (x < bx0) bx0 = x; if (x > bx1) bx1 = x
                    if (y < by0) by0 = y; if (y > by1) by1 = y
                }
            }
            if (n < 12 || bx1 <= bx0 || by1 <= by0) return null
            return BBox(bx0, bx1, by0, by1, n)
        }
        data class MatchRes(val rank: String, val d: Float, val secondR: String, val secondD: Float, val feat: IntArray)
        fun matchBBox(b: BBox): MatchRes? {
            val cw = b.x1 - b.x0 + 1; val ch = b.y1 - b.y0 + 1
            val crop = Bitmap.createBitmap(frame, x0 + b.x0, y0 + b.y0, cw, ch)
            val scaled = Bitmap.createScaledBitmap(crop, GLYPH_W, GLYPH_H, true)
            val feat = binFeature(toGray(scaled))
            var bestD = 2f; var bestR = ""; var secondD = 2f; var secondR = ""
            // 🔴 11-20 Bug3/Bug5：新模板 Qx/8x/7x 单独记录最优距离，原池"3"距离用于 8x margin 门控。
            var dQx = 2f; var d8x = 2f; var d7x = 2f; var d9x = 2f; var d8y = 2f; var d2x = 2f; var orig3D = 2f
            for ((lab, t) in playTpl) {
                if (t.size != GLYPH_W * GLYPH_H) continue
                var d = 0
                for (i in feat.indices) if (feat[i] != t[i]) d++
                val dd = d.toFloat() / feat.size
                when (lab) {
                    "Qx" -> if (dd < dQx) dQx = dd
                    "8x" -> if (dd < d8x) d8x = dd
                    "7x" -> if (dd < d7x) d7x = dd
                    "9x" -> if (dd < d9x) d9x = dd
                    "8y" -> if (dd < d8y) d8y = dd
                    "2x" -> if (dd < d2x) d2x = dd
                    else -> {
                        if (lab == "3" && dd < orig3D) orig3D = dd
                        if (dd < bestD) { secondD = bestD; secondR = bestR; bestD = dd; bestR = lab }
                        else if (dd < secondD) { secondD = dd; secondR = lab }
                    }
                }
            }
            // 🔴 11-20 综合门控（gd_gate_v3_ab 全量 58 处改善 0 回退）：
            //   6→Q：Qx≤0.10 且原判6；但 9x≤0.12 且比 Qx 更近时改 9（f65 真9 被 Qx 抢）。
            //   3→8/2：8x≤0.075、8y≤0.10、2x≤0.10 且都比原3近≥0.005，取距离最近者。
            //   J→7：7x≤0.10 且原判 J。原 best=WILD(级牌占位)/其它一律不动。
            val (pickR, pickD) = when {
                bestR == "6" && dQx <= NEW_TPL_GATE_DIST -> {
                    if (d9x <= NEW_9_GATE_DIST && d9x < dQx) "9" to d9x else "Q" to dQx
                }
                bestR == "3" -> {
                    var cr = bestR; var cd = bestD; var cbest = 2f
                    if (d8x <= NEW_8_GATE_DIST && (orig3D - d8x) >= NEW_8_GATE_MARGIN && d8x < cbest) {
                        cr = "8"; cd = d8x; cbest = d8x
                    }
                    if (d8y <= NEW_8Y_GATE_DIST && (orig3D - d8y) >= NEW_8_GATE_MARGIN && d8y < cbest) {
                        cr = "8"; cd = d8y; cbest = d8y
                    }
                    if (d2x <= NEW_2_GATE_DIST && (orig3D - d2x) >= NEW_8_GATE_MARGIN && d2x < cbest) {
                        cr = "2"; cd = d2x; cbest = d2x
                    }
                    cr to cd
                }
                bestR == "J" && d7x <= NEW_TPL_GATE_DIST -> "7" to d7x
                else -> bestR to bestD
            }
            if (pickR != bestR) { if (bestD > 0f) { secondD = bestD; secondR = bestR } }
            if (pickR.isEmpty()) return null
            return MatchRes(pickR, pickD, secondR, secondD, feat)
        }
        // 🔴 主策略 top50%（历史口径）：先跑它，成功就原样返回，绝不改动历史已认对的牌。
        // A/B 实证：若三策略无条件取最优，会把 14 处原本认对的 8 误改成 J（相邻牌串格），
        // 故多策略**只在主策略拒识时**才作兜底补认——只增不减、零误伤。
        val diag = StringBuilder()
        var cm: MatchRes? = null
        var usedBBox: BBox? = null
        val mainB = extract(maxOf(1, (h * 0.50f).toInt()))
        if (mainB != null) {
            cm = matchBBox(mainB)
            usedBBox = mainB
            cm?.let { diag.append("main:${it.rank}/${"%.3f".format(it.d)} ") }
        }
        if (cm == null || cm!!.d > MATCH_THRESHOLD_PLAY) {
            // 主策略拒识 → 才依次试 top65% / full 兜底
            for (rows in listOf(maxOf(1, (h * 0.65f).toInt()), h).distinct()) {
                val b = extract(rows) ?: continue
                val m = matchBBox(b) ?: continue
                diag.append("fb${rows}:${m.rank}/${"%.3f".format(m.d)} ")
                if (m.d <= MATCH_THRESHOLD_PLAY) { cm = m; usedBBox = b; break }
            }
        }
        val res = cm ?: run {
            Log.d(TAG, "playCellDiag seat=$seat x=$x0 $diag=> NONE")
            return null
        }
        if (res.d > MATCH_THRESHOLD_PLAY) {
            Log.d(TAG, "playCellDiag seat=$seat x=$x0 $diag=> REJECT(${res.rank}/${"%.3f".format(res.d)})")
            return null
        }
        val bestR = res.rank; val bestD = res.d; val secondD = res.secondD; val secondR = res.secondR
        val feat = res.feat
        Log.d(TAG, "playCellDiag seat=$seat x=$x0 $diag=> $bestR/${"%.4f".format(bestD)} " +
                "bbox=${usedBBox?.let { "${it.x0}..${it.x1},${it.y0}..${it.y1}" }}")
        // 🔴 11-16 7→J 第二道保险：真 J 距离全 ≤0.10，7 误认成 J 的高距离簇全 ≥0.15
        //   （0.10~0.15 是天然空白）。补 c67 真机小字 7 模板已根治本局，此门控防止
        //   跨局泛化不足时的漏网：best=J 且 dJ>0.10 且 7 与 J 距离差 <0.02 ⇒ 改判 7。
        //   绝不改 MATCH_THRESHOLD_PLAY=0.12。
        if (bestR == "J" && bestD > J7_GATE_DIST) {
            var d7 = 2f
            for ((lab, t) in playTpl) {
                if (lab != "7" || t.size != GLYPH_W * GLYPH_H) continue
                var d = 0
                for (i in feat.indices) if (feat[i] != t[i]) d++
                val dd = d.toFloat() / feat.size
                if (dd < d7) d7 = dd
            }
            if (d7 - bestD < J7_GATE_GAP) return "7" to bestD
        }
        val sgap = secondD - bestD
        if (gap > 0 && seat == 0 &&
            (bestR in AMB_RANKS_PLAY || secondR in AMB_RANKS_PLAY) && sgap < gap) return null
        return bestR to bestD
    }

    /** 🔴 11-16 出牌区逢人配（红桃级牌）颜色判据。
     *  用户亲述：一手 6 个 2 里有 1 张「粉色 2」其实是逢人配代替的。
     *  真机 085129 局 f152 对家实测：该格橙黄像素 758、其余格 0~129 ⇒ 阈值 0.045 可靠。
     *  橙色定义与 orangeRatio 一致（r>170,g∈(90,215),b<140,r-b>70），排除红桃/方块红字。
     *  返回该格橙黄像素占比。 */
    // 🔴 11-17：0.045→0.055。32局全量实测 51 格红桃/方块红字牌(K♥/10♦/4♥/J♣)
    //   橙占比落 0.045~0.052，被误判逢人配归并级牌列；真逢人配(085129 f152)为 0.1723。
    //   0.055 干净滤除红色字牌假橙，保留真逢人配，零回退。
    private const val WILD_PLAY_ORANGE_MIN = 0.055f
    // 🔴🔴 12-13 用户令「出牌区高橙围栏·全局版」：每格先判逢人配（图案成立才认配），
    //   凡最终没被确认为逢人配的牌，只要点数区橙占比≥此值 ⇒ 舍弃该格、等下一帧，
    //   绝不落回普通牌识别（f902 真逢人配Q 橙0.260 级绿0.154差阈值没过 → 降级判成方片QD，污染守恒）。
    //   🔴 12-12 旧版只在「橙白初筛达标分支的 else」内复核，初筛没达标/白底不够的超高橙牌会漏网；
    //      12-13 升级为全局围栏：移到整段逢人配判定之后、matchPlayCell54 之前，覆盖所有非配牌。
    //   实测(f902局逐格)：真逢人配点数区橙 0.260；正常牌(黑桃/红桃同花顺/方片/梅花) 0.000~0.038。
    //   0.12 远离两侧、零误伤；中低橙(<0.12)仍走原 matchPlayCell54，12-05 红牌被吞的旧bug不受影响。
    private const val WILD_PLAY_ORANGE_HIGH = 0.12f
    // 🔴 11-20 源头修复：红桃5(普通红桃牌)被 old 橙判据(0.0725≥0.055)误判成逢人配，
    //   强制归并级牌列 J（diff=0），模板其实认出 5@0.233——先认错、下游护栏全救不回。
    //   真逢人配=饱和橙黄(#FF8C1A 类 B≈68)，红桃5命中橙像素是"红字+白底抗锯齿"(B≈118)。
    //   实测命中橙像素里 B<100 占比：真逢人配 0.76~0.99，红桃5 仅 0.053。
    //   新判据：命中橙像素中深橙(B<100)占比 >=0.35 才算逢人配，红桃5天然被挡。
    private const val WILD_PLAY_DEEP_ORANGE_B = 100
    private const val WILD_PLAY_DEEP_ORANGE_FRAC = 0.35f
    private fun wildPlayOrangeRatio(frame: Bitmap, cx0: Int, gyTop: Int, cx1: Int, gyBot: Int): Float {
        val x0 = maxOf(cx0, 0); val y0 = maxOf(gyTop, 0)
        val x1 = minOf(cx1, frame.width); val y1 = minOf(gyBot, frame.height)
        if (x1 <= x0 || y1 <= y0) return 0f
        val w = x1 - x0; val h = y1 - y0
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, x0, y0, w, h)
            var c = 0      // 命中旧橙判据的像素数
            var deep = 0   // 其中深橙(B<100)像素数
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                if (r > 170 && g > 90 && g < 215 && b < 140 && r - b > 70) {
                    c++
                    if (b < WILD_PLAY_DEEP_ORANGE_B) deep++
                }
            }
            if (c == 0) return 0f
            // 深橙占比不足 => 是红字牌/白底抗锯齿，返回 0（绝不判逢人配）
            if (deep.toFloat() / c < WILD_PLAY_DEEP_ORANGE_FRAC) return 0f
            c.toFloat() / px.size
        } catch (e: Exception) { 0f }
    }

    // 🔴 11-20 花色符号指纹（用户亲述「用橙色♥分辨逢人配」）：
    //   逢人配＝红桃级牌，牌面「数字在下、花色符号在上」区域是【金黄填充♥】；
    //   普通红桃牌(红桃5/6/任意点数)同区域是【纯红实心♥】。实测对家下半部：
    //   真逢人配黄心占比 0.226、红心 0.002；红桃5 黄心 0.000、红心 0.240 —— 差 100 倍。
    //   🔴 与点数完全无关：红桃5/6/7/K 花色符号恒为纯红，只有逢人配是金黄。
    //   下方条件是【负向排除】：仅当明确是红心牌(红>>黄)时否决 wild 归并，
    //   只挡误判、不挡真逢人配（黄心牌不会被否决）。仅对家 idx=0 启用（几何已验证）。
    private fun wildPlayIsRedSuit(frame: Bitmap, cx0: Int, gyTop: Int, cx1: Int, gyBot: Int): Boolean {
        val x0 = maxOf(cx0, 0); val y0 = maxOf(gyTop, 0)
        val x1 = minOf(cx1, frame.width); val y1 = minOf(gyBot, frame.height)
        if (x1 <= x0 || y1 <= y0) return false
        val w = x1 - x0
        // 花色符号固定在格子下半部(60%~100%)，避开被高亮干扰的数字区
        val sy = y0 + (y1 - y0) * 3 / 5
        val h = y1 - sy
        if (h <= 0) return false
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, x0, sy, w, h)
            var yellow = 0; var red = 0
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                if (r > 190 && g > 150 && b < 150 && g - b > 40) yellow++   // 金黄♥
                if (r > 150 && g < 100 && b < 100) red++                     // 纯红♥
            }
            // 红心占主导 => 普通红桃牌 => 不是逢人配
            red > 40 && red.toFloat() > yellow.toFloat() * 1.5f
        } catch (e: Exception) { false }
    }

    // 🔴 11-17 逢人配白底护栏：真逢人配=白牌上橙黄牌角(白底≈0.50)，
    //   末段倒计时/结算动画整片橙黄高亮(白底≈0.12)。要求白底>=0.30 滤除动画帧。
    private const val WILD_PLAY_WHITE_MIN = 0.30f
    private fun wildPlayWhiteRatio(frame: Bitmap, cx0: Int, gyTop: Int, cx1: Int, gyBot: Int): Float {
        val x0 = maxOf(cx0, 0); val y0 = maxOf(gyTop, 0)
        val x1 = minOf(cx1, frame.width); val y1 = minOf(gyBot, frame.height)
        if (x1 <= x0 || y1 <= y0) return 0f
        val w = x1 - x0; val h = y1 - y0
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, x0, y0, w, h)
            var c = 0
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                if (r > 200 && g > 200 && b > 190 && (mx - mn) < 45) c++
            }
            c.toFloat() / px.size
        } catch (e: Exception) { 0f }
    }

    // 🔴 11-24 用户定稿「双区逢人配判据」的下半部分：花色区「黄心黄色占比」。
    //   把出牌格切两部分：上部点数区数橙(WILD_PLAY_ORANGE_MIN 不变)、下部花色区数黄心。
    //   实测(2400基准 WIN54 花色区)：真逢人配金黄♥占比 0.24~0.33；
    //   普通红桃牌 0.000、动画帧 0.02~0.06 —— 门槛 0.15 干净分离。
    //   🔴 只判花色区、与点数无关：红桃5/6/J/K 花色恒纯红，只有逢人配是金黄。
    private const val WILD_PLAY_YELLOW_MIN = 0.15f
    private fun wildPlayYellowRatio(frame: Bitmap, cx0: Int, y0: Int, cx1: Int, y1: Int): Float {
        val x0 = maxOf(cx0, 0); val yy0 = maxOf(y0, 0)
        val x1 = minOf(cx1, frame.width); val yy1 = minOf(y1, frame.height)
        if (x1 <= x0 || yy1 <= yy0) return 0f
        val w = x1 - x0; val h = yy1 - yy0
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, x0, yy0, w, h)
            var c = 0
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                if (r > 190 && g > 150 && b < 150 && g - b > 40) c++
            }
            c.toFloat() / px.size
        } catch (e: Exception) { 0f }
    }

    // 🔴 12-01 用户定稿「逢人配下半图案判据」：绿"级"字角标 + 白字。
    //   老判据下半只看黄心占比(>=0.15)，但大王 f444 的小丑黄帽黄心=0.765 比真逢人配(0.25)还高，
    //   上半橙=0.32 也比真逢人配(0.20)高 —— 上下两个单值都无法把大王和真逢人配分开。
    //   真逢人配下半【绿"级"字角标】：绿底(0.23~0.32) + 白字(绿区邻域白像素 0.15~0.18)；
    //   桌布假绿(f446/f815 大王浮在绿桌布上)：绿=0.264 但邻域白字=0.000；
    //   大王 f444：绿=0、白字=0。⇒「绿区邻域有白字」是逢人配独有的图案指纹，干净分离三者。
    //   采样带 = 花色窗底下方 y=suitY1+6..+48(2400基准)，x=cx0..+cellW(点数格左缘起，
    //   与 bestX ±8 搜索同源)；避开花色♥本身(suitY0..suitY1)与出牌区外的桌布文字。
    private const val WILD_GRADE_GREEN_MIN = 0.18f      // 绿底占比：真逢人配0.23~0.32
    private const val WILD_GRADE_WHITE_IN_MIN = 0.08f   // 绿区邻域白字占比：真逢人配0.15~0.18，桌布0.000
    /** 返回 Pair(绿占比, 绿区邻域白字占比)。返回值双达标才认逢人配。 */
    private fun wildPlayGradePattern(frame: Bitmap, cx0: Int, suitY1: Int, cellW: Int, sy: Float): Pair<Float, Float> {
        val x0 = maxOf(cx0, 0)
        val y0 = maxOf((suitY1 + 6 * sy).toInt(), 0)
        val x1 = minOf(cx0 + cellW, frame.width)
        val y1 = minOf((suitY1 + 48 * sy).toInt(), frame.height)
        if (x1 <= x0 || y1 <= y0) return 0f to 0f
        val w = x1 - x0; val h = y1 - y0
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, x0, y0, w, h)
            val green = BooleanArray(px.size)
            val white = BooleanArray(px.size)
            var gc = 0
            for (i in px.indices) {
                val r = (px[i] shr 16) and 0xff
                val g = (px[i] shr 8) and 0xff
                val b = px[i] and 0xff
                if (g > r + 20 && g > b + 20 && g > 80 && g < 205) { green[i] = true; gc++ }
                val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                if (r > 200 && g > 200 && b > 190 && mx - mn < 45) white[i] = true
            }
            if (gc == 0) return 0f to 0f
            // 手写膨胀2圈（无 scipy）：绿块邻域内的白像素占比 = "级"字的白笔画
            val dil = green.copyOf()
            repeat(2) {
                val d = dil.copyOf()
                for (y in 0 until h) for (x in 0 until w) {
                    val i = y * w + x
                    if (dil[i]) {
                        if (x > 0) d[i - 1] = true
                        if (x + 1 < w) d[i + 1] = true
                        if (y > 0) d[i - w] = true
                        if (y + 1 < h) d[i + w] = true
                    }
                }
                System.arraycopy(d, 0, dil, 0, w * h)
            }
            var wi = 0
            for (i in px.indices) if (white[i] && dil[i]) wi++
            (gc.toFloat() / px.size) to (wi.toFloat() / dil.count { it })
        } catch (e: Exception) { 0f to 0f }
    }

    /**
     * 自动记牌单帧：按各出牌区「本手张数 Δ」（由余牌框剩余降幅给定）驱动，用三家统一几何
     * 精确切 Δ 格，逐格识别点数。Δ=0（余牌框未降）或未知(-1)时该家不切格、不记账。
     * 大小王由 detectJokerCards 预检拦截；其余点数走 matchPlayCellFull（43 簇模板 + combo 门控）。
     * 🔴 11-16：wildKey 非空时，橙黄（逢人配）格的点数强制归并为级牌列，
     *    绝不按模板认出的「2/J」记账（用户：逢人配＝红桃级牌并入级牌列）。
     */
    fun scanFrame(
        frame: Bitmap, templates: Map<String, Bitmap>, deltas: IntArray,
        playTpl: List<Pair<String, IntArray>>, wildKey: String = "",
        playTplS0: List<Pair<String, IntArray>> = emptyList(),
        playTplS12: List<Pair<String, IntArray>> = emptyList(),
        play13: Play13Recognizer.Proto? = null,
        // 🔴 11-29 尾牌拒识：某家进入末手（余牌<=1/断流/名次徽章）时置 true，
        //   该家每格 dr>TAIL_DR_MAX 一律拒识（宁可漏、绝不把空桌布/倒计时图标认成牌）。
        //   正常期全程 false，真牌高diff(f346 五张10=0.38)不受影响。
        tailStrict: BooleanArray = BooleanArray(3)
    ): ScanResult {
        val W = frame.width
        val H = frame.height
        // 🔴 11-20 三家出牌区 15 张模板：idx==0 对家用 S0，上/下家用 S12。
        //   两套都非空时启用分座位；否则回退到统一 playTpl（兼容旧调用）。
        val bySeat = playTplS0.isNotEmpty() && playTplS12.isNotEmpty()
        Log.d(TAG, "=== scanFrame START ${W}x${H} tpl=${templates.size} playTpl=${playTpl.size} bySeat=$bySeat deltas=${deltas.toList()}")
        if (!bySeat && playTpl.isEmpty()) {
            Log.w(TAG, "ABORT: 出牌区模板为空")
            return ScanResult(emptyList(), emptyList())
        }
        val sx = W / Constants.PLAY_REF_W
        val sy = H / Constants.PLAY_REF_H
        val byRoi = mutableListOf<List<String>>()
        // 🔴 11-16：出牌区逢人配张数改为真实统计（旧版恒 0，导致「配 打N/剩X」永远不更新）。
        val byRoiWild = mutableListOf<Int>()
        val byRoiConf = mutableListOf<List<Float>>()   // 与 byRoi 同序的 bestD，供整帧合集优选
        val byRoiSuits = mutableListOf<List<String>>() // 🔴 11-27 与 byRoi 同序的逐张花色（备用）
        val byRoiDiag = mutableListOf<String>()        // 🔴 11-30 逐格诊断（纯记录旁路）
        val allHits = mutableListOf<CardHit>()
        val rois = Constants.playRoisPx(W, H)
        for (idx in rois.indices) {
            val roi = rois[idx]
            // 🔴 11-20 按座位选 15 张模板：对家 S0、上/下家 S12；未启用分座位则用统一 playTpl。
            val seatTpl = if (bySeat) (if (idx == 0) playTplS0 else playTplS12) else playTpl
            val d = deltas.getOrElse(idx) { -1 }
            if (d !in 1..8) {
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList())
                // 🔴 11-29 花色串"?" bug修复：byRoiSuits 必须与 byRoi 同步补位，否则索引错位→整手花色丢。
                byRoiSuits.add(emptyList())
                // 🔴 11-30 用户确认：无余牌框Δ=不需要辨识 ⇒ 本家不记录（占位"-"保持三家顺序），
                //   窗口外不写诊断文字。jpg 由 recorder 每帧照存，不受此影响。
                byRoiDiag.add("-")
                continue
            }
            if (roi.left < 0 || roi.top < 0 || roi.right > W || roi.bottom > H ||
                roi.width() <= 0 || roi.height() <= 0
            ) {
                Log.w(TAG, "skip bad ROI $roi (frame ${W}x${H})")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList())
                // 🔴 11-29 花色串"?" bug修复：byRoiSuits 必须与 byRoi 同步补位，否则索引错位→整手花色丢。
                byRoiSuits.add(emptyList())
                byRoiDiag.add("-")   // ROI 越界：无有效出牌区，不记诊断
                continue
            }
            // 王预检（🔴 11-30 方案C：固定槽位整牌模板比对；王模板缺失时回退旧白底投影）
            val jokers = detectJokerCards(frame, roi, W, H, play13, idx)
            val g = Constants.PLAY_GEOM[idx]
            val gyTop = (g.gyTop * sy).toInt()
            val cellH = (g.gyH * sy).toInt()
            val cellW = (g.cellW * sx).toInt().coerceAtLeast(1)
            val hits = mutableListOf<CardHit>()
            var wildCount = 0
            // 🔴 11-30 用户令「闹钟围栏要整张出牌区：有动画影响不管5张6张都舍弃」：
            //   整手体检——d 格里任意一格在 nominal±8 内都找不到白牌底（四边白框<0.45），
            //   说明这一手被橙色倒计时闹钟/空桌布/结算动画污染，整手舍弃、不产任何 hit。
            //   必须在王预检/逢人配/点数各分支之前拦，才能真正"整手"生效。
            if (!handAllWhiteFrame(frame, idx, d, sx, sy)) {
                Log.d(TAG, "★★整手白框围栏 roi=$idx Δ=$d → 舍弃整手（动画/空桌布）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(白框围栏:动画/空桌布/结算)")   // 🔴 11-30 旁路诊断
                continue
            }
            // 🔴 12-12 外边缘黑球围栏：牌上方本该绿桌布，某格压进大块黑色球道具 ⇒ 整手舍弃。
            //   补 handAllWhiteFrame 盲区（白框只测牌身四边、不测牌上方绿桌布带）。专治 f579 右上黑球。
            if (!handTopBlackFence(frame, idx, d, sx, sy)) {
                Log.d(TAG, "★★整手外缘黑球围栏 roi=$idx Δ=$d → 舍弃整手（牌上方黑色球侵入）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(外缘黑球:牌上方绿桌布带黑色侵入)")   // 旁路诊断
                continue
            }
            // 🔴 12-03 第四道围栏：半透明气泡/浮层盖住空位伪造假牌（白底骗过白框围栏），
            //   任一张牌点数区近乎纯白无笔画 ⇒ 整手舍弃，下一帧干净再认。
            if (!handNoGhostCard(frame, idx, d, sx, sy)) {
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(半透明覆盖:气泡/浮层假牌)")   // 🔴 12-03 旁路诊断
                continue
            }
            // 🔴 12-01 用户定稿「牌下缘白边落稳判据」：三家指定牌下缘白边必须是白牌实体，
            //   否则说明牌还在下落动画中（f189 上移79px露绿）或闹钟/空桌布压根无牌 ⇒ 整手舍弃。
            //   与白框围栏并存（两者都过才认），专治白框围栏挡不住的动画帧认错。
            if (!handBottomWhiteOk(frame, idx, d, sx, sy)) {
                Log.d(TAG, "★★整手牌下缘白边落稳围栏 roi=$idx Δ=$d → 舍弃整手（动画未落稳/无牌）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(下缘白边:动画未落稳/无牌)")   // 🔴 12-01 旁路诊断
                continue
            }
            // 🔴 12-03 用户定稿「白边溢出围栏」：牌身放大一圈(动画未落稳)时下缘白边越过落稳位、
            //   溢出带仍有大片白 ⇒ 整手舍弃，等下一帧落稳再认（144205 f618 对家9♦→8H 漏6张）。
            //   与上面两道互补：那两道挡「白边太小/没有」，这道挡「白边过大/过长」。
            if (!handOverflowOk(frame, idx, sx, sy)) {
                Log.d(TAG, "★★整手白边溢出围栏 roi=$idx Δ=$d → 舍弃整手（动画放大未落稳）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(白边溢出:动画放大未落稳)")   // 🔴 12-03 旁路诊断
                continue
            }
            // 🔴 12-03 第五道围栏「牌顶边不齐」：同手各格白牌顶边 y 最大−最小 >= 8px ⇒
            //   牌还在下落/飞入途中（170313 f447 首格 4♦ 被认成 JH，spread=13）⇒ 整手舍弃；
            //   下一帧落稳（f448 spread=4）pending 不清、重新整帧认满，不会漏牌。
            if (!handTopSpreadOk(frame, idx, d, sx, sy)) {
                Log.d(TAG, "★★整手顶边不齐围栏 roi=$idx Δ=$d → 舍弃整手（动画未落稳）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(顶边不齐:动画未落稳)")   // 🔴 12-03 旁路诊断
                continue
            }
            // 🔴 12-12 第六道围栏「牌顶绝对位移」：牌顶冒出点数窗口上边界 P0 超过 3px ⇒
            //   整手飞入未落稳（f614 六张一起偏高 6px、格间齐但绝对位移超标，前五道全放行）。
            //   与「顶边不齐」互补：那道测格间参差，这道测相对 nominal 格线的绝对 Y 位移。
            //   下一帧落稳牌顶回到 P0+2~+4，pending 不清、重新整帧认满，不会漏牌。
            if (!handTopRiseOk(frame, idx, d, sx, sy)) {
                Log.d(TAG, "★★整手牌顶绝对位移围栏 roi=$idx Δ=$d → 舍弃整手（飞入未落稳）★★")
                byRoi.add(emptyList()); byRoiWild.add(0); byRoiConf.add(emptyList()); byRoiSuits.add(emptyList())
                byRoiDiag.add("${d}格|整手舍弃(牌顶位移:飞入未落稳)")   // 🔴 12-12 旁路诊断
                continue
            }
            // 🔴 11-13 真机 20261113_145548/f00084：一张王牌白底宽约 46px（1200 参考系），
            // 会横跨「按余牌框 Δ 切出的」2~3 个格。旧版每格都 firstOrNull 命中同一张王，
            // Δ=2 时产出 dw,dw（画面里其实只有 1 张彩色大王）⇒ 凭空多扣 1 张。
            // 给每个王命中加「已归属」标记：一张王只能落进一个格。
            val jokerUsed = BooleanArray(jokers.size)
            val cellNotes = mutableListOf<String>()   // 🔴 11-30 每格一句诊断，循环末拼进 byRoiDiag
            for (k in 1..d) {
                val cx0 = Constants.playCellX0(idx, d, k, sx).toInt()
                val cx1 = cx0 + cellW
                if (cx0 < 0 || cx1 > W || gyTop < 0 || gyTop + cellH > H) {
                    cellNotes.add("格$k:越界舍弃")
                    continue
                }
                val center = (cx0 + cx1) / 2f
                // 🔴 12-01 14:35 用户令「把左44辨认王放在原来单张王(整牌预检)的前边，没找到还有后边兜底」：
                //   左44升级为 ±8 搜 x 口径（单张真王16/16、单张普通牌21样本零误报），提前为第一优先；
                //   整牌预检(固定锚点94×124)退为兜底——左44搜x没认出的格才走它。
                //   多王叠放 step≈43、每张露左43px含JOKER字母 ⇒ 逐格各认一张；相邻格搜索窗
                //   [cx0-8,cx0+8] 与 [cx0+35,cx0+51] 不重叠，一格最多认一张王。
                //   y0 用王顶（非点数区），保证窗口覆盖整张竖牌 JOKER 字母。
                if (play13 != null && play13.jokerDwL44 != null && play13.jokerXwL44 != null) {
                    val jokerTopY = when (idx) { 0 -> 200; 1 -> 363; 2 -> 363; else -> -1 }
                    val jy0 = (jokerTopY * sy).toInt()
                    val wm = Play13Recognizer.matchJokerL44Search(frame, cx0, jy0, play13)
                    if (wm != null) {
                        val jkey = wm.first
                        // 去重：整牌预检列表里中心最近的那张王标记已用，兜底时不再重复认同一张。
                        val usedJi = jokers.indices.filter { !jokerUsed[it] }
                            .minByOrNull { j -> kotlin.math.abs(center - (jokers[j].x0 + jokers[j].x1) / 2f) }
                        if (usedJi != null &&
                            kotlin.math.abs(center - (jokers[usedJi].x0 + jokers[usedJi].x1) / 2f) <= cellW * 1.5f) {
                            jokerUsed[usedJi] = true
                        }
                        val hit = CardHit(cx0, cx1, jkey, 0f, "-", 1f, -1f, cellH, 0f, 8, suit = jkey)
                        hits.add(hit); allHits.add(hit)
                        Log.d(TAG, "★★jokerL44搜索 roi=$idx 格$k x=${wm.second} → $jkey (主判·搜x)")
                        cellNotes.add("格$k:${diagSuitCn(jkey)}(王角标)")
                        continue
                    }
                }
                // 整牌预检（固定槽位94×124）退为兜底：左44搜x没认出的格才走这里。
                // 🔴 11-21 bug B：未用王里取「中心最近」者（一张王仍只落一格，历史 bug 不复发）。
                val ji = jokers.indices
                    .filter { !jokerUsed[it] }
                    .minByOrNull { j -> kotlin.math.abs(center - (jokers[j].x0 + jokers[j].x1) / 2f) }
                if (ji != null && kotlin.math.abs(center - (jokers[ji].x0 + jokers[ji].x1) / 2f) <= cellW * 1.5f) {
                    jokerUsed[ji] = true
                    val hit = CardHit(cx0, cx1, jokers[ji].key, 0f, "-", 1f, -1f, cellH, 0f, 8,
                        suit = jokers[ji].key)  // 王花色=王类型本身
                    hits.add(hit); allHits.add(hit)
                    cellNotes.add("格$k:${diagSuitCn(jokers[ji].key)}(王预检)")
                    continue
                }
                // 🔴 11-24 用户定稿「双区逢人配判据」：把出牌格切上下两部分——
                //   ① 上部点数区(WIN54 点数行 360..416 / 对家198..254)：橙黄占比不变(>=0.055+深橙)；
                //   ② 下部花色区(WIN54 花色行 418..452 / 对家256..290)：黄心占比 >=0.15(提高)。
                //   两样同时成立才判逢人配；否则视为「点数/花色无法判断」→ 拒识该格、等下一帧，
                //   绝不让 engine4 把橙J按字形认成 J(这正是 f156 漏归 A 的旧错)。
                //   白底护栏(>=0.30)保留：挡 f064 整片橙黄动画帧(双区也过但白底仅0.06)。
                val syWin = frame.height.toFloat() / Constants.PLAY_REF_H
                val w54 = WIN54[idx.coerceIn(0, 2)]
                // 点数区(WIN54 上半)：对家198..254、上/下家360..416；花色区(下半)：256..290 / 418..452
                val rankY0 = (w54[0] * syWin).toInt()
                val rankY1 = (w54[1] * syWin).toInt()
                val suitY0 = (w54[2] * syWin).toInt()
                val suitY1 = (w54[3] * syWin).toInt()
                // 🔴 11-29 诊断版：无论走哪条分支，每格先打一行全比值日志，定位「静默丢格」。
                //   原逻辑只在橙白都过才算黄心/红否决；现在提前全部算出，判定式保持等价。
                val orangeDiag = wildPlayOrangeRatio(frame, cx0, rankY0, cx1, rankY1)
                val whiteDiag = wildPlayWhiteRatio(frame, cx0, gyTop, cx1, gyTop + cellH)
                val yellowDiag = wildPlayYellowRatio(frame, cx0, suitY0, cx1, suitY1)
                // 🔴 12-01 下半图案判据：花色窗底下方绿"级"字角标 + 白字（真逢人配独有）。
                //   采样 x=cx0..+cellW(点数格左缘)，y=suitY1+6..+48(2400基准)。
                val gradePat = wildPlayGradePattern(frame, cx0, suitY1, cellW, sy)
                val gradeGreenDiag = gradePat.first
                val gradeWhiteDiag = gradePat.second
                val gradeOk = gradeGreenDiag >= WILD_GRADE_GREEN_MIN && gradeWhiteDiag >= WILD_GRADE_WHITE_IN_MIN
                // 对家纯红♥排除：红心牌下部是纯红，黄心占比天然不达标，此处双重保险
                val redSuitDiag = idx == 0 && wildPlayIsRedSuit(frame, cx0, gyTop, cx1, gyTop + cellH)
                Log.d(TAG, "出牌格诊断 roi=$idx 格$k x=$cx0 d=$d Δ格数=$d " +
                    "橙=${"%.3f".format(orangeDiag)} 白=${"%.3f".format(whiteDiag)} " +
                    "黄=${"%.3f".format(yellowDiag)} 级绿=${"%.3f".format(gradeGreenDiag)} 级白=${"%.3f".format(gradeWhiteDiag)} " +
                    "红否决=$redSuitDiag wildKey=$wildKey")
                if (wildKey.isNotEmpty() &&
                    orangeDiag >= WILD_PLAY_ORANGE_MIN &&
                    whiteDiag >= WILD_PLAY_WHITE_MIN) {
                    // 🔴 12-01 下半必须是「黄♥ + 绿级字(带白字)」图案，两者缺一不可：
                    //   大王 f444 黄心0.765/橙0.32都超标，但绿级字=0 ⇒ 挡住；
                    //   桌布假绿 f446 绿0.264但白字=0 ⇒ 挡住。
                    if (yellowDiag >= WILD_PLAY_YELLOW_MIN && gradeOk && !redSuitDiag) {
                        val hit = CardHit(cx0, cx1, wildKey, 0f, "-", 1f, -1f, cellH, 0f, 8,
                            suit = "H")  // 逢人配按铁律=红桃级牌
                        hits.add(hit); allHits.add(hit)
                        wildCount++
                        Log.d(TAG, "出牌区逢人配 roi=$idx 格$k 图案成立→归并 $wildKey 橙=${"%.3f".format(orangeDiag)} 黄=${"%.3f".format(yellowDiag)} 级绿=${"%.3f".format(gradeGreenDiag)} 级白=${"%.3f".format(gradeWhiteDiag)}")
                        cellNotes.add("格$k:逢人配$wildKey(橙${"%.2f".format(orangeDiag)}/黄${"%.2f".format(yellowDiag)}/级${"%.2f".format(gradeGreenDiag)})")
                        // 图案成立=真逢人配，已认到；跳过后面"其他牌"级，避免同一格重复扣。
                        continue
                    } else {
                        // 🔴 12-05 治本（用户令「从头循环：王→逢人配→其他牌」）：
                        //   橙+白初筛达标但下半图案不成立（黄心不足/无绿级字/红否决）→
                        //   旧逻辑在此静默丢格 + 无条件 continue，直接跳过"其他牌"点数识别，
                        //   导致 ♠10♥10♣10♦10 这类红牌被"红否决"吞掉第4张 → 整手认不满 → 永久漏4张。
                        //   改为：不吞格、不 continue，落回下面 matchPlayCell54（"其他牌"级），
                        //   让每一帧都从头走全三级链。真逢人配走上面图案成立分支，不受影响。
                        //   ⚠️ 这里绝不 add cellNotes：交给 matchPlayCell54 记（认出记点数、认不出记
                        //   "不认识"），否则 recognized 计数翻倍会把认不满误判成认满。
                        //   准确性由 matchPlayCell54 自身 dr<=0.32/margin 门控 + 五道整手围栏兜底。
                        Log.d(TAG, "★★出牌区疑似逢人配 roi=$idx 格$k 图案不成立→落回其他牌★★ 橙=${"%.3f".format(orangeDiag)} 白=${"%.3f".format(whiteDiag)} 黄=${"%.3f".format(yellowDiag)} 级绿=${"%.3f".format(gradeGreenDiag)} 级白=${"%.3f".format(gradeWhiteDiag)} 红否决=$redSuitDiag")
                        // 🔴 12-13：局部高橙复核上移为「全局围栏」（见下方 matchPlayCell54 之前），
                        //   本分支只记录图案不成立，不再在这里 continue；统一由全局围栏裁决。
                    }
                    // 🔴 图案不成立时不 continue：自然落下去走 matchPlayCell54（"其他牌"级）。
                }
                // 🔴🔴 12-13 用户令「出牌区高橙围栏·全局版」：先查逢人配——
                //   上面图案成立的真逢人配已经 hits.add + continue 记走；能走到这里的一律是
                //   「最终没被确认为逢人配」的牌（含三类：初筛没达标/白底不够/图案不成立）。
                //   这类牌只要点数区橙占比超标(>=WILD_PLAY_ORANGE_HIGH) ⇒ 舍弃该格、转下一帧，
                //   绝不落回 matchPlayCell54 认成别的花色点数（f902 真配Q 被认成方片QD）。
                //   ⚠ 王分支在前面已 continue，不经过本围栏（王不适用橙判据）。
                //   中低橙(<0.12)仍照常走 matchPlayCell54，12-05「红牌被吞致整手漏4张」旧bug不动。
                if (orangeDiag >= WILD_PLAY_ORANGE_HIGH) {
                    Log.d(TAG, "★★高橙全局围栏舍弃 roi=$idx 格$k 橙=${"%.3f".format(orangeDiag)}≥${"%.2f".format(WILD_PLAY_ORANGE_HIGH)} 非逢人配→转下一帧★★")
                    cellNotes.add("格$k:高橙围栏舍弃(橙${"%.2f".format(orangeDiag)})")
                    continue
                }
                // 🔴 2026-11-14：出牌区单格识别改用 43 簇模板 + combo 门控（matchPlayCellFull，
                // 忠实移植 gd_play_reco.py::match_play_cell）。旧版 findGlyphBlocks+matchGlyph（15 秩模板）
                // 在漂移局把 7 顶部50%截断成 6，制造 7→6 误读；combo 门控把歧义格拒识为漏张（可接受警告）。
                // 🔴 2026-11-21 下家单张左切根治（用户洞察：单张牌右缘无邻牌，可整体左移）：
                //   下家右缘钉死 L=a-cw(Δ+1)，单张 Δ=1 时格左缘=1894，把双字符「10」的"1"左半
                //   切掉⇒二值畸变拒识(距c32b 0.138>0.12)。此前补 c10_leftcut 逐帧模板只增益2格，
                //   改几何左移-2px 则全部单张10认出(11/11)。只动模板匹配入参 x0，王预检/逢人配
                //   判据仍用原cx0..cx1(不受影响)。全库A/B(48局164单张帧,正常模板无leftcut):
                //   正确率 122→128、认错0；f95 距c32b 0.1375→0.0758。−1~−3等效、−6崩、禁全局移。
                // 🔴 2026-11-21 16:05 双张左切根治（承接单张左移）：下家右缘钉死 L=a-cw(Δ+1)，
                //   Δ=2 时 k1 左缘=1850 把「10」的"1"左半切掉⇒拒识；整体左移-3px 后 k1/k2
                //   在当前 c32 单一下能被认出(距0.022~0.045)，可彻底删掉粗体专用模板 c32b。
                //   全量48局1561格A/B：GAIN6/LOSS0/CHG1(该CHG是修正真机把红桃10误记成2)。
                //   仅 idx==2 生效，且只动模板匹配入参；王预检/逢人配判据仍用原 cx0..cx1。
                val shiftX = if (idx == 2) (if (d == 1) 2 else if (d == 2) 3 else 0) else 0
                val matchX0 = cx0 - shiftX
                val matchX1 = cx1 - shiftX
                if (play13 != null) {
                    // 🔴 11-27 17:05：出牌区唯一识别器 = 13点数+4花色 RGBA 模板（与起手同款）。
                    //   54整牌模板链路已抹掉。王/逢人配/级牌分支已在前面拦截。
                    val r54 = matchPlayCell54(frame, matchX0, idx, play13)
                    if (r54 != null) {
                        val key = r54[0] as String; val suit = r54[1] as String
                        val dr = r54[2] as Float; val ds = r54[3] as Float
                        // 🔴 11-29 尾牌拒识（用户令：宁可漏、绝不认错）：末手态该家 dr>TAIL_DR_MAX(0.32) 一律不认。
                        //   假牌 f145 闹钟认成4(dr0.312)、f148 空桌布认成10(dr0.390)、
                        //   f153 结算认成10(dr0.446/0.450) —— 12-01 起这类假牌主要由「牌下缘白边围栏+
                        //   整手白框围栏」在逐格识别前整手舍弃，dr 门槛退为第二道闸；放宽到 0.32 放行
                        //   0.305 级真牌(181211 上家末手第3张A)。正常期 tailStrict=false 不生效。
                        if (tailStrict.getOrElse(idx) { false } && dr > TAIL_DR_MAX) {
                            Log.d(TAG, "★★尾牌拒识 roi=$idx 格$k $key$suit dr=${"%.3f".format(dr)}>${"%.2f".format(TAIL_DR_MAX)} →宁可漏★★")
                            cellNotes.add("格$k:不认识(尾牌拒识 $key dr=${"%.3f".format(dr)}>${"%.2f".format(TAIL_DR_MAX)})")
                        } else {
                        // diff 记点数距 dr（下游守恒/置信只看相对大小），花色距写日志供核对
                        // 🔴 11-27：suit 随 hit 落 events（备用，不进记账）；点数 key 仍进浮窗账本。
                        val hit = CardHit(cx0, cx1, key, dr, "-", 1f, -1f, cellH, 0f, 8, suit = suit)
                        hits.add(hit); allHits.add(hit)
                        Log.d(TAG, "play13rgba roi=$idx 格$k → $key$suit dr=${"%.3f".format(dr)} ds=${"%.3f".format(ds)} x=${r54[4]} matchX0=$matchX0 shiftX=$shiftX 橙=${"%.3f".format(orangeDiag)} 白=${"%.3f".format(whiteDiag)} 黄=${"%.3f".format(yellowDiag)}")
                        cellNotes.add("格$k:${diagSuitCn(suit)}$key(距${"%.3f".format(dr)})")
                        }
                    } else {
                        // 🔴 11-29 诊断版：识别返回 null（异常）也要留痕，防静默丢格找不到出处
                        Log.d(TAG, "★★play13rgba roi=$idx 格$k 返回null丢格★★ matchX0=$matchX0 shiftX=$shiftX 橙=${"%.3f".format(orangeDiag)} 白=${"%.3f".format(whiteDiag)} 黄=${"%.3f".format(yellowDiag)}")
                        cellNotes.add("格$k:不认识(模板拒识 dr≥0.32/margin<0.004)")
                    }
                } else {
                    val m = matchPlayCellFull(frame, matchX0, gyTop, matchX1, gyTop + cellH, seatTpl, GAP_PLAY, idx)
                    if (m != null) {
                        // 🔴 11-17：c_grade8 模板标签占位符 WILD（带级标动画帧，点数=当前级牌）。
                        //   按本局图标级牌动态替换，避免级牌≠8 的局把带级标帧误认成 8；
                        //   wildKey 未知时拒收该帧（宁可漏记，绝不记入非法 key）。
                        if (m.first == "WILD" && wildKey.isEmpty()) {
                            cellNotes.add("格$k:不认识(WILD但级牌未知)")
                            continue
                        }
                        val key = if (m.first == "WILD") wildKey else m.first
                        val hit = CardHit(cx0, cx1, key, m.second, "-", 1f, -1f, cellH, 0f, 8)
                        hits.add(hit); allHits.add(hit)
                        cellNotes.add("格$k:$key(回退模板 距${"%.3f".format(m.second)})")
                    }
                }
            }
            byRoi.add(hits.map { it.key })
            byRoiConf.add(hits.map { it.diff })
            byRoiSuits.add(hits.map { it.suit })
            byRoiWild.add(wildCount)
            // 🔴 11-30 用户令「每帧出一个结果，对照 jpg 查因」：拼本家逐格串。
            //   末尾附 认/Δ + 是否舍弃（认不满 Δ 即整手不扣，正是 f339 那种情况）。
            val recognized = cellNotes.count { !it.contains("不认识") && !it.contains("舍弃") }
            val verdict = if (recognized == d) "认满${d}/${d}→提交" else "认${recognized}/${d}→舍弃(整手不扣)"
            byRoiDiag.add("${d}格|$verdict|" + cellNotes.joinToString("|"))
            Log.d(TAG, "playROI[$idx] Δ=$d 命中=${hits.map { it.key }} 王预检=${jokers.size} 逢人配=$wildCount")
        }
        val res = ScanResult(byRoi, allHits, byRoiWild, byRoiConf, byRoiSuits, byRoiDiag)
        Log.d(TAG, "=== scanFrame END count=${res.count()} wild=${byRoiWild.toList()}")
        return res
    }

    /**
     * 出牌区单格识别：在给定格图区域（约 22×30，已按三家几何切出）内，用
     * 「非白且非绿级标」的墨迹掩膜（覆盖黑/红/金——金色逢人配点数也认得出）绑定字形方框，
     * 最近邻重采样到 GLYPH_W×GLYPH_H，再与 15 类实拍模板比二值形状。
     * 大小王不在此处理（由 detectJokerCards 预先拦截后透传）。返回点数 key，认不出返回 null。
     */
    private fun playCellMatch(
        frame: Bitmap, cx0: Int, cy0: Int, cx1: Int, cy1: Int,
        tplFeature: Map<String, IntArray>
    ): String? {
        if (cx1 <= cx0 || cy1 <= cy0) return null
        val w = cx1 - cx0; val h = cy1 - cy0
        if (w < 6 || h < 6) return null
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, cx0, cy0, w, h)
        val ink = BooleanArray(w * h)
        var bx0 = w; var bx1 = -1; var by0 = h; var by1 = -1; var n = 0
        for (y in 0 until h) for (x in 0 until w) {
            val p = px[y * w + x]
            val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            val isGreen = g > r + 25 && g > b + 25 && lum < 200   // 绿级标（逢人配专属标记）排除
            val isInk = lum < 215 && !isGreen
            if (isInk) {
                ink[y * w + x] = true
                n++
                if (x < bx0) bx0 = x; if (x > bx1) bx1 = x
                if (y < by0) by0 = y; if (y > by1) by1 = y
            }
        }
        if (n < 6 || bx1 <= bx0 || by1 <= by0) return null
        val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
        val pw = (bw * 0.12f).toInt().coerceAtLeast(1)
        val ph = (bh * 0.12f).toInt().coerceAtLeast(1)
        val sx0 = (bx0 - pw).coerceAtLeast(0)
        val sy0 = (by0 - ph).coerceAtLeast(0)
        val sx1 = (bx1 + pw).coerceAtMost(w - 1)
        val sy1 = (by1 + ph).coerceAtMost(h - 1)
        val cw = sx1 - sx0 + 1; val ch = sy1 - sy0 + 1
        // 重采样墨迹到 GLYPH_W×GLYPH_H（最近邻，与 binFeature 同口径）
        val feat = IntArray(GLYPH_W * GLYPH_H)
        for (j in 0 until GLYPH_H) for (i in 0 until GLYPH_W) {
            val sxi = (sx0 + i * cw / GLYPH_W).coerceAtMost(w - 1)
            val syi = (sy0 + j * ch / GLYPH_H).coerceAtMost(h - 1)
            feat[j * GLYPH_W + i] = if (ink[syi * w + sxi]) 1 else 0
        }
        val best = bestTwo(listOf(feat), tplFeature, NON_JOKER_KEYS) ?: return null
        if (best.diff > MATCH_THRESHOLD_GLYPH) return null
        if (best.runnerUpDiff - best.diff < MIN_RUNNER_GAP) return null
        return best.key
    }

    /** ROI 内红/黑点数字符连通块（4 邻域），按实测 heightRatio 滤花色小图标与 UI 大字。 */
    private fun findGlyphBlocks(frame: Bitmap, roi: Rect, frameW: Int, frameH: Int): List<GlyphBox> {
        val w = roi.width()
        val h = roi.height()
        val px = IntArray(w * h)
        return try {
            frame.getPixels(px, 0, w, roi.left, roi.top, w, h)
            val dark = BooleanArray(w * h)
            for (i in px.indices) {
                val p = px[i]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val red = r > 120 && r - g > 50 && r - b > 50
                val black = r < 90 && g < 90 && b < 90
                // 🔴 v2.3.5 A3：逢人配（红桃级牌）的角标是橙黄色，既不满足 red
                // （r-g 常只有 40 左右）也不满足 black ⇒ 旧掩膜把最左整列漏掉，
                // orange 全 0.000、wildIdx=-1、7 少扣 1 张。橙黄必须单独入掩膜。
                val orange = r > 170 && g > 90 && g < 215 && b < 140 && r - b > 70
                val blueUi = b > 135 && b - r > 55 && b - g > 25   // 余牌框
                dark[i] = (red || black || orange) && !blueUi
            }
            val seen = BooleanArray(w * h)
            val stack = IntArray(w * h)
            val raw = mutableListOf<GlyphBox>()
            for (y in 0 until h) for (x in 0 until w) {
                val start = y * w + x
                if (!dark[start] || seen[start]) continue
                var sp = 0
                stack[sp++] = start
                seen[start] = true
                var minX = x; var maxX = x; var minY = y; var maxY = y
                while (sp > 0) {
                    val cur = stack[--sp]
                    val cx = cur % w
                    val cy = cur / w
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    if (cx > 0) { val n = cur - 1; if (dark[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cx < w - 1) { val n = cur + 1; if (dark[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cy > 0) { val n = cur - w; if (dark[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cy < h - 1) { val n = cur + w; if (dark[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                }
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                val ratio = bh.toFloat() / frameH
                val slim = bw.toFloat() / bh.coerceAtLeast(1) < 0.30f
                val minW = (frameW * 0.004f).toInt().coerceAtLeast(4)
                val maxW = (frameW * 0.030f).toInt().coerceAtLeast(20)
                val normal = ratio >= H_RATIO_PLAY_MIN && ratio <= H_RATIO_PLAY_MAX && !slim
                val joker = ratio >= H_RATIO_JOKER_MIN && ratio <= H_RATIO_MAX && slim
                if ((normal || joker) && bw in minW..maxW) {
                    raw.add(GlyphBox(roi.left + minX, roi.top + minY, roi.left + maxX, roi.top + maxY))
                }
            }
            mergeFragments(raw, frameW, frameH)
        } catch (e: Exception) {
            Log.e(TAG, "findGlyphBlocks EXCEPTION ${e.message}")
            emptyList()
        }
    }

    /**
     * 合并同一 y 带内紧邻碎片：典型是「10」被拆成「1」「0」两个连通块。
     *
     * v2.3.1 修「77733 整手漏牌」真根因（离线严格复刻帧 250 对家 ROI 实证）：
     * 旧版主排序键是 `((y0+y1)/2)/yTol` 的**整数除法**，y 中心 215 与 216 会被劈到
     * 组 17 / 18，导致同一行五个角标的 x 顺序被打乱（1157 排到 1070 前面）；
     * 随后 `b.x0 - cur.x1 <= gap` 对**负间隙**恒真，x=1070、1113 两块被 1157 那块
     * 吞掉 ⇒ 5 张 77733 只剩 3 张（7/3/3）。真机表现就是「整手零命中 / 少记」。
     * 现在：① 只按 x0 排序；② 间隙须落在 [-overlapTol, gap]（允许「1」「0」
     * 实测 -2px 的小重叠，禁掉 -113/-70px 那种大幅 x 倒退）；
     * ③ 两块都窄且合并后宽高比 <=1.0，才允许粘（只针对裂开的「1」「0」）。
     * 相邻两张牌的角标间隙实测 16~19px（>gap=7）、单块宽高比 0.62~0.65（>0.58），
     * 三道判据任一都能挡住，绝不把整手牌粘成一块；也不会误伤 v2.1.2 修好的「10」。
     */
    private fun mergeFragments(src: List<GlyphBox>, frameW: Int, frameH: Int): List<GlyphBox> {
        if (src.isEmpty()) return emptyList()
        val gap = (frameW * 0.003f).toInt().coerceAtLeast(3)
        val yTol = (frameH * 0.012f).toInt().coerceAtLeast(5)
        val overlapTol = (frameW * MERGE_OVERLAP_RATIO).toInt().coerceAtLeast(2)
        val sorted = src.sortedBy { it.x0 }
        val out = mutableListOf<GlyphBox>()
        var cur = sorted[0]
        for (i in 1 until sorted.size) {
            val b = sorted[i]
            val dc = (cur.y0 + cur.y1) / 2
            val db = (b.y0 + b.y1) / 2
            val dist = b.x0 - cur.x1
            val curH = (cur.y1 - cur.y0 + 1).coerceAtLeast(1)
            val bH = (b.y1 - b.y0 + 1).coerceAtLeast(1)
            val curW = cur.x1 - cur.x0 + 1
            val bW = b.x1 - b.x0 + 1
            val bothSlim = curW.toFloat() <= curH * MERGE_SLIM_RATIO &&
                    bW.toFloat() <= bH * MERGE_SLIM_RATIO
            val mergedW = b.x1 - cur.x0 + 1
            val mergedH = maxOf(cur.y1, b.y1) - minOf(cur.y0, b.y0) + 1
            val shapeOk = mergedW.toFloat() / mergedH.coerceAtLeast(1) <= MERGE_MAX_WH
            if (dist >= -overlapTol && dist <= gap &&
                kotlin.math.abs(db - dc) <= yTol && bothSlim && shapeOk) {
                cur = GlyphBox(cur.x0, minOf(cur.y0, b.y0), maxOf(cur.x1, b.x1), maxOf(cur.y1, b.y1))
            } else {
                out.add(cur)
                cur = b
            }
        }
        out.add(cur)
        return out
    }

    /**
     * 白牌背景校验（v2.1.2）：统计字符块外扩 8px 环带里「近白像素」占比。
     * 牌点字符一定印在白牌上；上家 ROI 左缘切进来的绿色斜条 / 余牌框碎片周围是木纹与蓝底。
     * 22 张真机图实测：真字符 0.70~1.00（67 个），UI 碎片 0.00~0.03（4 个）。
     * 旧版这 4 个碎片因 slim + ratio>=0.065 走 JOKER 分支，会被**误记成小王**污染账本。
     */
    private fun whiteRingRatio(frame: Bitmap, box: GlyphBox): Float {
        return try {
            val pad = WHITE_RING_PAD
            val x0 = (box.x0 - pad).coerceAtLeast(0)
            val y0 = (box.y0 - pad).coerceAtLeast(0)
            val x1 = (box.x1 + pad + 1).coerceAtMost(frame.width)
            val y1 = (box.y1 + pad + 1).coerceAtMost(frame.height)
            if (x1 <= x0 || y1 <= y0) return 0f
            val w = x1 - x0
            val h = y1 - y0
            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, x0, y0, w, h)
            val ix0 = box.x0 - x0
            val iy0 = box.y0 - y0
            val ix1 = (box.x1 - x0).coerceAtMost(w - 1)
            val iy1 = (box.y1 - y0).coerceAtMost(h - 1)
            var white = 0
            var total = 0
            for (y in 0 until h) for (x in 0 until w) {
                if (x in ix0..ix1 && y in iy0..iy1) continue   // 只统计环带，排除字符本身
                val p = px[y * w + x]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                if (mn > 180 && mx - mn < 40) white++
                total++
            }
            if (total == 0) 0f else white.toFloat() / total
        } catch (e: Exception) {
            Log.e(TAG, "whiteRingRatio EXCEPTION ${e.message}")
            0f
        }
    }

    /**
     * v2.3.1 闭合孔拓扑分类：返回 0=无孔 / 1=单孔 / 2=双孔且面积相近 / -1=算不出。
     *
     * 「孔」＝字符笔画围出的亮背景连通块，且**不接触裁切块边界**（触边的是牌面留白）。
     * 只依赖拓扑，不受字体粗细、红黑颜色、缩放影响；这是把 8 从 3/6/9 里分开的
     * 唯一稳定判据。真实角标实证：8 的孔 [156,190]、6 的 [216]、4 的 [112]、
     * A 的 [67]、Q 的 [26,384]、3/7/J/K/5 的 [] —— 与模板孔型完全一致。
     */
    private fun holeClass(sub: Bitmap): Int {
        val w = sub.width
        val h = sub.height
        if (w < 6 || h < 6) return -1
        return try {
            val px = IntArray(w * h)
            sub.getPixels(px, 0, w, 0, 0, w, h)
            val bg = BooleanArray(w * h)
            for (i in px.indices) {
                val p = px[i]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                bg[i] = (r * 299 + g * 587 + b * 114) / 1000 >= 150
            }
            val seen = BooleanArray(w * h)
            val stack = IntArray(w * h)
            val areas = mutableListOf<Int>()
            val minArea = (w * h * HOLE_MIN_AREA_RATIO).toInt().coerceAtLeast(8)
            for (y in 0 until h) for (x in 0 until w) {
                val s0 = y * w + x
                if (!bg[s0] || seen[s0]) continue
                var sp = 0
                stack[sp++] = s0
                seen[s0] = true
                var area = 0
                var touch = false
                while (sp > 0) {
                    val c = stack[--sp]
                    area++
                    val cx = c % w
                    val cy = c / w
                    if (cx == 0 || cy == 0 || cx == w - 1 || cy == h - 1) touch = true
                    if (cx > 0) { val n = c - 1; if (bg[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cx < w - 1) { val n = c + 1; if (bg[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cy > 0) { val n = c - w; if (bg[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                    if (cy < h - 1) { val n = c + w; if (bg[n] && !seen[n]) { seen[n] = true; stack[sp++] = n } }
                }
                if (!touch && area >= minArea) areas.add(area)
            }
            if (areas.isEmpty()) 0 else {
                areas.sortDescending()
                if (areas.size >= 2 && areas[1].toFloat() / areas[0] >= HOLE_TWIN_RATIO) 2 else 1
            }
        } catch (e: Exception) {
            Log.e(TAG, "holeClass EXCEPTION ${e.message}")
            -1
        }
    }

    /** 字符块 → 32×40 二值特征 → 模板匹配；同时写入科学的「高度」属性。 */
    private fun matchGlyph(
        frame: Bitmap, box: GlyphBox, tplFeature: Map<String, IntArray>, frameH: Int,
        requireWhiteRing: Boolean = true
    ): CardHit? {
        return try {
            val pad = 3
            val x0 = (box.x0 - pad).coerceAtLeast(0)
            val y0 = (box.y0 - pad).coerceAtLeast(0)
            val x1 = (box.x1 + pad + 1).coerceAtMost(frame.width)
            val y1 = (box.y1 + pad + 1).coerceAtMost(frame.height)
            if (x1 <= x0 || y1 <= y0) return null
            val sub = Bitmap.createBitmap(frame, x0, y0, x1 - x0, y1 - y0)
            val glyphH = box.y1 - box.y0 + 1
            val ratio = glyphH.toFloat() / frameH
            val bw = box.x1 - box.x0 + 1
            val slim = bw.toFloat() / glyphH.coerceAtLeast(1) < 0.30f
            // v2.1.2：**先做白牌背景校验，且必须放在 JOKER 分支之前**。
            // 否则绿色斜条/余牌框碎片会被 slim+ratio 判成 JOKER，直接记一张小王。
            // v2.2：手牌区牌挨得极密，「环带」里全是邻牌的花色与字符，近白占比被拉到
            // 0.2 以下（离线实测 39 块只剩 12 块通过），会把起手牌误杀到凑不满 20 张。
            // 手牌 ROI 已把范围限定在牌面区，故 scanHand 传 requireWhiteRing=false。
            if (requireWhiteRing) {
                val whiteRing = whiteRingRatio(frame, box)
                if (whiteRing < WHITE_RING_MIN) {
                    Log.d(TAG, "glyph REJECT non-white bg ${"%.2f".format(whiteRing)} h=$glyphH w=$bw")
                    return null
                }
            }
            // JOKER 竖排长字母不做形状匹配，按「红色 / 多彩」区分彩色大王、黑白小王。
            // 🔴 v2.3.5：真机有一条 1px 宽、90px 高的 UI 竖线碎片走这条分支被判成小王
            // （起手列12 xw 的根因）；加最小宽度 + 白牌环带两道闸，普通牌绝不误判成王。
            if (slim && ratio >= H_RATIO_JOKER_MIN &&
                bw >= (frameH * 0.008f).toInt().coerceAtLeast(4) &&
                whiteRingRatio(frame, box) >= WHITE_RING_MIN
            ) {
                val red = redRatio(sub)
                val sat = colorfulRatio(sub)
                val key = if (red >= JOKER_RED_THRESHOLD || sat >= 0.25f) "dw" else "xw"
                return CardHit(box.x0, box.x1, key, 0f, "-", 1f, red, glyphH, ratio,
                    if (ratio >= H_RATIO_HAND_MIN) 10 else 8)
            }
            val gray = toGray(Bitmap.createScaledBitmap(sub, GLYPH_W, GLYPH_H, true))
            val feat = binFeature(gray)
            val scale = if (ratio >= H_RATIO_HAND_MIN) 10
                        else if (ratio >= H_RATIO_PLAY_MIN) 8 else 0
            // 🔴 v2.3.5 A2：2 孔且两孔面积相近是「8」的唯一拓扑特征（Q 的小尾巴孔已归 1 类）。
            // 旧版仍拿 8 模板比形状，真 8 的 top1 是 3(0.211)、8 模板 0.306 超过 0.270
            // ⇒ 整列被拒识成 unknown。这里直接按拓扑定 8，不再受模板质量拖累。
            val hc = holeClass(sub)
            if (hc == 2) {
                Log.d(TAG, "glyph 2-HOLE -> 8 (拓扑唯一) h=$glyphH w=$bw")
                return CardHit(box.x0, box.x1, "8", 0.18f, "hole2", 1f,
                    -1f, glyphH, ratio, scale)
            }
            // v2.3.1 闭合孔拓扑先圈定候选，再比形状 —— 修「8 被认成 3」。
            // v2.3.5：王模板一律排除（普通「2」的次优曾是 xw，抖动就误报王）。
            val allowed = when (hc) {
                0 -> HOLE0_KEYS
                1 -> HOLE1_KEYS
                2 -> HOLE2_KEYS
                else -> NON_JOKER_KEYS
            }
            val best = bestTwo(listOf(feat), tplFeature, allowed) ?: return null

            // v2.1.2 两位数「10」专用判定。
            // 🔴 v2.3.5 A1：旧版只看「宽高比 >=0.78 + best.diff>0.15」就判 10，
            // 真机 9 列顶块因被裁切 w32/h39=0.82 被判 10，整列 4 张投成 10×4
            // （我手里一张 10 都没有，浮窗却显示 10 只剩 4 张）。现在必须同时满足：
            //   ① 孔类不是 0 孔（10 的「0」有闭合孔，9♠ 那种 0 孔块直接排除）；
            //   ② 块内水平投影确有两个分离字符峰（1 与 0 之间的空隙）。
            val twoDigit = bw.toFloat() / glyphH.coerceAtLeast(1) >= TWO_DIGIT_RATIO &&
                    hc != 0 && hasTwoGlyphPeaks(sub)
            if (twoDigit && best.diff > TWO_DIGIT_SINGLE_CONF) {
                val s10 = if (ratio >= H_RATIO_HAND_MIN) 10
                          else if (ratio >= H_RATIO_PLAY_MIN) 8 else 0
                Log.d(TAG, "glyph TWO-DIGIT -> 10 (best ${best.key}/${"%.3f".format(best.diff)}) h=$glyphH w=$bw")
                return CardHit(box.x0, box.x1, "10", 0f, "twoDigit", 1f,
                    -1f, glyphH, ratio, s10)
            }
            if (best.diff > MATCH_THRESHOLD_GLYPH) {
                Log.d(TAG, "glyph REJECT diff=${"%.3f".format(best.diff)} h=$glyphH hole=$hc")
                return null
            }
            if (best.runnerUpDiff - best.diff < MIN_RUNNER_GAP) {
                Log.d(TAG, "glyph REJECT ambiguous ${best.key}/${"%.3f".format(best.diff)} " +
                        "vs ${best.runnerUp}/${"%.3f".format(best.runnerUpDiff)} hole=$hc")
                return null
            }
            var key = best.key
            val jokerRed = -1f
            CardHit(box.x0, box.x1, key, best.diff, best.runnerUp, best.runnerUpDiff,
                jokerRed, glyphH, ratio, scale)
        } catch (e: Exception) {
            Log.e(TAG, "matchGlyph EXCEPTION ${e.message}")
            null
        }
    }

    // ==================== v2.3.5 新增：起手降序先验 / 王牌判据辅助 ====================

    /** 彩色像素占暗色像素的比例：彩色大王 JOKER 标高、黑白小王接近 0。 */
    private fun colorfulRatio(sub: Bitmap): Float = try {
        val w = sub.width; val h = sub.height
        val px = IntArray(w * h)
        sub.getPixels(px, 0, w, 0, 0, w, h)
        var dark = 0; var color = 0
        for (p in px) {
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mx < 150) { dark++; if (mx - mn > 45) color++ }
        }
        if (dark == 0) 0f else color.toFloat() / dark
    } catch (_: Exception) { 0f }

    /**
     * 两位数「10」的结构判据：块内水平投影必须有左右两个字符峰、中间一个低谷。
     * 单字符（9/8/A…）即使因裁切变宽也过不了这一关，杜绝 9→10 误判。
     */
    private fun hasTwoGlyphPeaks(sub: Bitmap): Boolean = try {
        val w = sub.width; val h = sub.height
        if (w < 10 || h < 10) false else {
            val px = IntArray(w * h)
            sub.getPixels(px, 0, w, 0, 0, w, h)
            val col = IntArray(w)
            for (x in 0 until w) {
                var c = 0
                for (y in 0 until h) {
                    val p = px[y * w + x]
                    val r = (p shr 16) and 0xff
                    val g = (p shr 8) and 0xff
                    val b = p and 0xff
                    if ((r * 299 + g * 587 + b * 114) / 1000 < 150) c++
                }
                col[x] = c
            }
            val mx = col.maxOrNull() ?: 0
            if (mx < 3) false else {
                val lo = (w * 0.25f).toInt()
                val hi = (w * 0.75f).toInt().coerceAtMost(w - 1)
                var valley = -1; var vmin = mx
                for (x in lo..hi) if (col[x] < vmin) { vmin = col[x]; valley = x }
                if (valley < 0 || vmin > mx * 0.45f) false else {
                    var left = 0; var right = 0
                    for (x in 0 until valley) left += col[x]
                    for (x in valley + 1 until w) right += col[x]
                    left >= mx * 2 && right >= mx * 2
                }
            }
        }
    } catch (_: Exception) { false }

    private fun cropSub(frame: Bitmap, box: GlyphBox, pad: Int = 3): Bitmap? {
        val x0 = (box.x0 - pad).coerceAtLeast(0)
        val y0 = (box.y0 - pad).coerceAtLeast(0)
        val x1 = (box.x1 + pad + 1).coerceAtMost(frame.width)
        val y1 = (box.y1 + pad + 1).coerceAtMost(frame.height)
        if (x1 <= x0 || y1 <= y0) return null
        return Bitmap.createBitmap(frame, x0, y0, x1 - x0, y1 - y0)
    }

    /** 一个角标块对 13 个普通点数模板的全量差异（王模板已排除）。 */
    private fun glyphAllScores(
        frame: Bitmap, box: GlyphBox, tplFeature: Map<String, IntArray>
    ): Map<String, Float>? {
        val sub = cropSub(frame, box) ?: return null
        val feat = binFeature(toGray(Bitmap.createScaledBitmap(sub, GLYPH_W, GLYPH_H, true)))
        if (feat.size != GLYPH_W * GLYPH_H) return null
        val out = mutableMapOf<String, Float>()
        for ((k, tg) in tplFeature) {
            if (k in JOKER_KEYS || tg.size != feat.size) continue
            var d = 0
            for (i in feat.indices) if (feat[i] != tg[i]) d++
            out[k] = d.toFloat() / feat.size
        }
        return out
    }

    /**
     * 一列指派到每个普通点数的平均代价。
     *  · 孔类与该点数不符 → +HAND_HOLE_PENALTY（9♠ 的 0 孔块因此不会投给 10）；
     *  · 2 孔块给 8 奖励（8 模板本身质量差，拓扑才是可靠判据）。
     */
    private fun columnScores(
        frame: Bitmap, g: List<GlyphBox>, tplFeature: Map<String, IntArray>
    ): Map<String, Float> {
        val acc = mutableMapOf<String, MutableList<Float>>()
        for (box in g) {
            val sc = glyphAllScores(frame, box, tplFeature) ?: continue
            val sub = cropSub(frame, box)
            val hc = if (sub != null) holeClass(sub) else -1
            val allowed = when (hc) {
                0 -> HOLE0_KEYS
                1 -> HOLE1_KEYS
                2 -> HOLE2_KEYS
                else -> null
            }
            for ((k, d) in sc) {
                val pen = if (allowed != null && k !in allowed) HAND_HOLE_PENALTY else 0f
                val bonus = if (hc == 2 && k == "8") HAND_HOLE2_BONUS else 0f
                acc.getOrPut(k) { mutableListOf() }.add(d + pen + bonus)
            }
        }
        return acc.mapValues { (_, ds) -> ds.sum() / ds.size }
    }

    /**
     * 严格递减序列 DP：理牌后 12 个普通点数从左到右按 A K Q J 10 9 8 7 6 5 4 3 2
     * 降序排列（缺的点数直接跳号），级牌/逢人配/大小王被提到最左、不参与。
     * 用「全局最小代价的严格递减子序列」给每列指派点数 —— 比逐列投票 + LIS 踢列稳：
     * 个别角标认错时由左右列的降序约束纠正，不再整列作废后摊回 15 列制造 ±1 偏差。
     */
    private fun assignDescending(costs: List<Map<String, Float>>): List<String> {
        if (costs.isEmpty()) return emptyList()
        val lv = Constants.LEVELS
        val L = lv.size
        val INF = 1e9f
        val dp = Array(costs.size) { FloatArray(L) { INF } }
        val pre = Array(costs.size) { IntArray(L) { -1 } }
        for (l in 0 until L) dp[0][l] = costs[0][lv[l]] ?: HAND_DP_UNKNOWN_COST
        for (i in 1 until costs.size) {
            for (l in 0 until L) {
                var best = INF; var bp = -1
                for (p in l + 1 until L) if (dp[i - 1][p] < best) { best = dp[i - 1][p]; bp = p }
                dp[i][l] = (if (best >= INF) 0f else best) + (costs[i][lv[l]] ?: HAND_DP_UNKNOWN_COST)
                pre[i][l] = bp
            }
        }
        var cur = 0; var bestVal = INF
        for (l in 0 until L) if (dp[costs.size - 1][l] < bestVal) {
            bestVal = dp[costs.size - 1][l]; cur = l
        }
        val out = MutableList(costs.size) { "" }
        for (i in costs.size - 1 downTo 0) {
            out[i] = lv[cur]
            val p = pre[i][cur]
            if (p < 0) break
            cur = p
        }
        for (i in out.indices) if (out[i].isEmpty())
            out[i] = costs[i].minByOrNull { it.value }?.key ?: "2"
        return out
    }

    /**
     * 识别「一行牌」bitmap：列投影切段 → 逐段生成角标候选 → 与模板二值形状匹配。
     * 与 recognize() 核心一致，但输入已是裁好的一行（不再依赖 ROI 与上半 65% 限制）。
     */
    private fun recognizeRow(rowBmp: Bitmap, templates: Map<String, Bitmap>): List<CardHit> {
        val w = rowBmp.width
        val h = rowBmp.height
        val px = IntArray(w * h)
        rowBmp.getPixels(px, 0, w, 0, 0, w, h)

        // 列投影（白牌掩膜）
        val colWhite = IntArray(w)
        for (x in 0 until w) {
            var c = 0
            for (y in 0 until h) {
                val p = px[y * w + x]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                if (mn > 165 && mx - mn < 55) c++
            }
            colWhite[x] = c
        }
        val needWhite = (h * 0.15f).toInt().coerceAtLeast(2)
        val minGap = (w * 0.008f).toInt().coerceAtLeast(2)
        val minCardW = (w * 0.012f).toInt().coerceAtLeast(6)
        val segs = mutableListOf<Pair<Int, Int>>()
        var start = -1
        for (x in 0 until w) {
            val isCard = colWhite[x] > needWhite
            if (isCard && start < 0) start = x
            if (!isCard && start >= 0) { segs.add(start to x - 1); start = -1 }
        }
        if (start >= 0) segs.add(start to w - 1)
        val merged = mutableListOf<Pair<Int, Int>>()
        for (seg in segs) {
            if (merged.isNotEmpty() && seg.first - merged.last().second <= minGap)
                merged[merged.lastIndex] = merged.last().first to seg.second
            else merged.add(seg)
        }
        val valid = merged.filter { it.second - it.first + 1 >= minCardW }

        val tplFeature = templates.mapValues { (_, tpl) ->
            binFeature(toGray(Bitmap.createScaledBitmap(tpl, GLYPH_W, GLYPH_H, true)))
        }
        val hits = mutableListOf<CardHit>()
        for ((idx, seg) in valid.withIndex()) {
            val x0 = seg.first; val x1 = seg.second; val cw = x1 - x0 + 1
            val card = try { Bitmap.createBitmap(rowBmp, x0, 0, cw, h) } catch (e: Exception) { continue }
            val candidates = glyphCandidates(card).map { binFeature(it) }
            val best = bestTwo(candidates, tplFeature) ?: continue
            var key = best.key
            var jokerRed = -1f
            if (key == "xw" || key == "dw") {
                jokerRed = redRatio(card)
                key = if (jokerRed >= JOKER_RED_THRESHOLD) "dw" else "xw"
            }
            if (best.diff <= MATCH_THRESHOLD) {
                hits.add(CardHit(x0, x1, key, best.diff, best.runnerUp, best.runnerUpDiff, jokerRed))
                Log.d(TAG, "rowHit[$idx] x=$x0-$x1 key=$key diff=${"%.3f".format(best.diff)}")
            } else {
                Log.d(TAG, "rowHit[$idx] REJECT diff=${"%.3f".format(best.diff)} > $MATCH_THRESHOLD")
            }
        }
        return hits
    }

    /** ROI 画面指纹：16x16 采样灰度高位，用于判断是否「画面没变、别重复记牌」。 */
    fun roiFingerprint(frame: Bitmap, roi: Rect): Long {
        if (roi.left < 0 || roi.top < 0 || roi.right > frame.width || roi.bottom > frame.height ||
            roi.width() <= 0 || roi.height() <= 0
        ) return -1L
        return try {
            val b = Bitmap.createScaledBitmap(
                Bitmap.createBitmap(frame, roi.left, roi.top, roi.width(), roi.height()), 16, 16, true
            )
            val px = IntArray(256)
            b.getPixels(px, 0, 16, 0, 0, 16, 16)
            var h = 1469598103934665603L
            for (p in px) {
                val lum = ((((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 +
                        (p and 0xff) * 114) / 1000) and 0xf0
                h = (h xor lum.toLong()) * 1099511628211L
            }
            h
        } catch (e: Exception) { -1L }
    }

    /** 生成该牌的多尺度 32x40 灰度候选特征。 */
    private fun glyphCandidates(card: Bitmap): List<IntArray> {
        val out = mutableListOf<IntArray>()
        for (s in CROPS) {
            val gx = (card.width * s[0]).toInt()
            val gy = (card.height * s[1]).toInt()
            val gw = (card.width * s[2]).toInt().coerceAtLeast(4)
            val gh = (card.height * s[3]).toInt().coerceAtLeast(4)
            if (gx + gw > card.width || gy + gh > card.height) continue
            try {
                val sub = Bitmap.createBitmap(card, gx, gy, gw, gh)
                val scaled = Bitmap.createScaledBitmap(sub, GLYPH_W, GLYPH_H, true)
                out.add(toGray(scaled))
            } catch (_: Exception) { }
        }
        // 自适应：在牌上半部找暗色字符包围盒（牌角数字），加边距后归一化
        try {
            val px = IntArray(card.width * card.height)
            card.getPixels(px, 0, card.width, 0, 0, card.width, card.height)
            val band = (card.height * 0.55f).toInt().coerceAtLeast(4)
            var nx0 = card.width; var nx1 = 0; var ny0 = band; var ny1 = 0; var n = 0
            for (y in 0 until band) for (x in 0 until card.width) {
                val p = px[y * card.width + x]
                val lum = ((((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 +
                        (p and 0xff) * 114) / 1000)
                if (lum < 120) {
                    n++
                    if (x < nx0) nx0 = x; if (x > nx1) nx1 = x
                    if (y < ny0) ny0 = y; if (y > ny1) ny1 = y
                }
            }
            if (n > 12 && nx1 > nx0 && ny1 > ny0) {
                val padX = ((nx1 - nx0 + 1) * 0.25f).toInt().coerceAtLeast(2)
                val padY = ((ny1 - ny0 + 1) * 0.15f).toInt().coerceAtLeast(2)
                val bx0 = (nx0 - padX).coerceIn(0, card.width - 1)
                val by0 = (ny0 - padY).coerceIn(0, card.height - 1)
                val bx1 = (nx1 + padX + 1).coerceIn(bx0 + 1, card.width)
                val by1 = (ny1 + padY + 1).coerceIn(by0 + 1, card.height)
                val sub = Bitmap.createBitmap(card, bx0, by0, bx1 - bx0, by1 - by0)
                out.add(toGray(Bitmap.createScaledBitmap(sub, GLYPH_W, GLYPH_H, true)))
            }
        } catch (_: Exception) { }
        return out
    }

    /** 王牌判别用：牌面内「红色调」像素占比（彩色大王字母深红，黑白小王≈0）。 */
    private fun redRatio(card: Bitmap): Float {
        return try {
            val px = IntArray(card.width * card.height)
            card.getPixels(px, 0, card.width, 0, 0, card.width, card.height)
            var red = 0
            for (p in px) {
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                if (r - maxOf(g, b) > 25 && r > 70) red++
            }
            red.toFloat() / px.size
        } catch (e: Exception) { 0f }
    }

    // ========== 出牌区 13点数+4花色 RGBA 模板识别（与起手牌 Tpl54Recognizer 同款，窗口大小不同）==========

    /**
     * 🔴 11-30 用户令「橙色闹钟加白框判断围栏，整张出牌区」：识别某一手之前先对整手 d 格体检。
     *   每格在 nominal cx0 ± TPL54_SEARCH 内取【最大】四边带白框（真牌总能找到白牌底位置，
     *   闹钟/空桌布无论怎么搜都是低值），整手取【最小】；任意格 < PLAY_WHITE_EDGE_MIN
     *   ⇒ 整手舍弃（不管这手是 5 张还是 6 张、被污染的只是其中一格）。
     *   四边带 = 点数窗口 y∈[P0,P1) 上/下各 PLAY_EDGE_H 行、左/右各 PLAY_EDGE_V 列；
     *   近白判据同 whiteRingRatio（mn>180 && mx-mn<40）。
     *   离线全库247手（gd_whitering_hand_verify2.py）：假手14手 min≤0.31（闹钟f648=0.16、
     *   空桌布/结算=0.00、半手污染f401=0.31），真手最低0.595，间隙0.283；王格0.72~0.74不误伤。
     */
    /** 🔴 12-03「半透明覆盖整手舍弃」围栏：逐格算点数区深色像素占比，任一格
     *  近乎纯白（<PLAY_GHOST_DARK_MIN，气泡/浮层盖住空位伪造的假牌）⇒ 整手舍弃。
     *  三家点数区 y 用 PLAY_GEOM.gyTop + 21..+72（对家 gyH100，上下家 gyH68 截到 +68）。
     *  与现有白框/下缘白边/溢出三道并列，任一不过即整手不认，下一帧干净帧再认。 */
    private fun handNoGhostCard(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            val g = Constants.PLAY_GEOM[idx.coerceIn(0, 2)]
            val y0 = ((g.gyTop + 21) * sy).toInt().coerceAtLeast(0)
            val y1 = ((g.gyTop + 72) * sy).toInt().coerceAtMost(frame.height)
            val xa = (6 * sx).toInt().coerceAtLeast(1)
            val xb = (38 * sx).toInt().coerceAtLeast(xa + 1)
            if (y1 <= y0) return true
            for (k in 1..d) {
                val xn = Constants.playCellX0(idx, d, k, sx).toInt()
                var dark = 0; var total = 0
                for (y in y0 until y1) {
                    val row = IntArray(xb - xa)
                    frame.getPixels(row, 0, xb - xa, xn + xa, y, xb - xa, 1)
                    for (p in row) {
                        val r = (p shr 16) and 0xff; val gg = (p shr 8) and 0xff; val b = p and 0xff
                        val lum = (r * 299 + gg * 587 + b * 114) / 1000
                        total++
                        if (lum < 160) dark++
                    }
                }
                if (total > 0 && dark.toFloat() / total < PLAY_GHOST_DARK_MIN) {
                    Log.d(TAG, "★★整手半透明覆盖围栏 roi=$idx Δ=$d 格$k 点数区深色占比=" +
                            "${"%.3f".format(dark.toFloat() / total)}<${PLAY_GHOST_DARK_MIN} → 舍弃整手（气泡/浮层假牌）★★")
                    return false
                }
            }
            true
        } catch (e: Exception) { true }   // 异常不阻断（保守放行，另有其它围栏）
    }

    private fun handAllWhiteFrame(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            val win = WIN54[idx.coerceIn(0, 2)]
            val P0 = (win[0] * sy).toInt().coerceAtLeast(0)
            val P1 = (win[1] * sy).toInt().coerceAtMost(frame.height)
            val cw = (44 * sx).toInt().coerceAtLeast(1)
            if (P1 <= P0 || cw <= 0) return false
            val eh = (PLAY_EDGE_H * sy).toInt().coerceAtLeast(2).coerceAtMost((P1 - P0) / 3)
            val ev = (PLAY_EDGE_V * sx).toInt().coerceAtLeast(2).coerceAtMost(cw / 3)
            for (k in 1..d) {
                val xn = Constants.playCellX0(idx, d, k, sx).toInt()
                var best = -1f
                for (dx in -TPL54_SEARCH..TPL54_SEARCH) {
                    val xx = xn + dx
                    if (xx < 0 || xx + cw > frame.width) continue
                    val px = IntArray(cw * (P1 - P0))
                    frame.getPixels(px, 0, cw, xx, P0, cw, P1 - P0)
                    var white = 0; var total = 0
                    for (y in 0 until P1 - P0) for (x in 0 until cw) {
                        if (x >= ev && x < cw - ev && y >= eh && y < (P1 - P0) - eh) continue
                        val p = px[y * cw + x]
                        val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                        if (minOf(r, g, b) > 180 && maxOf(r, g, b) - minOf(r, g, b) < 40) white++
                        total++
                    }
                    if (total > 0) {
                        val ratio = white.toFloat() / total
                        if (ratio > best) best = ratio
                    }
                }
                if (best < PLAY_WHITE_EDGE_MIN) return false   // 该格白框不达标 → 整手舍弃
            }
            return true
        } catch (e: Exception) { false }
    }

    /** 🔴 12-12 用户定稿「遮挡帧作废」判据：**这一手牌面是否还在牌面上**（不逐格否决，只看整体）。
     *
     *  背景（123313 f614/f615 上家木板 10♠10♥9♥9♣8♣8♦）：
     *  f614 认满 6/6 挂起待确认（正确行为），f615 本该是确认帧，但**第 1 格被黄色小鸡表情
     *  压住左半张牌** ⇒ handAllWhiteFrame 整手舍弃（格1 白 0.391 < 0.45）⇒ 落进
     *  「挂起候选兜底」**只用 f614 单帧直接提交**，把 f614 误认的「红桃5」写进账本。
     *  而 f616/f617 牌面完全干净稳定（正确答案就在那里），却因 pending 已清再也不会被扫描。
     *
     *  根因：兜底分支不区分「本帧牌面被遮挡（牌还在，下一帧就干净）」与「牌面已撤走」。
     *  本函数提供该区分：返回整手各格四边白带白占比的**平均值**，
     *  牌面还在（含个别格被遮）⇒ 高；牌面已撤走/空桌布/倒计时 ⇒ 接近 0。
     *
     *  ✅ 实测（123313）：
     *    · 上家 f609~f611（牌未落）avg 0.000~0.001；f612（飞入中）0.413；
     *      f613/f614 干净 0.792/0.818；**f615 被小鸡遮格1 = 0.745**；f616~f619 稳定 0.816~0.820。
     *    · 对家 f948（牌未落）0.055；f950~f977 稳定 0.854；**f978~f990 牌撤走 0.112~0.122**；f990 0.000。
     *  ⇒ 阈值 PLAY_CARDS_PRESENT_MIN=0.35 落在「牌在 0.745」与「牌撤走 0.122」正中，
     *    两侧各留 2 倍以上安全间隙。判据只看均值、不逐格否决，故 f615 这种单格遮挡仍判「牌在」。
     *
     *  @return 各格白占比均值；d<=0 或取样失败返回 -1f（调用方按「未知」处理，不作废）。 */
    fun handCardsPresentAvg(frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float): Float {
        return try {
            if (d <= 0) return -1f
            val win = WIN54[idx.coerceIn(0, 2)]
            val P0 = (win[0] * sy).toInt().coerceAtLeast(0)
            val P1 = (win[1] * sy).toInt().coerceAtMost(frame.height)
            val cw = (44 * sx).toInt().coerceAtLeast(1)
            if (P1 <= P0 || cw <= 0) return -1f
            val eh = (PLAY_EDGE_H * sy).toInt().coerceAtLeast(2).coerceAtMost((P1 - P0) / 3)
            val ev = (PLAY_EDGE_V * sx).toInt().coerceAtLeast(2).coerceAtMost(cw / 3)
            var sum = 0f
            var n = 0
            for (k in 1..d) {
                val xn = Constants.playCellX0(idx, d, k, sx).toInt()
                var best = -1f
                for (dx in -TPL54_SEARCH..TPL54_SEARCH) {
                    val xx = xn + dx
                    if (xx < 0 || xx + cw > frame.width) continue
                    val px = IntArray(cw * (P1 - P0))
                    frame.getPixels(px, 0, cw, xx, P0, cw, P1 - P0)
                    var white = 0; var total = 0
                    for (y in 0 until P1 - P0) for (x in 0 until cw) {
                        if (x >= ev && x < cw - ev && y >= eh && y < (P1 - P0) - eh) continue
                        val p = px[y * cw + x]
                        val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                        if (minOf(r, g, b) > 180 && maxOf(r, g, b) - minOf(r, g, b) < 40) white++
                        total++
                    }
                    if (total > 0) {
                        val ratio = white.toFloat() / total
                        if (ratio > best) best = ratio
                    }
                }
                if (best >= 0f) { sum += best; n++ }
            }
            if (n == 0) -1f else sum / n
        } catch (e: Exception) { -1f }
    }

    /** 🔴 12-12 整手牌【外边缘/绿桌布带黑球侵入】围栏（识别前、一票否决）。
     *  用户令「整手牌的周边再往外就是绿桌布；579 右上角黑球必须落在框内并排除」。
     *  做法：扫牌身下段纯白带定出整手真实外接矩形(xl..xr)，按 Δ 均分每格；
     *  每格正上方 BAND(70px@2400) 本该是绿桌布，若某格黑色像素占比 > 0.35
     *  （黑球/黑色道具压进牌上方）⇒ 整手舍弃，等下一帧干净再认。
     *  ✅ 全量 26 手验证：仅 579 第4张(黑0.525)命中，其余帧所有格均 < 0.35，零误伤。
     *  白框围栏 handAllWhiteFrame 只测牌身四边白带、不测牌上方绿桌布，故此围栏补其盲区。 */
    private fun handTopBlackFence(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            if (d <= 0) return true
            val xa: Int; val xb: Int; val ys: Int; val ye: Int; val yt: Int
            when (idx.coerceIn(0, 2)) {
                0 -> { xa=(948f*sx).toInt(); xb=(1452f*sx).toInt(); ys=(300f*sy).toInt(); ye=(320f*sy).toInt(); yt=(200f*sy).toInt() }
                1 -> { xa=(288f*sx).toInt(); xb=(792f*sx).toInt();  ys=(415f*sy).toInt(); ye=(433f*sy).toInt(); yt=(380f*sy).toInt() }
                else -> { xa=(1596f*sx).toInt(); xb=(2100f*sx).toInt(); ys=(415f*sy).toInt(); ye=(433f*sy).toInt(); yt=(380f*sy).toInt() }
            }
            if (xb<=xa || ye<=ys || yt<=0) return true
            // 1) 扫牌身下段纯白像素，定整手真实左右缘（不被黄晕虚白撑大的干净带）
            var minx=Int.MAX_VALUE; var maxx=-1; var cnt=0
            for (y in ys until ye) {
                val row=IntArray(xb-xa)
                frame.getPixels(row,0,xb-xa,xa,y,xb-xa,1)
                for (i in row.indices) {
                    val p=row[i]
                    val r=(p shr 16) and 0xff; val g=(p shr 8) and 0xff; val b=p and 0xff
                    if (minOf(r,g,b)>175 && maxOf(r,g,b)-minOf(r,g,b)<45) {
                        val x=xa+i
                        if (x<minx) minx=x
                        if (x>maxx) maxx=x
                        cnt++
                    }
                }
            }
            if (cnt<40*d || maxx<=minx) return true   // 扫不到足够白牌 ⇒ 保守放行（另有其它围栏）
            // 2) 均分 Δ 格，逐格测正上方带黑占比
            val band=(70f*sy).toInt().coerceAtLeast(1)
            val y0=(yt-band).coerceAtLeast(0)
            val cellw=(maxx-minx).toFloat()/d
            for (k in 0 until d) {
                val gx0=(minx+k*cellw).toInt().coerceAtLeast(0)
                val gx1=(minx+(k+1)*cellw).toInt().coerceAtMost(frame.width)
                if (gx1<=gx0) continue
                var bk=0; var tot=0
                for (y in y0 until yt) {
                    val row=IntArray(gx1-gx0)
                    frame.getPixels(row,0,gx1-gx0,gx0,y,gx1-gx0,1)
                    for (p in row) {
                        val r=(p shr 16) and 0xff; val g=(p shr 8) and 0xff; val b=p and 0xff
                        if (r<85 && g<85 && b<85) bk++
                        tot++
                    }
                }
                if (tot>0 && bk.toFloat()/tot>0.35f) return false   // 该格上方大块黑球侵入 ⇒ 整手舍弃
            }
            return true
        } catch (e: Exception) { true }   // 异常保守放行
    }

    /** 🔴 12-01 牌下缘白边落稳校验（整手级、识别前、一票否决）。
     *  三家固定采样点：上家=左数第一张、下家=右数第一张、对家=中间格下边。
     *  在牌下缘白边带内、nominal±TPL54_SEARCH 取最大白占比；低于阈值 ⇒ 该点不是白牌
     *  （动画未落稳露绿桌布 / 闹钟空桌布压根没牌）⇒ 整手舍弃。
     *  @return true=牌已落稳可识别；false=未落稳/无牌，整手舍弃。 */
    private fun handBottomWhiteOk(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            val band = PLAY_BOTTOM_BAND[idx.coerceIn(0, 2)]
            val y0 = (band[0] * sy).toInt().coerceAtLeast(0)
            val y1 = (band[1] * sy).toInt().coerceAtMost(frame.height)
            val cw = (44 * sx).toInt().coerceAtLeast(1)
            if (y1 <= y0 || cw <= 0) return false
            // 三家指定牌的 nominal 左缘 x
            val xn = when (idx) {
                0 -> 1192f - 44f                       // 对家中间格左缘 mid，与Δ无关
                1 -> 404f                               // 上家左数第一张（左缘钉死）
                else -> 1982f - 44f * (d + 1) + 43f * (d - 1)  // 下家右数第一张（右缘钉死）
            } * sx
            var best = 0f
            for (dx in -TPL54_SEARCH..TPL54_SEARCH) {
                val xx = (xn + dx).toInt()
                if (xx < 0 || xx + cw > frame.width) continue
                val px = IntArray(cw * (y1 - y0))
                frame.getPixels(px, 0, cw, xx, y0, cw, y1 - y0)
                var white = 0
                for (p in px) {
                    val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                    if (minOf(r, g, b) > 180 && maxOf(r, g, b) - minOf(r, g, b) < 40) white++
                }
                val ratio = white.toFloat() / px.size
                if (ratio > best) best = ratio
            }
            best >= PLAY_BOTTOM_WHITE_MIN
        } catch (e: Exception) { false }
    }

    /** 🔴 12-03 用户定稿「白边溢出/落稳过度围栏」——与「白边太小」互补的另一面：
     *  牌还在下落动画中时会被放大一圈（144205 f618 对家红桃9整张偏大），
     *  白牌身下缘越过落稳位置、往下多伸一大段（f618 溢出带连续白 99px），
     *  此时点数/花色模板错位 → 9♦ 读成 8H ⇒ 3 个 8 超额 cap 整手回滚、漏 6 张。
     *  原理：牌真正落稳后，白牌身下缘收在固定 y（对家≈323、上下家≈486），
     *  其下 6px 窄溢出带是纯绿桌布（白≈0）。动画帧牌身放大溢出带仍有大片白。
     *  全库 427 手真牌提交帧：溢出带最长连续白列 对家 p99=0/max=0（除 f618=99），
     *  上家 max=7、下家 max=15；阈值 30px 有 ≥6 倍安全间隙，零误伤。
     *  与 handAllWhiteFrame/handBottomWhiteOk 并列「三道都过才认」。
     *  三家扫描范围收在真实出牌区（避免把头像/记牌器等 UI 白元素算进来）。 */
    private const val OVERFLOW_RUN_MAX = 30           // 溢出带最长连续白列 >= 此值 ⇒ 动画未落稳，整手舍弃
    private val OVERFLOW_BAND = arrayOf(
        intArrayOf(324, 330, 1000, 1330),   // seat0 对家：下缘323之下，牌区 x1000..1330
        intArrayOf(489, 495, 404, 760),     // seat1 上家：下缘486之下，牌区 x404..760
        intArrayOf(489, 495, 1630, 1982)    // seat2 下家：下缘486之下，牌区 x1630..1982
    )

    /** @return true=牌已落稳（溢出带无大片白）；false=动画未落稳，整手舍弃。 */
    private fun handOverflowOk(
        frame: Bitmap, idx: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            val b = OVERFLOW_BAND[idx.coerceIn(0, 2)]
            val y0 = (b[0] * sy).toInt().coerceAtLeast(0)
            val y1 = (b[1] * sy).toInt().coerceAtMost(frame.height)
            val x0 = (b[2] * sx).toInt().coerceAtLeast(0)
            val x1 = (b[3] * sx).toInt().coerceAtMost(frame.width)
            if (y1 <= y0 || x1 <= x0) return true   // 采样带不可用时放行，不误伤
            val bw = x1 - x0
            val px = IntArray(bw * (y1 - y0))
            frame.getPixels(px, 0, bw, x0, y0, bw, y1 - y0)
            // 每列白占比 > 0.5 算「白列」，取最长连续白列段
            val colWhite = IntArray(bw)
            for (yy in 0 until y1 - y0) {
                for (xx in 0 until bw) {
                    val p = px[yy * bw + xx]
                    val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val bl = p and 0xff
                    if (minOf(r, g, bl) > 180 && maxOf(r, g, bl) - minOf(r, g, bl) < 40) colWhite[xx]++
                }
            }
            var run = 0; var best = 0
            for (xx in 0 until bw) {
                if (colWhite[xx] * 2 > (y1 - y0)) { run++; if (run > best) best = run }
                else run = 0
            }
            best < OVERFLOW_RUN_MAX
        } catch (e: Exception) { true }   // 异常放行，绝不因诊断逻辑误伤真牌
    }

    /** 🔴 12-03 第五道围栏「牌顶边不齐 = 动画未落稳」（整手级、识别前、一票否决）。
     *  逐格在点数区 x∈[xn+10,xn+34)、y∈[gyTop-22,gyTop+70) 自下而上找
     *  连续 20 行白占比 ≥0.60 的首行 y 作为该格牌顶边；整手取 max(top)-min(top)。
     *  全库 549 手回放（gd_topspread_verify_20261203.py）：spread>=8 仅挡 16/549(2.9%)，
     *  p95=6、p98=20，中间空档明显；含 170313 f447 动画帧(spread=13)、161825 f545 气泡假牌、
     *  144205 f618 动画放大、091140 f291 假Δ 等已知假帧，零误伤正常落稳帧。
     *  挡掉后 pending 不清，下一帧落稳会重新整帧认满（已核 f448 原图 6 张全在、清晰落稳）。
     *  与白框/半透明/下缘白边/白边溢出四道并列，任一不过即整手不认。
     *  @return true=顶边齐可识别；false=动画未落稳，整手舍弃。 */
    private const val TOP_SPREAD_MAX = 8            // 顶边跨度 >= 此值（2400基准 px）⇒ 舍弃整手
    private const val TOP_RUN = 20                  // 白行连续长度
    private const val TOP_WHITE_MIN = 0.60f         // 行白占比门槛
    private const val TOP_BACK = 22                  // 顶边搜索起点 gyTop-22
    private const val TOP_FWD = 70                   // 顶边搜索终点 gyTop+70

    private fun handTopSpreadOk(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            if (d < 2) return true                    // 单张无从比顶边，交其它围栏
            val g = Constants.PLAY_GEOM[idx.coerceIn(0, 2)]
            val ys = ((g.gyTop - TOP_BACK) * sy).toInt().coerceAtLeast(0)
            val ye = ((g.gyTop + TOP_FWD) * sy).toInt().coerceAtMost(frame.height)
            val run = (TOP_RUN * sy).toInt().coerceAtLeast(1)
            val xa = (10 * sx).toInt().coerceAtLeast(1)
            val xb = (34 * sx).toInt().coerceAtLeast(xa + 1)
            val w = xb - xa
            if (ye - ys <= run || w <= 0) return true
            var topMin = Int.MAX_VALUE
            var topMax = Int.MIN_VALUE
            var valid = 0
            for (k in 1..d) {
                val xn = Constants.playCellX0(idx, d, k, sx).toInt()
                if (xn + xb > frame.width || xn < 0) continue
                val px = IntArray(w * (ye - ys))
                frame.getPixels(px, 0, w, xn + xa, ys, w, ye - ys)
                var found = -1
                var i = 0
                while (i + run <= ye - ys) {
                    var white = 0
                    for (yy in i until i + run) {
                        val base = yy * w
                        for (xx in 0 until w) {
                            val p = px[base + xx]
                            val r = (p shr 16) and 0xff
                            val gg = (p shr 8) and 0xff
                            val b = p and 0xff
                            if (minOf(r, gg, b) > 180 && maxOf(r, gg, b) - minOf(r, gg, b) < 40) white++
                        }
                    }
                    if (white.toFloat() / (run * w) >= TOP_WHITE_MIN) {
                        found = ys + i
                        break
                    }
                    i++
                }
                if (found >= 0) {
                    valid++
                    if (found < topMin) topMin = found
                    if (found > topMax) topMax = found
                }
            }
            if (valid < 2) return true                 // 样本不足，交其它围栏
            val spread = topMax - topMin
            if (spread >= (TOP_SPREAD_MAX * sy).toInt().coerceAtLeast(1)) {
                Log.d(TAG, "★★整手顶边不齐围栏 roi=$idx Δ=$d spread=$spread " +
                        "tops[$topMin,$topMax] >= $TOP_SPREAD_MAX → 舍弃整手（动画未落稳）★★")
                return false
            }
            true
        } catch (e: Exception) { true }                // 异常放行，绝不因诊断逻辑误伤真牌
    }

    // ===== 🔴 12-12 第六道围栏「牌顶绝对位移 / 牌顶冒出窗口上边界」=====
    // 背景（123313 f614 上家末张 8♦ 认成 5H）：
    //   现有五道围栏测的是「格间参差/白框占比/颜色占比」，没有一道测「整手相对 nominal 格线的绝对 Y 位移」。
    //   f614 六张牌一起处在飞入途中、整体比稳态高 6px，格间照样齐、白框照样够，五道全放行，
    //   末张点数区被上移 6px 切歪 ⇒ 8♦ 匹配成 5H，两帧复核被 f615 小鸡遮挡绕过，错账入账。
    // 判据：每格「从点数窗口上边界上方搜索带往下扫，每列首个白像素」取中位数 = 该格白牌纸真实上缘。
    //   稳态落位= P0+2~+4（三家实测：上/下家 P0+2~+3、对家 P0+2）；飞入帧牌顶冒到 P0 上方（负偏移）。
    //   任一格牌顶 <= P0 - TOP_RISE_MAX ⇒ 整手未落稳、舍弃等下一帧。
    // 口径：每列首个白像素中位数（不是 handTopSpreadOk 的「连续20行白≥0.6」——那个会被点数笔画打断）。
    // 全库 146 局 / 认满帧 7912 格 A/B（_判据关键帧验.py）：
    //   阈值 -3 ⇒ 对家 1.63% / 上家 0.27% / 下家 0.00% 触发，逐帧核=-3/-4/-5/-20 全是飞入未落稳帧，
    //   f614 正在其中；稳态 P0+2~+4 全部安全。取 -3 留 5px 余量（稳态最近 +2 到阈值 -3 隔 5px）。
    private const val TOP_RISE_MAX = 3                 // 牌顶冒出 P0 超过 3px(2400基准) ⇒ 舍弃整手
    private const val TOP_RISE_BACK = 18                // 搜索起点：P0 - 18（够抓 -20 级飞入帧）
    private const val TOP_RISE_FWD = 52                 // 搜索终点：P0 + 52
    private const val TOP_RISE_MIN_COLS = 12            // 至少这么多列找到白，才算该格有牌

    private fun handTopRiseOk(
        frame: Bitmap, idx: Int, d: Int, sx: Float, sy: Float
    ): Boolean {
        return try {
            if (d < 1) return true
            val win = WIN54[idx.coerceIn(0, 2)]
            val P0 = (win[0] * sy).toInt().coerceAtLeast(0)
            val ys = ((win[0] - TOP_RISE_BACK) * sy).toInt().coerceAtLeast(0)
            val ye = ((win[0] + TOP_RISE_FWD) * sy).toInt().coerceAtMost(frame.height)
            val cw = (44 * sx).toInt().coerceAtLeast(1)
            if (ye <= ys || P0 <= 0) return true
            val thr = P0 - (TOP_RISE_MAX * sy).toInt().coerceAtLeast(1)
            for (k in 1..d) {
                val xn = Constants.playCellX0(idx, d, k, sx).toInt()
                val xa = xn + (4 * sx).toInt().coerceAtLeast(1)
                val xb = xn + cw - (4 * sx).toInt().coerceAtLeast(1)
                if (xa < 0 || xb > frame.width || xa >= xb) continue
                val tops = IntArray(xb - xa)
                var n = 0
                for (x in xa until xb) {
                    for (y in ys until ye) {
                        val p = frame.getPixel(x, y)
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        if (minOf(r, g, b) > 180 && maxOf(r, g, b) - minOf(r, g, b) < 40) {
                            tops[n++] = y
                            break                      // 每列只取首个白（牌纸上缘），避开点数笔画
                        }
                    }
                }
                if (n < TOP_RISE_MIN_COLS) continue     // 该格无牌/遮挡，交其它围栏，不因本围栏误伤
                val sorted = tops.copyOf(n)
                sorted.sort()
                val topMed = sorted[n / 2]
                if (topMed <= thr) {
                    Log.d(TAG, "★★整手牌顶绝对位移围栏 roi=$idx Δ=$d 格$k 牌顶中位=$topMed " +
                            "<= P0($P0)-$TOP_RISE_MAX=$thr → 舍弃整手（飞入未落稳）★★")
                    return false
                }
            }
            true
        } catch (e: Exception) { true }                // 异常放行，绝不因诊断逻辑误伤真牌
    }

    /**
     * 🔴 11-27 17:05 用户定稿：出牌区识别彻底改用 13点数+4花色 RGBA 平均模板，
     *   **54整牌模板(CardTpl54/feat54/red54/hd54/loadCardTpl54)已从程序抹掉**。
     *   - ±8 搜 x：用点数区 RGBA 与 13 点数模板的最小 subDist 定位真实左缘（不再靠红黑汉明）。
     *   - 点数 = 点数区 44x56 RGBA 距 13 模板最小；花色 = 花色区 44x34 RGBA 距 4 模板最小。
     *   王/逢人配/级牌由上游分支拦截，不走这里。拒识返回 null。
     * @return (rank, suit, dr, ds, usedX)
     */
    fun matchPlayCell54(
        frame: Bitmap, x0nom: Int, seat: Int, play13: Play13Recognizer.Proto?
    ): Array<Any>? {
        if (play13 == null) return null
        val win = WIN54[seat.coerceIn(0, 2)]
        val fy = frame.height.toFloat() / Constants.PLAY_REF_H
        val P0 = (win[0] * fy).toInt().coerceAtLeast(0)
        val P1 = (win[1] * fy).toInt().coerceAtMost(frame.height)
        val S0 = (win[2] * fy).toInt().coerceAtLeast(0)
        val S1 = (win[3] * fy).toInt().coerceAtMost(frame.height)
        val sxScale = frame.width.toFloat() / Constants.PLAY_REF_W
        val cw = (44 * sxScale).toInt().coerceAtLeast(1)
        if (P1 <= P0 || S1 <= S0) return null

        fun pointFeat(x: Int): FloatArray? {
            if (x < 0 || x + cw > frame.width) return null
            val px = IntArray(cw * (P1 - P0))
            frame.getPixels(px, 0, cw, x, P0, cw, P1 - P0)
            return Play13Recognizer.rgbFeat(px, cw, P1 - P0, Play13Recognizer.PW, Play13Recognizer.PH)
        }
        // ① ±8 搜 x：纯点数区 RGBA 与 13 模板最小距定位真实左缘（点数主导，不被花色拖累）
        var bestD = Float.MAX_VALUE; var bestX = -1
        for (dx in -TPL54_SEARCH..TPL54_SEARCH) {
            val xx = x0nom + dx
            val fp = pointFeat(xx) ?: continue
            val d = Play13Recognizer.classifyRank(fp, play13).second
            if (d < bestD) { bestD = d; bestX = xx }
        }
        if (bestX < 0) return null
        // 🔴 11-30 白框围栏已上移到 scanFrame 的「整手体检」（handAllWhiteFrame）：
        //   整手里任意一格被动画/空桌布污染就整手舍弃，不再逐格判（逐格挡不住半手污染）。
        // ② 点数区特征：bestX 处的 44×56 特征（点数判定推迟到花色定族之后）
        val fp = pointFeat(bestX) ?: return null
        // ③ 🔴 11-28 花色优先：花色区独立 ±8 搜 x，4 彩色花色模板最小距；记录该 x 处花色特征 fs。
        var suit = "?"; var ds = 9f; var sfeat: FloatArray? = null
        for (dx in -TPL54_SEARCH..TPL54_SEARCH) {
            val xx = bestX + dx
            if (xx < 0 || xx + cw > frame.width) continue
            val ps = IntArray(cw * (S1 - S0))
            frame.getPixels(ps, 0, cw, xx, S0, cw, S1 - S0)
            val fs = Play13Recognizer.rgbFeat(ps, cw, S1 - S0, Play13Recognizer.SW, Play13Recognizer.SH)
            val (s, d) = Play13Recognizer.classifySuit(fs, play13)
            if (d < ds) { ds = d; suit = s; sfeat = fs }
        }
        // ④ 🔴 黑族 S/C 尖头汉明复核：彩色花色判成黑族时，用符号 bbox→40×40 与 suit4 S/C 模板复核。
        var finalSuit = suit
        if ((suit == "S" || suit == "C") && sfeat != null) {
            val sh = Play13Recognizer.shapeSc(sfeat!!, play13.suitShape)
            if (sh != null) finalSuit = sh.toString()
        }
        // ⑤ 🔴 11-30 用户定稿：与起手牌完全同款——黑红一律用同一套「去底置白+墨迹染纯红」rank，
        //   花色只负责定族，不再按族切 rankBlack 深灰模板（那是 f138 5/9→6 的根因）。
        //   同起手 recognizeSplitDetailed 取 bestD/margin，过不了置信围栏直接拒识（宁可不认不能认错）。
        val (rank, dr, margin) = Play13Recognizer.classifyRankDetailed(fp, play13.rank)
        if (!Play13Recognizer.rankConfident(dr, margin)) return null
        return arrayOf(rank, finalSuit, dr, ds, bestX.toFloat())
    }

    /**
     * 灰度 32x40 → 二值形状特征：暗像素=1，找字符包围盒，加 12% 边距后
     * 最近邻缩放回 32x40。消除白底稀释、统一字符位置与大小，是识别准确率的关键。
     */
    private fun binFeature(gray: IntArray): IntArray {
        val w = GLYPH_W; val h = GLYPH_H
        if (gray.size != w * h) return IntArray(w * h)
        val bw = IntArray(gray.size) { if (gray[it] < 150) 1 else 0 }
        var x0 = w; var x1 = -1; var y0 = h; var y1 = -1; var n = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (bw[y * w + x] == 1) {
                n++
                if (x < x0) x0 = x; if (x > x1) x1 = x
                if (y < y0) y0 = y; if (y > y1) y1 = y
            }
        }
        if (n < 12 || x1 <= x0 || y1 <= y0) return bw
        val pw = ((x1 - x0 + 1) * 0.12f).toInt().coerceAtLeast(1)
        val ph = ((y1 - y0 + 1) * 0.12f).toInt().coerceAtLeast(1)
        val bx0 = (x0 - pw).coerceAtLeast(0)
        val by0 = (y0 - ph).coerceAtLeast(0)
        val bx1 = (x1 + pw).coerceAtMost(w - 1)
        val by1 = (y1 + ph).coerceAtMost(h - 1)
        val cw = bx1 - bx0 + 1
        val ch = by1 - by0 + 1
        val out = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val sx = (bx0 + i * cw / w).coerceAtMost(w - 1)
            val sy = (by0 + j * ch / h).coerceAtMost(h - 1)
            out[j * w + i] = bw[sy * w + sx]
        }
        return out
    }

    /**
     * 多候选 × 全模板（二值形状），返回全局最优 + 次优。diff = 不同像素占比 0~1。
     * v2.3.1：`allowed` 非空时只在该拓扑类模板里比（孔类约束）；其它三处调用
     * 不传该参数，行为完全不变。
     */
    private fun bestTwo(
        candidates: List<IntArray>, tpl: Map<String, IntArray>,
        allowed: Set<String>? = null
    ): LevelGuess? {
        val scores = mutableListOf<Pair<String, Float>>()
        for ((key, tg) in tpl) {
            if (allowed != null && key !in allowed) continue
            if (tg.size != GLYPH_W * GLYPH_H) continue
            var best = Float.MAX_VALUE
            for (glyph in candidates) {
                if (glyph.size != tg.size) continue
                var diffCnt = 0
                for (i in glyph.indices) if (glyph[i] != tg[i]) diffCnt++
                val d = diffCnt.toFloat() / glyph.size
                if (d < best) best = d
            }
            if (best < Float.MAX_VALUE) scores.add(Pair(key, best))
        }
        if (scores.isEmpty()) return null
        scores.sortBy { it.second }
        val b = scores[0]
        val r = scores.getOrElse(1) { Pair("-", 1f) }
        return LevelGuess(b.first, b.second, r.first, r.second)
    }

    /** 级牌图标专用：字体粗圆、与牌角模板不同源，保留灰度绝对差匹配（4 张截图验证 top1 全对）。 */
    private fun bestTwoGray(
        glyph: IntArray,
        templates: Map<String, Bitmap>,
        threshold: Float
    ): LevelGuess? {
        val scores = mutableListOf<Pair<String, Float>>()
        for ((key, tpl) in templates) {
            if (key == "xw" || key == "dw") continue
            val tg = toGray(Bitmap.createScaledBitmap(tpl, GLYPH_W, GLYPH_H, true))
            if (tg.size != glyph.size) continue
            var sum = 0
            for (i in glyph.indices) sum += abs(glyph[i] - tg[i])
            scores.add(Pair(key, sum.toFloat() / (glyph.size * 255)))
        }
        if (scores.isEmpty()) return null
        scores.sortBy { it.second }
        val b = scores[0]
        if (b.second > threshold) return null
        val r = scores.getOrElse(1) { Pair("-", 1f) }
        return LevelGuess(b.first, b.second, r.first, r.second)
    }

    /**
     * 自动读**左上角级牌图标**（级牌权威来源，11-17 定稿）：
     * 先找高亮近中性的白底数字牌包围盒排除木纹，内缩 6px 去描边，再找黑色数字。
     * 🔴 11-17：`templates` 必须传 loadLevelTemplates() 的粗圆体专用字模（13 种全覆盖），
     *   不是牌角衬线体 templates/（那套会把「6」误认成 Q、19 局只中 7）。
     *   专用字模下 19 局真值 19/19、2/5/7/K 补齐后共 13 种全命中，top1 距离≤0.182、次选≥0.213。
     */
    fun detectLevel(frame: Bitmap, templates: Map<String, Bitmap>): LevelGuess? {
        if (templates.isEmpty()) return null
        val r = Constants.gradeRoi(frame.width, frame.height)
        if (r.width() <= 0 || r.height() <= 0 ||
            r.right > frame.width || r.bottom > frame.height
        ) return null
        return try {
            val icon = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height())
            val w = icon.width
            val h = icon.height
            val px = IntArray(w * h)
            icon.getPixels(px, 0, w, 0, 0, w, h)

            val x0 = (w * 0.40f).toInt()
            val x1 = (w * 0.92f).toInt().coerceAtMost(w)
            val y0 = (h * 0.15f).toInt()
            val y1 = (h * 0.92f).toInt().coerceAtMost(h)

            var wx0 = x1; var wx1 = x0; var wy0 = y1; var wy1 = y0
            var whiteCnt = 0
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    val p = px[y * w + x]
                    val rr = (p shr 16) and 0xff
                    val gg = (p shr 8) and 0xff
                    val bb = p and 0xff
                    val mx = maxOf(rr, gg, bb)
                    val mn = minOf(rr, gg, bb)
                    if (mn > 175 && mx - mn < 45) {
                        whiteCnt++
                        if (x < wx0) wx0 = x
                        if (x > wx1) wx1 = x
                        if (y < wy0) wy0 = y
                        if (y > wy1) wy1 = y
                    }
                }
            }
            if (whiteCnt < 100 || wx1 <= wx0 || wy1 <= wy0) {
                Log.d(TAG, "detectLevel: 白牌未找到 whiteCnt=$whiteCnt"); return null
            }

            // 🔴 12-01 气泡污染修正：提示气泡(白底+深棕字)与级牌白牌同为"近中性白"，
            //   把白牌 bbox 从正常的 57×75(x[70,126] y[30,105]) 撑成 73×86(x[70,142] y[19,105])，
            //   黑像素 bbox 右缘被气泡字顶到 x135，裁切混入气泡→认错/拒识(183934/184314/154303/170416)。
            //   实测：白 bbox 宽>65 即被气泡污染；收缩右界到 wx0+38、y0拉回30，其余链路不动。
            //   全库8局抽帧A/B：正常3局零变化，污染5局从全拒识变全锁定，判定冲突0次。
            if (wx1 - wx0 + 1 > 65) {
                wx1 = wx0 + 38
                wy0 = 30
            }

            val ix0 = (wx0 + 6).coerceAtMost(wx1)
            val iy0 = (wy0 + 6).coerceAtMost(wy1)
            val ix1 = (wx1 - 6).coerceAtLeast(ix0 + 1)
            val iy1 = (wy1 - 6).coerceAtLeast(iy0 + 1)
            var nx0 = ix1; var nx1 = ix0; var ny0 = iy1; var ny1 = iy0
            var dark = 0
            for (y in iy0 until iy1) {
                for (x in ix0 until ix1) {
                    val p = px[y * w + x]
                    val lum = ((((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 +
                            (p and 0xff) * 114) / 1000)
                    if (lum < 120) {
                        dark++
                        if (x < nx0) nx0 = x
                        if (x > nx1) nx1 = x
                        if (y < ny0) ny0 = y
                        if (y > ny1) ny1 = y
                    }
                }
            }
            if (dark < 20 || nx1 <= nx0 || ny1 <= ny0) {
                Log.d(TAG, "detectLevel: 数字未找到 dark=$dark"); return null
            }

            val padX = ((nx1 - nx0 + 1) * 0.25f).toInt().coerceAtLeast(2)
            val padY = ((ny1 - ny0 + 1) * 0.15f).toInt().coerceAtLeast(2)
            val bx0 = (nx0 - padX).coerceIn(0, w - 1)
            val by0 = (ny0 - padY).coerceIn(0, h - 1)
            val bx1 = (nx1 + padX + 1).coerceIn(bx0 + 1, w)
            val by1 = (ny1 + padY + 1).coerceIn(by0 + 1, h)
            val sub = Bitmap.createBitmap(icon, bx0, by0, bx1 - bx0, by1 - by0)
            val glyph = toGray(Bitmap.createScaledBitmap(sub, GLYPH_W, GLYPH_H, true))
            val got = bestTwoGray(glyph, templates, 0.30f)
            Log.d(TAG, "detectLevel: guess=$got")
            got
        } catch (e: Exception) {
            Log.e(TAG, "detectLevel EXCEPTION ${e.message}", e); null
        }
    }

    /**
     * 统计画面里「逢人配橙」像素数（调试用，**未用于任何自动判定**）。
     * 实测底部橙色 UI 会造成恒定高计数，无区分度。
     */
    fun wildOrangeCount(frame: Bitmap, roi: Rect? = null): Int {
        val r = roi ?: Rect(0, (frame.height * 0.55f).toInt(), frame.width, frame.height)
        val l = r.left.coerceIn(0, frame.width - 1)
        val t = r.top.coerceIn(0, frame.height - 1)
        val w = (r.right.coerceAtMost(frame.width) - l).coerceAtLeast(1)
        val h = (r.bottom.coerceAtMost(frame.height) - t).coerceAtLeast(1)
        return try {
            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, l, t, w, h)
            var cnt = 0
            var i = 0
            while (i < px.size) {
                val p = px[i]
                val rr = (p shr 16) and 0xff
                val gg = (p shr 8) and 0xff
                val bb = p and 0xff
                if (rr > 200 && gg in 100..200 && bb < 130 && (rr - bb) > 110) cnt++
                i += 2
            }
            cnt
        } catch (e: Exception) { 0 }
    }

    /** 采集模板用：从 ROI 中央裁一张牌并取点数区域，输出 32x40 灰度位图。 */
    fun extractCenterGlyph(frame: Bitmap, roi: Rect): Bitmap? {
        if (roi.left < 0 || roi.top < 0 ||
            roi.right > frame.width || roi.bottom > frame.height ||
            roi.width() <= 0 || roi.height() <= 0
        ) return null
        return try {
            val roiBmp = Bitmap.createBitmap(frame, roi.left, roi.top, roi.width(), roi.height())
            val glyph = glyphCandidates(roiBmp).firstOrNull() ?: return null
            grayToBitmap(glyph, GLYPH_W, GLYPH_H)
        } catch (e: Exception) { null }
    }

    private fun toGray(bmp: Bitmap): IntArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            out[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return out
    }

    private fun grayToBitmap(gray: IntArray, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h)
        for (i in gray.indices) {
            val v = gray[i].coerceIn(0, 255)
            px[i] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }
}

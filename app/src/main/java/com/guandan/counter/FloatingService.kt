package com.guandan.counter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ScaleXSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat

/** v2.3.2 野卡聚合日志去重：只在「打N/剩X」变化时打印，避免逐帧刷屏。 */
private var gdLastWildLog = ""

/**
 * v2.6.0 记牌器浮窗卡牌定义（照抄游戏自带记牌器形式）。
 * kind: 0=逢人配(黄心♥) 1=大王 2=小王 3=普通点数。
 * key: 账本键（逢人配用 "wild" 走 wildOut()，其余走 CardState.remain(key)）。
 */
private data class UiCard(val key: String, val face: String, val kind: Int)

/**
 * 🔴 11-21 记牌面板格线色 —— 真机原生同源采样 RGB≈(228,226,224) = #E4E2E0（暖灰）。
 * 旧值 #E2E6EB 偏冷偏蓝、#DCD7D1 偏深，均与真机原生不符。
 */
// 🔴 12-04 用户令「格线稍微浓一些」：E4E2E0(228,226,224)→CFCBC7(207,203,199)，暖灰同色系加深约20。
private const val GRID_LINE = 0xFFCFCBC7.toInt()

/**
 * 🔴 11-21 原生配色（真机同源 _native_live_crop.png 逐像素采样，非静态截图——静态图有色偏）。
 *   面板底 (253,249,245)=#FDF9F5；牌面灰 (79,79,79)=#4F4F4F；
 *   张数橙 (214,124,53)=#D67C35（≤3）；张数红 (220,22,22)=#DC1616（≥4，正红）。
 */
private const val PANEL_BG   = 0xFFFDF9F5.toInt() // 面板暖白底
private const val FACE_GRAY  = 0xFF4F4F4F.toInt() // 牌面深灰
private const val NUM_ORANGE = 0xFFD67C35.toInt() // 张数≤3 亮橙
private const val NUM_RED    = 0xFFDC1616.toInt() // 张数≥4 正红
private const val NEG_RED    = 0xFFA00000.toInt() // 🔴 12-12 负数余牌警示（深红，与正红区分）

/** 16 张卡：第一行 ♥配/大/小/A/K/Q/J/10，第二行 9/8/7/6/5/4/3/2（参考图顺序）。 */
private val UI_CARDS = listOf(
    UiCard("wild", "♥", 0), UiCard("dw", "大", 1), UiCard("xw", "小", 2),
    UiCard("A", "A", 3), UiCard("K", "K", 3), UiCard("Q", "Q", 3), UiCard("J", "J", 3),
    UiCard("10", "10", 3), UiCard("9", "9", 3), UiCard("8", "8", 3),
    UiCard("7", "7", 3), UiCard("6", "6", 3), UiCard("5", "5", 3), UiCard("4", "4", 3),
    UiCard("3", "3", 3), UiCard("2", "2", 3)
)

/**
 * 🔴 2026-11-15 09:28 用户定稿状态机：**无固定窗口**，认满才扣、认不满一直等。
 *   A0=X（上次余牌框），本帧 A1=Y，A=X-Y；A>0 ⇒ A0=Y、待认 need=A；
 *   出牌区认出 A 张才扣，认不满就下一帧继续；三家各自独立循环。
 * 该常量只是防死等的**安全上限**（120 帧 ≈ 2.4 分钟），超时按整帧兜底并告警，
 * 不是「窗口长度」——正常一手通常 1~3 帧就认满。
 */
private const val GD_MAX_WAIT_FRAMES = 120

/**
 * 🔴🔴 12-12 用户定稿「对不上就整手舍弃·下帧从头开始」：
 * need（余牌框Δ）与出牌区实际张数持续对不上的帧数上限。
 * 正常动画期 1~3 帧内牌落稳即可认满；超过该帧数仍认不满 ⇒ 基准或牌面有问题，
 * 整手舍弃并回滚基准，下一帧重新算Δ，绝不再等 120 帧去 pickFrame 凑数入账。
 */
private const val VOID_MISMATCH_FRAMES = 6

/**
 * 🔴🔴 12-12 用户定稿「遮挡帧作废」：
 * 挂起候选（已认满一帧、等下一帧确认）期间，若本帧牌面**仍在牌面上**却认不满
 * （表情/气泡/倒计时压住某几格），说明这是**遮挡**而非**牌面撤走**——
 * 此时绝不能用挂起帧单帧提交（123313 f615 小鸡遮格1 ⇒ f614 误认的「红桃5」被写进账本），
 * 必须整手作废 + 回滚基准，等下一帧干净牌面重新认。
 * 判据＝整手各格白占比均值 >= Recognizer.PLAY_CARDS_PRESENT_MIN（牌在 0.745 / 牌撤走 0.122）。
 * 取样失败（返回 -1）时按「未知」处理，不作废，维持原兜底行为。
 */
private const val VOID_OCCLUDED_ENABLED = true

/**
 * 🔴🔴 12-12 用户定稿「第4条·作废次数上限」：
 * 同一基准（target+need 相同）连续作废达到此次数后，**停止回滚**，
 * 让 lastUi 自然落到 target，放弃这一手、浮窗如实显示漏张。
 * 必要性：回滚让下一帧能重算Δ，但若牌面确实认不出（永久遮挡/牌已撤走），
 * 会每 VOID_MISMATCH_FRAMES 帧无限循环重建 pending；更危险的是 lastUi 长期停在
 * 旧基准，该家下一次**真实**出牌会被算成偏大的 Δ ⇒ 认错风险（比漏更严重）。
 * 取 2：给一次「下一帧干净后重来」的机会，仍不行就果断放弃。
 */
private const val VOID_MAX_RETRY = 2

/**
 * 🔴 11-16 二游手：余牌框从 P(1..8) 直接断流(-1)且此后不再恢复（区别于头游的
 * 「断流→残留小值V→伪Δ」）。连续断流达到该帧数即确认该家最后一手已一次性出完，
 * 用断流期缓存的 P 张整帧补记（Δ=P,target=0）。头游断流通常 2~3 帧即恢复，
 * 10 帧足以区分；末游的零散小牌认不满 P 张整帧，天然排除。
 *
 * 🔴 11-18 设计定稿（用户亲述确认）：**末手唯一判据＝余牌框消失/断流，绝不读
 * 「头游」「二游」动画文字**。理由：①那些大字是短时动画（084416 f129 橙色
 *「头游」、f132 倒计时「20」），持续几帧且遮挡出牌区，OCR/颜色识别都不可靠；
 *  ②余牌框是纯数据信号：末手＝余牌由 P(1..8) 变 -1 断流、持续 N 帧不恢复
 *  （二游）或回落到残留小值 V<P（头游），再配合断流期牌面认满 P 张整帧；
 *  ③头/二/三/末游是赛后人工标签，程序只能靠余牌框动态推断。
 *
 * 🔴 11-18 补充（084416 实证）：头游不止「断流→回落小值V」一种模式，还有
 * 「断流后持续 -1 很久、到结算前才读到 0」——下家 f149余框5 → f150起断流 →
 * f235才读0，走普通Δ(5→0,target=0)路径入账，牌面AKQJ10在f152-158已完整。
 * 此刻对家余框=6、上家=18 ⇒ 下家先出完=头游；对家f177的5432A是二游。
 * 归属只按「谁先把余框归0」的时序，绝不因 secondReady 命中就把先出完者降级成二游。
 */
private const val VANISH_SECOND_CONFIRM = 10

/**
 * 前台服务：持有 MediaProjection 录屏，弹出**左上角紧凑悬浮窗**，**启动时即全自动记牌**。
 *
 * v1.13（2026-11-08）：①修「从 10 开始牌点与张数逐列错开」——两行改为**共用列容器**，
 *  且「10」占 2 单元宽；②浮窗往上压扁（y 2%~24% → 1%~12.8%），让对家出满 8 张时
 *  左边线 x≈0.414 完整露出；③PLAY_ROIS 换成三家实测 8 张框，另加中央「我的出牌区」待用框。
 * v1.11（2026-11-07）：①大小王由「大王/小王」改单字「大/小」且列等宽；②绿色按钮从顶部通栏改到**浮窗最左侧竖条**（整条可点）；③浮窗整体上移（顶 5%→2%、底 27%→24%），仍不挡对家剩牌数与左上角级牌图标。
 * v1.8（2026-11-07）：修「浮窗占满、挡住对家剩余牌数」+ 牌点与张数同字号。
 *  - 浮窗从整条通栏改为**左上角面板**（左 2%→右 42%、顶部 5%~27%），把顶部中央
 *    （x≈43%~53%）的「对家剩余牌数」让出来不遮挡；左/右家剩牌数在 y≈33%~40% 中部，
 *    本面板 y 只到 27%，竖向也不碰。
 *  - 牌点标识与剩余张数**同一字号**（一般大）；大小王为双字，列权重 2 加宽保证同字号不挤。
 *  - 录屏授权仍由 MainActivity 在用户点「开始记牌」后直接请求，授权成功才启动本服务并
 *    立即清零开始自动记牌，零干涉；浮窗顶部保留一个绿色「开始记牌/重新开始」按钮作重置。
 *  - 计数准确：Recognizer.scanFrame 只扫出牌区（排除顶部状态条与底部手牌），
 *    CardState.unionVisible 按「逐帧增量、只增不减」累计已出牌（牌收回不回退）。
 */
class FloatingService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var overlay: OverlayView
    // 🔴 12-09：抓帧线程读、主线程（onProjectionStopped 回调）写，必须 @Volatile 防可见性/撕裂。
    @Volatile private var capturer: ScreenCapturer? = null
    private var boxRect: Rect? = null
    // 🔴 11-25 浮窗可拖动：记录用户拖拽相对默认红框(left/top)的偏移，旋转重建时沿用。
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    /** 拖拽后回调保存偏移，供旋转重建时恢复。 */
    private fun saveDragOffset(dx: Int, dy: Int) {
        dragOffsetX = dx; dragOffsetY = dy
    }

    /** 自动记牌后台循环：独立 HandlerThread，避免阻塞主线程/浮窗渲染。 */
    private var autoThread: HandlerThread? = null
    private var autoHandler: Handler? = null
    private var autoRunning = false
    /** 常态抓屏间隔：识别+落盘实测 ≈42ms，1000ms 一帧后台线程占用约 4%。
     *  🔴 v2.4.9（用户 11-18「把读屏间隔改为1秒」）：1200L→1000L。
     *  🔴 v2.6.4（用户 11-25 15:52「把出牌的抓屏间隔改为0.75秒」）：1000L→750L。
     *  🔴 11-29（用户「把后面截屏改为500ms」）：750L→500L。
     *  注意：记牌触发是「余牌框变小」下降沿，非固定频率轮询；余牌框下降后持续显示数秒，
     *  改 500ms 仅把下降沿观测延迟上界从 ≤1042ms 降到 ≤542ms，
     *  **对识别率提升是边际的**——真正的漏记根因在识别器（点数错列/橙字/叠放双王/级牌），
     *  不在采样频率。起手加密段 AUTO_INTERVAL_FAST_MS 不动。
     *  🔴 11-30（用户「所有间距改成250ms，起手125不动」）：500L→250L，全 jpg 后单帧已无 PNG
     *     编码阻塞(原来 changed 帧 ~1.8s)，250ms 稳得住；加密抓帧只为多留现场、不靠它提识别率。
     *  🔴 12-05（用户「挂起无兜底+压到125ms一起改」）：250L→125L。起因 144641 对家出 KK 只在
     *     出牌区停留约1帧(310ms)就被倒计时覆盖，2帧一致抓不到第2帧→漏2张。实测存图间距中位
     *     313ms(无图277ms)，压到125L 让 310ms 窗口能抓2~3帧。 */
    private val AUTO_INTERVAL_MS = 125L
    /**
     * 🔴 v2.3.4d（用户 11-10 10:01「能不能把抓屏间隔短一些」）：**开局加密抓屏**。
     * 起手 27 张未扣完前用 250ms，扣完立刻降回常态（v2.4.9 起 1000ms），只在开局几秒高频，整局开销可控。
     *
     * 收益是**时序**而非识别率：真机 20261110_083103 服务启动→首出仅 5331ms，
     * 1200ms 间隔只给 4 帧；加密后 17 帧（单帧处理 ≈42ms，实际步长 ≈292ms），
     * 首出信号的观测延迟上界从 ≤1242ms 降到 ≤292ms，「首出之前扣完」更保险，
     * bestHandScan 也能多攒几帧候选。
     *
     * ⚠️ 实测边界：1242ms 网格下 f00001–f00004 全是 19块/6列/keys=0，但 f00004→f00005
     * 手牌涨到 21 块、f00005→f00006 再到 28 块，说明两次采样之间**存在渐进过渡画面**。
     * 加密到 250ms 会多采 4~5 张中间帧，有可能在首出之前拿到更多逐张结果；
     * 离线录屏没有这些帧，**无法证实也无法证伪，须真机加密录一局才能定论**。
     *
     * ⛔ 「首出后回补逐张分布」暂不实施（用户 11-10 10:23 质疑「我也出牌了会准确吗」）：
     * hand[k] 是**开局那一刻的历史快照**，我出牌后当前手牌 ≠ 快照；而我不扫自家出牌区、
     * 余牌框只有三家，我出 1~2 张时手牌块数抖动 ±2 与识别噪声同量级，程序**无法证明我没出牌**。
     * 用残手重排会让 15 列分布错 n 张，且 Σ 仍 = 27、两套账仍同源、gap 仍 0 —— 自检全绿，
     * 错账隐形。详见 `修复验收报告_v2.3.4_20261110.md` ⑧ 节。
     */
    /** 🔴 11-29（用户「起手抓帧频率提高1倍」）：250L→125L，起手段采样频率翻倍，
     *  首出信号观测延迟上界再减半；常态 500L 不动。 */
    private val AUTO_INTERVAL_FAST_MS = 125L
    private fun currentIntervalMs(): Long =
        if (CardState.handDeducted()) AUTO_INTERVAL_MS else AUTO_INTERVAL_FAST_MS
    /**
     * v2.0.1 硬修复：所有 View / Toast 操作必须回主线程。
     * v2.0 把 setVisibility / setStatus / refresh 直接放在 auto-recog 后台线程里，
     * 每抓第一帧就抛 CalledFromWrongThreadException 杀进程（真机日志实证），
     * 于是「历代版本从没成功记过牌」。
     */
    private val uiHandler = Handler(Looper.getMainLooper())
    private fun postUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { block() } catch (e: Exception) { Log.e("GdSvc", "postUi EXCEPTION ${e.message}", e) }
        } else {
            uiHandler.post {
                try { block() } catch (e: Exception) { Log.e("GdSvc", "postUi EXCEPTION ${e.message}", e) }
            }
        }
    }
    // v2.0 诊断计数：让用户不用 adb 也能一眼看出「到底在不在识别」
    private var frameCount = 0
    private var lastHitCount = 0
    private var tplCount = 0
    /** 🔴 11-27：统一 83 张模板(play_templates)已删除，出牌区只用分座位 S0/S12。 */
    /** 🔴 11-20 三家出牌区 15 张模板：对家 S0 / 上下家 S12（assets/play_tpl_s0|s12）。 */
    private var playTplS0: List<Pair<String, IntArray>>? = null
    private var playTplS12: List<Pair<String, IntArray>>? = null
    /** 🔴 11-23 54整牌模板（点数+花色联合，修正竖向窗口），懒加载一次。 */
    /** 🔴 11-27 新识别器模板：13点数类+4花色类(不分红黑)，从152046真实帧抠出。 */
    private var play13proto: Play13Recognizer.Proto? = null
    /** v2.1 余牌框数字 0-9 模板（assets/digits/），懒加载一次。 */
    private var digitTpls: Map<Int, BooleanArray> = emptyMap()
    /** 🔴 11-16 橙态余牌框专用字模（余牌<5 整框变橙时启用，三家统一）。 */
    private var orangeDigitTpls: Map<Int, BooleanArray> = emptyMap()
    /** 🔴 11-17 橙态识别 v2 模板（纯黄掩膜，读准橙2）；v1 失败时兜底。 */
    private var orangeV2Tpls: Recognizer.OrangeV2Tpls? = null
    /** 🔴 11-17 橙态双帧确认豁免：只对橙态 ok 且近邻帧有同值确认的下降豁免众数回填
     *  （修 155421 橙2被压成7）。流式看不到未来帧，用「最近3帧橙态ok读数」历史窗口
     *  替代 Python 的 ±2 预扫：本帧 ok=2 且历史上出现过 2 ⇒ 确认；单帧 ok 不确认
     *  （挡住 192750/192249/193719 的单帧假象）。窗口非橙记 -1。 */
    private var curOrangeOk = BooleanArray(3) { false }          // 本帧各家是否橙态 ok
    private var curOrangeOkVal = IntArray(3) { -1 }              // 本帧各家橙态 ok 读数
    // 🔴 11-26 诊断：v2 原始读数(含low_conf预测)与距离，仅供 events 定位，不进状态机。
    private var diagV2Raw = IntArray(3) { -99 }
    private var diagV2D = IntArray(3) { -99 }
    /** 🔴 11-27 起手 27 张「点数+花色」备用记录（点数进账本、花色仅写 events 供核对）。
     *  扣账成功那一帧从 useFinal.keys/cardSuits 逐张拼，格式 9H,AD,xw,...；每帧随 events 重复写。 */
    private var diagHandCards = ""
    private val orangeOkHist = Array(3) { ArrayDeque<Int>() }    // 最近3帧橙态 ok 读数(含本帧)
    /** 🔴 11-17 级牌图标专用字模（assets/digits_level/，13 种粗圆体点数），懒加载一次。 */
    private var levelTpls: Map<String, android.graphics.Bitmap> = emptyMap()
    /** 🔴 11-17 级牌图标扫描的稳定值：连续 STABLE 帧同值才采纳，防单帧误读。 */
    private var iconLevel = ""
    private var iconLevelLast = ""
    private var iconLevelStreak = 0
    private val ICON_LEVEL_STABLE = 3
    /** v2.3.9 上一帧三家余牌框剩余（驱动出牌区切格 Δ）；-1=尚未读到有效值。 */
    private var lastUi = IntArray(3) { -1 }
    /** 🔴🔴 12-12 用户定稿「对不上就整手舍弃·下帧从头开始」：
     *  记录本帧被作废那一手**建立前**的可信基准（= pending.target + pending.need）。
     *  作废时必须把 lastUi 回滚到这个基准，否则下一帧余牌框不变（仍==target）就再也
     *  算不出 Δ，那一手会永久漏（100123 f392-f419 整整 28 帧就是这么卡死的）。
     *  -1=本帧无作废。 */
    private val voidRollbackUi = IntArray(3) { -1 }
    /** 🔴🔴 12-12「第4条·作废次数上限」：每家最近一次作废的基准值（target+need）。 */
    private val voidLastBase = IntArray(3) { -1 }
    /** 🔴🔴 12-12「第4条·作废次数上限」：同一基准已连续作废的次数。
     *  达到 VOID_MAX_RETRY 后停止回滚、放弃该手（如实漏），防无限循环与偏大Δ认错。 */
    private val voidRetryCount = IntArray(3) { 0 }
    /** 🔴 11-24 绿桌布末手判据：该家是否曾读到过有效余牌。
     *  开局桌布全绿时 lastUi=-1，必须排除，否则会被误判成「已出完」。 */
    private val greenEverUi = BooleanArray(3) { false }
    /** 🔴 11-16 余牌框读数众数投票窗口（每家最近 5 帧有效读数）。
     *  用于否决 `21→2→21` 这类孤立错值造成的假 Δ（NEWD 类兜底 9 手）。
     *  只在「本帧值 ≠ 窗口众数 且 本帧值在窗口里只出现 1 次」时回填众数；
     *  真实下降会连续多帧稳定，众数自然跟随，绝不滞后或吞掉真事件。 */
    private val uiVoteWin = Array(3) { ArrayDeque<Int>() }
    private fun resetUiVote() {
        for (i in 0..2) uiVoteWin[i].clear()
        // 🔴 11-17：清掉橙态双帧确认状态，防跨局残留。
        curOrangeOk = BooleanArray(3) { false }
        curOrangeOkVal = IntArray(3) { -1 }
        for (i in 0..2) orangeOkHist[i].clear()
        // 🔴 11-16：新局/重置时一并清掉窄补扫快照，避免跨局残留帧被误回看。
        prevRawUi = IntArray(3) { -1 }
        prevStabUi = IntArray(3) { -1 }
        for (pf in preFrames) pf.bmp.recycle()
        preFrames.clear()
        prevByRoi = emptyList()
        prevByRoiConf = emptyList()
        prevByRoiWild = emptyList()
        resetVanish()
    }
    private fun resetVanish() {
        for (i in 0..2) {
            vanishFrames[i] = 0
            vanishNeed[i] = -1
            vanishShot[i] = null
            handFinished[i] = false
            rankBadgeInit[i] = false
            rankBadgePrev[i] = false
            rankBadgeTrigger[i] = false
            rankBadgeNeed[i] = -1
            rankBadgeDone[i] = false
            rankBadgeShot[i] = null
            greenEverUi[i] = false
        }
    }
    /**
     * 🔴🔴 11-24 用户定稿：末手硬信号改为「余牌框全绿＝出牌零」，**舍弃游字徽章判断**。
     * 真机事实（gd_green_finish_{scan,verify,verify2}_20261124.py 全库 26 局实测）：
     *   有牌时余牌框是橙/蓝底带数字，ROI 青绿占比 上限 对家0.469/上家0.325/下家0.496；
     *   出完牌后框消失露青绿桌布，青绿占比 下限 对家0.836/上家0.771/下家0.690；
     *   阈值 0.60 干净分开（全库零交叉）。
     * 「全绿」比游字徽章早约 19 帧（104858 局下家 f270 vs 徽章 f290），
     * 根治「最后一手等很多帧才判对」。
     * 防误触发：① 必须曾读到过有效余牌（lastUi>=0）后才认，开局桌布全绿(lastUi=-1)天然排除；
     *           ② absent→present 跳变只触发一次；③ 结算画面变米黄(绿占比0)不误判。
     * 触发后仍走原 rankBadgeTrigger 下游链路：按末 P 张认满整帧提交 + forceBook + 冻结。
     */
    private val GREEN_FINISH_RATIO = 0.60f
    /** 🔴 11-25 对家绿桌布专用 ROI：用户涂黄图 _s0_green_frame_v2_20261125.png 定稿
     *  x1402-1458 / y102-122（蓝余牌框下沿往上、三游标志框往下之间的桌布带）。
     *  注意：SEAT_REMAIN_ROIS 是对家余牌「数字识别」ROI，不能动；此处仅末手绿判定另用窄带。
     *  该处桌布为暗青绿 RGB≈(25,125,117)，r 下限须放宽到 18（上下家仍 28）。 */
    private val S0_GREEN_ROI = floatArrayOf(1402f / 2400f, 102f / 1080f, 1458f / 2400f, 122f / 1080f)
    private fun detectFinishBadge(frame: Bitmap) {
        val rois = Constants.seatRemainRoisPx(frame.width, frame.height)
        val sx = frame.width / 2400f
        val sy = frame.height / 1080f
        for (i in 0..2) {
            if (rankBadgeDone[i]) continue
            // 对家用独立黄框窄 ROI；上下家仍用原余牌框 ROI
            val x0 = if (i == 0) (S0_GREEN_ROI[0] * 2400f * sx).toInt().coerceAtLeast(0) else rois[i].left.coerceAtLeast(0)
            val y0 = if (i == 0) (S0_GREEN_ROI[1] * 1080f * sy).toInt().coerceAtLeast(0) else rois[i].top.coerceAtLeast(0)
            val x1 = if (i == 0) (S0_GREEN_ROI[2] * 2400f * sx).toInt().coerceAtMost(frame.width) else rois[i].right.coerceAtMost(frame.width)
            val y1 = if (i == 0) (S0_GREEN_ROI[3] * 1080f * sy).toInt().coerceAtMost(frame.height) else rois[i].bottom.coerceAtMost(frame.height)
            if (x1 <= x0 || y1 <= y0) continue
            val bw = x1 - x0
            val bh = y1 - y0
            val px = IntArray(bw * bh)
            frame.getPixels(px, 0, bw, x0, y0, bw, bh)
            // 青绿桌布像素（逐行复刻已验证的 Python green_ratio）；对家 r 下限 18，上下家 28
            val rLo = if (i == 0) 18 else 28
            var green = 0
            for (k in px.indices) {
                val c = px[k]
                val pr = (c shr 16) and 0xff
                val pg = (c shr 8) and 0xff
                val pb = c and 0xff
                if (pg > pr + 12 && pg > pb + 2 && pr > rLo && pb > 82 && pg > 88 && pg < 195) green++
            }
            val ratio = green.toFloat() / (bw * bh)
            // 🔴 必须曾读到过有效余牌(greenEverUi)才认全绿——开局桌布全绿 lastUi=-1 天然排除。
            val present = ratio >= GREEN_FINISH_RATIO && greenEverUi[i]
            if (!rankBadgeInit[i]) {
                rankBadgeInit[i] = true
            } else if (!rankBadgeDone[i] && present && !rankBadgePrev[i]) {
                rankBadgeTrigger[i] = true
                val ratioTxt = String.format("%.2f", java.lang.Double.valueOf(ratio.toDouble()))
                Log.d("GdSvc", "余牌框全绿 seat=$i 绿占比=$ratioTxt " +
                        "lastUi=${lastUi[i]} vanishNeed=${vanishNeed[i]}")
            }
            rankBadgePrev[i] = present
        }
    }

    private fun stabilizeUi(raw: IntArray): IntArray {
        val out = IntArray(3) { -1 }
        for (i in 0..2) {
            val x = raw.getOrElse(i) { -1 }
            val win = uiVoteWin[i]
            if (x in 0..Constants.HAND_PER_SEAT) {
                win.addLast(x)
                if (win.size > 5) win.removeFirst()
            }
            // 🔴 11-17 橙态 ok 历史窗口：先算「不含本帧」的历史是否已有同值 ok，
            // 再更新窗口（避免本帧自证）。流式等价 Python ±2 预扫的双帧确认。
            val histBefore = orangeOkHist[i].toList()
            val okConfirmed = curOrangeOk[i] && x >= 0 && histBefore.contains(x)
            orangeOkHist[i].addLast(if (curOrangeOk[i]) curOrangeOkVal[i] else -1)
            if (orangeOkHist[i].size > 3) orangeOkHist[i].removeFirst()

            if (x < 0) {
                // 🔴 11-25 bug修复（20261125_101135 下家 f242 少记5张）：
                //   断流(-1)=信号丢失，断续后的新读数须重建基准。若不清空，
                //   断流前的旧值(8)会在恢复帧把真实下降(3)众数回填成8，吞掉Δ=5整手。
                //   已离线单局验证：修后 f242 need5/target3 正确出现、守恒27/27不变。
                win.clear()
                out[i] = -1; continue
            }
            // 🔴 12-02 断流重建期高v2d单帧误读拒识（20261202_100356 上家f425漏4张9）：
            //   断流后 win.clear()，重建期前2帧 win.size<3 直接 out=x 无众数保护；
            //   f425 真值5被橙态动画光效误读成1(v2d=48，正常采纳帧<=35)，状态机算
            //   Δ=9-1=8(真值应4)，按8格切、后4格空桌布→围栏正确拒识→4张9永久漏。
            //   判据：重建期(win.size<3) + 本帧橙态 v2d>40 ⇒ 拒识(-1)，下一帧正常
            //   读数(如f426读5/v2d25)立即补上，Δ算对。
            //   全库12局981采纳帧A/B：仅f425(误读1→5)与f641(43/读4正确，误伤1帧
            //   下一帧即补回)两帧差异，零回退。正常采纳帧 v2d: p99=35/max常规=35。
            if (win.size < 3 && diagV2D[i] > 40) {
                out[i] = -1; continue
            }
            if (win.size < 3) { out[i] = x; continue }
            val snap = win.toList()
            val counts = snap.groupingBy { it }.eachCount()
            // 众数：出现次数最多；并列时取窗口里最近出现的那个值。
            var mode = x; var modeCount = -1
            for (idxWin in snap.indices.reversed()) {
                val v = snap[idxWin]
                val c = counts[v] ?: 0
                if (c > modeCount) { mode = v; modeCount = c }
            }
            val xCount = counts[x] ?: 0
            // 🔴 11-16：曾试「合法下降豁免」(mode-x∈1..8 立即放行) 以修 085129 的
            // f159 三张牌，单局 100%，但 30 局全量回放放行 40 个假 Δ：
            // 守恒 75/90→51/90、兜底 67→99 ⇒ **已证伪，禁止再试**。
            // 🔴 11-17 唯一例外：橙态识别器确认(ok)且历史上同值确认过的下降才豁免——
            //   与全局豁免严格区别：白态一律不动、单帧 ok 不豁免。
            // 🔴 12-02 modeCount 门槛 3→2（20261202_144205 上家 f411 漏3张真3）：
            //   真下降 19→15 连续两帧后窗口 [19,19,19,15,15] ⇒ 次值 15 已 2 票、
            //   xCount=2>1 自然放行，门槛降到 2 对真实下降零影响（全库 A/B 单局 diff
            //   仅 f411 一处）。但动画抖动插入孤立第3值时窗口变 [19,19,15,15,14]：
            //   19/15 各 2 票、14 仅 1 票，旧门槛 3 判 modeCount=2<3 ⇒ 14 被放行 →
            //   假 Δ=15-14=1 覆盖已建立的真 Δ=4(need=4) → 只切1格 → 4张真3 只扣1张。
            //   门槛 2 让此孤立值回填到 15、假 Δ 消失，need=4 保持可认满。
            //   ⚠️ xCount<=1 护栏不变：连续 2 帧的真实下降绝不会被回填。
            val willBackfill = x != mode && xCount <= 1 && modeCount >= 2
            if (willBackfill && okConfirmed && 1 <= (mode - x) && (mode - x) <= 8) {
                Log.d("GdSvc", "橙态双帧豁免 seat=$i 保留 ${x}(众数$mode) hist=$histBefore")
                out[i] = x
            } else {
                if (willBackfill) Log.d("GdSvc", "余牌框众数回填 seat=$i ${x}->${mode} 窗口=$snap")
                out[i] = if (willBackfill) mode else x
            }
        }
        // 🔴 12-03「只减不增」护栏放在**状态机层**（见主循环 1127 行起），不放这里：
        //   101 完整回跳撤销 / 102 部分回升重建 / 103 继续下降重建都依赖受控回升纠错，
        //   在稳定化层无差别拦回升会破坏这些已验证自愈（全库 A/B 082454 丢5张、091140 丢4张）。
        return out
    }
    /**
     * 🔴 2026-11-15 09:28 用户定稿状态机（取代 09:10 的固定 3 帧窗口）：
     *   上次余牌框 A0=X，本帧 A1=Y，A=X-Y；A>0 ⇒ A0=Y、待认 need=A；
     *   出牌区辨认出 A 个牌 ⇒ 扣 A 个牌、本手结束；
     *   出牌区遮挡没认出 A 个 ⇒ **下一帧继续辨认**（无固定窗口上限）；
     *   三家各自独立循环，只关注每帧的余牌框和出牌区，不遗漏、不多扣。
     * 仍沿用 09:10 的「整帧采用、绝不跨帧拼格」：合格帧必须同时满足
     *   ① 余牌数正确：该帧余牌读数 == 本手 target(=Y)，孤立错值帧不采纳
     *   ② 牌无遮挡能辨认准确：认出张数 == need
     * 找到即扣；等不到时（新 Δ / 超时 / 局末）用已收帧中认出最多的一整帧兜底。
     * ⚠️ 仍是「余牌框不变就不扫」的窄例外：只在有 pending 时扫，普通帧一律不扫。
     */
    private class FrameShot(
        val labels: List<String>,
        val confs: List<Float>,
        val seatValue: Int,
        /** 🔴 11-16：本帧出牌区识别出的逢人配张数，用于拒收动画高亮误报整帧。 */
        val wild: Int = 0,
        /** 🔴 11-29 f179 同花顺花色丢失修复：缓存帧必须与点数同源保存花色。
         *  末手提交帧牌已撤走⇒当帧 res.byRoiSuits 为空⇒花色全?；从本字段取回。 */
        val suits: List<String> = emptyList()
    ) {
        /** 该帧牌面整体清晰度：逐牌模板距离之和，越小越清晰。 */
        val dist: Float = confs.sum()
    }

    private class PendingHand(val need: Int, val target: Int) {
        val shots = mutableListOf<FrameShot>()
        var waited = 0
        // 🔴 12-04 多帧一致性提交：认满帧先挂起为候选（不扣账），下一帧认出
        // 同样内容才正式提交。动画/特效/气泡帧认出的内容与落稳后不同，时序
        // 确认不依赖围栏堆（92 个阈值只能挡已见过的模式）。
        var confirmed: FrameShot? = null
    }

    /** 等不到「余牌数正确 + 牌完整」整帧时的兜底：优先余牌数正确的帧，
     *  取认出最多、最清晰的一整帧（绝不拼格）；一手只提交一次。 */
    private fun pickFrame(p: PendingHand): FrameShot {
        // 🔴 11-16：逢人配全局只有 2 张，单手 wild>2 的整帧必是出牌动画橙黄高亮误报，
        //    连兜底都不得采用（优先筛掉，全被筛掉时才退回原池，不制造空提交）。
        val base = p.shots.filter { it.wild <= Constants.WILD_CARD_COUNT }.ifEmpty { p.shots }
        val trusted = base.filter { it.seatValue == p.target }
        val pool = trusted.ifEmpty { base }
        var best = pool.firstOrNull() ?: return p.shots.last()
        for (s in pool) {
            if (s.labels.size > best.labels.size ||
                (s.labels.size == best.labels.size && s.dist < best.dist)) best = s
        }
        return best
    }

    /** 🔴🔴 12-13 用户定稿：余牌框变化/旧手兜底时写入「最后认满候选帧」。
     *  优先 confirmed——它是「整帧认满 + 已挂起复核」的时序可信帧；
     *  没挂起过才退回 pickFrame(认最多最清晰)。绝不跨帧拼格。 */
    private fun pickRecheckFrame(p: PendingHand): FrameShot {
        val c = p.confirmed
        if (c != null && c.labels.size == p.need && c.wild <= Constants.WILD_CARD_COUNT) return c
        return pickFrame(p)
    }

    /** 🔴 11-20 Bug2：旧手是否真的「认满过」——存在某一整帧认出 need 张。
     *  没认满的旧手（如对4只认出1张）其残牌绝不可拼进新手整帧，否则
     *  f84 单张4 → f91 扣成 4,K,K 跨手串账。无合法整帧的残牌一律丢弃（宁可漏记如实显示）。 */
    private fun handFullySeen(p: PendingHand?): Boolean {
        if (p == null) return false
        return p.shots.any { it.labels.size >= p.need }
    }

    private val pendingHands = arrayOfNulls<PendingHand>(3)
    /** 🔴 11-24 牌先出框后降回看（preplay）：截图帧在 finally 会 recycle，
     *  故缓存最近若干帧的 ARGB_8888 副本 + 该帧三家原始余牌读数。
     *  150334 下家 f171 已摊 65432 同花顺、f175 余牌框才 10→5，Δ 帧牌已撤走。 */
    private data class PreFrame(val fc: Int, val bmp: android.graphics.Bitmap, var raw: IntArray)
    private val preFrames = ArrayDeque<PreFrame>()
    private val PREPLAY_CACHE_MAX = 7   // 当前帧 + 最多回看 6 帧（对齐 PREPLAY_BACK）
    // 🔴 11-16 窄补扫：上一帧的原始/去噪余牌读数 + 出牌区整帧快照。
    // 与 gd_full_replay_20261116.py 的「兜底前最后手段」逐字对应。
    private var prevRawUi = IntArray(3) { -1 }
    private var prevStabUi = IntArray(3) { -1 }
    private var prevByRoi: List<List<String>> = emptyList()
    private var prevByRoiConf: List<List<Float>> = emptyList()
    private var prevByRoiWild: List<Int> = emptyList()

    // 🔴 11-16 头游手：余牌框从 P 掉到消失(-1)再跳到小值 V 时，游戏已把最后 P 张
    // 一次性出完，5→2 只是框内残留误读。断流期间按 P 切格扫描并缓存整帧，
    // 恢复小值时用该整帧把伪 Δ(P-V) 替换成真头游手 Δ=P。
    private val vanishFrames = IntArray(3)
    private val vanishNeed = IntArray(3) { -1 }
    private val vanishShot = arrayOfNulls<FrameShot>(3)
    /** 🔴 11-16 二游手：该家已用「头游替换」或「二游补扫」记过最后一手，防止重复提交。 */
    private val handFinished = BooleanArray(3)
    // 🔴 11-19 名次徽章硬信号：下家头像下方「二游」紫色小徽章在 f286 突然出现，
    // 但出牌区 A K Q J 10 五张还完整摊着、余牌框被动画打到 -1。旧逻辑只认
    // 「断流>=10帧」且 forceBook 又被守恒护栏卡住 ⇒ 这手一直漏。徽章是持久 UI，
    // 不在出牌区、不受大字动画影响，absent→present 一出现就按末手认满整帧提交。
    private val rankBadgeInit = BooleanArray(3) { false }
    private val rankBadgePrev = BooleanArray(3) { false }
    private val rankBadgeTrigger = BooleanArray(3) { false }
    private val rankBadgeNeed = IntArray(3) { -1 }
    private val rankBadgeDone = BooleanArray(3) { false }
    private val rankBadgeShot = arrayOfNulls<FrameShot>(3)

    // 🔴🔴 11-19 用户实锤：名次徽章文字（头游/二游/三游/末游）**颜色和字都随名次变**
    //   （对家金棕「三游」、下家粉紫「二游」、上家灰蓝「末游」、自己红「头游」），
    //   唯一不变的是白色描边的「游」字。且名次每局不固定 ⇒ 绝不能按颜色/整词判。
    //   三家「游」字位置固定（2400×1080 基准，局部 ±10px 搜索容忍抖动）：
    //     对家 seat0：名牌右侧  游字左上角 (1409,60)
    //     上家 seat1：名牌下方  游字左上角 (212,557)
    //     下家 seat2：名牌下方  游字左上角 (2164,556)
    //   模板＝从 083651 f309 下家「二游」的游字白色笔画掩膜（36 行 × 50 列）。
    //   IoU>=0.42 命中；余牌框白数字帧实测仅 0.19~0.26，稳定区分。
    private val youTmplHex = arrayOf(
        "0000000000000", "0000000300000", "00001c0381c00",
        "00001e0383c00", "00001e0787c00", "0007ff0f87803",
        "000fff0f87007", "0007ff7ff8007", "000007fff8003",
        "000003fff0000", "000003c1e0000", "0003ffc1e0e00",
        "0007ff81e0e00", "000fff01c3e00", "0007803fe3800",
        "0003c03fe1000", "0001e03fe0000", "0000e038e0000",
        "0000f038e0000", "0007ff38e0000", "000fffb8e3800",
        "0007ff38e3800", "0001f030e3800", "0000f038e3800",
        "00007038e3800", "0000703873c06", "0000703873c1f",
        "000070387bc1f", "0000703f79e1f", "00007f1fb8e00",
        "00003f1f18e00", "0000000000000", "0000000000000",
        "0000000000000", "0000000000000", "0000000000000"
    )
    private val youGlyphW = 50
    private val youGlyphH = youTmplHex.size            // 36
    private val youCenterX = intArrayOf(1409, 212, 2164)
    private val youCenterY = intArrayOf(60, 557, 556)
    /** 从 hex 解出的模板 bit（行优先，长度 36*50）。 */
    private val youTmplBits: BooleanArray by lazy {
        val bits = BooleanArray(youGlyphH * youGlyphW)
        for (r in 0 until youGlyphH) {
            val v = youTmplHex[r].toLong(16)
            for (c in 0 until youGlyphW) bits[r * youGlyphW + c] = ((v shr c) and 1L) != 0L
        }
        bits
    }
    /** 全程记录器：仅在「记录中」状态下开档与写帧。 */
    private val recorder = SessionRecorder(this)
    /**
     * 🔴 v2.4.2（用户 11-13 定稿）：**浮窗默认不记录屏幕**。
     * 授权成功后只把浮窗摆好，既不 recorder.start() 也不 startAutoLoop()；
     * 点「开始」→ 清零 + 开新档 + 启抓屏循环，按钮变红「结束」；
     * 点「结束」→ 停循环 + 收档 flush，按钮变回绿「开始」。
     * @Volatile：抓屏线程在 runAutoOnce 开头读它，停止瞬间不允许再记一帧。
     */
    @Volatile
    private var recording = false
    /**
     * v2.3.4 起手 27 张扣除 —— **「首出之前必须扣完」**。
     *
     * v2.3.3 靠「累计 40 帧后兜底扣总数」，前 40 帧卡在房间界面就会漏扣；
     * v2.3.4b 改为「手牌在场连续 2 帧 + 最多 10 帧逐张宽限期」，但仍有一个真 bug：
     *   真机 20261110_083103 的**首出发生在 f00005**（seat 27→26、roi0='3'），
     *   而宽限期抓到 19 张逐张的稳定帧是 **f00006** ⇒ 扣牌晚于首出一帧。
     *
     * 🔴 v2.3.4c（用户 11-10 09:41 定稿）：**起手牌最后的扣牌时机必须在首出之前**。
     *   runAutoOnce 已把 scanFrame / readSeatRemain 提到本函数之前；本函数拿到本帧的
     *   出牌证据与余牌框，一旦判定「首出已发生/正在发生」，立即在 onFrameEvents 记账前扣牌，
     *   绝不再等宽限期。宁可少认几张逐张牌，也绝不把 27 张拖到首出之后。
     *
     * 首出信号三源（任一为真）：三家 play ROI 非空 / 余牌框 1..26 / 我的手牌块数较峰值掉 ≥3。
     * 第三源专门覆盖「我自己首出」——按设计不扫自家出牌区，只能靠手牌张数变化发现。
     *
     * 无论走哪条路，CardState 都把 27 张**写进 hand[k]**（spreadEstimate 按容量比例），
     * 浮窗 15 列开局严格 = 81，与 remainTotal() 同源；v2.3.3 那个「只扣总数、
     * 15 列不动」的 handLump 假账已废止（用户 11-10 实测投诉「27 张根本没减」）。
     * 扣完后 handDeducted() 为真，本函数每帧早退，零额外开销。
     */
    /**
     * v2.3.4d：宽限期改为**时间基准**（12 秒），不能再按帧数。
     * 旧值「10 帧」在 1200ms 下是 12s，一旦开局加密到 250ms 就缩成 2.5s，
     * 语义会随帧率漂移；改成毫秒后两种间隔下都是同样的 12 秒。
     */
    private val HAND_GRACE_MS = 12_000L
    /** 首出强制扣牌时放宽的逐张门槛：宁可保住部分逐张，也不退化成全估算（仅首出触发时用）。 */
    private val FIRST_PLAY_MIN_KEYS = 14
    private var handPresentFrames = 0
    private var handGraceStartMs = 0L
    /** 🔴 v2.3.8：起手逐张识别失败标记。为真时账本保持满牌 108，绝不摊假账。 */
    private var startHandFailed = false
    private var peakHandBlocks = 0
    /**
     * v2.3.4d：加密抓屏后，发牌/理牌动画中间帧的角标块数会上下波动（19→21→28）。
     * 只允许「手牌连续 3 帧块数不变」之后才启用「块数掉≥3 ⇒ 我自己首出」这条信号，
     * 否则动画抖动会被误判成首出，在牌还没铺完时就提前扣牌。
     */
    private var handStableFrames = 0
    private var lastHandBlocks = -1
    /** 🔴 12-05：非对局态守卫已删除（idleFrames/IDLE_RESET_FRAMES 一并移除），结束归零只走用户点「结束」。 */
    /** 宽限期内缓存的「出牌前最佳逐张帧」：首出触发时用它，不用已少牌的残手。 */
    private var bestHandScan: HandScan? = null
    /** 🔴 11-18：起手阶段所有稳定帧 wildCount 的最大观测值。
     *  真机原始帧与录屏 JPEG 帧像素不一致，扣牌那一帧的逢人配橙黄判据可能偶然不命中
     *  （录屏同帧稳定 0.077、真机扣牌帧显示「持0」）。改为整个起手阶段累积：
     *  只要任意一稳定帧认出配，扣牌就采用该值，不依赖单帧偶然性。历史 27 局验证无配局恒 0、零误报。 */
    private var bestWildCount = 0
    /** 🔴 11-27 rank16 二值点数模板已彻底删除（含资产），起手点数唯一走 tpl54。 */
    /** 🔴 11-25 起手普通牌花色的 4 张符号模板（assets/hand54/suit4，首次用到载入一次）。
     *  逢人配/王不走这套，沿用老办法。 */
    private var v4SuitTpl: Map<String, BooleanArray>? = null
    /** 🔴 11-26 用户定稿：起手点数识别改用 54 整图模板（assets/hand54/tpl54，含点数+花色+白边），
     *  彻底取代 rank16 二值点数（真机把 6/8 认成 3 的根因）。与离线脚本同源。 */
    private var tpl54: Map<String, FloatArray>? = null
    private fun resetHandVote() {
        handPresentFrames = 0
        handGraceStartMs = 0L
        peakHandBlocks = 0
        handStableFrames = 0
        lastHandBlocks = -1
        bestHandScan = null
        bestWildCount = 0
    }

    /**
     * 首出信号：三者任一为真即认为「首出已发生/正在发生」。
     *  · play ROI 非空：最直接（真机 f00005 roi0='3'）；
     *  · 余牌框 1..26：牌点没认出时也能发现有人出牌；读不到=-1、未发牌=0 都不算；
     *  · 手牌块数较峰值掉 ≥3：我自己首出时（峰值须 ≥24，避免发牌动画误判）；
     *    v2.3.4d 起还要求「手牌连续 3 帧块数稳定」，否则加密抓屏下动画抖动会误触发。
     */
    private fun firstPlaySignal(res: ScanResult, ui: IntArray): Boolean {
        if (res.byRoi.any { it.isNotEmpty() }) return true
        // 🔴 v2.3.8：大厅/选场界面的余牌框会读到 "7,1,-1" 这类 UI 数字，旧判据
        // `ui.any { 1..26 }` 直接当成首出 ⇒ 还在大厅就扣 27 张（真机 20261111_112055
        // seq26 实测）。真对局首出时另两家仍接近 27，用「有效余牌框合计 ≥ 2×27」挡掉大厅误读。
        // 真对局开局阶段：有人已出牌(<27)，且至少一家还是接近满手(>=20)。
        // 大厅 UI 数字如 7,1,-1 两家都远低于 20 ⇒ 挡住；发牌完成 27,27,27 无人出牌 ⇒ 挡住；
        // 第三家余牌框读不到(27,20,-1)时仍靠「一家接近满手 + 一家已出牌」捕获，不用求和。
        val anyPlayed = ui.any { it in 1 until Constants.HAND_PER_SEAT }
        val nearFull = ui.any { it >= Constants.HAND_PER_SEAT - 7 }
        if (anyPlayed && nearFull) return true
        // 🔴 v2.3.7 删除旧启发式「handStable>=3 && peak>=24 && cur<=peak-3 ⇒ 首出」
        // （真机 20261110_174506 实证）：发牌平铺 35 块 → 收拢摞稳 26/27 块时该式
        // 必然成立，于是在三家 seat=27,27,27、seen=0（根本没人出牌）的 f00036
        // 被误判首出 ⇒ 立即扣 27 张，且首出分支优先取 bestHandScan（过渡帧）⇒
        // 扣出 [0,1,0,0,8,4,3,0,0,3,0,2,6,0,0] 这种荒唐向量。
        // 现在只用「出牌区识别到牌 / 余牌框已 <27」两个硬信号；真首出仍会被捕获，
        // 「扣牌必须在首出之前」的硬约束不变，另有 12s 全估算兜底防漏扣。
        return false
    }

    private fun tryDeductStartHand(
        frame: Bitmap, templates: Map<String, Bitmap>, res: ScanResult, ui: IntArray
    ) {
        if (CardState.handDeducted()) return
        // 🔴 v2.3.9：起手 27 张只走「白底牌面网格」识别器（离线 15 局/405 张
        // 留一局交叉验证逐张 100%；11-12 四张独立真机截图 4/4 全对）。
        // 🔴 11-12 堵后门：v4 判废时**绝不回退旧角标链路**。旧链路能凑出 27 个 key，
        // 但点数是猜的，会扣出「Σ=81 逐列全假」的账（IMG2 浮窗实证 11/15 列错）。
        // 按用户铁律：认不清就不扣，账本保持 108，下一帧继续重试 v4。
        if (v4SuitTpl == null) v4SuitTpl = HandGridRecognizer.loadSuitTemplates(this)
        // 🔴 11-27 用户死命令：起手点数唯一走 54 整图模板（rank16 二值已彻底删除）。
        //  54 资产不全即判废不扣，绝不回退、绝不静默凑数。
        if (tpl54 == null) tpl54 = Tpl54Recognizer.load(this)
        // 🔴 11-27 用户定稿：传 iconLevel 作逢人配权威点数，命中即强制判为红桃级牌(code=级牌+H)，
        //   从双区点数/花色识别里"排出去"。级牌未锁定时 iconLevel="" ⇒ scan 内不排、保留原码。
        val v4 = tpl54?.let { HandGridRecognizer.scan(frame, it, v4SuitTpl, iconLevel) }
        if (v4 == null || !v4.ok) {
            if (!startHandFailed) {
                startHandFailed = true
                postUi { overlay.refresh() }
            }
            Log.d("GdSvc", "起手未识别（v4=${v4?.reason ?: "模板未载入"}），不回退旧链路，账本保持 108")
            return
        }
        val scan = v4
        startHandFailed = false
        // v2.3.4d：统计「手牌块数连续稳定帧数」，加密抓屏下用于抑制动画抖动误判首出。
        if (scan.blockCount == lastHandBlocks && scan.blockCount >= 18) handStableFrames++
        else if (scan.blockCount != lastHandBlocks) handStableFrames = 0
        lastHandBlocks = scan.blockCount
        val firstPlay = firstPlaySignal(res, ui)
        // 首出帧若我自己的手牌已明显变少，就别把这张「残手」写进缓存。
        val handIntact = scan.blockCount >= (peakHandBlocks - 2).coerceAtLeast(0)
        if (!firstPlay || handIntact) {
            // 🔴 v2.3.7 回退 v2.3.6 的「列数少＝摞形态优先」：真机 f00030 平铺帧
            // 19 列被 >16 拒掉、f00031 动画中间帧只有 1 块/1 列 —— 列数少根本不等于
            // 摞稳，该判据反而把过渡帧钉在缓存里；首出分支又优先取缓存 ⇒ 用错帧扣牌。
            // 现在只缓存「连续≥2 帧块数不变」的稳定帧，并取逐张识别数最多的扫描。
            val prev = bestHandScan
            val better = prev == null ||
                (scan.keys.size > prev.keys.size && scan.columns.size in 8..Constants.HAND_MAX_COLUMNS) ||
                (scan.keys.size == prev.keys.size && scan.columns.size < prev.columns.size)
            if (scan.ok && handStableFrames >= 2 && better) bestHandScan = scan
            // 🔴 11-18：起手阶段累积 wildCount 最大值（不依赖扣牌单帧）。
            // 只在手牌还完整（未首出）时累积，避免出牌区残影/结算小字污染。
            if (scan.ok && !firstPlay && scan.blockCount >= 18) {
                if (scan.wildCount > bestWildCount) bestWildCount = scan.wildCount
            }
            if (scan.blockCount > peakHandBlocks) peakHandBlocks = scan.blockCount
        }
        // 手牌还没铺开：没首出就继续等；一旦首出，即使没铺开也必须立刻扣。
        if (scan.blockCount < 18 && !firstPlay) { resetHandVote(); return }
        handPresentFrames++
        // 🔴 v2.3.6（真机 20261110_162508 实证）：**发牌过渡帧绝不能扣牌**。
        // 该局 f00001~f00030 还没发牌；f00032 手牌首次出现时是「27 张平铺展开」的
        // 动画中间帧（角标块数上下波动）；到 f00040 才收拢成用户定稿的摞形态。
        // 旧逻辑只要连续 2 帧 keys>=18 就在 f00032 直接扣 27 张，扣完 handDeducted
        // 每帧早退、之后再稳也不重认 ⇒ 27 张里 22 张摊错列、最左 3 张 JOKER 全漏。
        // handStableFrames 本就是为「抑制发牌/收拢动画抖动」设计的，现在同时用作
        // 提前扣牌门槛：块数连续 3 帧不变＝牌已摞稳。
        // 首出信号一到仍立即扣（「扣牌必须在首出之前」硬约束不变），不会更晚。
        if (!firstPlay && (handPresentFrames < 2 || handStableFrames < 3)) return

        // 选逐张结果：首出时优先「出牌前缓存的完整手牌」，并放宽门槛保住部分逐张；
        // 非首出时维持 18 张严格门槛 + 宽限期。
        val use = if (firstPlay) {
            val b = bestHandScan
            if (b != null && b.ok && b.keys.size >= FIRST_PLAY_MIN_KEYS) b
            else if (scan.ok && scan.keys.size >= 18) scan else null
        } else {
            if (scan.ok && scan.keys.size >= 18) scan
            else bestHandScan?.takeIf { it.ok && it.keys.size >= 18 }
        }
        // 硬约束：首出一到立即扣，绝不再等宽限期（宽限期只在「还没人出牌」时生效）。
        // v2.3.4d：宽限期按**真实经过时间**算，帧率从 1200ms 变 250ms 也不会缩水。
        if (!firstPlay && use == null) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (handGraceStartMs == 0L) handGraceStartMs = now
            if (now - handGraceStartMs < HAND_GRACE_MS) return
        }
        // 🔴 11-28 用户定稿「起手围栏：只有认全27张才扣牌，否则宁可漏掉」。
        //   allConfident=false ⇒ 27张里有牌点数识别不可信（bestD≥0.32 或 margin<0.004，
        //   典型如 3/8 混淆），此时整手不扣、账本保持108、等下一帧重试；首出也不强制扣。
        //   目的：宁可这局起手漏扣，也不能把认错的点数照扣进账本（防「10只扣2张」类错账）。
        if (use != null && !use.allConfident) {
            Log.d("GdSvc", "起手围栏：27张未全部认准（allConfident=false），整手不扣、账本保持108，等下一帧")
            startHandFailed = true
            postUi { overlay.refresh() }
            return
        }
        if (use != null) {
            // 🔴 11-18：扣牌帧 wildCount 可能为 0（真机原始帧橙黄判据偶然不命中），
            // 但起手阶段累积观测到过配（bestWildCount>0）⇒ 用累积值补入这一帧。
            // 只补 wildCount 字段，keys/columns 一字不动 ⇒ 15 列分账与守恒零影响。
            val useFinal = if (use.wildCount <= 0 && bestWildCount > 0)
                use.copy(wildCount = bestWildCount) else use
            val n = CardState.startHandColumns(useFinal)
            if (n > 0) {
                startHandFailed = false
                // 🔴 11-27：起手 27 张「点数+花色」逐张拼备用串（花色符号→字母）写 events；
                //   点数仍走 CardState 15 列分账、浮窗显示逻辑一字未动。
                // 🔴 11-27 修复王重复拼接：王的 cardSuits 就是 "xw"/"dw"（见 HandGridRecognizer
                //   王花色=类型本身），旧代码 k+sl 拼成 dwdw/xwxw。王只写 key，不拼花色。
                diagHandCards = useFinal.keys.indices.joinToString(",") { i ->
                    val k = useFinal.keys.getOrElse(i) { "?" }
                    if (k == "xw" || k == "dw") k
                    else {
                        val s = useFinal.cardSuits.getOrElse(i) { "?" }
                        val sl = when (s) { "♠" -> "S"; "♥" -> "H"; "♣" -> "C"; "♦" -> "D"; else -> s }
                        k + sl
                    }
                }
                // 🔴 12-03 新浮窗花色旁路账本：起手 27 张逐张花色入账（只喂 15×5 浮窗显示，
                //   点数账本完全不动）。跳过"?"未识别花色的张，绝不猜花色填格。
                CardState.startSuitHand(
                    diagHandCards.split(",").filter { it.isNotBlank() && !it.endsWith("?") }
                )
                Log.d("GdSvc", "起手扣除成功 $n 张（${if (firstPlay) "首出强制·" else ""}逐张 " +
                        "${use.columns.size}列/${use.keys.size}张，配${useFinal.wildCount}张/${bestWildCount}）｜${use.reason}")
                // 🔴 v2.3.4f：起手扣牌阶段**绝不弹 Toast**（详见 toast() 注释）。
                // 反馈已由浮窗状态行「起手✓27(...列,估N)」给出，无需再来一条底部提示条。
                // 🔴 12-04/12-09 用户令：起手认出后浮窗整体挪到左上角（级牌此时已锁定，
                //   图标不再被扫）。右侧恢复显示与挪窗合并在 dockOverlayLeft 的 post 里同帧完成，
                //   避免先在上屏外露出表格闪一下。
                dockOverlayLeft()
                return
            }
        }
        // 🔴 v2.3.8：**取消静默全估算**（用户 11-11 实测「记录一开始又 6666666612，我只能重置」）。
        // 旧版 startHandLump() 把 27 张按容量比例摊进 15 列：Σ 虽=81，但每列都是假的
        // 6,6,...,1,2，整局账本从假底子起步 ⇒ 一眼假、只能手动重置。总量对 ≠ 扣对。
        // 现在认不出真实点数就：不扣、不置 handDeducted、账本保持满牌 108、
        // 浮窗明确写「⚠起手未识别·请重置」，并继续每帧重试识别（handDeducted 仍为 false）。
        startHandFailed = true
        Log.d("GdSvc", "起手未识别，拒绝全估算假账（blocks=${scan.blockCount}, " +
                "首出=$firstPlay）；账本保持 108，等待下一帧重试")
        postUi { overlay.refresh() }
    }
    private val autoRunnable = object : Runnable {
        override fun run() {
            if (!autoRunning) return
            // 顶层兜底：任何未捕获异常都不得再杀死识别线程/进程，循环必须一直活着。
            try {
                runAutoOnce()
            } catch (t: Throwable) {
                Log.e("GdSvc", "autoRunnable 顶层异常兜底 ${t.message}", t)
            }
            // v2.3.4d：起手未扣完 → 250ms 加密；扣完立刻回到 1200ms 常态。
            if (autoRunning) autoHandler?.postDelayed(this, currentIntervalMs())
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // 🔴 12-09 用户令：全部监控已移除（ExitMonitor 崩溃捕获/死因汇总/存活脉冲/会话记录
        //    全部停用，不再写任何监控文件、不再起任何后台活动），原因是与手机管家三项设置冲突。
        //    :guard 守护进程早已在 2.21.0 移除，本次一并删除其死代码文件。
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        startForeground(Constants.NOTIF_ID, buildNotification())

        val rc = intent?.getIntExtra(Constants.EXTRA_RESULT_CODE, -1) ?: -1
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            intent?.getParcelableExtra(Constants.EXTRA_RESULT_DATA, Intent::class.java)
        else
            @Suppress("DEPRECATION") intent?.getParcelableExtra(Constants.EXTRA_RESULT_DATA)
        // 注意：MediaProjection 授权成功时 resultCode == Activity.RESULT_OK == -1，
        // 绝不能用 `rc != -1` 判断（成功值恰为 -1 会被误判为未授权）。应以返回的
        // data（授权 Intent）是否非空为准；rc 原样传给 getMediaProjection 即可。
        if (data != null) {
            try {
                capturer = ScreenCapturer(this, rc, data)
                // 🔴 12-09 健壮性：授权被撤销/系统回收时不再静默停帧，而是停循环并提示重新授权。
                capturer?.onProjectionStopped = { handleProjectionStopped() }
                Log.d("GdSvc", "MediaProjection 就绪(capturer!=null)，启动自动记牌")
            } catch (e: Exception) {
                capturer = null
                Log.e("GdSvc", "MediaProjection 建立失败: ${e.message}", e)
            }
        } else {
            Log.w("GdSvc", "启动未带录屏授权(intent无result data)，自动记牌将不可用（回App首页点开始并授权）")
        }
        // Android 14+ 媒体投影前台服务需登记 MediaProjection（反射，API34 以下忽略）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val proj = capturer?.projection
                if (proj != null) {
                    Service::class.java
                        .getMethod("setMediaProjection", MediaProjection::class.java)
                        .invoke(this, proj)
                }
            } catch (e: Exception) {
                Log.w("GdSvc", "setMediaProjection 反射失败（API34 以下可忽略）: ${e.message}")
            }
        }

        // 🔴 11-15 修复「浮窗一启动就带上一局残存记忆 6666778」：
        // OverlayView 的 init 里会立刻 refresh()，而 CardState.init() 会从
        // SharedPreferences load() 回上一局的 hand/played。旧顺序是先 buildOverlay()
        // 再 CardState.reset() ⇒ 残局被直接画进 15 列，之后 reset 又没有再 refresh，
        // 于是浮窗一直挂着 6,6,6,6,7,7,8… 的假账，直到用户点「开始」才被冲掉。
        // 现在**先清账本、再建浮窗**，建完再刷一次，保证启动即纯 88888888（王各 2）。
        CardState.reset()
        resetHandVote()
        lastUi = IntArray(3) { -1 }
        resetUiVote()
        resetVanish()
        for (i in 0..2) pendingHands[i] = null
        startHandFailed = false
        buildOverlay()
        // 用户在记录中又回首页点「开始」重新授权：先把上一局档收好，绝不丢帧。
        if (recording) stopRecording()
        // 🔴 v2.4.2：**授权成功也不自动记录**。旧版一拿到 MediaProjection 就
        // recorder.start()+startAutoLoop()，把大厅/桌面/上一局残局全录进档。
        // 现在只摆浮窗、清干净账本，等用户点浮窗「开始」才开档抓屏。
        recording = false
        overlay.setRecordState(false, 0)
        overlay.refresh()
        if (capturer != null) {
            overlay.setStatus("待开始：点左侧「开始」记录本局")
        } else {
            overlay.setStatus("录屏未授权：回App首页点「开始」并允许录屏")
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlay.isInitialized) ensureOverlayBox()
    }

    /**
     * 悬浮窗停靠框换算（横屏游戏用长边为宽）。详见 Constants.OVERLAY_BOX。
     */
    private fun overlayBoxPx(): Rect {
        val p = Point()
        @Suppress("DEPRECATION") val display = wm.defaultDisplay
        @Suppress("DEPRECATION") display.getRealSize(p)
        @Suppress("DEPRECATION") val rot = display.rotation
        val cfgLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val rotLand = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
        val sizeLand = p.x > p.y
        val landscape = cfgLand || rotLand || sizeLand
        val shortSide = minOf(p.x, p.y)
        val longSide = maxOf(p.x, p.y)
        val screenW = if (landscape) longSide else shortSide
        val screenH = if (landscape) shortSide else longSide
        val b = Constants.OVERLAY_BOX
        // 直接按真实屏幕宽高比例换算，横竖屏都保持同样占比，且竖屏不再被缩放压扁。
        val box = Rect(
            (screenW * b[0]).toInt(), (screenH * b[1]).toInt(),
            (screenW * b[2]).toInt(), (screenH * b[3]).toInt()
        )
        Log.d("GdSvc", "overlayBox raw=${p.x}x${p.y} rot=$rot land=$landscape screen=${screenW}x${screenH} -> $box")
        return box
    }

    private fun ensureOverlayBox() {
        val b = overlayBoxPx()
        if (b == boxRect && ::overlay.isInitialized) return
        buildOverlay()
    }

    private fun buildOverlay() {
        if (::overlay.isInitialized) {
            try { wm.removeView(overlay) } catch (_: Exception) { }
            Log.d("GdSvc", "已移除旧浮窗")
        }
        val box = overlayBoxPx()
        boxRect = box
        overlay = OverlayView(this, box.width(), box.height())
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            box.width(), box.height(), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        // 🔴 12-16 用户令「改变浮窗起始位置，放在中间顶部」：
        //   浮窗首次出现/重建时水平居中贴屏顶，不再以红框左上角为基准、也不叠加历史拖拽偏移。
        //   点「开始」贴右上角、起手认出挪左上角、结束回停靠位三段后续位置一律不变。
        //   拖动功能保留（运行时即时生效）；起始位固定居中，与"跨重建记忆拖动位"解耦。
        val real = currentRealSize()
        val maxX = (real.x - box.width()).coerceAtLeast(0)
        val startX = ((real.x - box.width()) / 2).coerceIn(0, maxX)   // 水平居中
        val startY = 0                                                  // 贴顶
        params.x = startX
        params.y = startY
        wm.addView(overlay, params)
        // homeX/homeY 同步为居中基准：拖动结束按「相对居中位」算偏移，避免虚假大偏移。
        overlay.bindParams(params, wm, startX, startY, ::saveDragOffset)
        Log.d("GdSvc", "浮窗起始定位·顶部居中 x=$startX y=$startY (屏${real.x}x${real.y} w=${box.width()} h=${box.height()})")
        overlayHomeSaved = false   // 重建浮窗后回到顶部居中起始位，等本次点开始再记停靠位
        overlayAtLeft = false
    }

    /**
     * 🔴 12-04 用户令「待起手牌认出后挪到左上角」；🔴 12-09 用户再加：点「开始」时先把
     * 左按钮列贴到屏幕右上角，认出 27 张起手牌后再整体挪到左上角。
     * 三段位置互不影响：
     *   ① 用户停靠位（dockHomeX/Y）——本局点开始时存一次，结束归零还原；
     *   ② 起手前右上角锚点（real.x - 左按钮宽, 0）——只露按钮列，右侧 GONE 留在屏外；
     *   ③ 起手认出后的左上角（0,0）——整块浮窗（含恢复的牌面）回左上。
     */
    private var overlayHomeSaved = false
    private var overlayAtLeft = false
    private var dockHomeX = 0
    private var dockHomeY = 0

    /** 只在本局第一次变位时记下用户停靠位，避免把右上角锚点误存成"家"。 */
    private fun saveOverlayHomeOnce() {
        if (!::overlay.isInitialized || overlayHomeSaved) return
        val lp = overlay.currentParamsOrNull() ?: return
        dockHomeX = lp.x; dockHomeY = lp.y
        overlayHomeSaved = true
    }

        /** 点「开始」→右侧整块隐藏期间，窗口收缩到只剩左按钮列并贴屏幕右上角。 */
        private fun moveOverlayToPreHandRight() {
            if (!::overlay.isInitialized) return
            overlay.post {
                saveOverlayHomeOnce()
                val real = currentRealSize()
                // 🔴 12-09：先把窗口宽度收缩到只剩按钮列，再按收缩后的宽度贴右缘。
                //   不收缩的话整块 boxW 窗口只是挪过去，右侧空一大块（用户指出的 bug）。
                overlay.setWindowCollapsed(true)
                val w = overlay.leftColumnWidth()
                val x = (real.x - w).coerceAtLeast(0)
                overlayAtLeft = false
                overlay.moveTo(x, 0)
                Log.d("GdSvc", "点开始→窗口收缩仅剩按钮列贴右上角 x=$x w=$w (原停靠位 $dockHomeX,$dockHomeY)")
            }
        }

    private fun dockOverlayLeft() {
        if (!::overlay.isInitialized) return
        overlay.post {
            saveOverlayHomeOnce()
            if (overlayAtLeft) return@post
            overlayAtLeft = true
            // 🔴 12-09：起手认出与"整体挪左上角 + 窗口展开整块宽度"同一帧完成，
            //   避免右侧数字栏先在上屏外闪一下。
            overlay.setWindowCollapsed(false)
            overlay.setPreHandHidden(false)
            overlay.moveTo(0, 0)
            overlay.refresh()
            Log.d("GdSvc", "起手认出→窗口展开整块+浮窗整体挪左上角 (原停靠位 $dockHomeX,$dockHomeY)")
        }
    }

    private fun undockOverlay() {
        if (!::overlay.isInitialized) return
        overlay.post {
            if (!overlayHomeSaved) return@post
            overlayAtLeft = false
            overlayHomeSaved = false
            // 🔴 12-09：结束归零也要把窗口宽度从"仅按钮列"恢复成整块，否则结束后只剩按钮。
            overlay.setWindowCollapsed(false)
            overlay.moveTo(dockHomeX, dockHomeY)
            Log.d("GdSvc", "新局复位→窗口展开整块+浮窗回停靠位 $dockHomeX,$dockHomeY")
        }
    }

    private fun currentRealSize(): Point {
        val p = Point()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p)
        return p
    }

    /**
     * 抓一帧。v2.0.1：删除「隐藏浮窗 → 抓帧 → 恢复」整套动作。
     *  ① 浮窗停靠框 y∈[0.010,0.128]，三家出牌 ROI 最小 y=0.140，二者**从不相交**，
     *     浮窗根本不会污染识别区域，隐藏纯属多余；
     *  ② 旧实现在 auto-recog 后台线程直接 setVisibility()，每帧必抛
     *     CalledFromWrongThreadException 杀进程（真机 10:42:59 / 10:43:05 两次实证）；
     *  ③ 隐藏还会让浮窗每帧闪一次（开局 250ms、其后 1200ms），反而干扰看牌。
     * 另外每帧前做一次 VirtualDisplay 尺寸自适应：用户从竖屏 App 切回横屏游戏时，
     * 保证抓到的帧与按横屏标定的三家 ROI 处于同一坐标系。
     */
    private fun captureFrameSafe(): android.graphics.Bitmap? {
        val p = currentRealSize()
        // 🔴 16:53 修复：抓帧 VirtualDisplay 尺寸必须恒为横屏（长边×短边）。
        // getRealSize 在「竖屏桌面点开始」那一瞬会返回 1080×2400（真机两次实证），
        // ensureSize 据此把 2400×1080 横屏 VirtualDisplay resize 成竖屏 → 缓冲区重建 →
        // acquireLatestImage 连续 8 次 null → 一帧拿不到自停（2.17/2.18/2.19 通病，2.16 无）。
        // 三家 ROI 全部按横屏 2400×1080 标定，抓帧尺寸取 max×min 恒定横屏，杜绝被瞬时方向带偏。
        val capW = maxOf(p.x, p.y)
        val capH = minOf(p.x, p.y)
        capturer?.ensureSize(capW, capH)
        return capturer?.captureFrame()
    }

    /** 自动记牌单次：抓屏 → 三家出牌框字符块识别 → 按出牌事件记账 → 刷新浮窗。 */
    private fun runAutoOnce() {
        // v2.4.2：点「结束」后若已有一个 in-flight 帧，绝不再抓屏/记账/写档。
        if (!recording) return
        val frame = captureFrameSafe()
        if (frame == null) {
            // 🔴 12-07 删整段 8 帧计数：抓不到画面就直接跳过这一帧，不计数、不提示、
            // 更不停记录。打游戏切场景/来电/横竖屏抖动偶发抓空属正常，下一帧再抓即可。
            return
        }
        try {
            val templates = loadTemplates()
            tplCount = templates.size
            if (templates.isEmpty()) {
                postUi {
                    overlay.setDiag(frameCount, 0, 0)
                    overlay.setStatus("牌面模板缺失 0/15：请重开一次 App")
                }
                return
            }
            // 🔴 11-20 三家出牌区 15 张模板（对家 S0 / 上下家 S12），懒加载一次。
            //   两套都齐全时用分座位识别；任一缺失则整组回退到 83 张统一模板。
            if (playTplS0 == null || playTplS12 == null) {
                val s0 = Recognizer.loadPlayTemplates(this, "play_tpl_s0")
                val s12 = Recognizer.loadPlayTemplates(this, "play_tpl_s12")
                if (s0.isNotEmpty() && s12.isNotEmpty()) {
                    playTplS0 = s0
                    playTplS12 = s12
                    Log.i("GdSvc", "出牌区15张模板已加载: S0=${s0.size} S12=${s12.size}")
                } else {
                    Log.w("GdSvc", "出牌区15张模板缺失(S0=${s0.size} S12=${s12.size})，回退83张统一模板")
                }
            }
            // 🔴 11-27 17:05：54整牌模板链路已彻底抹掉；出牌区唯一识别器 = 13点数+4花色 RGBA 模板。
            if (play13proto == null) {
                play13proto = Play13Recognizer.load(this)
                if (play13proto != null) Log.i("GdSvc", "play13rgba模板已加载: 点数13类 花色4类")
                else Log.w("GdSvc", "play13rgba模板加载失败，出牌区将拒识（宁漏不认错）")
            }
            val playTpl = emptyList<Pair<String, IntArray>>()  // 11-27 统一模板已删，保留参数位兼容 scanFrame 签名
            val tplS0 = playTplS0 ?: emptyList()
            val tplS12 = playTplS12 ?: emptyList()
            // 🔴 12-12「遮挡帧作废」判据要按 2400×1080 基准换算切格坐标（与 Recognizer 内部一致）。
            val sx = frame.width / 2400f
            val sy = frame.height / 1080f
            // 竖屏帧（还在 App 首页/桌面）不参与记牌：ROI 是按横屏 2400×1080 标定的，
            // 用竖屏坐标算出来的框会落到别处，误命中会污染事件式账本。
            // v2.1.6：frameCount 只在「真正落盘的横屏游戏帧」上递增，使状态行「帧N」
            // 与右侧「●录N帧」严格一致（旧版竖屏也计数，两个数差一大截让人误以为没录上）。
            if (frame.width < frame.height) {
                postUi {
                    overlay.setDiag(frameCount, 0, tplCount)
                    overlay.setStatus("等待横屏游戏画面…（当前帧 ${frame.width}×${frame.height}）")
                }
                return
            }
            frameCount++
            // 🔴 11-24 牌先出框后降回看：缓存最近 PREPLAY_CACHE_MAX 帧副本，
            // 帧在 finally 会 recycle，必须 copy。只保留有界队列，逐帧回收最老副本。
            preFrames.addLast(PreFrame(frameCount,
                frame.copy(android.graphics.Bitmap.Config.ARGB_8888, false), IntArray(3) { -1 }))
            while (preFrames.size > PREPLAY_CACHE_MAX) preFrames.removeFirst().bmp.recycle()
            // 🔴 v2.3.4c（用户 11-10 09:41 硬约束）：**起手 27 张必须在首出之前扣完**。
            // 因此每帧先扫三家出牌区 + 三家余牌框，把「首出信号」交给起手扣除函数；
            // 扣牌必须排在 CardState.onFrameEvents()（第一笔 seen 入账）之前。
            // 🔴 v2.3.9 余牌框剩余张数提前读，用于驱动出牌区「按 Δ 切格」：
            // 某家本帧剩余比上帧少 Δ 张 ⇒ 该家本手出了 Δ 张 ⇒ 只切 Δ 格识别（余牌框变小才扫描记牌）。
            if (digitTpls.isEmpty()) digitTpls = Recognizer.loadDigitTemplates(this)
            if (orangeDigitTpls.isEmpty()) orangeDigitTpls = Recognizer.loadOrangeDigitTemplates(this)
            if (orangeV2Tpls == null) orangeV2Tpls = Recognizer.loadOrangeV2Templates(this)
            // 🔴 11-17 级牌图标扫描（左上角「级牌X」为权威来源）：
            //   级牌一局恒定，锁定后不再重扫（防中后期动画帧误读覆盖）。
            //   未锁定时连续 ICON_LEVEL_STABLE 帧同值才采纳，防单帧误读。
            if (iconLevel.isEmpty()) {
                if (levelTpls.isEmpty()) levelTpls = Recognizer.loadLevelTemplates(this)
                if (levelTpls.isNotEmpty()) {
                    val guess = Recognizer.detectLevel(frame, levelTpls)
                    val key = guess?.key ?: ""
                    if (key.isNotEmpty() && key == iconLevelLast) {
                        iconLevelStreak++
                    } else {
                        iconLevelLast = key
                        iconLevelStreak = if (key.isEmpty()) 0 else 1
                    }
                    if (iconLevelStreak >= ICON_LEVEL_STABLE) {
                        iconLevel = iconLevelLast
                        Log.d("GdSvc", "级牌图标锁定=$iconLevel diff=${guess?.diff} 帧=$frameCount")
                        postUi { overlay.setStatus("级牌=$iconLevel（图标扫描）") }
                    }
                }
            }
            val uiRaw = Recognizer.readSeatRemain(frame, digitTpls, orangeDigitTpls,
                orangeV2Tpls, curOrangeOk, diagV2Raw, diagV2D)
            // 🔴 12-01 余牌框假0拦截（用户授权）：全库6局实测——「0」118帧全为白态(v2raw=-99)
            //   且集中在开局发牌前(lastUi=-1)；正值(≥1)→0 跳变=0处，真出完路径是
            //   3→-1→绿桌布露底，从不显示数字0。橙动画帧白态v3会把数字误读成0
            //   （183934 f215：框里清楚是6、被橙倒计时干扰读成0→setUiRemain单调门控卡死gap）。
            //   判据：本局已建立基准(lastUi>=1) 且 白态(!curOrangeOk) 读到0 ⇒ 断流(-1)，
            //   交给断流重扫/绿桌布判据处理；开局占位(lastUi<1)与橙态v2(读1~5)一律不碰。
            for (i in 0..2) {
                if (uiRaw[i] == 0 && !curOrangeOk[i] && lastUi[i] >= 1) {
                    Log.d("GdSvc", "余牌框假0拦截 seat=$i lastUi=${lastUi[i]} 白态读0→断流(-1)")
                    uiRaw[i] = -1
                }
            }
            // 🔴 12-03 特效帧读数冻结（20261203_103458 漏2张根因·自愈规则被特效误读反噬）：
            //   白态帧被紫/粉光斑(f600)、黄光斑(f601)覆盖时，余牌框真值 6 被孤立读成 9/8，
            //   触发 102「部分回升」+103「继续下降」重建把真Δ5 缩成 3 ⇒ 只认中间3张漏两端。
            //   修法：特效帧的污染读数直接冻结为 lastUi（cur==prev ⇒ 无Δ、不触发任何自愈重建，
            //   pending need=5 保持等待），等特效消失后的干净帧（f602 读回6）再按真Δ认满整手。
            //   护栏：① 仅白态(!curOrangeOk)——橙底帧全是黄/紫，已由识别器 v2d 护栏接管；
            //         ② 仅本帧读数有效正值 0..27；③ 仅 lastUi 有效 0..27（开局/断流态不冻）。
            //   全库像素验证：103458 仅命中 f600紫104/f601黄192 两帧（正是目标），
            //   对照局 102931/144205/091140 全帧扫描命中 0，零误伤。
            val seatFx = Recognizer.detectSeatFx(frame)
            for (i in 0..2) {
                if (seatFx[i] && !curOrangeOk[i] &&
                    uiRaw[i] in 0..Constants.HAND_PER_SEAT &&
                    lastUi[i] in 0..Constants.HAND_PER_SEAT && uiRaw[i] != lastUi[i]) {
                    Log.d("GdSvc", "特效帧读数冻结 seat=$i 读${uiRaw[i]}→冻结${lastUi[i]}（真值不变，待干净帧认满）")
                    uiRaw[i] = lastUi[i]
                }
            }
            // 🔴 12-04 用户定稿：余牌框动画帧检测——对家框外环带暖斑命中 ⇒ 读数断流-1。
            //   淡金/粉光斑压框边时精确 ROI 紫/黄判据漏判(f590/f591 8→4/2)，
            //   环带判据(f588=1779/f589=125/f590=146/f591=164 vs 干净帧恒0)命中即断流，
            //   绝不把污染读数喂进状态机；断流后干净帧读回真值重建真Δ、认满整手。
            //   ⚠️ 必须断流不可冻结 lastUi：f589 环带=125 也是真Δ帧(8)，冻结成13会丢Δ=5。
            val seatRingFx = Recognizer.detectSeatRingFx(frame)
            if (seatRingFx[0]) uiRaw[0] = -1
            // 🔴 11-24：把本帧原始读数回填到帧缓存，供随后 Δ 触发时做「牌先出框后降」回看。
            if (preFrames.isNotEmpty()) preFrames.last().raw = uiRaw.copyOf()
            // 🔴 11-17：把本帧橙态 ok 读数同步给 stabilizeUi 的双帧确认（非橙=-1）。
            for (i in 0..2) curOrangeOkVal[i] = if (curOrangeOk[i]) uiRaw[i] else -1
            // 🔴 11-16：否决孤立错读（21→2→21）造成的假 Δ，真实连续下降原样放行。
            val ui = stabilizeUi(uiRaw)
            // 🔴🔴 12-12 用户定稿「余牌框只减不增·读过头超基准舍弃」（100123 f395 漏4张A根因）：
            //   f392 下家真出4张A(26→22)建立 pending(need=4,target=22,base=target+need=26)；
            //   f394 断流(lastUi保持22)；f395 光斑把余牌框孤立误读成27——牌只会越打越少，
            //   读数27 > 基准26 物理不可能。旧代码四个回升分支全不匹配：
            //     101完整回跳需 cur==base(27≠26)、102部分回升需 cur<base(27>26)、
            //     103继续下降需 cur<target(27>22)、rebounded护栏需 pending==null(此处非null)
            //   ⇒ 27 被当真值写进 lastUi，下一帧真值22 算出假Δ=27-22=5 ⇒ 按5格切牌，
            //   第5格是空桌布 ⇒ 白框围栏整手拒识 ⇒ 4张真A永久漏、gap恒挂4。
            //   修法：有 pending 且 cur > base 且 old基准有效 ⇒ 读过头孤立误读，本帧读数
            //   维持上一帧 lastUi（既不留假值、也不建新 pending），等下一帧真值回来按真Δ
            //   继续认满。严格只拦「超过已认基准」，绝不碰 101(cur==base)/102(cur<base)/
            //   103(cur<target)/rebounded(pending==null) 四种已验证自愈，也绝不拦合法下降。
            for (i in 0..2) {
                val pp = pendingHands[i]
                val base = if (pp != null) pp.target + pp.need else -1
                val cur = ui.getOrElse(i) { -1 }
                if (pp != null && base in 1..Constants.HAND_PER_SEAT &&
                    lastUi[i] in 1..Constants.HAND_PER_SEAT && cur > base) {
                    Log.d("GdSvc", "只减不增·读过头舍弃 seat=$i 读${cur}>基准$base ⇒ 维持${lastUi[i]}（pending保${pp.need}张）")
                    ui[i] = lastUi[i]
                }
            }
            // 🔴 11-19：在余牌框稳定后立刻看持久名次徽章；它是 finish 的独立硬信号。
            detectFinishBadge(frame)
            // 🔴 2026-11-15 09:10 整帧合集：真实 Δ 单独记录，窗口内补扫不算新 Δ。
            val realDelta = IntArray(3) { -1 }
            val deltas = IntArray(3) { -1 }
            // 🔴 11-16 头游手：本帧是否为「断流恢复」帧（余牌从消失跳回小值），
            // 以及断流期间缓存的整手牌。见 vanishFrames/vanishShot。
            val finishNow = BooleanArray(3)
            // 🔴 11-16 二游手：断流持续 >= VANISH_SECOND_CONFIRM 帧、且该家未记过末手 ⇒
            // 进入二游确认区（最终还须断流期缓存的整帧认满 P 张才真正提交）。
            val secondReady = BooleanArray(3)
            for (i in 0..2) {
                val cur = ui.getOrElse(i) { -1 }
                var prev = lastUi[i]
                // 🔴 12-03 读过头型假Δ·部分回升重建（091140 f423/f424「漏5张」根因）：
                // 与 12-03 已修「完整回跳 u==base→撤销」互斥的另一类假Δ——
                // 上帧孤立读过头（余牌 12 读成 4 ⇒ 假Δ8、target=4、base=12），假值被写进
                // lastUi；本帧回升到真值 8（target<cur<base），lastUi 仍卡在假值 target，
                // 正常 Δ 逻辑算不出下降 ⇒ 假Δ8 撑着 pending 一直按 8 格切 → 白框围栏含
                // 空桌布 → 整手永认不满 ⇒ 真牌（4张4）从头到尾不进账本。
                // 修法：把 lastUi 恢复真基准 base、清 pending、读数层纠偏，让下方正常
                // 下降逻辑本帧算出真Δ=base-cur，scanFrame 按真格数认满入账。
                // 护栏（真机 lastUi 逻辑全库 A/B：898 手真提交零误伤，命中仅 2 例全是真漏）：
                //   ① pending 存在；② lastUi 被假值污染(prev==target)；
                //   ③ cur 回升(cur>prev) 但未到完整基准(cur<base)。
                // 「完整回跳」(cur==base) 走下方 1188 行撤销分支，与此互斥。
                val pp = pendingHands[i]
                if (pp != null && prev == pp.target && cur > prev && cur < pp.target + pp.need) {
                    val base = pp.target + pp.need
                    prev = base                                   // 恢复真基准，下方按 base-cur 算真Δ
                    pendingHands[i] = null
                    CardState.restoreSeatUiAfterFakeDelta(i, cur) // 读数层纠偏，gap 立即消
                    vanishFrames[i] = 0
                    vanishNeed[i] = -1
                    Log.d("GdSvc", "读过头假Δ部分回升重建 seat=$i 旧Δ${pp.need}/t${pp.target}/b$base 真值$cur ⇒ 真Δ=${base - cur}")
                }
                // 🔴 12-03 继续下降型假Δ重建（094951 f121/f122「漏4张」根因）：
                // 假Δ那一手整手舍弃后 pending 未认满，真值继续下降（cur<pp.target）⇒
                // pp.target 是假值污染，base=pp.target+pp.need 才是真基准；按真Δ=base-cur
                // 切真格数，本帧落稳整帧就能认满入账，避免前一手被永久丢弃。
                // 与「部分回升」(cur>target) 互斥；handFullySeen 排除已认满的旧手，
                // 防两笔独立牌跨手串账（11-20 Bug2 铁律）。
                if (cur in 0..Constants.HAND_PER_SEAT && !handFinished[i]) {
                    val ppDown = pendingHands[i]
                    // waited<=3：只救「假Δ刚建立就被下一帧真值戳穿」的短命 pending，
                    // 绝不把挂了很久的旧手与新手合并（11-20 Bug2 两笔独立提交铁律）。
                    // 全库A/B（精确 lastUi+pending 生命周期）命中仅 2 例且均 waited=1：
                    // 094951 f122（真漏4）、144205 f411（已知假Δ），零误伤。
                    if (ppDown != null && !handFullySeen(ppDown) && ppDown.waited <= 3 &&
                        cur < ppDown.target) {
                        val baseDown = ppDown.target + ppDown.need
                        val needDown = baseDown - cur
                        if (baseDown in 0..Constants.HAND_PER_SEAT && needDown in 2..8) {
                            prev = baseDown
                            pendingHands[i] = null
                            vanishFrames[i] = 0
                            vanishNeed[i] = -1
                            // 不调 restoreSeatUiAfterFakeDelta：此处 cur<prev 是下降，
                            // 帧末 setUiRemain(真值) 会自然把被假值污染的 seatUi 降下来。
                            Log.d("GdSvc", "继续下降假Δ重建 seat=$i 旧Δ${ppDown.need}/t${ppDown.target}/b$baseDown 真值$cur ⇒ 真Δ=$needDown")
                        }
                    }
                }
                // 🔴 12-03 用户铁律「余牌框只能减不能加」：无 pending 时的孤立回升一律
                //   无视→断流(-1)。f490 把真值16误读成19，因 f488 已认满扣完、pending 清空，
                //   旧代码把19当新基准，f491读回16⇒假Δ3 重复扣 K/6/J（对家29>27）。
                //   ⚠️ 只在 pending==null 时拦：101完整回跳/102部分回升/103继续下降三种
                //   受控回升都在 pending 存在时发生，是已验证的真值纠错，绝不可拦。
                //   开局 lastUi<1（0→27起手）与断流恢复（vanishFrames>0）同样排除。
                val rebounded = cur in 1..Constants.HAND_PER_SEAT &&
                                prev in 1..Constants.HAND_PER_SEAT &&
                                cur > prev && cur - prev <= 8 &&
                                pendingHands[i] == null && vanishFrames[i] == 0
                if (rebounded) {
                    Log.d("GdSvc", "只减不增·孤立回升断流 seat=$i 读${cur}>lastUi${prev} ⇒ -1")
                    ui[i] = -1
                }
                val cur2 = if (rebounded) -1 else cur
                if (cur2 in 0..Constants.HAND_PER_SEAT && prev in 0..Constants.HAND_PER_SEAT && cur2 < prev) {
                    val n = prev - cur2
                    if (n in 1..8) realDelta[i] = n
                }
                // 断流态：余牌 -1、lastUi=P(1..8) ⇒ 记断流帧数并记住 P
                if (cur < 0 && prev in 1..8) {
                    vanishFrames[i]++
                    vanishNeed[i] = prev
                    // 二游：持续断流到阈值且此前未被头游/二游记过末手 ⇒ 待整帧认满确认
                    if (vanishFrames[i] >= VANISH_SECOND_CONFIRM && !handFinished[i]) {
                        secondReady[i] = true
                    }
                } else if (cur >= 0 && vanishFrames[i] >= 2 &&
                           vanishNeed[i] in 1..8 && vanishNeed[i]!! > cur) {
                    // 🔴 12-18 修复（断流恢复假末手覆盖，20261217_182007 f521 漏 K♠）：
                    //   原在此处用 vanishShot 认满 P 张就把 realDelta 覆盖成末手全出
                    //   (need=P, target=0)。但 11-25 起三家末手统一走绿桌布(rankBadge)，
                    //   1571 行 greenOnlySeat=true 使 1574 的 finishNow 入库分支恒不触发
                    //   ——这条覆盖早已不贡献任何入库，只会在"断流后正常扣少量牌"时把
                    //   切格数从真值 Δ=need-cur 污染成 P（本例 6→5 却切 6 格→白框围栏
                    //   整手舍弃→K♠ 漏记）。全库 157 局 A/B 仅此 1 帧差异、零回退。
                    //   故去掉覆盖：realDelta 保持上方 1331-1334 算出的真 Δ=need-cur。
                    vanishFrames[i] = 0
                    vanishNeed[i] = -1
                } else if (cur >= 0) {
                    vanishFrames[i] = 0
                    vanishNeed[i] = -1
                }
                // 窗口内即使本帧余牌框没降，也继续按 need 切格扫描（只在有 pending 时）。
                deltas[i] = if (realDelta[i] in 1..8) realDelta[i]
                            else (pendingHands[i]?.need ?: -1)
            }
            // 🔴 11-17 定稿：级牌唯一权威来源=左上角图标扫描 iconLevel。
            //   用户明确：起手牌判定级牌必须去掉（起手无配时手牌推断直接失效）。
            //   图标未锁定的头几帧 wildKey="" —— 宁可暂不归并，也绝不回退到
            //   handWildKey/CardState.level 这类非图标来源；图标连续3帧即锁定。
            val wildKey = iconLevel
            // 🔴 11-29 尾牌拒识（用户令：任何情况不认错、宁可漏）：某家进入末手态即置位，
            //   该家每格 dr>0.30 拒识。判据=余牌框<=1 或已断流(-1) 或已记末手/名次徽章触发。
            //   正常期(余牌>=2、无断流)全 false，真牌高diff不受影响。
            val tailStrict = BooleanArray(3) { i ->
                ui.getOrElse(i) { -1 } <= 1 ||
                vanishFrames[i] >= 1 || rankBadgeTrigger[i] || rankBadgeDone[i]
            }
            val res = Recognizer.scanFrame(frame, templates, deltas, playTpl, wildKey, tplS0, tplS12, play13proto, tailStrict = tailStrict)
            // 🔴 11-16 头游手：断流帧（余牌-1、lastUi=P）按 P 切格再扫一次，认满 P 张缓存整帧。
            // 🔴 11-24：重扫改用真实 wildKey 让末手逢人配归级牌列（旧"空 key 防动画"已被
            //   deep-orange+白底判据 + wild<=2 护栏取代，见 Recognizer.wildPlay* 与下方门控）。
            for (i in 0..2) {
                if (handFinished[i]) continue   // 末手已入库的家不再扫，防重复
                if (vanishFrames[i] < 1 || vanishNeed[i] !in 1..8) continue
                val dd = IntArray(3) { -1 }
                dd[i] = vanishNeed[i]!!
                // 🔴 11-24 兜底逢人配：末手重扫必须传真实 wildKey(=iconLevel)，
                //   否则 Recognizer.scanFrame 里 `wildKey.isNotEmpty()` 恒 false，
                //   逢人配分支被整段跳过 ⇒ 橙J 被 engine4 认成普通 J（f156 同花顺漏归A）。
                //   动画帧整片橙黄高亮仍由下面 wild<=WILD_CARD_COUNT 护栏拒收（见 1051 行）。
                val vr = Recognizer.scanFrame(frame, templates, dd, playTpl, wildKey, tplS0, tplS12, play13proto,
                    tailStrict = BooleanArray(3).also { it[i] = true })  // 11-29 尾牌拒识：断流重扫该家严格
                val lab = vr.byRoi.getOrElse(i) { emptyList() }
                val vwild = vr.byRoiWild.getOrElse(i) { 0 }
                // 🔴 11-20 根治 f155 末手漏记：断流初期抓到的常是「上一手残留整帧」
                // （070926 对家 f143 残留 6J1093 先占住 vanishShot，真末手 f147-151
                // 的 AKQJ10 因 vanishShot!=null 被永久忽略，二游补记记成重复旧牌）。
                // 断流期牌面会翻成真末手：签名不同就用最新认满整帧覆盖旧缓存。
                // 只在认满 P 张且签名不同时覆盖，绝不拼格、不放宽阈值。
                // 🔴 11-24：加 wild<=2 护栏。传真实 wildKey 后动画帧会把五张全染橙→wild=5，
                //   若无护栏会产出 AAAAA 假整帧（f155）；与主扫描 1198 行门控完全一致。
                if (lab.size == vanishNeed[i] && vwild <= Constants.WILD_CARD_COUNT) {
                    val oldSig = vanishShot[i]?.labels?.joinToString(",") ?: ""
                    val newSig = lab.joinToString(",")
                    if (vanishShot[i] == null || newSig != oldSig) {
                        vanishShot[i] = FrameShot(
                            lab, vr.byRoiConf.getOrElse(i) { emptyList() },
                            vanishNeed[i]!!, vwild,
                            vr.byRoiSuits.getOrElse(i) { emptyList() }   // 🔴 11-29 花色与点数同源缓存
                        )
                        Log.d("GdSvc", "末手候选${if (oldSig.isEmpty()) "" else "覆盖"} seat=$i " +
                                "断流帧 按P=${vanishNeed[i]} 认满 ${lab.size} 张=$lab 配$vwild")
                    }
                }
            }
            lastHitCount = res.hits.size
            // 🔴 12-03 假Δ回跳恢复（082454 f384「漏5张」根因）：
            // 上一帧余牌框孤立低值(如 20)建立了 pending(need=5,target=20)，本帧回升到
            // 基准 25，证明那次 Δ 是动画抖动假象、牌根本没出。但 setUiRemain 单调门控
            // 会把 seatUi 卡在 20 ⇒ audit().gap 恒挂 5、浮窗误报「⚠漏5张」几十帧。
            // 这里在 setUiRemain 之前，用严格护栏识别「回升恰等于 pending 基准」并纠偏：
            //   ① pending 存在；② ui 有效且在 1..8 上升幅度；③ ui == target+need（原基准）。
            // 全库 A/B：870 手真提交零误伤，8 次假Δ回跳全命中。
            for (i in 0..2) {
                val p = pendingHands[i] ?: continue
                val u = ui.getOrElse(i) { -1 }
                val base = p.target + p.need
                if (u in 1..Constants.HAND_PER_SEAT && u == base && u - p.target == p.need) {
                    if (CardState.restoreSeatUiAfterFakeDelta(i, u)) {
                        pendingHands[i] = null
                        vanishFrames[i] = 0
                        vanishNeed[i] = -1
                        Log.d("GdSvc", "假Δ回跳撤销 seat=$i Δ=${p.need} 基准$base 回升$u ⇒ pending清空·gap归零")
                    }
                }
            }
            tryDeductStartHand(frame, templates, res, ui)
            CardState.setUiRemain(ui)
            // 🔴 2026-11-15 09:28 按家独立状态机：A0 一降即更新、认满才扣、认不满一直等。
            // 仍是整帧采用、绝不跨帧拼格。未结算期间冻结该家账本，否则
            // onFrameEvents 的 sig.isEmpty() 分支会推进 lastUiAtEvent，
            // 使 Δ+1 帧真正认出牌时 uiDrop=0 而不记账。
            val finalByRoi = res.byRoi.toMutableList()
            // 🔴 11-29 f179 花色丢失修复：与 finalByRoi 逐条同源并行的花色表。
            //   点数从缓存帧取、花色从当帧取 ⇒ 末手提交帧牌已撤走 ⇒ 花色全?。
            //   这里默认取当帧花色；凡 finalByRoi[i] 被缓存帧覆盖处，必须同步覆盖 suits。
            val finalByRoiSuits = res.byRoiSuits.toMutableList()
            // 🔴 11-25 bug修复（浮窗♥配漏扣）：状态机从缓存帧(shot)取牌面塞进 finalByRoi，
            //   但落账 wild 传的是当帧 res.byRoiWild（提交帧牌已撤走⇒0），导致逢人配
            //   从缓存认出、账本 seen(级牌)扣了、浮窗 wildPlayed 却没加⇒♥配格漏扣。
            //   -1=该家没被状态机覆盖，沿用当帧 res.byRoiWild；>=0=用选中 shot 的 wild。
            val finalWild = IntArray(3) { -1 }
            val hold = BooleanArray(3)
            // 🔴 11-18 三带二漏记根治：状态机「认满整帧」提交时在此打权威张数标记（>0），
            //   转交落账层信任该数、不再用时序不同步的 uiDrop 二次裁剪三带二里三张同点。
            //   仅在 shot.labels.size==need 的强门控分支设置；兜底/残牌重现一律保持 -1 走老逻辑。
            val bookNeed = IntArray(3) { -1 }
            // 🔴 11-18 末手强制记账：头游替换/二游补记提交整手牌时，该家余牌框仍在
            //   断流(-1)，uiDrop=0、签名又可能是上一手残留 ⇒ onFrameEvents 会把它当
            //   「没有新的一手」吞掉（084416 下家 AKQJ10 五张顺子整手漏记的实例）。
            //   置 true 让该家强制按新一手入账（仍走 cap 上限保护）。
            val forceBook = BooleanArray(3)
            // 🔴 11-19：名次徽章确认末手后，该家游戏余牌框应视为 0；
            // 否则 CardState 仍拿断流前的 5 当外部权威，守恒护栏会算出 gap=0 而拒记。
            val finishZeroUi = BooleanArray(3)
            val badgeJustCommitted = BooleanArray(3)
            // 徽章硬信号优先于所有 Δ/断流推断：出现即按末 P 张整帧认满提交一次。
            for (i in 0..2) {
                if (rankBadgeDone[i]) {
                    if (!badgeJustCommitted[i]) hold[i] = true   // 已提交的家后续帧一律冻结，防重复
                    continue
                }
                // 🔴 11-25 用户定稿（122152 f137 旋转假绿根因）：绿桌布（余数归零）只是
                //   「候选末手信号」，绝不是扣牌依据。末手认牌循环期间，一旦余牌框又读到
                //   有效值 >0（有余数），即证明此前全绿是出牌动画/画面旋转瞬间露出的桌布
                //   假象（f137 绿0.754→f138 回0.022且余牌=5）——本轮末手判定作废：
                //   撤销 trigger + 挂起 shot + need（即「上一把的缓存清零，不许再用一次」），
                //   回到按家状态机正常循环；绝不 forceBook、绝不复用挂起帧的牌面。
                //   与离线 gd_full_replay_iconwild.py 第329行「全绿后又恢复 ui>0 ⇒ 拒」守卫
                //   流式等价：离线脚本有此守卫故 A/B 恒 PASS，旧 Kotlin 漏实现才在真机误扣。
                val uiNow = ui.getOrElse(i) { -1 }
                if (uiNow > 0) {
                    if (rankBadgeTrigger[i] || rankBadgeShot[i] != null) {
                        rankBadgeTrigger[i] = false
                        rankBadgeShot[i] = null
                        rankBadgeNeed[i] = -1
                        Log.d("GdSvc", "末手循环撤销 seat=$i 余牌框恢复有数 ui=$uiNow（假绿/动画帧不扣）")
                    }
                    continue
                }
                if (!rankBadgeTrigger[i] && rankBadgeShot[i] == null) continue
                val p = when {
                    rankBadgeNeed[i] in 1..8 -> rankBadgeNeed[i]
                    lastUi[i] in 1..8 -> lastUi[i]
                    else -> vanishNeed[i]
                }
                if (p !in 1..8) continue          // 暂时拿不到 P：保留触发，下一帧再判
                rankBadgeTrigger[i] = false
                rankBadgeNeed[i] = p
                val dd = IntArray(3) { -1 }
                dd[i] = p
                // 🔴 11-24 兜底逢人配：同末手重扫，名次徽章重扫也传真实 wildKey；
                //   wild<=2 护栏挡动画帧整片橙黄（与主扫描 1198 行一致）。
                val br = Recognizer.scanFrame(frame, templates, dd, playTpl, wildKey, tplS0, tplS12, play13proto,
                    tailStrict = BooleanArray(3).also { it[i] = true })  // 11-29 尾牌拒识：徽章末手重扫该家严格
                val lab = br.byRoi.getOrElse(i) { emptyList() }
                val bwild = br.byRoiWild.getOrElse(i) { 0 }
                // 🔴 12-04 多帧一致性：状态机挂起的已认满候选（认满帧等确认期间牌面被撤走时兜底）
                val confShot = pendingHands[i]?.confirmed
                if (lab.size == p && bwild <= Constants.WILD_CARD_COUNT) {
                    finalByRoi[i] = lab
                    finalByRoiSuits[i] = br.byRoiSuits.getOrElse(i) { emptyList() }  // 🔴 11-29 花色同源
                    finalWild[i] = bwild               // 🔴 浮窗♥配：用重扫帧识别到的 wild
                    bookNeed[i] = p                    // 权威张数：绕开 uiDrop/allowBook 的时序陷阱
                    forceBook[i] = true
                    finishZeroUi[i] = true
                    rankBadgeDone[i] = true
                    rankBadgeShot[i] = null
                    badgeJustCommitted[i] = true
                    handFinished[i] = true
                    pendingHands[i] = null
                    vanishShot[i] = null
                    Log.d("GdSvc", "名次徽章末手入库 seat=$i Δ=$p => $lab bookNeed=$p")
                } else if (confShot != null && confShot.labels.size == p &&
                    confShot.wild <= Constants.WILD_CARD_COUNT) {
                    // 🔴 12-04 多帧一致性：重扫认不满但状态机挂着已认满候选（牌面在
                    // 确认等待期被撤走）——用挂起整帧提交，优于如实记漏；仍带权威
                    // 张数 + forceBook 走 cap 上限保护，不虚扣。
                    finalByRoi[i] = confShot.labels
                    finalByRoiSuits[i] = confShot.suits   // 🔴 11-29 花色同源：取挂起帧
                    finalWild[i] = confShot.wild
                    bookNeed[i] = p
                    forceBook[i] = true
                    finishZeroUi[i] = true
                    rankBadgeDone[i] = true
                    rankBadgeShot[i] = null
                    badgeJustCommitted[i] = true
                    handFinished[i] = true
                    pendingHands[i] = null
                    vanishShot[i] = null
                    Log.d("GdSvc", "名次徽章末手·挂起确认帧入库 seat=$i Δ=$p => ${confShot.labels}")
                } else {
                    rankBadgeShot[i] = FrameShot(
                        lab, br.byRoiConf.getOrElse(i) { emptyList() }, p,
                        br.byRoiWild.getOrElse(i) { 0 },
                        br.byRoiSuits.getOrElse(i) { emptyList() }  // 🔴 11-29 花色同源
                    )
                    hold[i] = true
                    // 🔴🔴 12-01 用户定稿「末手不认也要如实写漏记 + 余牌归零」：
                    //   绿桌布全绿已确认该家出完(p 张)，但重扫只认出 lab.size 张 < p。
                    //   此刻必须把该家余牌框权威值压到 0（forceSeatUiZero）：
                    //     ① 状态行三家余牌显示「上 0」而不是残留的「上 3」；
                    //     ② audit().gap = Σ点剩余 − ΣseatUi 立刻暴露 p−lab.size 张漏记，
                    //        显示「⚠漏N张」，不再被「账本没扣3张 / 余牌框也没归零」两头相抵
                    //        成假「✓呼应」（181211 上家末手 3A 正是这个假呼应 bug）。
                    //   只在「真绿确认区」执行：本循环上方 uiNow>0 已撤销 trigger/shot 并
                    //   continue（11-25 假绿/旋转门控），能走到这里说明余牌框持续读不到有效值。
                    //   绝不 forceBook、绝不摊点数——牌没认出就不进账本，只如实报漏。
                    val miss = p - lab.size
                    CardState.forceSeatUiZero(i)
                    finishZeroUi[i] = true
                    Log.d("GdSvc", "末手未认满·余牌归零 seat=$i 需$p 认出${lab.size} 漏${miss} ⇒ 如实记漏")
                    Log.d("GdSvc", "名次徽章末手待认满 seat=$i 需要$p 本帧${lab.size}张=$lab")
                }
            }
            for (i in 0..2) {
                if (rankBadgeDone[i] || rankBadgeShot[i] != null) continue
                val y = ui.getOrElse(i) { -1 }
                val newDelta = realDelta[i] in 1..8
                val old = if (newDelta) pendingHands[i] else null
                // 🔴 11-25 用户定稿：三家(seat0/1/2)末手统一走绿桌布(rankBadge)判据，
                //   断流 head/second 两路对三家全禁用。对家(seat0)绿判定用独立黄框窄 ROI
                //   (x1402-1458/y102-122, r下限18)，上下家仍用原余牌框 ROI(r下限28)。
                //   离线全量 A/B 38局：full 977→979、forced/diff/守恒不变、回退0。
                val greenOnlySeat = true
                // 🔴 11-16 头游手恢复帧：把伪 Δ(P→小值) 替换为真头游手 Δ=P，
                // target=0（余牌已出完），直接用断流期缓存的 P 张整帧提交。
                if (finishNow[i] && !greenOnlySeat) {
                    val shot = vanishShot[i]!!
                    finalByRoi[i] = shot.labels
                    finalByRoiSuits[i] = shot.suits  // 🔴 11-29 头游末手：花色同源
                    finalWild[i] = shot.wild          // 🔴 浮窗♥配：用断流缓存帧的 wild
                    bookNeed[i] = shot.labels.size   // 🔴 11-19：forced 末手同样必须带权威张数
                    pendingHands[i] = null
                    vanishShot[i] = null
                    handFinished[i] = true
                    forceBook[i] = true   // 🔴 11-18 断流恢复帧 ui 是残留小值，uiDrop 不可信 ⇒ 强制入账
                    finishZeroUi[i] = true
                    // ✅ 修编译错误：FrameShot 无 need 字段，Δ 就是缓存整帧的张数。
                    Log.d("GdSvc", "头游手入库 seat=$i Δ=${shot.labels.size} => ${shot.labels} forceBook")
                    continue
                }
                // 🔴 11-16 二游手：持续断流已达阈值、该家未记过末手，且断流期缓存的
                // P 张整帧确实认满 ⇒ 补记 Δ=P,target=0 的末手（整帧采用，绝不拼格）。
                // 末游零散小牌认不满 P 张 ⇒ vanishShot 为 null ⇒ 天然排除，符合
                // 「三游一出胜负已定」业务边界。
                if (secondReady[i] && !greenOnlySeat && !handFinished[i] &&
                    vanishShot[i] != null && vanishNeed[i] in 1..8 &&
                    vanishShot[i]!!.labels.size == vanishNeed[i]) {
                    val shot = vanishShot[i]!!
                    finalByRoi[i] = shot.labels
                    finalByRoiSuits[i] = shot.suits  // 🔴 11-29 二游末手：花色同源
                    finalWild[i] = shot.wild          // 🔴 浮窗♥配：用二游断流缓存帧的 wild
                    bookNeed[i] = shot.labels.size   // 🔴 11-19：forced 末手同样必须带权威张数
                    pendingHands[i] = null
                    vanishShot[i] = null
                    handFinished[i] = true
                    forceBook[i] = true   // 🔴 11-18 二游断流期 ui=-1，uiDrop=0 会被守卫吞掉 ⇒ 强制入账
                    finishZeroUi[i] = true
                    Log.d("GdSvc", "二游手入库 seat=$i Δ=${shot.labels.size} => ${shot.labels} forceBook")
                    continue
                }
                // ① A = A0 - Y > 0 ⇒ 基准推进到 Y（lastUi 本帧末统一更新），开新一手。
                if (newDelta) pendingHands[i] = PendingHand(realDelta[i], y)
                // 🔴 11-24 牌先出框后降回看（preplay）：牌面可比余牌框下降早好几帧出现，
                // Δ 触发帧牌往往已撤走（150334 下家 f171 65432 同花顺、f175 Δ=5 时已空）。
                // 仅在该 Δ 首次建立时回看一次最近 PREPLAY_CACHE_MAX 帧：
                // ① 回看帧原始余牌必须 == 事件前基准(target+need)，证明该家当时未扣；
                // ② 整帧认满 need 张、wild<=2；③ 只取最近一个合法整帧、绝不跨帧拼格。
                // 放到 shots 末尾作兜底候选：当前帧正常认满时优先走原分支。
                val ppPre = pendingHands[i]
                if (newDelta && ppPre != null) {
                    val needPre = realDelta[i]
                    val basePre = y + needPre
                    val ddPre = IntArray(3) { -1 }
                    ddPre[i] = needPre
                    for (pf in preFrames.asReversed()) {
                        if (pf.fc >= frameCount || pf.raw.getOrElse(i) { -1 } != basePre) continue
                        val brp = Recognizer.scanFrame(pf.bmp, templates, ddPre, playTpl,
                            wildKey, tplS0, tplS12, play13proto,
                            tailStrict = BooleanArray(3).also { it[i] = true })  // 11-29 尾牌拒识：回看帧该家严格
                        val labp = brp.byRoi.getOrElse(i) { emptyList() }
                        val wp = brp.byRoiWild.getOrElse(i) { 0 }
                        if (labp.size == needPre && wp <= Constants.WILD_CARD_COUNT) {
                            ppPre.shots.add(FrameShot(labp,
                                brp.byRoiConf.getOrElse(i) { emptyList() }, basePre, wp,
                                brp.byRoiSuits.getOrElse(i) { emptyList() }))  // 🔴 11-29 花色同源
                            Log.d("GdSvc", "牌先出框后降回看 seat=$i 帧${pf.fc} " +
                                    "raw=${pf.raw[i]} 牌=$labp")
                            break
                        }
                    }
                }
                // 🔴 11-16 窄补扫：牌面常比余牌框数字早一帧出现，众数去噪又可能把真实
                // 下降压后一帧 ⇒ Δ 触发帧牌已消失（085129 f160 的三张 K/A 曾全漏）。
                // 把「上一帧原始读数已 == target、且该帧确实被众数回填压掉、且认满
                // need 张、且逢人配不超 2 张」的整帧作为**兜底候选**加进 shots：
                // 正常整帧认满时它不参与，只有等不到时才由 pickFrame 选中。
                // 不新增 Δ 事件、不改读数、不改守恒、绝不跨帧逐格拼凑。
                val np = pendingHands[i]
                if (newDelta && np != null && prevRawUi[i] == y && prevStabUi[i] != y) {
                    val backLab = prevByRoi.getOrElse(i) { emptyList() }
                    val backWild = prevByRoiWild.getOrElse(i) { 0 }
                    if (backLab.size == realDelta[i] && backWild <= Constants.WILD_CARD_COUNT) {
                        np.shots.add(
                            FrameShot(backLab, prevByRoiConf.getOrElse(i) { emptyList() },
                                y, backWild)
                            // 🔴 11-29：窄补扫无 prevByRoiSuits 变量，花色留空（该兜底极少触发，不强猜）
                        )
                        Log.d("GdSvc", "窄补扫候选 seat=$i 前帧原始余牌=$y " +
                                "被压为${prevStabUi[i]} 牌=$backLab")
                    }
                }
                val p = pendingHands[i] ?: continue
                val shot = FrameShot(
                    res.byRoi.getOrElse(i) { emptyList() },
                    res.byRoiConf.getOrElse(i) { emptyList() },
                    y,
                    res.byRoiWild.getOrElse(i) { 0 },
                    res.byRoiSuits.getOrElse(i) { emptyList() }  // 🔴 11-29 花色同源
                )
                p.shots.add(shot)
                p.waited++
                // 🔴🔴 12-12 用户定稿「对不上就整手舍弃·下帧从头开始」：
                //   need（余牌框Δ算出的应出张数）与出牌区实际张数对不上 ⇒ 可能余牌框读错、
                //   可能出牌区被污染、也可能两者都错 —— 任何一种都不该入账，
                //   故不猜谁错，整手舍弃并把基准回滚到这一手建立前的可信值，下一帧重新算Δ。
                //   ⚠️ 回滚基准是必须的：只清 pending 不回滚，下一帧余牌框仍==target，
                //   就再也算不出Δ，那一手会永久漏（100123 f392-f419 整整 28 帧就是这么卡死的）。
                //   两个触发条件：
                //     ① 出牌区认出张数 > need：物理矛盾（该家不可能出更多张），立即舍弃；
                //     ② 持续认不满（labels.size < need）达 VOID_MISMATCH_FRAMES 帧：
                //        正常动画期 1~3 帧内会落稳认满，超时仍对不上说明基准或牌面有问题，
                //        不再等 120 帧超时去 pickFrame 凑数入账（凑数=认错风险）。
                //   ⚠️ 已挂起候选（confirmed 非空）同样适用：100123 f395 认满4张A挂起后，
                //      f396 起一直按假Δ=5 切格、认 0 张，若不适用此判据会死等到 120 帧超时。
                //      挂起候选本身不可信（need 可能来自污染基准），故一并舍弃。
                //   舍弃后不入账、不扣账、不摊牌，账本保持原样（如实显示漏张）。
                val mismatchOver = shot.labels.size > p.need
                // 🔴 12-13 用户定稿：候选认满的复核态由下方 inRecheck 前置拦截统一处理，
                //   认不满帧不会走到这里；故 mismatchStuck 只管「无候选时持续认不满」的假Δ情形。
                val mismatchStuck = shot.labels.size < p.need &&
                    p.waited >= VOID_MISMATCH_FRAMES
                // 🔴🔴 12-12 用户定稿：删除 120 帧超时 pickFrame 凑数入账后门。
                //   超时与"认多/认不满/遮挡"同性质——都是没拿到可信整帧，
                //   一律整手舍弃、回滚基准、下帧从头开始；宁可如实漏，绝不凑数认错。
                val timeoutVoid = p.waited >= GD_MAX_WAIT_FRAMES
                // 🔴🔴 12-12 用户定稿「遮挡帧作废」：
                //   已挂起候选（上一帧认满）而本帧认不满时，必须分清两种情况：
                //     · **牌面已撤走**（avg 白占比低）⇒ 该手牌确实打完了，用挂起帧兜底提交是对的；
                //     · **牌面还在、只是被遮挡**（表情/气泡/倒计时压住某几格）⇒ 绝不能单帧提交！
                //       123313 f615 小鸡压住第1格 ⇒ 围栏整手舍弃 ⇒ 兜底用 f614 单帧提交，
                //       把 f614 误认的「红桃5」写进账本（真值 8♦），而 f616/f617 牌面已干净、
                //       因 pending 已清再也不会被扫描 ⇒ 正确答案被一个动画表情挡掉。
                //   判据＝整手各格白占比均值 >= PLAY_CARDS_PRESENT_MIN（实测牌在 0.745 / 牌撤走 0.122）。
                //   取样失败(-1)按「未知」处理，不作废，维持原兜底行为。
                val presentAvg = if (VOID_OCCLUDED_ENABLED && p.confirmed != null &&
                    shot.labels.size < p.need
                ) Recognizer.handCardsPresentAvg(frame, i, p.need, sx, sy) else -1f
                val occluded = presentAvg >= Recognizer.PLAY_CARDS_PRESENT_MIN
                // 🔴🔴 12-13 用户定稿「预备写入帧滚动复核」状态机（覆盖上一版「候选保留」）：
                //   规则原话：不一致帧当作预备写入帧，下一帧复核，一致写入；不一致，
                //   当作新的预备写入帧；直到一致或余牌框变化把预备写入帧写入。
                //   落到代码＝预备写入帧(candidate)一旦认满(confFull)：
                //     · 本帧认不满/认多/被挡/断流(非合格整帧) ⇒ 有问题帧，整帧丢弃、
                //       预备写入帧原样保留、hold 等下一帧复核（绝不作废）；
                //     · 本帧是合格整帧(余牌框对+认满 need 张+wild合法)但与预备写入帧
                //       点数或花色不一致 ⇒ 本帧成为【新的预备写入帧】(替换 candidate)，
                //       下一帧复核，绝不跨帧拼格；
                //     · 本帧合格整帧且点数+花色逐张一致 ⇒ 落下方 when 第一分支正式提交；
                //     · 一直复核不到一致帧 ⇒ 不在此提交也不作废；等余牌框变化(newDelta)
                //       时由下方 old 分支用 p.confirmed(最后那帧预备写入)兜底写入。
                //   123313 f614 错牌已被识别层 handTopRiseOk 飞入围栏+两帧花色复核拦掉
                //   （f614 认不满），到不了 confFull；本改动不碰识别层，不动那条防线。
                val confFull = p.confirmed != null && p.confirmed!!.labels.size == p.need &&
                    p.confirmed!!.wild <= Constants.WILD_CARD_COUNT
                if (confFull) {
                    val c = p.confirmed!!
                    // 本帧是否「合格整帧」——有资格当预备写入帧（余牌框对+认满+wild合法）
                    val shotFull = shot.seatValue == p.target && shot.labels.size == p.need &&
                        shot.wild <= Constants.WILD_CARD_COUNT
                    val sameNow = shotFull &&
                        shot.labels == c.labels && shot.suits == c.suits
                    if (!shotFull) {
                        // 有问题帧（认不满/认多/被挡/断流）⇒ 整帧丢弃、预备写入帧保留，下一帧复核
                        finalByRoi[i] = emptyList<String>()
                        finalByRoiSuits[i] = emptyList<String>()
                        finalWild[i] = 0
                        hold[i] = true
                        val confLab = c.labels.toString()
                        val shotLab = shot.labels.toString()
                        Log.d("GdSvc", "复核有问题帧·整帧丢弃·预备保留 seat=$i need=${p.need} " +
                                "第${p.waited}帧 本帧=$shotLab 预备=$confLab " +
                                "⇒ 下一帧复核（一致或余牌框变化才写入）")
                        continue
                    }
                    if (!sameNow) {
                        // 不一致帧（合格整帧但点数/花色与预备不同）⇒ 本帧成为新的预备写入帧
                        p.confirmed = shot
                        finalByRoi[i] = emptyList<String>()
                        finalByRoiSuits[i] = emptyList<String>()
                        finalWild[i] = 0
                        hold[i] = true
                        val confLab = c.labels.toString()
                        val shotLab = shot.labels.toString()
                        Log.d("GdSvc", "复核不一致·换预备写入帧 seat=$i need=${p.need} " +
                                "第${p.waited}帧 本帧=$shotLab 旧预备=$confLab " +
                                "⇒ 本帧成为新预备·下一帧复核")
                        continue
                    }
                    // 逐张一致 ⇒ 落到下方 when 第一分支，走「两帧一致正式提交」
                }
                // 候选认满且逐张一致，或候选未满 ⇒ 走原作废判据（认多/持续认不满/超时）。
                val occludedEffective = false   // 复核态遮挡已在上游整帧丢弃；候选未满无遮挡判据
                if (mismatchOver || mismatchStuck || occludedEffective || timeoutVoid) {
                    val baseVoid = p.target + p.need
                    // 🔴🔴 12-12「第4条·作废次数上限」：同一基准连续作废达 VOID_MAX_RETRY 次
                    //   即停止回滚，让 lastUi 自然落到 target ⇒ 下一帧 prev==cur 算不出Δ，
                    //   这一手彻底放弃、浮窗如实显示漏张。
                    //   防的是：① 牌面确实认不出时每 6 帧无限循环重建 pending；
                    //            ② lastUi 长期停在旧基准，该家下一次真实出牌被算成偏大Δ（认错风险）。
                    val retry = if (voidLastBase[i] == baseVoid) voidRetryCount[i] + 1 else 1
                    voidLastBase[i] = baseVoid
                    voidRetryCount[i] = retry
                    val stopRollback = retry >= VOID_MAX_RETRY
                    val why = when {
                        timeoutVoid -> "等待超时${GD_MAX_WAIT_FRAMES}帧"
                        occluded -> "遮挡·牌面仍在(白均值%.3f)".format(presentAvg)
                        mismatchOver -> "认多矛盾"
                        else -> "持续认不满"
                    }
                    Log.w("GdSvc", "对不上·整手舍弃 seat=$i need=${p.need} 出牌区${shot.labels.size}张 " +
                            "第${p.waited}帧（$why）已挂起=${p.confirmed != null} " +
                            (if (stopRollback) "⇒ 连续作废${retry}次·停止回滚·放弃该手(如实漏)"
                             else "⇒ 回滚基准$baseVoid 下帧从头开始"))
                    pendingHands[i] = null
                    if (stopRollback) {
                        // 🔴 12-12「第4条」：放弃该手 ⇒ 基准直接落到 target（而非 base），
                        //   下一帧 prev==cur 算不出Δ，不再重建 pending，避免无限循环。
                        //   显式写回是因为本帧余牌框可能断流(-1)，lastUi 不会被常规更新覆盖。
                        if (p.target in 0..Constants.HAND_PER_SEAT) voidRollbackUi[i] = p.target
                    } else if (baseVoid in 1..Constants.HAND_PER_SEAT) {
                        voidRollbackUi[i] = baseVoid
                    }
                    finalByRoi[i] = emptyList<String>()
                    finalByRoiSuits[i] = emptyList<String>()
                    finalWild[i] = 0
                    hold[i] = false
                    continue
                }
                when {
                    // ② 余牌数正确 + 认出 A 张 + 逢人配不超全局 2 张 ⇒ 多帧一致性确认后采用。
                    //    🔴 12-04 多帧一致性提交（2.54.0-confirm）：认满帧先挂起不扣账，
                    //    下一帧认出同样内容才正式提交。证据（全库离线回放）：
                    //    · 170313 f534/f535/f536 连续三帧认满 K,Q,J,10,9 内容完全一致
                    //      ——牌落稳后下一帧再认还是同样结果，正确提交零延迟；
                    //    · hits 序列显示牌逐张飞入（[3]→[3,3,3,3]），动画期认满 ≠ 牌面稳定，
                    //      特效帧内容与落稳后不同（f447 4♦→JH、f545 气泡 7D 假牌）——
                    //      单帧判决被特效光谱击穿正是「每局一个新 bug」的机械原理。
                    //    挂起期间：① 认满且与候选一致 ⇒ 提交；② 认满但不一致 ⇒ 换候选
                    //    （新帧更接近落稳）；③ 牌面消失/新 Δ ⇒ 走 old/pickFrame 兜底
                    //    （candidate 已在 shots 里、handFullySeen 成立，不劣于立即提交）；
                    //    ④ 超时 120 帧 ⇒ pickFrame 从 trusted 认满帧兜底（= candidate）。
                    //    🔴 11-16：wild>2 是出牌动画高亮误报（f151 曾一帧报 4 张），
                    //    拒收并继续等下一帧干净整帧；收紧门控，绝不放宽识别阈值。
                    shot.seatValue == p.target && shot.labels.size == p.need &&
                        shot.wild <= Constants.WILD_CARD_COUNT -> {
                        val conf = p.confirmed
                        if (conf == null || conf.labels != shot.labels) {
                            // 首次认满或内容变化：挂起候选，等下一帧同内容确认
                            p.confirmed = shot
                            finalByRoi[i] = emptyList<String>()
                            finalByRoiSuits[i] = emptyList<String>()
                            finalWild[i] = 0
                            hold[i] = true
                            Log.d("GdSvc", "认满挂起待确认 seat=$i Δ=${p.need} 第${p.waited}帧 " +
                                    "=> ${shot.labels}")
                        } else if (conf.suits != shot.suits) {
                            // 🔴 12-12 用户定稿：点数一致但花色不一致 ⇒ 不当场入账、也不降级为 "?"，
                            //   而是把本帧更新为新候选，继续判下一帧，直到相邻两帧花色完全一致。
                            //   理由：花色是离散量，单帧可能被暖光/特效污染（f579 黄染梅花→方片），
                            //   逐帧比对即可自愈——错帧被下一帧正确花色覆盖后再提交。
                            //   始终不一致则由「余牌框变化/断流/超时」兜底分支用最后一帧真实花色入账。
                            p.confirmed = shot
                            finalByRoi[i] = emptyList<String>()
                            finalByRoiSuits[i] = emptyList<String>()
                            finalWild[i] = 0
                            hold[i] = true
                            Log.d("GdSvc", "花色待复核 seat=$i Δ=${p.need} 第${p.waited}帧 " +
                                    "点数=${shot.labels} 花色 ${conf.suits}!=${shot.suits} 等下一帧")
                        } else {
                            // —— 点数 + 花色两帧都逐张一致 ⇒ 正式提交（花色取最后一帧 shot）——
                            // 🔴 11-20 Bug2：旧手只有在「真的认满过」(handFullySeen) 时，其整帧才与
                            //  新手一并提交（两笔独立扣减）；没认满的旧手残牌（如 f84 对4只认1张）
                            //  一律丢弃，绝不拼进 f91 的 KK 造成 4,K,K 跨手串账。
                            val useOldHand = old?.takeIf { handFullySeen(it) }
                            val oldShot = useOldHand?.let { pickRecheckFrame(it) }
                            finalByRoi[i] = if (oldShot != null)
                                oldShot.labels + shot.labels else shot.labels
                            // 🔴 12-12 花色同源：两帧花色已确认一致，取最后一帧 shot.suits；
                            //   旧手 oldShot 花色仍按其自身同源取（已确认过的整帧）。
                            finalByRoiSuits[i] = if (oldShot != null)
                                oldShot.suits + shot.suits else shot.suits
                            // 🔴 浮窗♥配：wild 与牌面同源，取选中整帧的 wild（含合并旧手）
                            finalWild[i] = (oldShot?.wild ?: 0) + shot.wild
                            // 🔴 11-18：认满整帧——权威张数 = 最终提交张数（含 old+shot 合并两笔）
                            bookNeed[i] = finalByRoi[i].size
                            Log.d("GdSvc", "整帧认满·两帧一致 seat=$i Δ=${p.need} 第${p.waited}帧 " +
                                    "余牌=${shot.seatValue} 距=${shot.dist} => ${shot.labels}")
                            pendingHands[i] = null
                            // 🔴 12-12「第4条」：这一手成功入账 ⇒ 清空作废计数，
                            //   下一手若再对不上，从 1 重新计（不继承上一手的作废历史）。
                            voidLastBase[i] = -1
                            voidRetryCount[i] = 0
                        }
                    }
                    // 🔴 11-17 断流尾帧回看（对应 gd_full_replay_iconwild 的 tail_edge）：
                    //   Δ 触发帧牌面被倒计时覆盖/撤走认不满，但余牌框断流(-1)时牌面
                    //   已整帧认满 need 张——这是「牌先打出、余牌框滞后刷新」的本手
                    //   稳定牌面。护栏：① 本帧 ui<0 断流；② 认满 need 张；③ wild<=2。
                    //   严格只认断流帧（绝不取 seatValue==target 的正常帧，那些走上面
                    //   分支），避免取到上一手残牌。已离线目视排除「不出/对王/单王」。
                    y < 0 && shot.labels.size == p.need &&
                        shot.wild <= Constants.WILD_CARD_COUNT -> {
                        finalByRoi[i] = shot.labels
                        finalByRoiSuits[i] = shot.suits  // 🔴 11-29 断流尾帧：花色同源
                        finalWild[i] = shot.wild          // 🔴 浮窗♥配：断流尾帧 wild 同源
                        bookNeed[i] = finalByRoi[i].size   // 🔴 11-18：断流尾帧认满也是权威整手
                        Log.d("GdSvc", "断流尾帧认满 seat=$i Δ=${p.need} 第${p.waited}帧 " +
                                "余牌=$y => ${shot.labels}")
                        pendingHands[i] = null
                    }
                    // 🔴 11-20 Bug2：旧一手没认满又来新 Δ——只有认满过的旧手才兜底结算其整帧；
                    //  没认满的残牌丢弃（不虚扣、不串账），新一手继续等。
                    old?.let { handFullySeen(it) } == true -> {
                        val oldPicked = pickRecheckFrame(old!!)
                        Log.d("GdSvc", "余牌框变化·旧手用最后认满候选写入 seat=$i " +
                                "候选=${old!!.confirmed?.labels} ⇒ ${oldPicked.labels}")
                        finalByRoi[i] = oldPicked.labels
                        finalByRoiSuits[i] = oldPicked.suits  // 🔴 11-29 旧手兜底：花色同源
                        finalWild[i] = oldPicked.wild   // 🔴 浮窗♥配：旧手兜底 wild 同源
                    }
                    // ③ 遮挡没认出 A 个（或逢人配超上限被拒收）⇒ 不扣、冻结账本，下一帧继续辨认。
                    // 🔴 12-05 挂起候选兜底（用户「挂起候选无兜底」）：若已认满挂起过(p.confirmed)、
                    //   本帧牌面被倒计时/撤走认不满，不能让那手认满的牌永久丢失。
                    //   比照 1427-1444 末手挂起兜底：用挂起整帧(认满过的真牌面)提交，不虚扣、不猜牌。
                    //   护栏同末手：labels.size==need 且 wild<=WILD_CARD_COUNT 才用，否则维持原拒识。
                    else -> {
                    p.confirmed?.let { conf ->
                        if (conf.labels.size == p.need && conf.wild <= Constants.WILD_CARD_COUNT) {
                            finalByRoi[i] = conf.labels
                            finalByRoiSuits[i] = conf.suits   // 花色与挂起帧同源
                            finalWild[i] = conf.wild
                            bookNeed[i] = conf.labels.size   // 权威张数＝挂起认满张数
                            pendingHands[i] = null
                            hold[i] = false
                            // 🔴 12-12「第4条」：兜底提交同样是成功入账 ⇒ 清空作废计数。
                            voidLastBase[i] = -1
                            voidRetryCount[i] = 0
                            Log.w("GdSvc", "挂起候选兜底提交 seat=$i Δ=${p.need} 第${p.waited}帧 " +
                                    "本帧认不满(${shot.labels.size}/${p.need}) → 用已确认帧 ${conf.labels}")
                        } else {
                            finalByRoi[i] = emptyList<String>()
                            finalByRoiSuits[i] = emptyList<String>()
                            finalWild[i] = 0
                            hold[i] = true
                        }
                    } ?: run {
                        if (shot.labels.size == p.need && shot.wild > Constants.WILD_CARD_COUNT) {
                            Log.d("GdSvc", "整帧拒收(逢人配超上限) seat=$i " +
                                    "wild=${shot.wild}/${Constants.WILD_CARD_COUNT} 第${p.waited}帧 ⇒ 等下一帧")
                        }
                        finalByRoi[i] = emptyList<String>()
                        finalByRoiSuits[i] = emptyList<String>()  // 🔴 11-29 拒识帧同步清空花色
                        finalWild[i] = 0             // 🔴 拒识帧不记 wild，防当帧动画误报混入
                        hold[i] = true
                    }
                    }
                }
            }
            // 🔴 11-19：末手/名次徽章确认后立即把该家余牌框基准压到 0，
            // 必须在 onFrameEvents 前生效，否则守恒护栏拿断流前的旧值挡账。
            for (i in 0..2) if (finishZeroUi[i]) CardState.forceSeatUiZero(i)
            // 仅在余牌框可读时更新上一帧值，避免遮挡帧污染 Δ
            for (i in 0..2) if (ui.getOrElse(i) { -1 } in 0..Constants.HAND_PER_SEAT) {
                lastUi[i] = ui[i]
                greenEverUi[i] = true
            }
            // 🔴🔴 12-12 用户定稿「对不上就整手舍弃·下帧从头开始」：
            //   本帧被作废的那一手必须把 lastUi 回滚到它建立前的可信基准（target+need）。
            //   否则下一帧余牌框仍 == target，prev==cur 算不出Δ，那一手永久漏
            //   （100123 f392-f419 整整 28 帧卡死、4张真A 永久漏就是这么来的）。
            //   回滚后下一帧按 base-cur 重算真Δ、重新建 pending，从头开始认。
            for (i in 0..2) {
                val rb = voidRollbackUi[i]
                // 🔴 12-12「第4条」放弃该手时 rb=target，target 可为 0（该家已出完），
                //   故下界放宽到 0。
                //   注：prevRawUi/prevStabUi 在本循环之后才快照本帧真实读数，不受回滚影响，
                //   11-16 窄补扫仍按真实读数工作，无需一并回滚。
                if (rb in 0..Constants.HAND_PER_SEAT) {
                    lastUi[i] = rb
                    Log.d("GdSvc", "舍弃回滚基准 seat=$i lastUi→$rb（下帧按 $rb-cur 重算Δ）")
                }
                voidRollbackUi[i] = -1
            }
            // 🔴 11-16 窄补扫：保存本帧快照，供下一帧「被众数压掉的真实下降」回看。
            prevRawUi = uiRaw.copyOf()
            prevStabUi = ui.copyOf()
            prevByRoi = res.byRoi
            prevByRoiConf = res.byRoiConf
            prevByRoiWild = res.byRoiWild
            // 🔴 12-05 用户令「去掉非对局守卫」：不再自动判定对局是否结束、不再自动 reset、
            //   也不再弹「等待开局（已重置上一局）」。何时结束/归零**完全由用户点「结束」按钮掌控**
            //   （stopRecording 已做全归零）。这样杜绝：同一文件内账本被守卫偷偷重置→下一把续帧串档、
            //   级牌 iconLevel 残留→起手按错点数认不出。
            // 🔴 浮窗♥配漏扣根治：wild 必须与提交的牌面(finalByRoi)同源。
            //   状态机从缓存帧取牌时 finalWild[i]>=0 用缓存帧的 wild；没被覆盖的家(-1)
            //   沿用当帧识别。旧版一律传 res.byRoiWild，提交帧牌已撤走⇒wild=0⇒浮窗不扣。
            val effWildByRoi = List(3) { i ->
                if (finalWild[i] >= 0) finalWild[i] else res.byRoiWild.getOrElse(i) { 0 }
            }
            // 🔴 12-03 花色旁路：把与 finalByRoi 同序的逐张花色传给账本，点数真正入账时
            //   同步扣对应花色格（只喂浮窗 15×5 显示，点数账本判断/写入一字未改）。
            val changed = CardState.onFrameEvents(finalByRoi, effWildByRoi, hold, forceBook, bookNeed, finalByRoiSuits)
            // 🔴 12-03 用户令「回滚不够扣＝有问题，下一帧继续扣」：认满提交后 cap 拦截整手回滚、
            //   账本一笔没扣，但状态机在认满时已清 pending、且余牌框不再降 ⇒ 永不重建 ⇒ 永久漏。
            //   这里读账本回滚快照，给该家重开 pending(need=回滚张数, target=当前余牌框有效读数)，
            //   下一帧牌面还在（或已落稳）即可重新整帧认满。仅当该家无 pending、读数有效时重开，
            //   不覆盖正在进行的正常 pending（防重复扣）。
            for (i in 0..2) {
                val rbNeed = CardState.rollbackNeed[i]
                if (rbNeed > 0 && pendingHands[i] == null && ui.getOrElse(i) { -1 } in 0..Constants.HAND_PER_SEAT) {
                    pendingHands[i] = PendingHand(rbNeed, ui[i])
                    Log.d("GdSvc", "回滚重开pending seat=$i need=$rbNeed target=${ui[i]} ⇒ 下一帧继续认")
                }
            }
            // 🔴 v2.3.5 B：结算收口判定。必须用**原始余牌框读数** ui，
            // 不能用 setUiRemain 过滤后保留旧值的 seatUi，否则结算时永远看不到「三家全 -1」。
            CardState.noteFrameEnd(ui, res.byRoi.any { it.isNotEmpty() })
            val audit = CardState.audit()
            // 🔴 12-09 用户令：监控心跳已移除（不再每帧写活动会话标记）。
            if (changed || (frameCount % 10 == 0)) {
                Log.d("GdSvc", "自动记牌 count=${res.count()} seen=${CardState.seenTotal()} " +
                        "余牌框[对上/下]=${ui.toList()} 校验ready=${audit.ready} gap=${audit.gap} " +
                        "每家差=${audit.perSeat.toList()}")
            }
            // —— v2.1.5 全程记录：frame 在 finally 会 recycle，必须在此之前完成像素拷贝。
            // 单独 try/catch：记录器出任何问题都绝不影响记牌主流程与浮窗刷新。
            try {
                recorder.onFrame(
                    frame,
                    buildRecordRow(res, ui, changed, audit, finalByRoi, finalByRoiSuits, res.byRoiDiag),
                    Constants.playRoisPx(frame.width, frame.height),
                    // 🔴 11-30 用户令：saveRois 与格式无关——有新牌面就存三家 ROI 裁图（仍 PNG 无损，判据核对用）。
                    changed || res.hits.isNotEmpty(),
                    // 🔴 startPhase 保留兼容，当前不参与格式判定。
                    !CardState.handDeducted(),
                    // 🔴 11-30 用户令「都存 jpg」：lossless 恒 false——全帧一律 JPEG q72。
                    //   起因：changed 帧 PNG 编码是单帧耗时大头(PC 316ms/手机更慢)，把帧间隔撑到 ~1500ms
                    //   导致抓漏（160951 漏 2 张）。jpg 在 PC 上逐格判据照样能跑（f339 实测），
                    //   每帧的识别真值另由新列 cellDiag 结构化落盘，不依赖 jpg 重跑。
                    false
                )
            } catch (e: Exception) {
                Log.e("GdSvc", "recorder.onFrame EXCEPTION ${e.message}", e)
            }
            postUi {
                overlay.setDiag(frameCount, lastHitCount, tplCount)
                overlay.setRecordFrames(recorder.frames())
                overlay.refresh()
            }
        } catch (e: Exception) {
            Log.e("GdSvc", "runAutoOnce EXCEPTION ${e.message}", e)
        } finally {
            frame.recycle()
        }
    }

    /**
     * v2.1.5 全程记录的一行明细（14 字段），顺序严格对应 SessionRecorder.HEADER。
     * 刻意把「命中分数 / 次优牌点 / 次优分数 / 字高 / 缩放」都留下：事后复盘时，
     * 漏检究竟是「没找到字符块」还是「歧义拒判」一看便知，不用再猜。
     * 分数统一乘 1000 转整数，避免不同 Locale 的小数点把 TSV 弄乱。
     */
    private fun buildRecordRow(
        res: ScanResult, ui: IntArray, changed: Boolean, audit: CardState.Audit,
        recordByRoi: List<List<String>>? = null,
        recordByRoiSuits: List<List<String>>? = null,
        recordByRoiDiag: List<String>? = null   // 🔴 11-30 逐格诊断（当帧同源）
    ): List<String> {
        // 🔴 11-27 末手/状态机缓存帧入库：events明细必须与账本同源。末手(绿桌布)从缓存帧
        //   认满牌面塞进 finalByRoi 扣账，但当帧 res.byRoi 牌已撤走⇒空；旧版记录用 res.byRoi
        //   导致「扣了5张、events明细空」(f240 对家 Q♠J♠10♠9♥8♠)。传入 finalByRoi 则点数明细
        //   与账本一致；花色仍取当帧(末手帧配不上给?，不硬猜)。
        val effByRoi = recordByRoi ?: res.byRoi
        val rois = (0..2).map { i -> effByRoi.getOrElse(i) { emptyList() }.joinToString(",") }
        val hits = res.hits.joinToString("|") { h ->
            "${h.key}:${(h.diff * 1000).toInt()}:${h.runnerUp}:" +
                    "${(h.runnerUpDiff * 1000).toInt()}:h${h.glyphH}:s${h.scale}"
        }
        // 🔴 11-27 出牌「点数+花色」备用串：按 ROI 逐张配对 byRoi[i] 与 byRoiSuits[i]，
        //   格式 3S,5H|K♦|...（每 ROI 一个 | 段）。点数照旧从 byRoi 进账本，花色只写 events。
        // 🔴 11-27 修复王重复拼接：王的 suit 已是 "xw"/"dw"（Recognizer CardHit 王花色=类型本身），
        //   旧代码 ks[j]+suit 拼成 dwdw / xw?。王只写 key，不拼花色。
        val playCards = (0..2).joinToString("|") { i ->
            val ks = effByRoi.getOrElse(i) { emptyList() }
            // 🔴 11-29 f179 修复：末手提交帧牌已撤走，花色必须从同源缓存帧取，
            //   不能再用当帧 res.byRoiSuits（空⇒全?）。正常帧 recordByRoiSuits 即当帧花色。
            val ss = (recordByRoiSuits ?: res.byRoiSuits).getOrElse(i) { emptyList() }
            ks.indices.joinToString(",") { j ->
                val k = ks[j]
                if (k == "xw" || k == "dw") k else k + ss.getOrElse(j) { "?" }
            }
        }
        return listOf(
            System.currentTimeMillis().toString(),
            frameCount.toString(),
            ui.joinToString(","),
            // 🔴 11-26 诊断：v2 每家 raw 预测(含low_conf)与 d*1000；-99=非橙态/无帧。
            diagV2Raw.joinToString(","),
            diagV2D.joinToString(","),
            rois[0], rois[1], rois[2],
            hits,
            CardState.seenTotal().toString(),
            CardState.remainTotal().toString(),
            audit.ready.toString(),
            audit.gap.toString(),
            audit.perSeat.joinToString(","),
            if (changed) "1" else "0",
            Constants.RANKS.joinToString(",") { CardState.remain(it.key).toString() },
            diagHandCards,   // 🔴 11-27 起手27张点数+花色（备用）
            playCards,       // 🔴 11-27 本帧出牌点数+花色（备用）
            // 🔴 11-30 用户令「每帧出一个结果，直接对照 jpg 查因」：三家逐格诊断串。
            //   优先用当帧 res.byRoiDiag；末手缓存帧提交时用同源缓存帧的诊断，
            //   与 finalByRoi/finalByRoiSuits 保持一致（否则末手帧诊断也对不上账本）。
            (if (recordByRoiDiag != null && recordByRoiDiag.isNotEmpty())
                recordByRoiDiag.joinToString(" ; ") else res.byRoiDiag.joinToString(" ; "))
        )
    }

    /**
     * 🔴 v2.4.2 浮窗「开始」：清零 → 开新会话档 → 启抓屏循环 → 按钮变「结束」。
     * 每次开始都是干净的一局：CardState.reset() 会把 lastUiAtEvent / seatUi 一并归 -1，
     * 与 11-13 修的「首次有效读数种基准」配合，不会残留上一局的余牌框记账死锁。
     */
    private fun startRecording() {
        if (recording) return
        if (capturer == null) {
            postUi { overlay.setStatus("录屏未授权：回App首页点「开始」并允许录屏") }
            return
        }
        CardState.reset()
        resetHandVote()
        lastUi = IntArray(3) { -1 }
        resetUiVote()
        resetVanish()
        for (i in 0..2) pendingHands[i] = null
        frameCount = 0
        startHandFailed = false
        // 🔴 12-01 新局重置起手手牌诊断串：它只在扣手牌成功那一帧赋值、
        //   之后每帧随 events 重复写。旧版 startRecording 不清 ⇒ 新局起手未扣之前
        //   一直沿用上一局的 handCards（183934/184314/184821 三局记录完全相同），
        //   追查起手漏扣时误把它当成本局已认出的 27 张。清空后：扣账前的帧为空，
        //   扣账成功帧才写入本局真实 27 张，events 与账本同源。
        diagHandCards = ""
        // 🔴 12-04：新局要重扫左上角级牌图标，先把上局 dock 到左上角的浮窗挪回右侧停靠位。
        undockOverlay()
        // 🔴 11-17 新局重置图标级牌扫描（级牌一局一变，不能沿用上一局的稳定值）
        iconLevel = ""
        iconLevelLast = ""
        iconLevelStreak = 0
        recorder.start()                    // 每局一个新目录，绝不覆盖上一局档案
        recording = true
        // 🔴 12-09 用户令：监控会话标记已移除（不再写 session_live）。
        // 🔴 12-08 用户令：点「开始」后右侧整块隐藏（只留左边按钮），等起手 27 张扣成功再恢复显示。
        // 🔴 12-09 用户令：隐藏期间左按钮列贴屏幕右上角，起手认出后再整体回左上角。
        postUi {
            overlay.setPreHandHidden(true)
            overlay.setRecordState(true, 0)
            overlay.refresh()
            moveOverlayToPreHandRight()
        }
        Log.d("GdSvc", "REC_START 开始记录：${recorder.path()}")
        startAutoLoop()
    }

    /**
     * 🔴 12-05 用户令「点结束就全归零」：先停循环再收档（flush 完队列里最后几帧），
     * 然后把**全部状态**清回起始态——账本、级牌、起手进度、出牌挂起、余牌投票、浮窗位置、
     * 帧计数一律归零。按钮变回绿「开始」、徽标回「○未记录」、表头级牌橙色消失、浮窗回停靠位。
     * 这样「结束」等价于一次完整复位，杜绝上一局残留带进下一局（橙级数/帧数接续/起手串档）。
     * 可从任意线程调用（UI 更新统一走 postUi），例如录屏授权被撤销时的收档归零。
     */
    private fun stopRecording() {
        if (!recording) return
        recording = false
        autoRunning = false
        try { autoHandler?.removeCallbacks(autoRunnable) } catch (_: Exception) { }
        // n 只用于日志/状态行告知本局落盘多少帧；归零前先取，收档文件本身不受影响。
        val n = recorder.frames()
        try {
            recorder.stop()             // 内部 seq 归零（12-05），关闭 writer、flush 队列
        } catch (e: Exception) {
            Log.e("GdSvc", "REC_STOP 收档异常 ${e.message}", e)
        }
        // 🔴 12-09 用户令：监控会话标记已移除（不再删 session_live、不再记 seenTotal）。

        // ===== 12-05 全归零：清理清单与 startRecording 保持一致（唯独不 recorder.start）=====
        CardState.reset()
        resetHandVote()
        lastUi = IntArray(3) { -1 }
        resetUiVote()               // 内含 resetVanish()
        for (i in 0..2) pendingHands[i] = null
        frameCount = 0
        startHandFailed = false
        diagHandCards = ""
        undockOverlay()             // 浮窗从左上角挪回右侧停靠位
        iconLevel = ""              // 表头级牌橙色消失，回到待扫描
        iconLevelLast = ""
        iconLevelStreak = 0

        postUi {
            overlay.setPreHandHidden(false)    // 🔴 12-08：结束归零后右侧恢复显示，回到起始态
            overlay.setRecordState(false, 0)   // 绿「开始」+「○未记录」（不是「■已存N帧」）
            overlay.setStatus("已结束并归零（本局存 ${n} 帧），点「开始」记录新局")
            overlay.refresh()
        }
        Log.d("GdSvc", "REC_STOP 终止记录 frames=$n，全部状态已归零")
    }

    /**
     * 🔴 12-09 健壮性：录屏授权被撤销 / 系统回收（MediaProjection.Callback.onStop）时调用。
     * 旧行为：Android 14+ 未注册回调会直接崩进程；Android 11 上 VirtualDisplay 静默停帧，
     * captureFrame 永远 null、浮窗看着像"死了"且无任何提示。
     * 现在：停循环 + 收档归零 + 释放抓屏 + 置 capturer=null，
     * 之后点浮窗「开始」会走既有的授权自恢复链路（拉起 MainActivity 自动弹授权框）。
     * 在主线程 Handler 上被调用；所有 UI 更新仍统一走 postUi。
     */
    private fun handleProjectionStopped() {
        Log.w("GdSvc", "PROJ_STOP 录屏授权被撤销/回收：停循环并等待重新授权")
        try { stopRecording() } catch (e: Exception) {
            Log.e("GdSvc", "PROJ_STOP stopRecording 异常: ${e.message}", e)
        }
        val old = capturer
        capturer = null
        try { old?.release() } catch (_: Exception) { }
        postUi {
            overlay.setStatus("⚠录屏授权已被系统收回，点「开始」重新授权")
            overlay.refresh()
        }
    }

    /** 启动自动记牌循环（v2.4.2 起只由 startRecording 调用）。 */
    fun startAutoLoop() {
        if (autoRunning) return
        if (capturer == null) {
            overlay.setStatus("录屏未授权：回App首页点开始并允许录屏")
            return
        }
        if (autoThread == null) {
            autoThread = HandlerThread("auto-recog").also { it.start() }
            autoHandler = Handler(autoThread!!.looper)
        }
        autoRunning = true
        postUi {
            overlay.setStatus("记录中·自动记牌…（已见 ${CardState.seenTotal()} 张）")
            overlay.refresh()
        }
        autoHandler?.post(autoRunnable)
    }

    private fun loadTemplates(): Map<String, android.graphics.Bitmap> {
        val map = mutableMapOf<String, android.graphics.Bitmap>()
        for (r in Constants.RANKS) {
            TemplateStore.load(r.key)?.let { map[r.key] = it }
        }
        // 大小王 JOKER 竖标模板不在 RANKS 内（TemplateStore 不会自动从 assets 导入），
        // 单独加载：先查用户/内置副本，缺失时回退到 assets/templates/joker_col.png。
        val jokerBmp = TemplateStore.load("joker_col") ?: runCatching {
            assets.open("templates/joker_col.png").use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        jokerBmp?.let { map["joker_col"] = it }
        return map
    }

    /**
     * 🔴 v2.3.4f **起手 27 张辨识不全的头号根因修复**：开局/扣牌阶段一律不弹 Toast。
     *
     * 系统 Toast 默认显示在**屏幕底部居中**（y≈0.70~0.80H），而 `SELF_HAND_ROI` 是
     * y 0.55~0.90 —— 完全重叠；MediaProjection 会把这个系统窗口一起截进录屏帧。
     * 真机 20261110_083103 实证（手牌区放大图）：
     *   · f00002~04「已清零并重新开始记牌」压住 J/10/9/8/7/6 中间列 → 28块/12列 掉到 19块/8列；
     *   · f00005 扣牌成功又弹「已扣起手 27 张…」继续遮；
     *   · 19 块 < MIN_HAND_ACCEPT(20) ⇒ 整手 ok=false、逐张结果全废 ⇒ 首出前 keys=0。
     * 两条 Toast 串行约 4~5 秒，而服务启动→首出只有 5.3 秒 ⇒ **首出前根本没有干净帧**。
     *
     * ⚠️ 不能用 `Toast.setGravity` 挪到顶部：真机中兴 Android 11+（API 30 起）
     * **文本 Toast 的 gravity 被系统忽略**，改了也依旧在底部。唯一可靠解＝不弹，
     * 把反馈写进浮窗状态行（该区域 y<0.12H，不参与任何识别 ROI）。
     */
    fun toast(msg: String) {
        Log.d("GdSvc", "toast: $msg")
        postUi {
            try { overlay.setStatus(msg) } catch (_: Exception) { }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                Constants.CHANNEL_ID, "记牌器录屏",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, Constants.CHANNEL_ID)
            .setContentTitle("记牌器（欢乐斗地主/掼蛋）")
            .setContentText("浮窗待命：点「开始」记录本局")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        // 🔴 12-09 用户令：生命周期监控已移除（不再写 LIFECYCLE_* 标记、不再起存活脉冲）。
        autoRunning = false
        // v2.1.5 收尾：把队列里最后几帧写完并 flush，保证这一局档案完整可导出。
        try { recorder.stop() } catch (_: Exception) { }
        try { autoHandler?.removeCallbacks(autoRunnable) } catch (_: Exception) { }
        try { autoThread?.quitSafely() } catch (_: Exception) { }
        autoThread = null
        autoHandler = null
        try { capturer?.release() } catch (_: Exception) { }
        try { wm.removeView(overlay) } catch (_: Exception) { }
        super.onDestroy()
    }

    // 🔴 12-09 用户令：onTaskRemoved 监控已移除，仅保留系统默认行为。
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        // 🔴 12-09 用户令：onTrimMemory 监控已移除，仅保留系统默认行为。
        super.onTrimMemory(level)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ============================================================
    // 悬浮窗 UI —— 左侧绿色竖条按钮（开始/重置）+ 右侧三行：牌点标识 / 剩余数 / 状态
    // ============================================================
    inner class OverlayView(
        context: Context,
        private val boxW: Int,
        private val boxH: Int
    ) : LinearLayout(context) {
        private lateinit var params: WindowManager.LayoutParams
        private lateinit var windowManager: WindowManager
        /** 🔴 11-25 可拖动：拖拽结束时把新偏移回传 Service 保存。 */
        private var onDragEnd: ((dx: Int, dy: Int) -> Unit)? = null
        // 拖拽状态：按下点 + 起始窗口位置 + 是否已进入拖拽(超阈值)
        private var dragStartX = 0f
        private var dragStartY = 0f
        private var dragBaseX = 0
        private var dragBaseY = 0
        private var dragging = false
        private val DRAG_SLOP = 8f

        private val status = TextView(context)
        private val startBtn = TextView(context)
        // 🔴 12-08 用户令：左侧按钮拆上下两块——上 2/3 开始/结束、下 1/3「隐牌开关」。
        //   常态红 X；点一下绿 ○ 且隐藏右侧全部格、白底显示「掼蛋打得好／对家相向而行不可少」；
        //   再点恢复。只切显示，账本/识别/守恒/漏牌判断一律不动。
        private val hideBtn = TextView(context)
        private var cardsHidden = false
        /** 🔴 12-12 用户令：右下角空白格（小王列×方片行）放「增减模式」按钮。
         *  默认增加：点任意数字格 +1；按一下本按钮切减少，再点数字格 −1。
         *  只切模式标志，数字修改走根 onTouch 命中格子 + CardState.adjustSuit。 */
        private val adjustBtn = TextView(context)
        private var adjustPlus = true   // true=点格 +1；false=点格 −1
        // 🔴 12-08 用户令：点「开始」后右侧整块隐藏（只留左边按钮），起手 27 张扣成功再恢复显示。
        //   与 cardsHidden 隐牌开关相互独立，二者合并到 applyRightVisibility() 统一决定显隐。
        private var preHandHidden = false
        /** 左侧按钮列宽度：起手前贴右上角时用它算锚点。 */
        private var leftBtnW = 0
        /** 根 View 左右 padding：收缩窗口宽度时要算进去，否则按钮列被压窄。 */
        private var rootPadPx = 0
        private lateinit var rightCol: LinearLayout
        private lateinit var cardsWrap: LinearLayout
        private val hideMsg = TextView(context)
        private val recBadge = TextView(context)   // v2.1.5 状态行右侧「●录N帧」
        // 🔴 11-20 用户定稿：删除底部「配 持N 打N/剩N」小字，与游戏自带记牌器一致；
        //    逢人配张数仍显示在牌面网格第一格 ♥ 的张数里（wildOut()）。
        /** 🔴 12-05 15:32 修复：数据格剩余张数图形（2=满框、1=半圆点、0=空）。
         *  旧实现用 TextView.foreground 挂 CountMarkDrawable —— 在这套无文本内容格上
         *  foreground 根本没被绘制 ⇒ 初始一片空白、出牌也不变。改为自定义 View 直接
         *  onDraw，完全绕开 foreground 机制，账本/守恒/漏牌判断一字不动。 */
        private val numbers = mutableMapOf<String, CountMarkView>()

        /** 🔴 12-03 表头行(row0) 13 个点数标签，单独登记以便级牌染橙、字号放大。 */
        private val headerNums = mutableMapOf<String, TextView>()
        /** v2.6.0 每张卡右上角绿色「级」角标，仅级牌那张显示。 */
        private val levelBadges = mutableMapOf<String, TextView>()
        private var started = false
        private var homeX = 0
        private var homeY = 0
        private var diagFrames = 0
        private var diagHits = 0
        private var diagTpl = 0

        /** 列宽：15 个牌点**一律等宽** ⇒ 共 15 单元（v2.1.1 起「10」不再占 2 单元）。 */
        private var unitW = 0f
        /** 牌点标识与剩余张数统一字号（一般大），按列宽与框高自适应，既大又不溢出。 */
        private var commonPx = 0
        /** 🔴 12-03 表头行字号（比数据格大）：行高的 1.15，仍受列宽约束不溢出。 */
        private var headerPx = 0
        /** v2.1.5 点数列之间的竖线宽度（px）；15 列之间共 14 条。 */
        private var sepW = 2
        // v2.1.4 字号放大：状态行 0.12→0.155、按钮 0.22→0.24（框高由 97 增到 135px 后
        // 二者实际像素 11→20、21→32）。
        // v2.1.5 按钮文案由「开始记牌」缩成「开始」，只剩 2 字，可再放大到 0.32（43px）。
        // 🔴 v2.6.1：框加高后状态行字号压到 0.10×boxH(≈23px)，把高度让给卡牌网格。
        private val statusPx = (boxH * 0.10f).toInt().coerceAtLeast(13)
        // 🔴 11-22 修按钮字溢出：原 0.32×boxH=74px > 按钮宽60px，字横向溢出压住第一列。
        //   按钮是竖排两字，单字宽≈字号，必须 ≤按钮宽减边距；取 0.19×boxH≈44px。
        private val startBtnPx = (boxH * 0.19f).toInt().coerceAtLeast(18)

        /** 全部按框高取像素，密度/方向变化时仍能严丝合缝塞进红框。 */
        private fun ph(f: Float) = (boxH * f).toInt().coerceAtLeast(1)

        /** 估算单列宽（init 早期 unitW 尚未计算）：框宽扣左侧按钮与预留后 /15。 */
        private fun unitWOfBox(): Float {
            val btnW = maxOf((boxW * 0.105f).toInt(), 60)
            val rightW = (boxW - btnW).coerceAtLeast(1)
            return ((rightW - 6 - 14 * 2) / 15f).coerceAtLeast(1f)
        }

        private fun setTextSizePx(tv: TextView, px: Int) =
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, px.toFloat())

        /**
         * v2.1.4 关键改造：**让字号只受「格高」约束，不再被最宽的那个字符卡死**。
         *
         * 旧算法 `commonPx = min(框高×0.40, 列宽×0.82)` 里的 0.82 是为了把双字符「10」
         * 硬塞进 1 列宽（"10" 自然宽≈1.12×字号），结果 12 个单字符列被它连坐，全部只能用
         * 28px 小字。现在改为：所有列**同字号、同字高**（满足「牌点与张数一般大」），
         * 只对自然宽度超过列宽的字符做横向压缩 —— 数字高度完全不变，
         * 因此「10」「小」「大」看起来和 2~A 一样大，只是横向收紧一点，绝不变矮。
         * 单字符（数字/字母）自然宽≈0.55×字号，46px 字只占 25px，列宽 34px 富余。
         *
         * v2.1.6 真机实证修裁切：旧版用 `View.scaleX` 缩放，那是**绘制之后**的整体变换，
         * 而 `isSingleLine=true` 的 TextView 会先按「列宽」排版，超宽的「10」在排版阶段
         * 就已被裁成「1(」，再怎么缩放也救不回来。改用 `ScaleXSpan`：它作用在**文本排版**
         * 阶段，measure 出来的宽度本身就变小，Layout 自然不会裁字。
         */
        private fun widthFactor(tv: TextView, sample: String): Float {
            val measured = tv.paint.measureText(sample)
            val limit = unitW * 0.92f
            return if (measured <= limit) 1f else (limit / measured).coerceAtLeast(0.40f)
        }

        /** 按列宽压缩字符横向宽度，字高不变；系数=1 时直接设纯文本。 */
        private fun fitText(tv: TextView, s: String) {
            val f = widthFactor(tv, s)
            val cs: CharSequence = if (f >= 1f) s else SpannableString(s).apply {
                setSpan(ScaleXSpan(f), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            tv.text = cs
        }

        init {
            orientation = HORIZONTAL
            // 🔴 11-20 定稿：整块浮窗＝一张白色圆角面板（照抄游戏自带记牌器），
            //    不再用半透明深色衬底；面板内格子用浅灰细线分隔，牌面上「牌面」下「张数」。
            // 🔴 11-22 用户定稿「和原生记牌器一模一样」：原生是【上下两块分离的圆角白面板】，
            //    中间透出游戏绿色背景 —— 不是一整块。故整体背景透明，白底圆角下移到每一行
            //    （见 buildCardGrid / buildStatusRow），中间留透明间隙透绿。
            setBackgroundColor(Color.TRANSPARENT)
            // 原生格内留白很少：padding 由框高0.010(≈2px)改为列宽0.02(≈3px)。
            val p = (unitWOfBox() * 0.02f).toInt().coerceAtLeast(2)
            rootPadPx = p
            setPadding(p, p, p, p)
            // 左侧「开始/结束」竖条按钮保留（用户明确要求保留开始按钮）。
            // 🔴 12-09：存为字段，供「点开始→按钮列贴屏幕右上角」计算锚点用。
            leftBtnW = maxOf((boxW * 0.105f).toInt(), 60)
            val rightW = (boxW - leftBtnW).coerceAtLeast(1)
            sepW = maxOf(2, ph(0.010f))
            // 🔴 12-05 16:17 用户令「浮窗格子应为正方形」：
            //   先定列宽 unitW，再令行高 = 列宽（原来行高按剩余高度均分=47.8px > 列宽42.9px，
            //   格子偏扁）。5 行+4 条横分隔线的总高 = 5×列宽 + 4×gapH，剩余高度全给底部状态行。
            //   buildCardGrid 里每行仍是 weight=1f 均分 gridH，5 行恰好各得 rowH=列宽 ⇒ 正方形。
            unitW = ((rightW - 2 * p - (15 - 1) * sepW) / 15f).coerceAtLeast(1f)
            val rowH = unitW                       // 正方形：行高 = 列宽
            val gapH = sepW.coerceAtLeast(1)
            val gridH = 5f * rowH + 4f * gapH      // 网格高度 = 5 行 + 4 条横分隔线
            val hStatus = (boxH - gridH - 2 * p).toInt().coerceAtLeast(statusPx + 3)
            // 🔴 用户 12-03「字体大一些」：每格只放一个数字/花色，字号按行高取 0.74，
            //   且受列宽约束（单字符≈0.62×字号），两者取小保证不溢出。较旧版(0.62×半行高)明显放大。
            commonPx = minOf((rowH * 0.78f).toInt(), (unitW * 0.86f).toInt()).coerceAtLeast(13)
            // 🔴 12-03 用户令「第一行字体变大、格子不变」：表头字号按行高 1.15，列宽上限放宽到 0.96。
            headerPx = minOf((rowH * 1.15f).toInt(), (unitW * 0.96f).toInt()).coerceAtLeast(commonPx)
            // 🔴 12-08 左侧按钮拆上下两块：上 2/3＝原「开始/结束」，下 1/3＝隐牌开关按钮。
            val leftCol = LinearLayout(context).apply { orientation = VERTICAL }
            leftCol.addView(buildStartBtn(leftBtnW), LayoutParams(leftBtnW, 0, 2f))
            // 两块之间一条细分隔线，视觉上分开
            leftCol.addView(View(context).apply { setBackgroundColor(GRID_LINE) },
                LayoutParams(leftBtnW, sepW))
            leftCol.addView(buildHideBtn(leftBtnW), LayoutParams(leftBtnW, 0, 1f))
            addView(leftCol, LayoutParams(leftBtnW, LayoutParams.MATCH_PARENT))

            rightCol = LinearLayout(context).apply { orientation = VERTICAL }
            // cardsWrap 包住「牌面网格 + 状态行」——隐牌时整块 GONE，改显示一句话。
            cardsWrap = LinearLayout(context).apply { orientation = VERTICAL }
            cardsWrap.addView(buildCardGrid(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            cardsWrap.addView(buildStatusRow(), LayoutParams(LayoutParams.MATCH_PARENT, hStatus))
            rightCol.addView(cardsWrap, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            hideMsg.apply {
                // 🔴 12-08 用户再改：第一行「掼蛋打得好」往上拉；第二行去句号「对家相向而行不可少」，
                //   且两行字号一般大。白色圆角背景铺满整个右侧（同隐藏前表格大小）。
                val line1 = "掼蛋打得好"
                val line2 = "对家相向而行不可少"
                // 两行同字号：按最长行(第二行)字数约束宽度，保证横屏/竖屏都横排放得下不溢出。
                val btnW = maxOf((boxW * 0.105f).toInt(), 60)
                val rightW = (boxW - btnW - 16).coerceAtLeast(1)
                val byH = (boxH * 0.26f).toInt()
                val byW = (rightW / maxOf(line1.length, line2.length).toFloat() * 0.92f).toInt()
                val unifiedPx = minOf(byH, byW).coerceAtLeast(14)
                text = line1 + "\n" + line2
                setTextSizePx(this, unifiedPx)
                setTextColor(FACE_GRAY)
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                // 🔴 12-08 用户再改：两行整体向下半个字高。字号/行距/第二行文案一律不动，
                //   只在原顶部 padding 0.02 基础上再加半个字高(unifiedPx/2)。
                setPadding(0, (boxH * 0.02f).toInt().coerceAtLeast(2) + unifiedPx / 2, 0, 0)
                isSingleLine = false
                setLineSpacing((boxH * 0.06f).toInt().toFloat(), 1f)
                // 白色圆角底，和牌面面板同圆角；铺满整块右列 ⇒ 与隐藏前表格一样大。
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = (unitWOfBox() * 0.10f).coerceAtLeast(6f)
                    setColor(Color.WHITE)
                }
                visibility = View.GONE
            }
            rightCol.addView(hideMsg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(rightCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            // 🔴 11-25 浮窗可拖动：整块浮窗按住即可拖动，松手保存位置。
            //   子 view（开始按钮）自己的 OnTouch 优先消费，故按钮点击不受影响；
            //   本监听器只处理未被按钮消费的区域。阈值 DRAG_SLOP 防误触。
            setOnTouchListener { v, ev ->
                if (!::params.isInitialized) return@setOnTouchListener false
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = ev.rawX; dragStartY = ev.rawY
                        dragBaseX = params.x; dragBaseY = params.y
                        dragging = false
                        // 必须消费 DOWN 才能收到后续 MOVE；按钮区域由子 view 先消费，
                        // 事件到不了这里，故不会吞掉「开始」按钮点击。
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - dragStartX
                        val dy = ev.rawY - dragStartY
                        if (!dragging && (kotlin.math.abs(dx) > DRAG_SLOP || kotlin.math.abs(dy) > DRAG_SLOP)) {
                            dragging = true
                        }
                        if (dragging) {
                            val real = currentRealSize()
                            // 🔴 12-09：起手前右侧 GONE、整块挪到右上角时，屏内可拖的只有左按钮列。
                            //   仍按 boxW clamp 会一拖就弹回，故改按当前可见宽度约束。
                            val visibleW = if (preHandHidden) leftColumnWidth() else boxW
                            val nx = (dragBaseX + dx).toInt().coerceIn(0, (real.x - visibleW).coerceAtLeast(0))
                            val ny = (dragBaseY + dy).toInt().coerceIn(0, (real.y - boxH).coerceAtLeast(0))
                            params.x = nx; params.y = ny
                            try { windowManager.updateViewLayout(v, params) } catch (_: Exception) { }
                        }
                        dragging
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            // 🔴 12-09：起手前在右上角拖按钮列只改本次临时位置，不写回用户停靠偏移
                            //   （此刻 params.x 是右上角锚点，减 homeX 会算出巨大假偏移）。
                            if (!preHandHidden) onDragEnd?.invoke(params.x - homeX, params.y - homeY)
                            dragging = false
                            true
                        } else if (ev.action == MotionEvent.ACTION_UP &&
                            !preHandHidden && !cardsHidden) {
                            // 🔴 12-12 用户令：轻点数字格按当前模式改该格（拖动过的绝不算点击）。
                            //   用 rawX/rawY + getLocationOnScreen 命中，避开多层 LinearLayout 坐标换算；
                            //   numbers 登记 54 格（52 花色格 + 小王 xw + 大王 dw）全部响应；
                            //   王图标位(row0/row2 c14)、表头、按钮、状态行一律不改。
                            val hitKey = numbers.entries.firstOrNull { e ->
                                val mv = e.value
                                if (mv.visibility != View.VISIBLE) return@firstOrNull false
                                val loc = IntArray(2)
                                mv.getLocationOnScreen(loc)
                                ev.rawX >= loc[0] && ev.rawX <= loc[0] + mv.width &&
                                    ev.rawY >= loc[1] && ev.rawY <= loc[1] + mv.height
                            }?.key
                            if (hitKey != null) {
                                val delta = if (adjustPlus) 1 else -1
                                CardState.adjustSuit(hitKey, delta)
                                recorder.logManualAdjust(hitKey, delta, CardState.suitRemain(hitKey))
                                refresh()
                            }
                            true   // DOWN 已消费，UP 也消费掉整个手势，避免漏事件
                        } else false
                    }
                    else -> false
                }
            }
            refresh()
        }

        /**
         * 牌点 + 张数网格：**每个牌点一个竖直列容器**，上标识、下张数共用同一列边界。
         *
         * 旧版是两个各自独立的 HORIZONTAL LinearLayout 各排 15 列；标识行里「10」是唯一
         * 双字符，会把该列撑宽，导致从 10 往后 J/Q/K/A/小/大 逐列右移，而张数行全单字符
         * 保持等宽 —— 这正是用户反馈「从 10 开始上下数字对不齐」的根因（2026-11-08）。
        * 改成列容器后上下天然对齐。v2.1.1 起 **15 列一律 weight=1f 完全等宽**
        * （旧版给「10」weight=2f 拿双倍列宽，视觉上明显比别的列宽、且挤压后续列）。
        * v2.1.4：取消「全局按 0.82 系数让 10 硬塞进列宽」的连坐式限字，改为统一大字
        * 号 + fitWidth 只对宽字符做横向压缩，牌点行字号仍全局一致。
         */
        /**
         * 🔴 12-03 新浮窗网格：15 列 × 5 行（表头 + ♠♥♣♦），每格只放一个字符。
         * 表头第1格空、第2~14格点数 2..A、第15格「王」位；
         * 4 个花色行第1格花色符号、第2~14格各点数剩余、第15格小王/大王剩余。
         * 逢人配＝红桃级牌那 2 张，直接体现在 ♥ 行级牌列，不单独标记。
         */
        private fun buildCardGrid(): LinearLayout {
            numbers.clear()
            headerNums.clear()
            val panelRadius = (unitWOfBox() * 0.10f).coerceAtLeast(6f)
            // 🔴 12-04 用户令「行距缩小一些，不要露出桌布」：
            //    旧版 5 行各自白底圆角、行间 2px 全透明 ⇒ 直接透出游戏青绿桌布。
            //    给 outer 补一层同色圆角白底，行间缝隙透出的是面板白而不是桌布；
            //    行距同步 0.06×列宽(2px) → 0.03×列宽(1px)，整体更紧凑。
            val outer = LinearLayout(context).apply {
                orientation = VERTICAL
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = panelRadius
                    setColor(PANEL_BG)
                }
            }
            for (row in 0..4) {
                val line = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = panelRadius
                        setColor(PANEL_BG)
                    }
                }
                for (c in 0..14) {
                    if (c > 0) {
                        line.addView(View(context).apply { setBackgroundColor(GRID_LINE) },
                            LayoutParams(sepW, LayoutParams.MATCH_PARENT))
                    }
                    line.addView(buildGridCell(row, c),
                        LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                }
                outer.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                if (row < 4) {
                    // 🔴 12-04 用户令「行间加灰色横线」：gap 由暖白 PANEL_BG 改 GRID_LINE 灰，
                    //    与竖线同色同粗(sepW≈2px)⇒横竖线连成完整网格；灰线不透明，仍遮住桌布不露绿。
                    val gapH = sepW.coerceAtLeast(1)
                    outer.addView(View(context).apply { setBackgroundColor(GRID_LINE) },
                        LayoutParams(LayoutParams.MATCH_PARENT, gapH))
                }
            }
            return outer
        }

        /** 🔴 12-03 用户令：剩余牌数字颜色与该花色颜色一致（♠♣黑 / ♥♦红 / 小王黑 / 大王红）。 */
        private fun suitColor(key: String): Int = when {
            key == "xw" -> FACE_GRAY                       // 小王余牌数字黑色
            key == "dw" -> NUM_RED                         // 大王余牌数字红色
            key.endsWith("S") || key.endsWith("C") -> FACE_GRAY  // 黑桃/梅花 黑
            key.endsWith("H") || key.endsWith("D") -> NUM_RED    // 红桃/方片 红
            else -> NUM_RED
        }

        /** 王图案格：从 assets 读 xw.png/dw.png，按 FIT_CENTER 缩进格子（不拉伸变形）。 */
        private fun kingIconView(name: String): ImageView {
            val bmp = context.assets.open("float_icons/$name.png").use { BitmapFactory.decodeStream(it) }
            return ImageView(context).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = name
            }
        }

        /** 单格：表头=点数/王图案，花色行首列=花色符号，其余=该花色点数剩余。 */
        private fun buildGridCell(row: Int, c: Int): View {
            // 🔴 12-12 用户令：右下角空白格(row4=♦行, c14=王列)放增减模式按钮。
            //   默认「+1」绿底，按一下切「−1」红底；点其他数字格按当前模式改。
            if (row == 4 && c == 14) return buildAdjustBtn()
            // 🔴 王区竖叠图案位：表头=小王图案，第3行=大王图案（assets 真图标，不再是文字）
            if (row == 0 && c == 14) return kingIconView("xw")
            if (row == 2 && c == 14) return kingIconView("dw")

            // 🔴 12-05 15:32：数据格（4 花色×13 点 + 两王）直接返回自定义 View 画图。
            //   旧版挂在 TextView.foreground 上的 Drawable 在无文本格上没被绘制 ⇒ 全空白。
            //   数据格 key 规则：row1..4 的 c in 1..13 = 点数+花色；row1 c14=xw；row3 c14=dw。
            val dataKey: String? = when {
                row in 1..4 && c in 1..13 -> Constants.LEVELS[c - 1] + Constants.SUITS[row - 1]
                row == 1 && c == 14 -> "xw"
                row == 3 && c == 14 -> "dw"
                else -> null
            }
            if (dataKey != null) {
                val mv = CountMarkView(context).apply {
                    markColor = suitColor(dataKey)
                    setMark(CardState.suitRemain(dataKey), suitColor(dataKey))
                }
                numbers[dataKey] = mv
                return mv
            }

            // 表头点数、花色符号列仍用 TextView 文本。
            val tv = TextView(context).apply {
                setTextSizePx(this, if (row == 0) headerPx else commonPx)
                setTypeface(if (row == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                gravity = Gravity.CENTER
                isSingleLine = true
                includeFontPadding = false
            }
            // 非数据格只剩：表头点数(row0 c1..13)、花色符号列(row1..4 c0)、row4 c14 王位空格。
            val initial = if (row == 0 && c in 1..13) {
                Constants.LEVELS[c - 1]
            } else if (row > 0 && c == 0) {
                Constants.SUIT_LABEL[Constants.SUITS[row - 1]] ?: Constants.SUITS[row - 1]
            } else {
                ""
            }
            if (row == 0 && c in 1..13) headerNums[Constants.LEVELS[c - 1]] = tv
            tv.text = initial
            tv.setTextColor(if (row > 0 && c == 0 &&
                (Constants.SUITS[row - 1] == "H" || Constants.SUITS[row - 1] == "D"))
                NUM_RED else FACE_GRAY)
            fitText(tv, initial)
            return tv
        }
        private fun buildStatusRow(): LinearLayout {
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                // 🔴 11-22 整体透明后状态行需自带白底圆角，否则深灰字压在游戏绿背景上看不清。
                //    与上面两块卡牌面板同色同圆角，视觉统一。
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = (unitWOfBox() * 0.10f).coerceAtLeast(6f)
                    setColor(PANEL_BG)
                }
                setPadding(6, 0, 6, 0)
            }
            status.apply {
                setTextSizePx(this, statusPx)
                // 🔴 11-21 面板改暖白底后，原浅蓝#DCE9F7 几乎看不见 → 改原生深灰
                setTextColor(FACE_GRAY)
                setTypeface(Typeface.DEFAULT)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            recBadge.apply {
                setTextSizePx(this, statusPx)
                setTextColor(NUM_RED)
                setTypeface(Typeface.DEFAULT)
                isSingleLine = true
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                text = "●录0帧"
            }
            line.addView(status, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            line.addView(recBadge,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            return line
        }

        /** 顶部「开始记牌 / 重新开始」大按钮。用 OnTouchListener 取代 OnClickListener：
         *  FLAG_NOT_FOCUSABLE 悬浮窗在部分 ROM 上 OnClickListener 不触发，而 onTouch 在窗口
         *  未设 FLAG_NOT_TOUCHABLE 时必然分发，是悬浮窗点击最可靠的写法。 */
        private fun buildStartBtn(w: Int): TextView {
            startBtn.apply {
                setTextSizePx(this, startBtnPx)
                setTextColor(Color.WHITE)
                setTypeface(Typeface.DEFAULT)
                gravity = Gravity.CENTER
                isSingleLine = false
                includeFontPadding = false
                isClickable = true
                setOnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            // 按下按当前状态加深：记录中＝深红，未记录＝深绿
                            (v as TextView).setBackgroundColor(
                                if (recording) 0xFF8E0000.toInt() else 0xFF1B5E20.toInt()
                            )
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            onStartBtnActivated()                       // 切换记录状态
                            setRecordState(recording, recorder.frames()) // 用最新状态恢复颜色
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            setRecordState(recording, recorder.frames())
                            true
                        }
                        else -> false
                    }
                }
            }
            // v2.4.2：初始＝不记录，绿「开始」；文案/颜色/徽标全由状态驱动。
            setRecordState(false, 0)
            return startBtn
        }

        /** 🔴 12-08 用户令：左侧下部 1/3 隐牌开关。
         *  常态＝红底白「✕」（牌面可见）；点一下＝绿底白「○」并隐藏右侧全部格、
         *  白底显示「掼蛋打得好／对家相向而行不可少」；再点恢复红「✕」、花色点数照常。
         *  ⚠️只切 View 的 visibility，账本/识别/守恒/漏牌判断一律不碰。 */
        private fun buildHideBtn(w: Int): TextView {
            hideBtn.apply {
                setTextSizePx(this, startBtnPx)
                setTextColor(Color.WHITE)
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                isSingleLine = true
                includeFontPadding = false
                isClickable = true
                setOnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            (v as TextView).setBackgroundColor(
                                if (cardsHidden) 0xFF1B5E20.toInt() else 0xFF8E0000.toInt()
                            )
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            toggleCardsHidden()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            applyHideBtnState()
                            true
                        }
                        else -> false
                    }
                }
            }
            applyHideBtnState()
            return hideBtn
        }

        /** 🔴 12-12 用户令：右下角空白格放「+1 / −1」增减模式按钮。
         *  默认 +1（绿底）：点任意数字格 +1；按一下切 −1（红底）：点数字格 −1。
         *  本按钮只切模式标志 adjustPlus，绝不直接改数字；数字改动统一走
         *  根 onTouch 命中格子 → CardState.adjustSuit → refresh。 */
        private fun buildAdjustBtn(): TextView {
            adjustBtn.apply {
                setTextSizePx(this, (startBtnPx * 0.78f).toInt().coerceAtLeast(12))
                setTextColor(Color.WHITE)
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                isSingleLine = true
                includeFontPadding = false
                isClickable = true
                setOnTouchListener { v, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            (v as TextView).alpha = 0.60f
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            (v as TextView).alpha = 1f
                            adjustPlus = !adjustPlus
                            applyAdjustBtnState()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            (v as TextView).alpha = 1f
                            true
                        }
                        else -> false
                    }
                }
            }
            applyAdjustBtnState()
            return adjustBtn
        }

        /** 增减按钮外观，由 adjustPlus 单一状态驱动：+1 绿 / −1 红。 */
        private fun applyAdjustBtnState() {
            adjustBtn.text = if (adjustPlus) "+1" else "-1"
            adjustBtn.setBackgroundColor(
                if (adjustPlus) 0xFF2E7D32.toInt() else 0xFFB71C1C.toInt()
            )
        }

        /** 隐牌开关的红✕/绿○外观，由 cardsHidden 单一状态驱动。 */
        private fun applyHideBtnState() {
            hideBtn.text = if (cardsHidden) "○" else "✕"
            hideBtn.setBackgroundColor(
                if (cardsHidden) 0xFF2E7D32.toInt() else 0xFFC62828.toInt()
            )
        }

        /** 🔴 12-08 统一显隐：右侧两块(cardsWrap 牌面+状态行 / hideMsg 提示文案)由
         *  cardsHidden(隐牌开关) 与 preHandHidden(起手前隐藏) 共同决定，互不干扰。
         *  · 起手前隐藏(preHandHidden=true)：整块右侧都 GONE，只留左边按钮；
         *  · 否则按隐牌开关：开→显示提示文案，关→显示牌面+状态行。
         *  只动 View visibility，账本/识别/守恒/漏牌判断一律不碰。 */
        private fun applyRightVisibility() {
            if (::cardsWrap.isInitialized) cardsWrap.visibility =
                if (cardsHidden || preHandHidden) View.GONE else View.VISIBLE
            hideMsg.visibility =
                if (cardsHidden && !preHandHidden) View.VISIBLE else View.GONE
        }

        /** 切换「隐藏右侧牌面 / 恢复」。只动显示层。 */
        private fun toggleCardsHidden() {
            cardsHidden = !cardsHidden
            applyRightVisibility()
            applyHideBtnState()
        }

        /** 🔴 12-08 用户令「点开始→右侧整块隐藏，起手扣成功→恢复」。
         *  起手前隐藏时隐牌开关以外的右侧全部 GONE；恢复后回到隐牌开关当前状态。 */
        fun setPreHandHidden(hidden: Boolean) {
            preHandHidden = hidden
            applyRightVisibility()
        }

        /** 🔴 v2.4.2 按钮＝本局记录开关：未记录→开始记录；记录中→终止记录。
         *  反馈只走浮窗状态行（v2.3.4f：绝不弹底部 Toast，Toast 会压住手牌区）。 */
        private fun onStartBtnActivated() {
            Log.d("GdSvc", "BTN_CLICK: 浮窗按钮激活，recording=$recording capturer=${capturer != null}")
            if (capturer == null) {
                // 🔴 12-07 授权自恢复：崩溃/强停后服务被 START_STICKY 拉起，
                //   intent 无授权数据 ⇒ capturer=null，旧版只写一行小字就 return，
                //   按钮看着像"死了"。改为直接拉起 MainActivity 自动弹录屏授权框，
                //   用户点「立即开始」即重建服务带回授权，无需手动回首页找按钮。
                setStatus("⚠录屏授权已失效，正在打开授权页…")
                try {
                    val i = Intent(this@FloatingService, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra(MainActivity.EXTRA_AUTO_AUTH, true)
                    }
                    startActivity(i)
                } catch (e: Exception) {
                    Log.e("GdSvc", "拉起MainActivity自动授权失败: ${e.message}", e)
                    setStatus("⚠录屏授权失效：请手动打开App点「开始」允许录屏")
                }
                return
            }
            if (recording) stopRecording() else startRecording()
            refresh()
        }

        fun setStatus(s: String) { status.text = s }

        /** 🔴 v2.4.2：按钮与记录徽标统一由开关状态驱动。
         *  未记录＝绿「开始」；记录中＝红「结束」；刚收档＝「■已存N帧」。 */
        fun setRecordState(on: Boolean, frames: Int) {
            startBtn.text = if (on) "结\n束" else "开\n始"
            startBtn.setBackgroundColor(if (on) 0xFFC62828.toInt() else 0xFF2E7D32.toInt())
            recBadge.text = when {
                on -> "●录${frames}帧"
                frames > 0 -> "■已存${frames}帧"
                else -> "○未记录"
            }
        }

        /** 全程记录帧数回显；停录后不再被 in-flight 帧改回「●录N帧」。 */
        fun setRecordFrames(n: Int) {
            if (recording) recBadge.text = "●录${n}帧"
        }

        /** 诊断计数：帧数 / 本帧命中张数 / 已载入模板数。 */
        fun setDiag(frames: Int, hits: Int, tpl: Int) {
            diagFrames = frames; diagHits = hits; diagTpl = tpl
        }

        fun refresh() {
            // 🔴 12-03 新浮窗刷新：52 花色格读花色旁路账本 suitRemain(key)，王格读 xw/dw。
            //   点数账本/守恒/自愈/漏牌判断一律不读这里，浮窗只如实显示花色格剩余。
            for ((key, mv) in numbers) {
                // 🔴 12-05 15:32：「2=满框、1=半圆点、0=空」——自定义 View 直接 onDraw，
                //   不再依赖 TextView.foreground。u 来自花色旁路账本 suitRemain（只喂显示）。
                mv.setMark(CardState.suitRemain(key), suitColor(key))
            }
            // 🔴 12-03 用户令：第一行表头「级牌」数字染橙，其余点数标签黑色。
            for ((lvl, tv) in headerNums) {
                tv.setTextColor(if (lvl == iconLevel) NUM_ORANGE else FACE_GRAY)
            }
            val exhausted = Constants.RANKS.filter { CardState.remain(it.key) == 0 }.map { it.label }
            val bombs = Constants.RANKS.filter {
                it.key != "xw" && it.key != "dw" && CardState.remain(it.key) >= 4
            }.map { it.label }
            val tw = CardState.remain("xw") + CardState.remain("dw") >= 2
            // v2.1 状态行：**把「每家剩余 ↔ 已统计牌」的呼应校验放在最前面**，
            // 即使单行被 ellipsize 截断，用户也一定先看到校验结论。
            // v2.2 起手扣除后 gap = Σ各点剩余 − 三家游戏剩余，0 = 记全了。
            //   ✓呼应 = 0；⚠漏N = 差 N 张没认出来；⚠多N = 重复多记；—待读 = 余牌框还没读到
            val a = CardState.audit()
            val fg = CardState.finishedGap()
            val seatTxt = (1..3).joinToString(" ") { i ->
                val v = CardState.seatUiRemain(i)
                val nm = when (i) { 1 -> "对"; 2 -> "上"; else -> "下" }
                nm + (if (v < 0) "?" else v.toString())
            }
            // 🔴 C（11-13 用户定稿）：停摊牌后 gap 就是真实漏记张数，宁可如实显示「⚠漏N张」
            // 也不把猜出来的点数摊进 15 列造一个「✓呼应」的假象。
            // 结算后余牌框全读不到（a.ready=false）时，用冻结的 finishGap 继续显示，不许冲掉。
            val chk = when {
                CardState.isFinished() && fg > 0 -> "⚠漏${fg}张"
                // 🔴 C：结算/遮挡导致余牌框读不到时，仍显示最近一次可信的漏记数，
                // 绝不把「⚠漏N」抹掉；只有从未读到过余牌框才显示「—待读」。
                !a.ready -> if (CardState.lastKnownGap() > 0)
                    "⚠漏${CardState.lastKnownGap()}张·待读" else "—待读"
                a.gap == 0 -> "✓呼应"
                a.gap > 0 -> "⚠漏${a.gap}张"
                else -> "⚠多${-a.gap}张"
            }
            val handTxt = when {
                startHandFailed && !CardState.handDeducted() -> "⚠起手未识别·请重置"
                !CardState.handDeducted() -> "起手待扣"
                // 🔴 v2.3.4：27 张已全部摊进 15 列，不再是「只扣总数的假账」；
                // 但必须如实标注估算张数，禁止再写「总扣27」这种误导文案。
                CardState.handIsLump() -> "起手✓${CardState.handTotal()}(全估${CardState.handEstimated()})"
                // v2.3：显示竖列数与「逢人配已并入级牌」，一眼看出没把配牌算成王/单列
                CardState.handColumns() > 0 ->
                    "起手✓${CardState.handTotal()}(${CardState.handColumns()}列" +
                            (if (iconLevel.isNotEmpty())
                                ",级牌${Constants.RANKS.firstOrNull { it.key == iconLevel }?.label
                                    ?: iconLevel}" else ",级牌扫描中") +
                            (if (CardState.handEstimated() > 0)
                                ",估${CardState.handEstimated()}" else "") + ")"
                else -> "起手✓${CardState.handTotal()}"
            }
            // 🔴 C 定稿：unattributed 恒为 0（摊牌已停用），漏记统一由「⚠漏N张」表达；
            // 不再写「未识别N」这种把猜出来的点数说成事实的文案。
            val unk = CardState.unattributedTotal()
            val unkTxt = if (unk > 0) " 未识别$unk" else ""
            val endTxt = if (CardState.isFinished()) " 本局结束" else ""
            // 🔴 11-20 用户定稿：删除底部「配 持N 打N/剩N」小字（wildBadge 已移除）。
            //    逢人配张数仍在牌面网格第一格 ♥ 显示（wildOut()），与游戏自带记牌器一致。
            //    保留 GdWild 去重诊断日志供事后复盘，仅不再更新任何小字 UI。
            val wp = CardState.wildPlayed()
            val wo = CardState.wildOut()
            val wm = CardState.wildMax()
            val wildKey = "$wp/$wo"
            if (wildKey != gdLastWildLog) {
                gdLastWildLog = wildKey
                Log.d("GdWild", "WILD played=$wp out=$wo max=$wm held=${CardState.wildsInHand()}")
            }
            status.text = "$chk $seatTxt｜$handTxt｜" +
                    "已见${CardState.seenTotal()}/${CardState.deck} 剩${CardState.remainTotal()}$unkTxt$endTxt｜" +
                    "帧${diagFrames} 命中${diagHits} 模板${diagTpl}｜" +
                    "已无:${if (exhausted.isEmpty()) "—" else exhausted.joinToString("")}｜" +
                    "炸弹${bombs.size}种｜王炸${if (tw) "可能" else "无"}"
        }

        fun bindParams(p: WindowManager.LayoutParams, w: WindowManager, hx: Int, hy: Int,
                       dragCb: (dx: Int, dy: Int) -> Unit) {
            params = p; windowManager = w; homeX = hx; homeY = hy; onDragEnd = dragCb
        }

        fun currentParamsOrNull(): WindowManager.LayoutParams? =
            if (::params.isInitialized) params else null

        /** 左侧按钮列宽度（起手前贴右上角用，含根 View 左右 padding）。 */
        fun leftColumnWidth(): Int = leftBtnW + rootPadPx * 2

        /**
         * 🔴 12-09 用户令「隐藏的数字栏消失，只有按钮靠右边」：
         * 起手前把窗口宽度真正收缩到只剩左按钮列（含 padding），右侧数字栏连窗口占位一起消失，
         * 按钮才能紧贴屏幕右缘。只改 LayoutParams.width，不动 View 显隐/账本/识别。
         * @param w 传 0 表示恢复整块宽度 boxW。
         */
        fun setWindowCollapsed(collapsed: Boolean) {
            if (!::params.isInitialized) return
            val w = if (collapsed) leftColumnWidth() else boxW
            if (params.width == w) return
            params.width = w
            try { windowManager.updateViewLayout(this, params) } catch (_: Exception) { }
        }

        /** 程序化挪窗（不改 onDragEnd 保存的停靠偏移）。 */
        fun moveTo(x: Int, y: Int) {
            if (!::params.isInitialized) return
            params.x = x; params.y = y
            try { windowManager.updateViewLayout(this, params) } catch (_: Exception) { }
        }
    }
}

/**
 * 🔴 12-05 用户令：数据格不再写数字，改用图形——
 *   2 张 → 花色色实心方块（正方形、占满格内较短边、居中）；
 *   1 张 → 花色色实心圆点（直径 = 方块边长的一半，居中）；
 *   0 张 → 不画。
 * 🔴 12-05 16:02 用户令「数字2改成实心」：2 张由空心描边方框改为实心填充方块。
 *
 * 🔴 12-05 15:32 修复「初始浮窗全空白、一直不变」：
 *   旧实现把 CountMarkDrawable 挂在 TextView.foreground 上，在这套无文本内容格里
 *   foreground drawable 根本没被绘制 ⇒ 一片空白。改为自定义 View 直接 onDraw，
 *   尺寸由 LinearLayout weight 分配（和旧 TextView 同位置同大小），必然绘制。
 * ⚠️ 必须是顶层类：Kotlin inner class 内不允许再声明 class（编译报 "Class is not allowed here"）。
 */
private class CountMarkView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var curCount = 0
    var markColor: Int = Color.GRAY

    /** 只在值变化时重绘，避免每帧 postUi 都 invalidate 全表。 */
    fun setMark(c: Int, color: Int) {
        if (c == curCount && color == markColor) return
        curCount = c
        markColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        if (side <= 2f) return
        val cx = width / 2f
        val cy = height / 2f
        if (curCount < 0) {
            // 🔴 12-12 用户令「显示真值」：扣超（-1/-2/-3）如实画警示数字，绝不再 return 空白掩盖。
            //   这是识别错误的可见信号——前面围栏/双帧复核是保底，万一漏了靠这个数字暴露。
            paint.color = NEG_RED
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            val label = curCount.toString()
            paint.textSize = side * (if (label.length >= 3) 0.42f else 0.62f)
            val fm = paint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, cx, baseline, paint)
            return
        }
        if (curCount == 0) return
        paint.color = markColor
        if (curCount >= 2) {
            // 🔴 12-05 16:02 用户令「数字2改成实心」：由空心描边改为实心填充。
            paint.style = Paint.Style.FILL
            val half = side / 2f - maxOf(2f, side * 0.06f)
            canvas.drawRect(cx - half, cy - half, cx + half, cy + half, paint)
        } else {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, side / 4f, paint)
        }
    }
}

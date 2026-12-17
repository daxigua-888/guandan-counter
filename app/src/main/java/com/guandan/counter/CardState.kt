package com.guandan.counter

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONObject

/**
 * 记牌器核心状态。
 * 支持两种玩法：掼蛋 108 张（每点数 8 张 / 王各 2 张）与斗地主 54 张（每点数 4 张 / 王各 1 张）。
 *
 * v2.1「按家分账 + 守恒呼应」：
 *  - 三家出牌 ROI 各自独立记账（seatPlayed），不再混成一个全局 seen 了事；
 *  - 同时读取游戏界面每家的「剩余张数」余牌框（seatUiRemain）作为**外部权威值**；
 *  - 恒等式：Σ(各点数剩余) − Σ(三家游戏剩余) − 27 = 漏记张数。
 *    推导：Σ各点剩余 = 108 − 三家已出(程序)；Σ三家游戏剩余 = 81 − 三家已出(真实)；
 *    自己的起手 27 张不计入 seen ⇒ 记全时差值恒为 27，漏记 n 张则差值 = 27 + n。
 *    这样「每家剩余张数」和「已统计的牌」互为校验，识别漏牌能被立刻发现。
 */
object CardState {
    private lateinit var prefs: SharedPreferences
    private val hand = mutableMapOf<String, Int>()
    private val played = mutableMapOf<String, Int>()
    private val seen = mutableMapOf<String, Int>()        // 自动记牌：历史上见过的牌（只增不减）
    private val lastVisible = mutableMapOf<String, Int>() // 上一帧各点数可见张数，算增量用（旧路径）

    /**
     * 🔴 12-03 新浮窗花色旁路账本（点数账本一字不动，本账只喂浮窗显示，不参与守恒/自愈/漏牌判断）。
     * key = 点数+花色字母（如 "5H" / "10S" / "xw" / "dw"）；value = 该具体花色牌已出现的张数。
     * 起手 27 张来自 HandScan.cardSuits 逐张花色；出牌来自 byRoiSuits（events playCards 同源）。
     * 浮窗每格剩余 = 总张数(2) − suitHand − suitSeen，与点数账本完全独立、互不影响。
     */
    private val suitHand = mutableMapOf<String, Int>()
    private val suitSeen = mutableMapOf<String, Int>()
    /** 🔴 12-12 用户令：浮窗数字格手动修正偏移（点一格 +1/−1）。
     *  独立第三本账，只叠加到 suitRemain 显示；suitHand/suitSeen 与点数账本一字不动。 */
    private val suitAdjust = mutableMapOf<String, Int>()
    /**
     * 🔴 v2.3.5 B：已打出但**没认出点数**的张数，按各列剩余容量分摊进 15 列。
     * 旧版把它挂在 unknownTotal 上「只扣总数不扣列」，正是 Σ15 与 remainTotal
     * 两套账裂开的口子。现在 15 列同源：remain(k) 也读它，Σ15 ≡ remainTotal()。
     */
    private val unattributed = mutableMapOf<String, Int>()
    /**
     * v2.3.5 B：每家「上一手已入账的牌点多重集」。
     * 旧版只要签名变化就把**整手 keys 重新 +1**，真机 seq131 `K,K,K` →
     * seq132 `K,K,K,K` 直接把同一手记了 6 张（真实只多 1 张），是 seen 虚高的主因。
     */
    private val lastBooked = Array(3) { mutableListOf<String>() }
    /** v2.3.5 B：牌局结束判定（三家余牌框全读不到 + 出牌区全空 持续 3 秒）。 */
    private var finished = false
    private var finishSince = 0L
    /** 🔴 B（11-13 用户拍板）：是否曾读到过任一有效余牌框值，防开局前误判结算。 */
    private var uiEverRead = false
    /** 🔴 C：结算时冻结的漏记张数，收口后状态行不再被「—待读」冲掉。 */
    private var finishGap = 0
    /** 🔴 B：丢首位补正累计次数，供 logcat / 离线复盘核验。 */
    private var seatFixCount = 0
    /** 🔴 C：最近一次「余牌框可读」时的真实 gap。结算画面余牌框全消失后仍要如实显示漏记数。 */
    private var lastKnownGap = 0
    private val history = mutableListOf<Op>()
    // v2.0 事件式记牌：每个 ROI 记住「上一手的牌点签名」，签名变化才算一手新牌。
    private val lastSig = mutableMapOf<Int, String>()
    // v2.1 按家分账：索引 0=我、1=对家、2=上家、3=下家；PLAY_ROIS[i] 对应座位 i+1。
    private val seatPlayed = IntArray(4)                 // 程序识别到的每家累计出牌张数

    /** 🔴 12-03 用户令「回滚不够扣＝有问题，下一帧继续扣」：onFrameEvents 每帧开头清零，
     *  某家整手 cap 回滚(booked<authNeed)时置该家 authNeed(>0)。状态机据此重开该家 pending，
     *  避免「认满清pending→回滚一笔不扣→pending 已丢→余牌框不再降→永久漏」的断链（f545 漏5张）。
     *  只读快照，不参与账本守恒。 */
    val rollbackNeed = IntArray(3) { -1 }
    private val seatUi = IntArray(4) { -1 }              // 游戏余牌框读数，-1 = **从未读到**（不参与校验）
    private val seatEventAt = LongArray(3)              // **每家独立**冷静期（旧版是全局，会吞牌）
    private val lastUiAtEvent = IntArray(3) { -1 }        // v2.2：上次入账时该家的余牌框值
    // v2.2 采样 1200ms，冷静期 900ms 几乎不生效却会误拦「两家连续出牌」，压到 400ms
    // 且对「空→非空边沿」与「余牌框下降」两类强证据直接放行。
    private val EVENT_COOLDOWN_MS = 400L
    /** v2.2 起手 27 张是否已扣除。 */
    private var handDeducted = false
    /**
     * v2.3.4 **已废止**：旧版分牌点不可靠时把 27 张挂在这里「只扣总数」，
     * 但 remain(k) 不读 handLump ⇒ 浮窗 15 列全程 8,8,…,2,2 不动，是假账
     * （用户 11-10 实测「我的 27 张根本没减」）。现在一律由 spreadEstimate()
     * 直接写进 hand[k]，本字段恒为 0，仅为兼容旧存档/旧读数保留。
     */
    private var handLump = 0
    /** v2.2 已确认出过、但牌点没认出来的张数（保证总数守恒，不瞎猜牌点）。 */
    private var unknownTotal = 0
    /** v2.3 起手牌竖列数与逢人配归并后的点数，只用于状态行/日志诊断。 */
    private var handColumnCount = 0
    private var wildMergedKey = ""
    /** 🔴 v2.3.2 逢人配追踪：我手里持有的逢人配数、三家已打出的逢人配数、各 ROI 当前一手已记入的基线（防同一手重复记）。 */
    private var wildsInHand = 0
    private var wildPlayed = 0
    private val wildBooked = IntArray(3)

    var mode: String = "hand"      // "hand" | "play"（手动模式用，自动记牌不依赖）
        set(value) { field = value; save() }
    var level: String = "2"
        set(value) { field = value; save() }
    /** 108=掼蛋（两副牌），54=斗地主。默认掼蛋 108 张。 */
    var deck: Int = Constants.DECK_GUANDAN
        set(value) { field = value; save() }

    private data class Op(val key: String, val mode: String, val delta: Int)

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences(Constants.PREFS, Context.MODE_PRIVATE)
        Constants.RANKS.forEach {
            hand[it.key] = 0; played[it.key] = 0; seen[it.key] = 0; lastVisible[it.key] = 0
        }
        load()
    }

    fun total(k: String) = Constants.totalFor(k, deck)
    fun hand(k: String) = hand[k] ?: 0
    fun played(k: String) = played[k] ?: 0
    fun unseen(k: String) = total(k) - hand(k) - played(k)
    fun handTotal() = Constants.RANKS.sumOf { hand(it.key) ?: 0 } + handLump
    fun playedTotal() = Constants.RANKS.sumOf { played(it.key) ?: 0 }
    fun unseenTotal() = deck - handTotal() - playedTotal()
    fun maxHand() = Constants.maxHand(deck)

    // ===== 自动记牌：整屏扫描 → seen 并集（只增不减） =====
    fun seen(k: String) = seen[k] ?: 0
    fun handDeducted() = handDeducted || handLump > 0
    /** v2.3.4：全估算（一张牌点都没认出）时状态行据实标注。 */
    fun handIsLump() = handEstimated >= Constants.HAND_PER_SEAT
    fun unknownTotal() = unknownTotal
    /**
     * 🔴 v2.3.4 **修复「27 张根本没减」**：把「未认出牌点的起手张数」按各点数
     * 剩余容量比例**直接写进 hand[k]**（最大余数法，Σ 严格 = n）。
     *
     * 旧版把余数挂在独立的 handLump 上，而 remain(k) 不含 handLump ⇒ 浮窗 15 列
     * 全程 8,8,…,2,2（合计 108）纹丝不动，状态行却写「起手✓总扣27」，是假账。
     * 现在两套账同源：Σhand(k) 恒等于 27，Σremain(k) 与 remainTotal() 开局严格 = 81，
     * 局末逐列 coerceAtLeast(0) 截断也同步，不再分裂。
     * 这是**按容量的估算分配**，不宣称哪张牌是什么点数；状态行标注「估N」。
     */
    private var handEstimated = 0
    private fun spreadEstimate(n: Int): Int {
        if (n <= 0) return 0
        val cap = Constants.RANKS.associate { it.key to (total(it.key) - hand(it.key)).coerceAtLeast(0) }
        val sumCap = cap.values.sum()
        if (sumCap <= 0) return 0
        val raw = Constants.RANKS.associate { it.key to n.toDouble() * (cap[it.key] ?: 0) / sumCap }
        val alloc = raw.mapValues { it.value.toInt() }.toMutableMap()
        var left = n - alloc.values.sum()
        for (r in Constants.RANKS.sortedByDescending { (raw[it.key] ?: 0.0) - (alloc[it.key] ?: 0) }) {
            if (left <= 0) break
            val k = r.key
            if ((alloc[k] ?: 0) < (cap[k] ?: 0)) { alloc[k] = (alloc[k] ?: 0) + 1; left-- }
        }
        if (left > 0) for (r in Constants.RANKS) {
            if (left <= 0) break
            val k = r.key
            if ((alloc[k] ?: 0) < (cap[k] ?: 0)) { alloc[k] = (alloc[k] ?: 0) + 1; left-- }
        }
        Constants.RANKS.forEach { hand[it.key] = hand(it.key) + (alloc[it.key] ?: 0) }
        return n - left
    }
    fun handEstimated() = handEstimated

    /**
     * v2.2 该点数「外面还剩几张」＝总数 − 我的起手 − 三家已见。
     * 用户定稿：起手 27 张必须首先从浮窗扣除；扣完后浮窗每个数字就是
     * **除我以外三家手里还剩的牌**，与游戏三家余牌框之和直接可比。
     */
    fun remain(k: String) =
        (total(k) - hand(k) - seen(k) - (unattributed[k] ?: 0)).coerceAtLeast(0)
    fun seenTotal() = Constants.RANKS.sumOf { seen(it.key) }
    fun unattributedTotal() = Constants.RANKS.sumOf { unattributed[it.key] ?: 0 }
    /**
     * 🔴 v2.3.5 B **两套账同源**：总数行直接取 15 列之和。
     *
     * 旧版 `deck - handTotal - seenTotal - unknownTotal` 与
     * `Σ max(0, total-hand-seen)` 是两套独立算式：真机 20261110_140638 里
     * `seen[k]` 的上限错用 total(k)（没减我起手的 hand(k)），某些点数累计
     * seen 超过「外面实有张数」后被 coerceAtLeast(0) 抬成 0 ⇒ Σ15 虚高，
     * 从 seq60 的 +1 一路裂到 seq140 的 **+8**，游戏早结束了浮窗还剩 12 张。
     * 现在 seen 受 `total-hand` 上限约束、未识别张数也写进 15 列，
     * 两者恒等，任何帧都不可能再裂开。
     */
    fun remainTotal() = Constants.RANKS.sumOf { remain(it.key) }

    // ============================================================
    // 🔴 12-03 花色旁路账本（只喂浮窗 15×5 显示，不参与点数账本任何守恒/自愈/漏牌判断）
    // ============================================================
    /** 某具体花色牌（如 "5H"）每副牌 1 张、两副共 2 张。王 key="xw"/"dw" 各 2 张。 */
    private fun suitTotal(k: String) = 2
    /** 该花色格还剩几张（浮窗显示真值，12-12 用户令：可为负数 -1/-2/-3）。
     *  🔴 不再 coerceAtLeast(0)：扣超了就如实显示负数，让识别错误在浮窗上暴露，
     *  绝不用 0 掩盖（否则用户不知道判错、发现不了 bug）。点数账本一字不动。 */
    fun suitRemain(k: String) =
        suitTotal(k) - (suitHand[k] ?: 0) - (suitSeen[k] ?: 0) + (suitAdjust[k] ?: 0)
    /** 🔴 12-12 用户令：手动修正某一花色格的剩余张数（+1/−1），只影响浮窗显示。
     *  绝不回写 suitHand/suitSeen/点数账本；重开一局 reset() 清零。 */
    fun adjustSuit(k: String, delta: Int) {
        suitAdjust[k] = (suitAdjust[k] ?: 0) + delta
        save()
    }
    /** 起手 27 张逐张花色串（点数+花色字母 / xw / dw）入账；只在扣牌成功那一刻调用一次。 */
    fun startSuitHand(cards: List<String>) {
        suitHand.clear(); suitSeen.clear()
        for (k in cards) suitHand[k] = (suitHand[k] ?: 0) + 1
        save()
    }
    /** 出牌一家的逐张花色串入账（与点数 onFrameEvents 同步调用，另路累加互不干扰）。 */
    fun addSuitSeen(cards: List<String>) {
        for (k in cards) suitSeen[k] = (suitSeen[k] ?: 0) + 1
    }
    fun suitHandReady() = suitHand.isNotEmpty()
    /** 点数 key + 花色字母 → 花色格 key；王=key 本身；花色未识别("?")→null（不猜）。 */
    private fun suitKeyOf(point: String, suit: String): String? {
        if (point == "xw" || point == "dw") return point
        if (suit == "S" || suit == "H" || suit == "C" || suit == "D") return point + suit
        return null
    }

    /**
     * 🔴🔴 C（11-13 用户定稿「账本只说真话，宁可显示⚠漏N也不造点数」）：**摊牌已永久停用**。
     *
     * 旧实现把「余牌框掉了 N 张却只认出 M 张」的 N−M 张按 15 列剩余容量比例均匀摊派，
     * 那些点数 100% 是猜的。真机 20261113_152906 实证：后续 60 张扣减里 46 张（76.7%）
     * 由本函数摊出，逐列全错；结算时 gap=0 是摊平出来的**假呼应**。
     * 现在三处调用全部改为「如实记漏」：差额留在 audit().gap，由状态行显示「⚠漏N张」。
     *
     * 本函数保留为 no-op 兜底：万一将来有人误加调用，也**绝不可能再造出点数**。
     */
    private fun spreadUnattributed(n: Int): Int {
        if (n > 0) Log.w("GdState", "拒绝摊牌：账本只记真识别牌（请求 $n 张）")
        return 0
    }

    fun isFinished() = finished
    /** 🔴 C：结算后如实展示的漏记张数（冻结值，不随结算画面「—待读」消失）。 */
    fun finishedGap() = finishGap
    /** 🔴 B：丢首位补正次数，0 = 本局余牌框全程未出现两位数裁切。 */
    fun seatFixCount() = seatFixCount
    /** 🔴 C：结算/余牌框读不到时仍可展示的最近一次真实漏记数。 */
    fun lastKnownGap() = lastKnownGap

    /**
     * v2.2 起手 27 张一次性扣除。
     * 由 FloatingService 在「开始」后开局头几帧对 SELF_HAND_ROI 扫描，多帧投票稳定后调用一次。
     * 少于 MIN_HAND_ACCEPT(20) 张视为没扫全，拒绝采纳（下帧继续重试），
     * 避免把半排手牌当成整手、把账本永久带歪。返回实际扣除张数，0 = 未采纳。
     */
    private const val MIN_HAND_ACCEPT = 20
    private const val MAX_HAND_ACCEPT = 27
    fun startHand(keys: List<String>): Int {
        if (handDeducted || keys.size !in MIN_HAND_ACCEPT..MAX_HAND_ACCEPT) return 0
        Constants.RANKS.forEach { hand[it.key] = 0 }
        var n = 0
        for (k in keys) {
            if (!hand.containsKey(k)) continue
            if (hand(k) >= total(k)) continue
            hand[k] = hand(k) + 1
            n++
        }
        if (n < MIN_HAND_ACCEPT) { Constants.RANKS.forEach { hand[it.key] = 0 }; return 0 }
        handDeducted = true
        handLump = 0
        save()
        Log.d("GdState", "起手扣除 $n 张（分牌点） keys=${keys.sorted()}")
        return n
    }

    /**
     * 🔴 v2.3 起手按「竖列模型」扣除（用户 2026-11-09 14:01 规则）。
     *
     * Recognizier.scanHandColumns 已保证：
     *   · 一个竖列＝同一点数，最多 16 列；
     *   · 逢人配（橙色红桃级牌）在大小王右侧、正常级牌左侧，其点数**强制归并到
     *     右侧级牌列**，与级牌列一起记到同一个 key，绝不单列、绝不记成大小王。
     * 这里做两件事（v2.3.4 最终模型）：
     *   ① 已认出点数的按牌点分账（每点不超过 total(k)）；
     *   ② 没认出点数的列 + 张数不足 27 的差额 → spreadEstimate() 按各点剩余容量
     *      比例**直接写进 hand[k]**，Σ 严格 = 27。绝不再挂 handLump（那样
     *      remain(k) 不读它，浮窗 15 列会一张不减）。
     */
    fun startHandColumns(scan: HandScan): Int {
        if (handDeducted() || !scan.ok) return 0
        // 🔴 v2.3.9 硬门槛：逐张 keys 必须**恰好 27 张**，差一张都不扣。
        // 旧版用 spreadEstimate(rest) 把差额按容量比例摊进 15 列，会摊出
        // 6,6,...,1,2 这种 Σ 虽=27 但每列全假的账（用户 11-11 真机「6666666612」）。
        // 现在认不清就保持 108、浮窗提示「⚠起手未识别·请重置」，继续逐帧重试。
        if (scan.keys.size != Constants.HAND_PER_SEAT) {
            Log.d("GdState", "起手拒绝：逐张 ${scan.keys.size} 张 ≠ 27，不摊牌")
            return 0
        }
        Constants.RANKS.forEach { hand[it.key] = 0 }
        var n = 0
        for (k in scan.keys) {
            if (!hand.containsKey(k) || hand(k) >= total(k)) {
                Constants.RANKS.forEach { hand[it.key] = 0 }
                Log.d("GdState", "起手拒绝：点数 $k 非法或超过上限，不摊牌")
                return 0
            }
            hand[k] = hand(k) + 1
            n++
        }
        if (n != Constants.HAND_PER_SEAT) {
            Constants.RANKS.forEach { hand[it.key] = 0 }
            return 0
        }
        handEstimated = 0
        handLump = 0
        handDeducted = true
        handColumnCount = scan.columns.size
        // 🔴 11-15 修复「起手逢人配在浮窗最下一行小字里没扣除」：
        // v4 白底网格识别器以前 HandColumn.wild 恒为 false ⇒ wildsInHand 恒 0，
        // 状态行「配 打0/剩2」永远不扣我起手拿到的配。现在 v4 用橙黄标签逐张
        // 统计出 wildCount，优先采用；旧链路没有该字段时退回 wild 列张数，不回退。
        wildsInHand = if (scan.wildCount > 0) scan.wildCount
                      else scan.columns.filter { it.wild }.sumOf { it.count }
        wildsInHand = wildsInHand.coerceIn(0, Constants.WILD_CARD_COUNT)
        wildMergedKey = scan.wildKey.ifEmpty {
            scan.columns.firstOrNull { it.wild }?.key ?: ""
        }
        save()
        Log.d("GdState", "起手扣除 $n 张（白底网格逐张 ${handColumnCount} 列，估算 0 " +
                "逢人配持${wildsInHand}张并入级牌${wildMergedKey.ifEmpty { "无" }}） keys=${scan.keys.sorted()}")
        return n
    }

    /** 状态行诊断：竖列数 / 逢人配归并到的级牌点数 / 旧版「仅扣总数」张数（v2.3.4 恒 0）。 */
    fun handColumns() = handColumnCount
    fun handWildKey() = wildMergedKey
    fun handLumpCount() = handLump
    /** 🔴 v2.3.2 逢人配追踪对外读数：我持有的逢人配数、三家已打出数、场上最多还能有数、还剩几张。 */
    fun wildsInHand() = wildsInHand
    fun wildPlayed() = wildPlayed
    fun wildMax() = (Constants.WILD_CARD_COUNT - wildsInHand).coerceAtLeast(0)
    fun wildOut() = (wildMax() - wildPlayed).coerceAtLeast(0)

    /**
     * 兜底：识别完全不可靠时，27 张仍按各点数容量比例**写进 hand[k]**，
     * 保证浮窗 15 列立刻从 108 减到 81（v2.3.4：绝不再做「只扣总数」的假账）。
     */
    fun startHandLump(): Int {
        if (handDeducted() || handLump > 0) return 0
        Constants.RANKS.forEach { hand[it.key] = 0 }
        val est = spreadEstimate(Constants.HAND_PER_SEAT)
        handEstimated = est
        handLump = 0
        handDeducted = true
        save()
        Log.d("GdState", "起手扣除 $est 张（全估算分摊到 15 列）")
        return est
    }

    /**
     * 每帧识别到的「当前可见张数」cur（点数->张数）。与上一帧比较：
     * 某点数当前可见比上一帧多 delta 张（有人出牌/发牌），则 seen 累加 delta；
     * 否则（牌消失或不变）seen 不变——实现「只增不减、不重复计」。
     * 返回是否有变化（便于日志）。
     */
    fun unionVisible(cur: Map<String, Int>): Boolean {
        var changed = false
        for (rd in Constants.RANKS) {
            val c = cur[rd.key] ?: 0
            val lv = lastVisible[rd.key] ?: 0
            val delta = c - lv
            if (delta > 0) {
                val ns = (seen[rd.key] ?: 0) + delta
                seen[rd.key] = ns.coerceAtMost(
                    (total(rd.key) - hand(rd.key) - (unattributed[rd.key] ?: 0)).coerceAtLeast(0))
                changed = true
            }
            lastVisible[rd.key] = c
        }
        return changed
    }

    /**
     * v2.1 按家事件式记牌。
     *
     * 修掉 v2.0 两个会「漏记/错记」的真 bug（用户反馈「每家剩余和已统计牌对不上」的根因）：
     *  ① 旧版用**全局** lastEventAt 冷静期：同一帧里两家同时出牌，只有第一家被记，
     *     第二家被跳过；且 lastSig 在跳过前就已更新 ⇒ 这一手**永久丢失**。
     *  ② 出牌区清空时必须把签名复位成空串，否则下一手出同样牌型（如又是 3 张 4）
     *     会被判「签名没变」而整手漏记。
     * 现在：每家独立冷静期；冷静期内**不更新签名**（下一帧继续重试）；空帧复位签名。
     */
    /**
     * v2.2 按家事件式记牌 —— 修掉 v2.1.6 实测的「识别 89 张、只入账 62 张」吞牌 bug。
     *
     * 旧逻辑只用「该 ROI 的牌点签名是否变化」判新一手，两种真实场景会整手丢失：
     *  ① 上一手牌没清走、下一手出同样牌型 ⇒ 签名相同被 skip；
     *  ② 两家同帧出牌 / 连续两帧各出一手 ⇒ 900ms 冷静期把第二家直接吞掉。
     * 现在引入**游戏余牌框剩余张数下降**作为权威触发：某家余牌框比上次入账时小 N，
     * 就一定是新出了一手（哪怕牌型完全相同），强制放行并按 N 补齐「没认出牌点」的差额。
     * 余牌框读不到时（黄框/框消失/结算）自动退回「空→非空边沿 + 签名变化」兜底。
     */
    /**
     * @param hold 2026-11-15 修复 C：某家处于「Δ 补扫窗口」且尚未结算时整家冻结。
     *   不冻结的话，本函数在 sig.isEmpty() 分支会把 lastUiAtEvent 推进到当前余牌框值，
     *   导致窗口内 Δ+1 帧真正认出牌时 uiDrop=0、被判「没有新的一手」而漏记。
     *   默认全 false ⇒ 所有既有调用行为完全不变。
     */
    fun onFrameEvents(
        byRoi: List<List<String>>, wildByRoi: List<Int> = emptyList(),
        hold: BooleanArray = BooleanArray(3),
        /** 🔴 11-18 末手强制记账：头游/二游整手补记时 ui 断流(-1) ⇒ uiDrop=0，
         *   旧签名又可能是残留值，导致本手被「签名未变/余牌框没降」守卫吞掉
         *   （084416 下家 AKQJ10 真实例子）。置 true 的家用作新一手强制入账，
         *   仍走下方 cap 上限保护，绝不虚扣。默认全 false ⇒ 既有调用行为完全不变。 */
        forceBook: BooleanArray = BooleanArray(3),
        /** 🔴 11-18 三带二漏记根治：状态机「整帧认满」提交时给出的**权威张数**（=need）。
         *  -1/0 = 本家本帧非状态机认满提交（原样走老逻辑，零行为变化）。
         *  >0   = 状态机已用「认满 need 张 && 余牌框==target」强门控确认这一手真实张数，
         *         落账层必须记满它，绝不再用时序不同步的 uiDrop 二次裁剪。 */
        bookNeed: IntArray = IntArray(3) { -1 },
        /** 🔴 12-03 花色旁路：与 byRoi 一一对应的逐张花色（S/H/C/D/xw/dw/?）。
         *  只喂浮窗 15×5 花色格显示；点数账本判断/写入一个字不改。默认空 ⇒ 零行为变化。 */
        suitsByRoi: List<List<String>> = emptyList()
    ): Boolean {
        if (finished) return false
        var changed = false
        val now = System.currentTimeMillis()
        for (q in 0..2) rollbackNeed[q] = -1   // 🔴 12-03 每帧清零回滚快照
        for (idx in 0..2) {
            if (hold.getOrElse(idx) { false }) continue
            val forced = forceBook.getOrElse(idx) { false }
            // 🔴 v2.3.9 守恒护栏：本次最多允许再扣「账本剩余 − 三家余牌框和」张。
            // 物理含义：外面实有的牌不可能比游戏显示的剩余更少；gap<=0 时一律拒绝再扣。
            // 每轮重算，因为上一轮刚记过账。
            val au = audit()
            val allowBook = if (au.ready) au.gap.coerceAtLeast(0) else Int.MAX_VALUE
            val keys = byRoi.getOrElse(idx) { emptyList() }
            // 🔴 12-03 花色旁路：与 keys 同序的逐张花色（仅在点数真正入账时同步扣花色格）
            val suits = suitsByRoi.getOrElse(idx) { emptyList() }
            val sig = keys.sorted().joinToString(",")
            // 🔴 状态机认满整帧提交的权威张数（>0 才生效）
            val authNeed = bookNeed.getOrElse(idx) { -1 }
            if (sig.isEmpty()) {
                // 出牌区被清空 → 解除上一手签名，允许下一手同牌型重新记一手
                if (lastSig[idx] != "") lastSig[idx] = ""
                lastBooked[idx].clear()
                wildBooked[idx] = 0
                // 🔴 C（11-13 用户定稿）：出牌区一张牌都没认到、余牌框确实下降 ⇒
                // 只如实记「漏 N 张」，绝不按容量摊点数；差额由 audit().gap 在状态行显示。
                // 基准 lastUiAtEvent 仍必须推进，否则下一帧会重复计算同一段跌幅。
                val ui = seatUi.getOrElse(idx + 1) { -1 }
                val last = lastUiAtEvent[idx]
                val uiDrop = if (ui in 0..Constants.HAND_PER_SEAT && last in 0..Constants.HAND_PER_SEAT && ui < last) last - ui else 0
                if (uiDrop > 0) {
                    Log.d("GdState", "未识别一手 roi=$idx uiDrop=$uiDrop 只记漏牌不摊点数")
                    lastUiAtEvent[idx] = ui
                    seatEventAt[idx] = now
                    // changed 保持 false：账本没有任何变化，绝不谎报「已记账」
                }
                continue
            }
            val prev = lastSig[idx] ?: ""
            val edge = prev.isEmpty()                       // 空→非空：最强的新一手证据
            val sigChanged = sig != prev
            val ui = seatUi.getOrElse(idx + 1) { -1 }
            val last = lastUiAtEvent[idx]
            val uiDrop = if (ui in 0..Constants.HAND_PER_SEAT && last in 0..Constants.HAND_PER_SEAT
                && ui < last) last - ui else 0             // 余牌框确实掉了 N 张
            // 🔴 v2.3.9 真机 20261112_150626 定稿：**余牌框没降 = 没有新的一手**。
            // 出牌区「旧牌重现 / 动画回摆 / 单帧识别抖动被判空后重新出现」会让
            // sig 空→非空(edge=true)，旧版据此把整手重记一遍；实测 12 次、多扣 16 张，
            // 正好等于末局 gap=-16。现在余牌框有效且未下降时只更新签名，绝不记账。
            // 离线整局回放：新规则 gap 全程恒 0（旧版末 -16），守恒护栏 0 次触发。
            // 🔴 11-18 fix：状态机「整帧认满」已提交(authNeed>0)时，牌先出、余牌框晚1帧
            //   未降属已知时序，绝不能在这里被 early-continue 吞掉——这正是三带二漏记根因。
            val uiValid = seatUi.getOrElse(idx + 1) { -1 } >= 0
            if (!forced && authNeed <= 0 && uiDrop <= 0 && uiValid) {
                lastSig[idx] = sig
                lastBooked[idx] = keys.toMutableList()
                // 不更新 lastUiAtEvent：后续余牌框真实下降仍会被完整捕获
                continue
            }
            if (!forced && authNeed <= 0 && !edge && !sigChanged && uiDrop <= 0) continue
            // 冷静期只约束「纯签名变化」这种弱证据；边沿与余牌框下降一律放行。
            if (!forced && authNeed <= 0 && !edge && uiDrop <= 0 && now - seatEventAt[idx] < EVENT_COOLDOWN_MS) continue

            // 🔴 v2.3.5 B：只有「空→非空边沿」或「余牌框确实下降」才是**新的一手**。
            // 旧版只要 sigChanged 就把整手 keys 重新 +1：真机 seq131 `K,K,K`(+3) →
            // seq132 `K,K,K,K`(+3)，真实只多出 1 张却记了 6 张。现在同一手内
            // 的签名抖动/牌逐张飞入只补「相对上一手的多重集增量」。
            // 🔴 11-18 forced（末手补记）一律当新一手，整手 keys 全入账。
            // 🔴 11-18 状态机「整帧认满」提交的权威一手：强制当新一手整手入账。
            //   authNeed>0 时牌面就是这一手全部张数（状态机已用余牌框 target 门控），
            //   绝不能再走「相对上一手的多重集增量」分支——那会把 33366 误当增量只记2张。
            val newHand = forced || authNeed > 0 || edge || uiDrop > 0
            val toBook = mutableListOf<String>()
            // 🔴 12-03 花色旁路：与 toBook 严格同序的逐张花色（点数入账才扣花色，回滚也回滚）
            val toBookSuit = mutableListOf<String>()
            if (newHand) {
                toBook.addAll(keys)
                for (j in keys.indices) toBookSuit.add(suits.getOrElse(j) { "?" })
            } else {
                val left = lastBooked[idx].groupingBy { it }.eachCount().toMutableMap()
                for (j in keys.indices) {
                    val k = keys[j]
                    val c = left[k] ?: 0
                    if (c > 0) left[k] = c - 1 else {
                        toBook.add(k)
                        toBookSuit.add(suits.getOrElse(j) { "?" })
                    }
                }
            }
            // 🔴 11-18 三带二漏记根治：状态机认满整帧(authNeed>0)时，toBook 就是该手
            //   权威张数（=状态机 need），绝不再用时序不同步的 uiDrop 二次裁剪。
            //   uiDrop 用的是「记账成功才推进」的 lastUiAtEvent，牌先出余牌框晚1帧时
            //   它偏小（真机 f296 认满5张只算2、f162 认满5张只算4），旧版据此 clear
            //   把多认的牌砍掉 ⇒ 三带二里三张同点只记两张。有 authNeed 就信它。
            //   🔴 allowBook 守恒护栏同理：它用「当前 gap」，而牌先出余牌框晚降时
            //   gap 暂时偏小甚至=0（f162 记账前 gap=0），会连同砍掉整手。状态机已用
            //   「认满 need 张 && 余牌框==target」确认此手真实存在，守恒天然成立，
            //   故 authNeed>0 时同样跳过 allowBook，仅保留上面的 authNeed 上限防多检。
            if (authNeed > 0) {
                if (toBook.size > authNeed) {
                    toBook.subList(authNeed, toBook.size).clear()
                    if (toBookSuit.size > authNeed) toBookSuit.subList(authNeed, toBookSuit.size).clear()
                }
            } else {
                if (uiDrop > 0 && toBook.size > uiDrop) {
                    toBook.subList(uiDrop, toBook.size).clear()
                    if (toBookSuit.size > uiDrop) toBookSuit.subList(uiDrop, toBookSuit.size).clear()
                }
                if (allowBook != Int.MAX_VALUE && toBook.size > allowBook) {
                    val ab = allowBook.coerceAtLeast(0)
                    toBook.subList(ab, toBook.size).clear()
                    if (toBookSuit.size > ab) toBookSuit.subList(ab, toBookSuit.size).clear()
                }
            }
            if (toBook.isEmpty()) {
                lastSig[idx] = sig
                lastBooked[idx] = keys.toMutableList()
                continue
            }
            var booked = 0
            // 🔴 11-29 f162 修复：记录扣牌前各点数 seen 快照，供 cap 吞牌时整手回滚。
            val startSeen = toBook.distinct().associateWith { seen[it] ?: 0 }
            // 🔴 12-03 花色旁路快照（回滚时同步恢复，绝不与点数账本脱节）
            val suitDelta = mutableListOf<String>()   // 本次实际扣过的花色格 key
            for (j in toBook.indices) {
                val k = toBook[j]
                val before = seen[k] ?: 0
                // 🔴 上限必须是「外面实有的张数」＝总数 − 我起手 − 已补的未识别张数。
                // 旧版用 total(k)，把我手里已有的牌也算成对手打过的，seen 超额后
                // remain(k) 被 coerceAtLeast(0) 抬成 0 ⇒ Σ15 虚高、两套账裂 +8。
                val cap = (total(k) - hand(k) - (unattributed[k] ?: 0)).coerceAtLeast(0)
                val after = (before + 1).coerceAtMost(cap)
                // 🔴 11-16：cap 拦截原本静默吞牌（085129 局 7→J 抢占 J 额度后，
                // f209 两张真 J 被无声丢弃，结算才以「⚠漏4张」暴露）。现在必须留日志。
                if (after <= before) {
                    Log.w("GdState", "cap拦截 roi=$idx key=$k before=$before cap=$cap " +
                            "total=${total(k)} hand=${hand(k)} unseen=${unattributed[k] ?: 0} " +
                            "⇒ 本张未入账（疑似错列或额度已满）")
                }
                if (after > before) {
                    seen[k] = after; booked++
                    // 🔴 12-03：点数真正入账 ⇒ 同步扣对应花色格（"?"未识别花色不猜、不入账）
                    val sk = suitKeyOf(k, toBookSuit.getOrElse(j) { "?" })
                    if (sk != null) { suitSeen[sk] = (suitSeen[sk] ?: 0) + 1; suitDelta.add(sk) }
                }
            }
            // 🔴 11-29 用户令（f162「6张只扣5张，少了应该不扣」）：状态机认满整帧
            //   (authNeed>0)时若 cap 拦截导致实际入账 booked < authNeed，则**整手回滚**：
            //   宁可漏记一手、账本不动，绝不记半手假账（破坏守恒/宁可不认不能认错）。
            //   回滚 seen 到入账前快照，且不推进 lastSig/lastBooked/lastUiAtEvent、
            //   不加 seatPlayed、changed 保持 false ⇒ 下一帧牌面还在可重新整帧认满。
            if (authNeed > 0 && booked < authNeed) {
                for ((k, v) in startSeen) seen[k] = v
                for (sk in suitDelta) suitSeen[sk] = (suitSeen[sk] ?: 0) - 1  // 花色同步回滚
                rollbackNeed[idx] = authNeed   // 🔴 12-03 告知状态机：本手没扣成，下一帧重开pending继续认
                Log.w("GdState", "★整手回滚 roi=$idx authNeed=$authNeed 实入$booked " +
                        "keys=$keys cap吞${authNeed - booked}张 ⇒ 本手不扣、账本不动、待重开pending")
                continue
            }
            // 🔴 C（11-13 用户定稿）：账本只说真话。
            // 这一手真实掉了 uiDrop 张、只认出 toBook.size 张 ⇒ 差额**留在 gap 里如实显示**，
            // 绝不按剩余容量摊进 15 列。摊出来的点数 100% 是猜的，会污染每一列。
            // authNeed>0（状态机认满整帧）时真实张数就是 authNeed，用它判漏更准。
            val trueDrop = if (authNeed > 0) authNeed else uiDrop
            if (trueDrop > toBook.size) {
                Log.d("GdState", "漏记 roi=$idx 本手${trueDrop}张 认出${toBook.size}张 漏${trueDrop - toBook.size}张")
            }
            seatPlayed[idx + 1] += toBook.size
            // 逢人配追踪：与「新一手」记账点同步累加，上限封顶防抖动重复记。
            val w = wildByRoi.getOrElse(idx) { 0 }
            if (edge || sigChanged) wildBooked[idx] = 0
            if (w > wildBooked[idx]) {
                wildPlayed = (wildPlayed + (w - wildBooked[idx])).coerceAtMost(wildMax())
                wildBooked[idx] = w
            }
            lastBooked[idx] = keys.toMutableList()
            lastSig[idx] = sig
            // 🔴 11-18 forced 末手：ui 断流(-1)或残留小值，绝不能写进基准，
            //   否则 f235 余牌框真归零时 uiDrop 被污染、可能重复记账。保留原基准。
            if (!forced) {
                // 🔴 11-18：authNeed>0 但余牌框断流(ui<0)时，写入 -1 会让后续 uiDrop
                //   永远算不出（last 不在 0..27）——与 forced 同理，保留原基准。
                if (authNeed <= 0 || ui in 0..Constants.HAND_PER_SEAT) lastUiAtEvent[idx] = ui
            }
            seatEventAt[idx] = now
            changed = true
            Log.d("GdState", "出牌事件 roi=$idx keys=$keys booked=$booked uiDrop=$uiDrop " +
                    "authNeed=$authNeed 该家已出=${seatPlayed[idx + 1]} " +
                    "seenTotal=${seenTotal()} 未识别=${unattributedTotal()}")
        }
        return changed
    }

    /**
     * 🔴 v2.3.5 B：每帧末尾判定「本局结束」并收口。
     *
     * 真机 20261110_140638：seq137 结算摊牌画面仍被当成一手新牌记了 11 张，
     * seq140 起 60 帧数字完全不动，`seen=77 Σ15=12 remainTotal=4` —— 用户看到的就是
     * 「游戏早结束了，浮窗还剩 12 张」。
     * 判据（三重防误杀）：三家余牌框**同时**读不到 + 三家出牌区全空 + 已记 ≥45 张，
     * 且**连续 3 秒**成立。符合即冻结记账，并把剩余张数按容量记为「未识别已出」
     * 写入 15 列 ⇒ 浮窗归零，状态行标「本局结束」。中途余牌框被短暂遮挡不会误触发。
     */
    fun noteFrameEnd(ui: IntArray, anyRoi: Boolean) {
        if (finished) return
        val blank = !anyRoi && ui.size >= 3 && ui[0] < 0 && ui[1] < 0 && ui[2] < 0
        // 🔴 C：旧判据 seenTotal()>=45 在「停摊牌」后几乎永远达不到（真机 20261113_152906
        // 全局只真认出 14 张），结算后账本会继续在大厅误记。补一条局末铁证：
        // 三家余牌框都曾有效且当前都 <=3 ⇒ 本局确已打完；中途动画遮挡不可能三家同时 <=3。
        val nearEnd = seenTotal() >= 45 ||
                (uiEverRead && handDeducted() && (1..3).all { seatUi[it] in 0..3 })
        if (blank && nearEnd) {
            val now = System.currentTimeMillis()
            if (finishSince == 0L) finishSince = now
            else if (now - finishSince >= 3000L) {
                // 🔴 C：收口只冻结记账，绝不把剩余张数摊成点数让浮窗「假归零」。
                // 漏记数冻结下来，状态行继续如实显示「⚠漏N张」。
                val a = audit()
                finishGap = if (a.ready) a.gap.coerceAtLeast(0) else remainTotal()
                finished = true
                Log.d("GdState", "本局结束：冻结记账，如实保留漏记 ${finishGap} 张，绝不摊牌归零")
            }
        } else finishSince = 0L
    }

    // ===== v2.1 每家剩余张数 ↔ 已统计牌 的逻辑呼应 =====

    /** 程序推算：某家剩余 = 27 − 该家累计已出。 */
    fun seatRemain(i: Int): Int =
        (Constants.HAND_PER_SEAT - seatPlayed.getOrElse(i) { 0 }).coerceAtLeast(0)

    /** 游戏余牌框读数；-1 = 从未读到（不参与校验）。 */
    fun seatUiRemain(i: Int): Int = seatUi.getOrElse(i) { -1 }

    /**
     * 三家余牌框读数（v[0]=对家 v[1]=上家 v[2]=下家）；-1 保留上次有效值，绝不当 0。
     *
     * v2.2 **合理性过滤**（离线回放 550 帧实证）：牌局中剩余张数只会单调不增，
     * 但真机读数会出现 `4→17→3`（对家 seq250）、`24→8→24`（下家 seq93）这类错读，
     * 旧版照单全收 ⇒ 守恒 gap 全程 −9~+21 乱跳，校验完全失效。
     * 现在：① 剩余不可能增加（新局由 reset 清零）；② 单次采样下降 >12 张判错读；
     * 拒绝后保留上次值，不参与校验。回放验证后对家轨迹变成干净的 27→…→4→3。
     */
    fun setUiRemain(v: IntArray) {
        for (k in 0..2) {
            var x = v.getOrElse(k) { -1 }
            if (x !in 0..Constants.HAND_PER_SEAT) continue
            uiEverRead = true
            val prev = seatUi[k + 1]
            if (prev < 0) {
                seatUi[k + 1] = x
                // 🔴 11-13 真机 20261113_145548 修复「三家一张不扣」死锁：
                // lastUiAtEvent 初值 -1，而 onFrameEvents 只在**记账成功**时才写它；
                // 余牌框可读时 uiValid=true、uiDrop 恒 0 ⇒ 第 388 行早退 ⇒ 永不记账 ⇒
                // 基准永不更新，形成死锁。首次读到有效余牌框就把基准种上。
                if (lastUiAtEvent[k] < 0) lastUiAtEvent[k] = x
                continue
            }
            // 🔴 B（11-13 用户拍板「先让余牌张数读数可信」）：两位数丢首位补正。
            // 对家余牌框 ROI 上下贴边裁切，实测 27→7、18→8、13→3、10→0、19→10；
            // 这类错读会把 uiDrop 与 gap 一起抬高，进而放行大额假账。
            // 判据：历史 >=10、本帧**非零**且 <=9、且降幅 >8（超出合法单手）。
            //   ⚠️ x=0 必须是「头游出完、余牌归零」，绝不参与丢首位补正——否则会把
            //      出完的 0 误修成 10/20，账本永不清零。0 由头游/结算事件或离线补正确认。
            // 只接受「补回 10/20 后降幅落在 0..8」的候选；补不回来就交回原有
            // 12 张护栏丢弃、保留旧值，**绝不硬凑**。
            // 纯读数层纠偏，不碰像素/亮度阈值/ROI ⇒ 零跨皮肤风险。
            if (prev >= 10 && x > 0 && x <= 9 && prev - x > 8) {
                var fixed = -1
                for (t in 2 downTo 1) {
                    val cand = x + 10 * t
                    if (cand <= Constants.HAND_PER_SEAT && cand <= prev && prev - cand in 0..8) {
                        fixed = cand
                        break
                    }
                }
                if (fixed >= 0) {
                    Log.d("GdSeat", "丢首位补正 座${k} ${prev}->${x} 修正为${fixed}")
                    x = fixed
                    seatFixCount++
                }
            }
            if (x > prev) {
                // 开局「未发牌 0 → 发牌 27」是正常跃迁，必须放行；
                // r3 回放实证：不加这个例外会把三家读数永久卡在 0，gap 爆到 46。
                // 🔴 同时重置记账基准：否则基准停在 0，之后 27→26 也算不出 uiDrop
                //（离线回放：只种基准不重置 ⇒ 全局仅记 2 张；重置后记 10 张）。
                if (prev <= 3 && x >= 20) {
                    seatUi[k + 1] = x
                    lastUiAtEvent[k] = x
                }
                continue                                   // 其余上升＝错读
            }
            if (prev - x > MAX_UI_DROP_PER_SAMPLE) continue    // 超大跳变＝错读
            seatUi[k + 1] = x
        }
    }
    private const val MAX_UI_DROP_PER_SAMPLE = 12

    /**
     * 🔴 12-03 假Δ回跳恢复（082454 f383/f384「漏5张」根因）：
     * 余牌框读到孤立低值（20）建立假 Δ=5 后，下一帧回升到真值 25。
     * setUiRemain 的单调门控（x>prev 拒绝）把 seatUi 卡在假值 20，
     * 于是 audit().gap = Σ点剩余 − ΣseatUi 恒挂 5，浮窗误报「⚠漏5张」数十帧
     * （f384~f433 共 50 帧），直到真出牌把余牌框降到 20 才碰巧归零。
     *
     * 本方法只做「读数层纠偏」：把 seatUi[k+1] 恢复到回升后的真值，
     * 让 gap 立即归零。护栏极严，调用方（FloatingService）必须已确认：
     *   ① 该家存在 pending（假 Δ 建立的缺口）；
     *   ② 回升值 == pending 基准(target+need)，即恰好回到假 Δ 前的值；
     *   ③ 回升幅度在 1..8（单手合法范围）。
     * 不满足任一条件一律不调用，故对真出牌/真实错读零影响。
     */
    fun restoreSeatUiAfterFakeDelta(k: Int, value: Int): Boolean {
        if (k !in 0..2) return false
        if (value !in 0..Constants.HAND_PER_SEAT) return false
        val prev = seatUi[k + 1]
        if (prev < 0 || value <= prev || value - prev > MAX_UI_DROP_PER_SAMPLE) return false
        seatUi[k + 1] = value
        lastUiAtEvent.set(k, value)
        Log.d("GdSeat", "假Δ回跳恢复 座${k} ${prev}->${value} ⇒ gap归零")
        return true
    }

    /**
     * 🔴 11-19 名次徽章/末手确认：游戏余牌框已被「二游」持久徽章取代（画面读数 -1），
     * 但 setUiRemain 对 -1 是「保留上次有效值」，会让守恒护栏误判 gap=0、拒记末手
     * （083651 f286 下家 AKQJ10 五张整手因此一直漏）。
     * 这里只把该家外部权威余牌压到 0；点数仍由 onFrameEvents 按认满整手入账，绝不摊牌。
     */
    fun forceSeatUiZero(idx: Int) {
        if (idx !in 0..2) return
        val k = idx + 1
        if (seatUi[k] > 0) {
            Log.d("GdSeat", "名次末手 seat=$idx 余牌框 ${seatUi[k]}->0")
            seatUi[k] = 0
        }
    }

    /** 三家游戏剩余合计；任一家读不到则返回 -1（表示无法校验）。 */
    fun uiRemainSum(): Int {
        var s = 0
        for (i in 1..3) {
            if (seatUi[i] < 0) return -1
            s += seatUi[i]
        }
        return s
    }

    /**
     * v2.2 守恒校验（起手 27 张扣除后公式变简单了）：
     *  gap = Σ各点数剩余 − Σ三家游戏剩余
     *  gap = 0 → 完全呼应；gap > 0 → 漏记 gap 张；gap < 0 → 多记 |gap| 张。
     *
     * 推导：Σ各点剩余 = 108 − 我起手27 − 三家已出(程序) − 未知；
     *       Σ三家游戏剩余 = 81 − 三家已出(真实)；
     *       记全时 108 − 27 − 真出 = 81 − 真出 ⇒ 差值恒为 0。
     * 旧版因为没扣起手，公式里硬减 27，一旦起手扣除就变成恒定 −27，必须同步改。
     */
    data class Audit(val ready: Boolean, val gap: Int, val uiSum: Int, val perSeat: IntArray)
    fun audit(): Audit {
        val sum = uiRemainSum()
        val per = IntArray(4)
        if (sum < 0) return Audit(false, 0, -1, per)
        for (i in 1..3) per[i] = seatRemain(i) - seatUi[i]   // >0 = 该家漏记
        val gap = remainTotal() - sum
        // 🔴 C：只有余牌框可读时的 gap 才是可信真值，记下来供结算画面「—待读」时继续展示，
        // 绝不因为暂时读不到就把「⚠漏N张」抹成「✓呼应」或干脆不显示。
        lastKnownGap = gap.coerceAtLeast(0)
        return Audit(true, gap, sum, per)
    }

    /** 切换玩法：牌数体系变了，必须清空本局重新记。 */
    fun switchDeck(d: Int) {
        if (d == deck) return
        deck = d
        reset()
    }

    /** 登记一次牌：m=hand/play，delta=+1/-1。返回是否成功（手动模式用）。 */
    fun record(k: String, m: String, delta: Int): Boolean {
        if (m == "hand") {
            val nh = hand(k) + delta
            if (nh < 0 || nh > total(k)) return false
            if (delta > 0 && handTotal() + delta > maxHand()) return false
            hand[k] = nh
        } else {
            val np = played(k) + delta
            if (np < 0 || np > total(k)) return false
            if (hand(k) + np > total(k)) return false
            played[k] = np
        }
        history.add(Op(k, m, delta))
        save()
        return true
    }

    fun undo() {
        val last = history.removeLastOrNull() ?: return
        if (last.mode == "hand") hand[last.key] = (hand(last.key) ?: 0) - last.delta
        else played[last.key] = (played(last.key) ?: 0) - last.delta
        save()
    }

    fun reset() {
        Constants.RANKS.forEach {
            hand[it.key] = 0; played[it.key] = 0; seen[it.key] = 0; lastVisible[it.key] = 0
        }
        suitHand.clear(); suitSeen.clear(); suitAdjust.clear()
        history.clear()
        lastSig.clear()
        handDeducted = false
        handLump = 0
        handEstimated = 0
        handColumnCount = 0
        wildMergedKey = ""
        wildsInHand = 0
        wildPlayed = 0
        for (i in 0..2) wildBooked[i] = 0
        unknownTotal = 0
        Constants.RANKS.forEach { unattributed[it.key] = 0 }
        for (i in 0..2) lastBooked[i].clear()
        finished = false
        finishSince = 0L
        uiEverRead = false
        finishGap = 0
        seatFixCount = 0
        lastKnownGap = 0
        for (i in 0..3) { seatPlayed[i] = 0; seatUi[i] = -1 }
        for (i in 0..2) { seatEventAt[i] = 0L; lastUiAtEvent[i] = -1 }
        save()
    }

    private fun save() {
        if (!::prefs.isInitialized) return
        try {
            val o = JSONObject()
            val h = JSONObject(); val p = JSONObject()
            Constants.RANKS.forEach { h.put(it.key, hand(it.key)); p.put(it.key, played(it.key)) }
            o.put("hand", h); o.put("played", p)
            // 花色旁路账本（只喂浮窗显示）
            val sh = JSONObject(); val ss = JSONObject(); val sa = JSONObject()
            suitHand.forEach { (k, v) -> sh.put(k, v) }
            suitSeen.forEach { (k, v) -> ss.put(k, v) }
            suitAdjust.forEach { (k, v) -> sa.put(k, v) }
            o.put("suitHand", sh); o.put("suitSeen", ss); o.put("suitAdjust", sa)
            o.put("mode", mode); o.put("level", level); o.put("deck", deck)
            prefs.edit().putString("cardstate", o.toString()).apply()
        } catch (_: Exception) { }
    }

    private fun load() {
        val s = prefs.getString("cardstate", null) ?: return
        try {
            val o = JSONObject(s)
            val h = o.getJSONObject("hand"); val p = o.getJSONObject("played")
            Constants.RANKS.forEach {
                hand[it.key] = h.optInt(it.key, 0)
                played[it.key] = p.optInt(it.key, 0)
            }
            suitHand.clear(); suitSeen.clear()
            o.optJSONObject("suitHand")?.let { j ->
                j.keys().forEach { k -> suitHand[k] = j.optInt(k, 0) }
            }
            o.optJSONObject("suitSeen")?.let { j ->
                j.keys().forEach { k -> suitSeen[k] = j.optInt(k, 0) }
            }
            suitAdjust.clear()
            o.optJSONObject("suitAdjust")?.let { j ->
                j.keys().forEach { k -> suitAdjust[k] = j.optInt(k, 0) }
            }
            mode = o.optString("mode", "hand")
            level = o.optString("level", "2")
            deck = o.optInt("deck", Constants.DECK_GUANDAN)
        } catch (_: Exception) { }
    }
}

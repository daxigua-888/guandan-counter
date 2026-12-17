package com.guandan.counter

import android.content.Context
import android.graphics.Rect

data class RankDef(val key: String, val label: String)

object Constants {
    const val PREFS = "guandan_prefs"
    const val CHANNEL_ID = "guandan_capture"
    const val NOTIF_ID = 1001

    const val EXTRA_RESULT_CODE = "result_code"
    const val EXTRA_RESULT_DATA = "result_data"

    const val KEY_ROI = "roi_rect"   // 存 "left,top,right,bottom"（屏幕实际像素）
    const val KEY_DECK = "deck_total"

    /**
     * 左上角「级牌」图标的相对屏幕范围（比例）。
     * 来自 1920x864 真机截图：整块图标 [97,105,190,175]，
     * 白底数字牌 [142,110,189,172]，数字本体 [147,113,167,145]。
     * 结构是「蓝色竖排级牌 | 白底黑字数字牌」，自动读级牌只取右半白牌。
     */
    val GRADE_ROI = floatArrayOf(0.045f, 0.10f, 0.11f, 0.22f)

    /** 逢人配（红桃级牌）在游戏里是橙黄色，UI 高亮统一用这个色。 */
    val WILD_ORANGE = 0xFFFF8C1A.toInt()

    /** 两副牌 108 张：腾讯斗地主 App 的掼蛋玩法（级牌/逢人配/四人各 27 张） */
    const val DECK_GUANDAN = 108
    /** 一副牌 54 张：经典斗地主（地主 20 张、农民各 17 张、底牌 3 张） */
    const val DECK_DDZ = 54

    /**
     * 悬浮窗停靠框（屏幕比例 [left, top, right, bottom]，基准横屏 1920×864）。
     *
     * v1.2 曾用用户手画红框 [287,2,1118,132] → [0.1495,0.0023,0.5823,0.1528]，
     * 即顶部正中央（左15%→右58%）。但掼蛋「对家/上家」的剩余牌数恰恰显示在
     * 顶部中央那条信息条里，锁进该框就会盖住它（用户 2026-11-07 15:51 反馈）。
     *
     * v1.3 改为**左上角、贴左锚定**：左 12%→右 41%（约 29% 屏宽），清掉正中央对手
     * 剩牌数；同时仍避开左上角「级牌」图标（约 5%–10%）。出牌区/手牌区在下方，不碰。
     * 浮窗的 x/y/宽/高全部由这个框换算，严禁超出；用户也可在浮窗里拖动、点「复位」回此框。
     */
    // 左上角紧凑面板（横屏 2400×1080 基准）：左 12%→右 38%、y 0.2%~9.2%。
    // v2.1.1 **再次收窄压扁**（原 [0.12,0.010,0.42,0.128]）：用户 11:45 反馈「浮窗压对家牌了」。
    // 实测（2400×1080 真机牌局叠框）：对家出牌 ROI 左端 0.395、顶端 0.140，出满 8 张时
    // 牌块左端外推到 x≈0.414；旧框右端 0.42、底端 0.128 与之几乎相贴，实机牌位稍上移
    // 或有窗口阴影就压住对家牌。新框四向留净空：
    //   右 0.38 < 0.395（36px）、底 0.092 < 0.140（52px）、左 0.12 > 级牌图标右端 0.11、
    //   也远小于对家余牌框 x=1400/2400=0.583 与队友信息条左端≈0.44。
    // 15 个牌点列**完全等宽**（「10」不再占双单元），字号按列宽自适应、牌点与张数同字号。
    //
    // v2.1.4（2026-11-09 09:20）**只加高、不向左右扩**：用户反馈「字体太小，看不见」。
    // 真机实测旧浮窗为 624×97 px，牌点/张数仅 28px、状态行 11px；字号被 97px 框高与
    // 34px 列宽双重卡死。改动：bottom 0.092 → 0.125（框高 97 → 135px，y 2~135），
    //   · 左/右边界比例一个像素都不动、宽度仍 624px（对家头像 x≈0.44 起、对家剩余
    //     余牌框 x=0.583、对家出牌 ROI 左端 0.395 全部保持原净空），只向下加高 38px；
    //   · 底 137px 距对家出牌 ROI 顶 151px 尚有 14px，距上家出牌 ROI 顶 324px 有 187px；
    //   · 浮窗下方 y 100~300 在真机截图里是纯绿色桌面空白，加高 38px 不遮任何牌或信息。
    // 配合 FloatingService 的粗体 + 宽字符横向自适应，字号 28 → 46px、状态行 11 → 20px、按钮 21 → 32px。
    // 🔴 v2.6.0（2026-11-20 08:5x）用户要求：浮窗移到**右上角**——「储豆罐/托管/规则/更多」
    // 那排顶部图标下方、下家（右侧玩家）头像上方的空白桌面区。形式照抄游戏自带记牌器。
    //   · 顶 0.08 > 顶部图标底约 0.07，不遮图标；
    //   · 右 0.97 留净空，左 0.72；两行8列卡牌。
    // 🔴 v2.6.1（2026-11-21 13:5x）用户选「右侧加高到极限」：真机原生记牌器在左上角，
    //   格子近正方(55×53)、字形高30px；我方右侧框原先底0.255(=189px高)把字挤小且溢出。
    //   现加高到 0.295（下家出牌 ROI 顶 0.300 留 0.005 安全边距，不遮出牌），
    //   h≈232px，两行8列格子由 64×75 变为 64×98，字号可放到 38px 且不再溢出。
    // 🔴 v2.6.2（2026-11-22 11:1x）用户「减少列宽、把字体也减小」：右边界 0.97→0.92，
    //   boxW 600→480px（列宽约64→50px，缩约20%），高度 0.295 不变。浮窗更紧凑、少遮牌。
    // 🔴 12-03 新浮窗 15列×5行：与桌面位置预览一致（1810,26)-(2330,262)=520×236，
    //    底边 262 < 下家出牌区上沿 324，留 62px 不遮挡。旧框 0.72/0.08/0.92/0.295。
    // 🔴 12-04 用户令「浮窗扩大40-50%，不压下家出牌区」：宽 520→754px(+45%)、高 236→288px(+22%)。
    //    字号被列宽卡住(unitW×0.86=24.7 < rowH×0.78)，扩宽后 unitW 28.7→42.7 ⇒ 字号 24.7→36.8px(+49%)。
    //    · 左边 1810→1576px，仍 > 对家余牌框右端 1472（+104px 净空），> 对家出牌区右端 1452；
    //    · 右边 2330 不动，底边 262→314px，仍 < 下家出牌区上沿 324（+10px 净空），不遮牌；
    //    · 高度只 +22% 而非 +45%：若同比例放大底边会到 368 > 324 压下家出牌区，故靠扩宽放大字号。
    val OVERLAY_BOX = floatArrayOf(0.6567f, 0.0241f, 0.9708f, 0.2907f)

    /**
     * 三家出牌区 ROI（归一化 [left, top, right, bottom]，相对横屏帧 width×height）。
     * 2026-11-08 两张真机截图白牌连通域实测（1080×486 / 1920×864 同为 20:9）：
     *   对家  7 张   x[0.4231,0.5759] y[0.1667,0.2922]
     *   上家  5 张10 x[0.1648,0.2815] y[0.3230,0.4506]  （此前误记为 4 张，已更正）
     *   下家  5 张   x[0.7135,0.8276] y[0.3252,0.4468]
     * 叠放步长模型（1080 宽基准）：首张 48px、每多一张 +19.5px
     *   ⇒ 5 张=126px、7 张=165px、新图 5 张 219px(1920宽→折 123px)，三者互证；
     *   ⇒ **8 张 = 184.5px = 0.171W**。三家锚点居中：0.4995 / 0.2232 / 0.7705。
     * 下面三个框＝按 8 张左右外推 + 余量，任一家出满 8 张也装得下；三框两两不重叠。
     * 自家出牌区（中央）见 SELF_PLAY_ROI，**待用、不参与扫描**。
     */
    val PLAY_ROIS = listOf(
        floatArrayOf(0.395f, 0.140f, 0.605f, 0.310f), // 对家（顶部中央）
        floatArrayOf(0.120f, 0.300f, 0.330f, 0.475f), // 上家（左中部）
        floatArrayOf(0.665f, 0.300f, 0.875f, 0.475f)  // 下家（右中部）
    )

    /**
     * 我自己的出牌区（屏幕中央）——**待用，故意不加入 PLAY_ROIS**。
     * 实测 4 张 3：x[0.4453,0.5531] y[0.4421,0.5764]（1920×864 图），锚点 x≈0.5 居中；
     * 按同一 8 张模型左右外推 → x[0.4145,0.5855]，加余量得下面框。
     * 待用原因：用户拟采用「开局一次性扣除起手 27 张」方案，记的是**对手剩余**
     *   R(p) = 8 − 起手(p) − 三家已出(p)，自己出牌不影响 R(p)，故不必扫自家出牌区。
     * 若该方案不采用，把本框 append 到 PLAY_ROIS 即可回退成「四区全扫」。
     */
    val SELF_PLAY_ROI = floatArrayOf(0.395f, 0.420f, 0.605f, 0.600f)

    /**
     * v2.3.3 **我自己的起手 27 张手牌区**（归一化，横屏帧）。
     * 用户 2026-11-09 定稿：「开始时我的 27 张牌必须首先扣除」。
     *
     * 真机实测（掼蛋会话 20261109_103333，历史 1200 缩略帧；现值已按 2400 基准换算）：
     *   · 开局发牌后手牌铺成「左右成列、每列上下叠同点数」的规整阵（约 13~16 列），
     *     角标三行 y≈0.63H / 0.70H / 0.77H；
     *   · 出牌过程中手牌退化为单排扇形横展，角标 y≈0.70~0.84H，偶有选中的牌上浮到 0.58H；
     *   · 用户给的定稿截图（1920×864）里下排角标到 0.82H、逢人配竖标到 0.87H。
     *
     * 🔴 v2.3.6（2026-11-10 真机 20261110_162508 实证改宽，**勿再改回 0.13/0.87**）：
     *   该局 f00032 只是**发牌平铺动画的过渡帧**（27 张一字排开、按点数降序），
     *   f00040 起才收拢成用户定稿的「同点数摞成一列」稳定形态（用户从不用一键理牌）。
     *   白牌面实测 x[106,2290] / 2400 = **4.4% ~ 95.4%**；旧框 x=156~1044
     *   左右各切掉约 100px，恰好把最左 **3 张 JOKER 王 + 1 张橙黄逢人配** 全切掉
     *   ⇒ 该局起手扣除向量里 xw=0/dw=0（王全漏），27 张中 22 张摊错列。
     *   改 [0.035,0.55,0.965,0.90] 后两种形态都包得住：
     *   · 理牌后竖列阵（20261110_140638）手牌 x≈0.18~0.82，仍在框内；
     *   · 左下角圆形头像 y≈0.889H 虽落入 x 范围，但中心 y>0.86H 会被
     *     HAND_GLYPH_Y_MAX 滤掉；底部「理牌/聊天」按钮 y>0.90H 在框外；
     *   · 三家出牌 ROI 最高只到 y=0.475，互不重叠；左上「级牌」面板 y=0.10~0.22H 不在框内。
     * 手牌角标与三家出牌区复用同一套识别链路（findGlyphBlocks + 模板匹配）。
     */
    val SELF_HAND_ROI = floatArrayOf(0.035f, 0.55f, 0.965f, 0.90f)

    /**
     * 🔴 v2.3 起手牌「竖列模型」—— 用户 2026-11-09 14:01 定稿，真机 gd_v12_preview 实证。
     *
     * 理牌后我自己的 27 张手牌按 x 排成一排竖列，**一个竖列肯定是相同点数的牌**：
     * 每列上下叠几张，每张只露出左上角一个点数角标（列内可能有 1~8 张）。
     * 列数最多 **16**，从左到右的固定构成：
     *   ① 大小王：大王列、小王列（最多 2 列，排在**最左**）
     *   ② 逢人配＝红桃级牌（橙黄色角标，最多 1 列、两副牌共 2 张）
     *   ③ 正常级牌＝当前级牌点数的其余花色（1 列）
     *   ④ 其余 12 个普通点数（13 个普通点数减去级牌点数，按点数降序 A K Q J 10 9 8 …）
     *   ⇒ 2 + 1 + 1 + 12 = **16 列**。
     *
     * 🔴 位置铁律：逢人配永远在【正常级牌的左侧】、【大小王的右侧】。
     *    本图无王 ⇒ 逢人配列就是最左列；有王时王列必在它左边。
     * 🔴 统计铁律（用户「别统计错了」）：逢人配虽然单独成一列、是万能牌，
     *    但它的**点数就是当前级牌点数**，必须并入浮窗「级牌」那一列扣除：
     *    既不新开第 16 个浮窗列，也绝不能记成大小王。浮窗恒为 15 列。
     *    实现上不依赖 CardState.level（默认 2 可能与真局不符），而是取
     *    **紧邻右侧的正常级牌列点数**作为逢人配列的点数，双列合并计账。
     *
     * 真机 1920×864 截图量测（output/gd_hand_columns_probe.py）：
     *   · 角标点数 y≈583 / 643（0.675H / 0.744H），上浮选中牌 y≈523（0.605H）；
     *   · 牌面中央大花色 y≈722（0.836H）——旧版把它当点数块，正是
     *     「39 个连通块混着点数字符与花色图标、分牌点不可靠」的根因；
     *     按 y 分层即可彻底滤掉（见 HAND_GLYPH_Y_MAX）。
     *   · 列中心间距≈0.052W，列内角标 x 抖动<0.02W ⇒ 聚类阈值 0.026W；
     *   · 逢人配角标橙黄像素占比 0.31，其余各列 0.00 ⇒ 橙色阈值 0.20 可靠。
     */
    const val HAND_MAX_COLUMNS = 16
    const val HAND_COL_GAP_RATIO = 0.026f
    /**
     * 只认「牌左上角角标」这一条 y 带，滤掉牌面中央大花色与底部 UI。
     * v2.3.3 放宽：实测手牌角标贯穿 y≈0.58H（上浮选中牌）~0.84H（下排角标），
     * 旧值 0.57~0.78 把下排与弹出牌整片切掉，是「27 张识别为 0」的死因之一。
     * 现取 0.55~0.86，覆盖所有手牌形态；底部「理牌/聊天」按钮条在 0.90H+，绝不落入。
     */
    const val HAND_GLYPH_Y_MIN = 0.55f
    const val HAND_GLYPH_Y_MAX = 0.86f
    /**
     * 角标内橙黄像素占比 >= 此值判逢人配（红桃级牌）。
     * v2.3.5：旧值 0.20 是按 1920×864 原图标定的；真机录屏缩到 2400×1080 后
     * 逢人配角标实测 0.297，但普通牌角标也被插值染出 0.067~0.112 的浅橙，
     * 更关键的是旧 dark 掩膜根本不认橙黄 ⇒ 最左逢人配列整列漏检、orange 全 0.000。
     * 现在掩膜已认橙黄，阈值降到 0.08 只作辅助（主判据是「最左 + 右邻同点数」位置先验）。
     */
    const val WILD_ORANGE_MIN = 0.08f
    /** 两副牌：每个点数 8 张，其中红桃级牌(逢人配) 2 张、正常级牌 6 张；大小王各 2 张。 */
    const val WILD_CARD_COUNT = 2

    /** 起手手牌区 → 帧像素 Rect。 */
    fun handRoiPx(W: Int, H: Int): Rect = Rect(
        (SELF_HAND_ROI[0] * W).toInt(), (SELF_HAND_ROI[1] * H).toInt(),
        (SELF_HAND_ROI[2] * W).toInt(), (SELF_HAND_ROI[3] * H).toInt()
    )

    /** 把归一化出牌区转成帧像素 Rect 列表（横屏）。 */
    fun playRoisPx(W: Int, H: Int): List<Rect> =
        PLAY_ROIS.map { r ->
            Rect((r[0] * W).toInt(), (r[1] * H).toInt(), (r[2] * W).toInt(), (r[3] * H).toInt())
        }

    /** 掼蛋四人各 27 张（两副牌 108 张平分）。 */
    const val HAND_PER_SEAT = 27

    /**
     * 三家「剩余张数」余牌框 ROI（**像素坐标，基准横屏 2400×1080**，与 PLAY_ROIS 同序：
     * [0]=对家、[1]=上家、[2]=下家）。
     *
     * 2026-11-08 用 22 张真机 2400×1080 截图裁切核对：余牌框是蓝底米白字小方块，
     * 字体统一、位置固定；数字为 0~27 的 1~2 位数。收紧到只含余牌框，避免卷入头像蓝圈。
     *  对家 (1400,42)-(1472,108)   上家 (310,386)-(372,456)   下家 (2014,386)-(2078,456)
     * 离线端到端验证：22 张图三家读数全部落在 0~27 且符合牌局递减逻辑，
     * 少数被「头游/游」图标或旧浮窗遮挡的帧返回 -1（读不到），安全降级不参与校验。
     */
    val SEAT_REMAIN_ROIS = listOf(
        floatArrayOf(1400f / 2400f, 42f / 1080f, 1472f / 2400f, 108f / 1080f),   // 对家
        floatArrayOf(310f / 2400f, 386f / 1080f, 372f / 2400f, 456f / 1080f),    // 上家
        floatArrayOf(2014f / 2400f, 386f / 1080f, 2078f / 2400f, 456f / 1080f)   // 下家
    )

    /** 把基准 2400×1080 的余牌框像素坐标按当前帧尺寸等比换算。 */
    fun seatRemainRoisPx(W: Int, H: Int): List<Rect> {
        val sx = W / 2400f
        val sy = H / 1080f
        return SEAT_REMAIN_ROIS.map { r ->
            Rect((r[0] * 2400f * sx).toInt(), (r[1] * 1080f * sy).toInt(),
                (r[2] * 2400f * sx).toInt(), (r[3] * 1080f * sy).toInt())
        }
    }

    // ===== 出牌区三家统一几何（**2400×1080 唯一基准**，2026-11-14 由原 1200 基准整体 ×2 等价换算）=====
    // 运行时 sx=W/2400、sy=H/1080（实机恒为 1.0）；实际像素与原 1200×2.0 完全一致。
    // 三家牌条由同一公式 W=44(Δ+1)、格宽 44、锚点相对左缘 +16 描述，
    // 差别只在锚点——上家左缘钉死、下家右缘钉死、对家以中心 x=1192 严格居中双向对称展开。
    const val PLAY_REF_W = 2400f
    /** 出牌区专用模板 key 前缀；Recognizer.scanFrame 据此识别并映射回 rank。 */
    const val PLAY_TPL_PREFIX = "RP_"
    const val PLAY_TPL_DIR = "play_tpl_s0"  // 11-27 出牌区主识别=13点数+4花色 RGBA 模板(Play13Recognizer)；S0/S12 仅作回退
    const val PLAY_REF_H = 1080f
    const val ANCHOR_CENTER = 0
    const val ANCHOR_LEFT = 1
    const val ANCHOR_RIGHT = 2
    data class PlayGeom(
        val gyTop: Int,   // 格图角标带顶（2400×1080 基准 y）
        val gyH: Int,     // 格图高度（约 88）
        val anchor: Int,
        val a: Float,     // 锚点 x（对家=中心, 上家=左缘, 下家=右缘）
        val step: Float,  // 相邻格中心点间距
        val cellW: Float  // 单格宽
    )
    val PLAY_GEOM = listOf(
        // 0 对家：顶部中央，居中双向展开（数值为 1200 基准 ×2，实际像素不变）。
        //   a=1192 时 cell 中心 = 1192 - 22Δ + 44(k-1)，对家空窗率 0/27。
        // 🔴 2026-11-15 对家 100% 攻关：gyTop 180→190、gyH 88→100。
        //   白牌区实际 y=200..323、点数字符 y=211..262；原 180/88 的 topH=44
        //   只截到 y180..224，把字符上半截断且带入绿桌布 ⇒ 与模板不同源。
        //   190/100 的 topH=50 覆盖 y190..240，配合对家专属真机模板 7 手 18/18。
        // 🔴 2026-11-21 切格根治（用户洞察"对家从中间往两边排列"）：真实格间距=43px
        //   不是 44px。原左端基准 L=a-44(Δ+1)/2 + step44*(k-1) 逐格右漂，首格混绿边、
        //   末格偏移。改为中心锚定 mid=a-44（与Δ无关的中间格左缘），第k格=mid+43*(k-(Δ+1)/2)。
        //   真机 f45 4444 / f117 KKKK 原各漏第4张；全量A/B增益129格 vs 回退9格(经核均假象)，
        //   整手认满 39.9%→57.3%。详见 jvm_check/s0_center43_ab_20261121.txt。
        PlayGeom(190, 100, ANCHOR_CENTER, 1192f, 43f, 44f),
        PlayGeom(368, 68, ANCHOR_LEFT, 404f, 43.2f, 44f),   // 1 上家：左中部，左缘钉死
        // 🔴 2026-11-21 下家 step 44→43（真机实测格间距）：右缘钉死 L=a-cw(Δ+1) 用 cw=44 不变，
        //   逐格 +step 累加改 43 ⇒ 第一格不动、越往左误差越小。全量A/B增益93格 vs 回退5格
        //   (5处均为"10"双字符左移2px切掉"1"致拒识，属少认非认错、下帧可兜底)，改变=0；
        //   整手认满 56.9%→66.9%。详见 jvm_check/s2_center43_ab2_20261121.txt。
        PlayGeom(368, 68, ANCHOR_RIGHT, 1982f, 43f, 44f)    // 2 下家：右中部，右缘钉死
    )

    /** 第 seat 家、本手 Δ 张、第 k 张(1..Δ) 的格图左缘 x（帧像素）。 */
    fun playCellX0(seat: Int, delta: Int, k: Int, sx: Float): Float {
        val g = PLAY_GEOM[seat]
        val a = g.a * sx
        val step = g.step * sx
        val cw = g.cellW * sx
        // 🔴 2026-11-21 对家(ANCHOR_CENTER)改为中心锚定：对家出牌"从中间往两边排列"。
        //   中间格左缘 mid = a - cw = 1148（2400基准），与张数 Δ 无关，故整体不随Δ漂移；
        //   第k格 = mid + step*(k-(Δ+1)/2)，step=43（真机实测间距）。
        //   上/下家仍用各自左缘/右缘钉死的原逻辑，不动。
        if (g.anchor == ANCHOR_CENTER) {
            val mid = a - cw
            return mid + step * (k - (delta + 1) / 2f)
        }
        val L = when (g.anchor) {
            ANCHOR_LEFT -> a
            else -> a - cw * (delta + 1)  // ANCHOR_RIGHT
        }
        return L + step * (k - 1)
    }

    /**
     * 牌点显示顺序：按用户要求「2 3 4 5 6 7 8 9 10 J Q K A」，末尾补大小王。
     * 只影响 UI 排列与模板采集顺序，CardState 一律按 key 存取，改序不影响计数。
     */
    val RANKS: List<RankDef> = listOf(
        RankDef("2", "2"), RankDef("3", "3"), RankDef("4", "4"),
        RankDef("5", "5"), RankDef("6", "6"), RankDef("7", "7"),
        RankDef("8", "8"), RankDef("9", "9"), RankDef("10", "10"),
        RankDef("J", "J"), RankDef("Q", "Q"), RankDef("K", "K"),
        RankDef("A", "A"), RankDef("xw", "小"), RankDef("dw", "大")
    )

    /** 掼蛋升级顺序：打 2 起步，逐级升到 A。 */
    val LEVELS = listOf("2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K", "A")

    /** 🔴 12-03 新浮窗 15列×5行：4 花色 × 13 点数 = 52 格，每格两副牌各 2 张；王单列。 */
    val SUITS = listOf("S", "H", "C", "D")
    val SUIT_LABEL = mapOf("S" to "♠", "H" to "♥", "C" to "♣", "D" to "♦")
    /** 52 花色格 key（点数+花色字母，如 "5H"），供浮窗逐格查询剩余。 */
    val SUIT_KEYS: List<String> = LEVELS.flatMap { p -> SUITS.map { s -> p + s } }

    fun def(key: String): RankDef = RANKS.first { it.key == key }

    /** 某点数在该玩法下总共有几张。 */
    fun totalFor(key: String, deck: Int): Int =
        if (key == "xw" || key == "dw") {
            if (deck == DECK_GUANDAN) 2 else 1
        } else {
            if (deck == DECK_GUANDAN) 8 else 4
        }

    /** 我的手牌上限：掼蛋 27、斗地主 20（地主）。 */
    fun maxHand(deck: Int) = if (deck == DECK_GUANDAN) 27 else 20
    fun deckName(deck: Int) = if (deck == DECK_GUANDAN) "掼蛋108" else "斗地主54"

    fun getDeck(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_DECK, DECK_GUANDAN)

    fun setDeck(ctx: Context, deck: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_DECK, deck).apply()
    }

    // ROI 存取（屏幕像素 Rect）
    fun getRoi(ctx: Context): Rect? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ROI, null) ?: return null
        val p = s.split(",").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return null
        return Rect(p[0], p[1], p[2], p[3])
    }

    fun setRoi(ctx: Context, r: Rect) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ROI, "${r.left},${r.top},${r.right},${r.bottom}").apply()
    }

    /** 按当前屏幕尺寸算出左上角级牌图标区域。 */
    fun gradeRoi(screenW: Int, screenH: Int): Rect = Rect(
        (screenW * GRADE_ROI[0]).toInt(),
        (screenH * GRADE_ROI[1]).toInt(),
        (screenW * GRADE_ROI[2]).toInt(),
        (screenH * GRADE_ROI[3]).toInt()
    )
}

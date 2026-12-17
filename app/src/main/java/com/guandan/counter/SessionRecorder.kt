package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v2.1.5 **全程记录器**：把用户打一整把牌的过程完整留档，事后离线复盘，专治「漏记」。
 *
 * 设计取舍（用户要求零干涉、最多一个按钮）：
 *  - 🔴 v2.4.2：**默认不记录**。服务拿到录屏授权只摆浮窗；只有用户点浮窗「开始」才
 *    start() 开档并启抓屏循环，点「结束」stop() 收档。每局一个目录，绝不覆盖上一局。
 *  - 每帧存**一张全屏帧**（2400×1080 原始帧）+ **一行完整明细 TSV**；
 *    🔴 11-30 用户令「都存 jpg」：全帧一律 **JPEG q72**（约 200~300KB）。起因：扣牌帧
 *    PNG 无损编码是单帧耗时大头(PC 316ms/手机更慢)，把帧间隔撑到 ~1500ms 抓漏牌。
 *    jpg 判据电脑上照样能跑（180740 f339 四格逐格比值实测），且每帧识别真值另由
 *    events.tsv 新列 **cellDiag**（逐格诊断，真机原始）结构化落盘，不依赖 jpg 重跑。
 *    🔴 11-27：检测到新一手牌时，另存三家出牌 ROI 的**原尺寸裁图 PNG 100 无损**
 *    （裁图小、编码快，判据核对留无损底，不受全帧 jpg 分流影响）。
 *  - 分阶段帧率（v2.3.4d）：起手 27 张未扣完时 250ms 一帧，扣完回到 1.2 秒一帧；
 *    一把 5 分钟常态约 250 帧 ≈ 15MB，开局加密只多约 1MB，手机完全放得下；
 *    超过 MAX_FRAMES 后只继续写文字明细、不再存图，避免无限涨爆存储。
 *  - 图片压缩在识别线程同步做（frame 在 runAutoOnce 的 finally 会 recycle，必须先拷出来），
 *    磁盘 IO 全部丢到独立 HandlerThread，不拖慢识别、不阻塞 UI。
 *
 * 存储位置（v2.1.6 改）：**应用私有目录** filesDir/records/<yyyyMMdd_HHmmss>/
 *   events.tsv   每帧明细（含三家余牌框、三家命中、命中分数/次优、账本、守恒 gap）
 *   frames/      全屏帧 f00001.png(起手) / f00030.jpg(扣完后) …
 *   rois/        出牌瞬间三家 ROI 原图 f00001_r0.png / _r1 / _r2（PNG 无损）
 *   meta.txt     版本、屏幕尺寸、ROI、采样间隔
 *
 * 🔴 为什么不再用 getExternalFilesDir：真机（中兴 Android 11+）实测
 *   `/sdcard/Android/data/com.guandan.counter/files/` 对 `adb shell` **和**
 *   `adb shell run-as` 都是 Permission denied ⇒ 档案写得进去却**根本导不出来**，
 *   「录下来再分析」形同虚设。应用私有 `/data/user/0/<pkg>/files/` 由 `run-as`
 *   可读，PC 端用 `adb exec-out run-as <pkg> tar -cf - -C …/records .` 一次拉全档。
 *   配套脚本：output/gd_session_pull.py（导出并自动跑 gd_session_analyze.py）。
 */
class SessionRecorder(private val ctx: Context) {

    companion object {
        private const val TAG = "GdRecord"
        // 🔴 12-12 用户令「存图数调到10000」：旧 1500 帧≈5分钟后只写文字不存图，
        //    bug 出现在5分钟后就无帧图可查。改 10000（≈30+分钟）覆盖整局。
        private const val MAX_FRAMES = 10000
        private const val THUMB_W = 2400  // 🔴 2026-11-14：存 2400 原始帧，标定 2400 参数
        private const val JPEG_FULL = 72

        /**
         * 🔴 12-05 运行时截图开关（用户令「装个开关，想屏蔽/恢复截图一下搞定」）：
         *   不再改常量重编——改为读 filesDir/[SAVE_IMG_FLAG]：
         *     文件不存在 / 内容 1,on,true → 存图（全帧 JPEG + ROI JPEG）
         *     内容 0,off,false           → 屏蔽（只写 events.tsv 文字明细）
         *   onFrame 每帧都读，adb 写完标记下一帧即生效，无需重编、无需重启浮窗。
         *   切换命令见项目根 gd_saveimg.sh（on/off/status）。
         */
        const val SAVE_IMG_FLAG = "save_images.flag"

        /** events.tsv 表头。FloatingService.buildRecordRow() 必须严格按此顺序给字段。 */
        // 🔴 11-30 末列 cellDiag：逐格诊断串（三家按「 ; 」分隔）。写入顺序 = data.joinToString + img，
        //   而 buildRecordRow 的 data 末列即 cellDiag、img 由 recorder 再追加 ⇒ HEADER 末两列 cellDiag→img。
        val HEADER = "seq\tts\tframe\tseat\tv2raw\tv2d\troi0\troi1\troi2\thits\tseen\tremainTotal\t" +
                "ready\tgap\tperSeat\tchanged\tremain15\thandCards\tplayCards\tcellDiag\timg"
    }

    private var dir: File? = null
    private var writer: BufferedWriter? = null
    private var ioThread: HandlerThread? = null
    private var io: Handler? = null
    private var seq = 0

    @Volatile
    private var running = false

    fun isRunning() = running
    fun frames() = seq
    fun path(): String = dir?.absolutePath ?: ""

    /**
     * 🔴 12-05 运行时截图开关：读 filesDir/save_images.flag。
     * 0/off/false → 屏蔽；其余（含文件不存在）→ 存图（默认存图，与当前行为一致）。
     * 每帧调用，adb 写完标记下一帧即生效。
     */
    private fun saveImages(): Boolean {
        return try {
            val f = File(ctx.filesDir, SAVE_IMG_FLAG)
            if (!f.exists()) true
            else when (f.readText().trim().lowercase(Locale.CHINA)) {
                "0", "off", "false" -> false
                else -> true
            }
        } catch (e: Exception) {
            true   // 读不到就默认存图，绝不因开关异常丢图
        }
    }

    /** 开始新会话；若上一局还在，先正常收尾（flush + 关线程），再开新目录。 */
    @Synchronized
    fun start() {
        if (running) stop()
        try {
            // v2.1.6：只用内部私有目录，保证 run-as 可导出（见文件头注释）。
            val base = File(ctx.filesDir, "records")
            // 🔴 12-05 16:02 用户令「每次点开始就清除上一局记录」：
            //    新建本局目录前，把 records/ 下所有旧局目录删净，手机永远只留当前这一局。
            //    放在 stop() 之后执行；即使上一局还在 running 也已被收尾关闭 writer。
            try {
                if (base.exists()) {
                    base.listFiles()?.forEach { old ->
                        try {
                            if (old.isDirectory) old.deleteRecursively() else old.delete()
                        } catch (e: Exception) {
                            Log.w(TAG, "CLEAR_OLD ${old.name} ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "CLEAR_OLD_RECORDS FAILED ${e.message}", e)
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())
            // 同一秒内重开不覆盖旧档
            var d = File(base, stamp)
            var n = 1
            while (d.exists()) { d = File(base, "${stamp}_$n"); n++ }
            File(d, "frames").mkdirs()
            File(d, "rois").mkdirs()
            val w = BufferedWriter(FileWriter(File(d, "events.tsv"), false))
            w.write(HEADER); w.newLine(); w.flush()
            val t = HandlerThread("gd-record").also { it.start() }
            dir = d
            writer = w
            ioThread = t
            io = Handler(t.looper)
            seq = 0
            running = true
            val ver = try {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
            } catch (_: Exception) { "?" }
            File(d, "meta.txt").writeText(
                // v2.3.4d：版本改为读 APK 真实 versionName（旧版写死 2.2.0，拉回录屏会误判版本）。
                "version=$ver\nstarted=${System.currentTimeMillis()}\n" +
                        // interval_ms 保留**常态**值以兼容旧解析脚本；起手未扣 27 张时
                        // FloatingService 会临时加密到 interval_ms_fast，真实间隔一律以
                        // events.tsv 的 ts 列为准，不要再拿 interval_ms 去推算帧时刻。
                        "interval_ms=750\ninterval_ms_fast=250\ninterval_mode=adaptive\n" +
                        "save_images=${saveImages()}\n" +
                        "thumb=${THUMB_W}px\n" +
                        "play_rois=${Constants.PLAY_ROIS.joinToString(";") { it.joinToString(",") }}\n" +
                        "seat_rois=${Constants.SEAT_REMAIN_ROIS.joinToString(";") { it.joinToString(",") }}\n"
            )
            Log.d(TAG, "SESSION_START ${d.absolutePath}")
        } catch (e: Exception) {
            running = false
            Log.e(TAG, "SESSION_START FAILED ${e.message}", e)
        }
    }

    /**
     * 🔴 12-12 用户令：手动改浮窗数字要落到后台记录，且绝不能连锁影响识别/点数账/守恒。
     *   写**独立文件 manual_adjust.tsv**，与 events.tsv 完全隔离——不动 HEADER 那 21 列结构，
     *   所有离线复盘脚本零影响。格式：ts / frame / key / delta / newValue。
     *   录制中写本局目录；未录制时写 filesDir 的全局同名文件，保证任何时刻改数都有据可查。
     *   本方法只 append 文本，不碰 writer/seq/点数账，零连锁。
     */
    fun logManualAdjust(key: String, delta: Int, newValue: Int) {
        val target = if (running && dir != null) File(dir, "manual_adjust.tsv")
                     else File(ctx.filesDir, "manual_adjust.tsv")
        try {
            val needHeader = !target.exists() || target.length() == 0L
            FileWriter(target, true).use { w ->
                if (needHeader) w.write("ts\tframe\tkey\tdelta\tnewValue\n")
                w.write("${System.currentTimeMillis()}\t${if (running) seq else -1}\t$key\t$delta\t$newValue\n")
            }
        } catch (e: Exception) {
            Log.w(TAG, "logManualAdjust ${e.message}")
        }
    }

    /** 按「开始」＝新一局：语义同 start，留个别名让调用处一眼看懂。 */
    fun restart() = start()

    /**
     * 收尾：先让 IO 线程把队列里所有帧写完，再 flush/关 writer，最后 quitSafely。
     * 用 quitSafely 而非 quit，保证不会丢掉最后几帧。
     */
    @Synchronized
    fun stop() {
        if (!running && writer == null) return
        running = false
        val w = writer
        val t = ioThread
        val h = io
        val d = dir
        val count = seq
        writer = null; io = null; ioThread = null; dir = null
        try {
            h?.post {
                try { w?.flush(); w?.close() } catch (e: Exception) {
                    Log.e(TAG, "close writer ${e.message}")
                }
            }
            t?.quitSafely()
        } catch (e: Exception) {
            Log.e(TAG, "stop ${e.message}", e)
        }
        Log.d(TAG, "SESSION_STOP frames=$count dir=${d?.absolutePath}")
        // 🔴 12-05 用户令「点结束就全归零」：内部帧计数归零，浮窗徽标回「○未记录」。
        //   count 是上面取的本局总数（日志/状态行用），这里清的是内部 seq，不影响已落盘文件。
        seq = 0
    }

    /**
     * 每帧调用一次，**必须在 frame.recycle() 之前**。
     * @param data 19 个字段，顺序见 HEADER（不含首尾的 seq 与 img；末列 cellDiag 为逐格诊断）
     * @param rois 三家出牌区（帧像素坐标）
     * @param saveRois 是否额外存三家 ROI 原尺寸裁图（检测到新一手牌时为 true）
     * @param startPhase 兼容旧调用点，当前不参与格式判定。
     * @param lossless 🔴 11-30 用户令「都存 jpg」：本流程调用点恒传 false → JPEG q72。
     *   PNG 编码(2400×1080 无损 PC 实测 ≈316ms、手机更慢)曾是单帧耗时大头、把间隔撑到 ~1500ms
     *   抓漏牌；去掉后 250ms 稳得住。判据真值由 data 末列 cellDiag 结构化落盘，
     *   jpg 电脑上照样能逐格跑比值(f339 实测)。默认 true 兼容其他潜在调用点。
     */
    fun onFrame(frame: Bitmap, data: List<String>, rois: List<Rect>, saveRois: Boolean,
                startPhase: Boolean = false, lossless: Boolean = true) {
        if (!running) return
        val n = ++seq
        // 🔴 11-30 用户令「都存 jpg」：全帧一律 JPEG q72(调用点 lossless=false)。
        //   起因：扣牌帧 PNG 无损编码是耗时大头(PC 316ms vs JPEG 7.4ms)，曾把帧间隔撑到 ~1500ms 抓漏。
        //   每帧识别真值另由 cellDiag 列落盘(真机原始、不依赖 jpg)，ROI 出牌区裁图仍 PNG100 无损。
        val ext = if (lossless) "png" else "jpg"
        val imgName = "f%05d.%s".format(n, ext)
        val saveImage = saveImages() && n <= MAX_FRAMES
        try {
            // —— 以下同步拷贝像素：frame 稍后会被 recycle，绝不能把 Bitmap 直接丢给 IO 线程。
            val fullBytes = if (saveImage) {
                val small = scaled(frame)
                val bos = ByteArrayOutputStream()
                if (lossless) {
                    // PNG 无损：真机帧本来就是 ARGB_8888（RGBA_8888），色度零损失。
                    small.compress(Bitmap.CompressFormat.PNG, 100, bos)
                } else {
                    // JPEG q72：中间帧只用于看时序，色度损失不参与判据。
                    small.compress(Bitmap.CompressFormat.JPEG, JPEG_FULL, bos)
                }
                // createScaledBitmap 在「目标尺寸==原尺寸」时会直接返回 src 本身；
                // 那种情况下绝不能 recycle，否则把录屏帧提前释放了。
                if (small !== frame) small.recycle()
                bos.toByteArray()
            } else null
            // 🔴 12-05 用户令「改jpg」：出牌区 ROI 也存 JPEG q90（与全帧同为 jpg）。
            val roiBytes = if (saveImage && saveRois) rois.mapNotNull { cropJpg(frame, it) } else emptyList()
            val line = buildString {
                append(n).append('\t')
                append(data.joinToString("\t")).append('\t')
                append(if (saveImage) imgName else "-")
            }
            val target = dir
            val w = writer
            io?.post {
                if (target == null || w == null) return@post
                try {
                    if (fullBytes != null) File(target, "frames/$imgName").writeBytes(fullBytes)
                    roiBytes.forEachIndexed { i, b ->
                        File(target, "rois/f%05d_r%d.jpg".format(n, i)).writeBytes(b)
                    }
                    w.write(line); w.newLine()
                    if (n % 10 == 0) w.flush()
                } catch (e: Exception) {
                    Log.e(TAG, "write frame $n ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "encode frame $n ${e.message}", e)
        }
    }

    private fun scaled(frame: Bitmap): Bitmap {
        if (THUMB_W == frame.width) return frame  // 2400 时不缩放，直接返回原帧
        val th = maxOf(1, (THUMB_W.toFloat() * frame.height / frame.width).toInt())
        return Bitmap.createScaledBitmap(frame, THUMB_W, th, true)
    }

    /** 🔴 12-05 用户令「改jpg」：出牌区 ROI 存 JPEG q90（不再是 PNG100 无损）。裁剪在真机原始 Bitmap 上做。 */
    private fun cropJpg(frame: Bitmap, r: Rect): ByteArray? {
        if (r.left < 0 || r.top < 0 || r.right > frame.width || r.bottom > frame.height ||
            r.width() <= 0 || r.height() <= 0
        ) return null
        val c = try {
            Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height())
        } catch (e: Exception) {
            return null
        }
        val bos = ByteArrayOutputStream()
        c.compress(Bitmap.CompressFormat.JPEG, 90, bos)
        if (c !== frame) c.recycle()
        return bos.toByteArray()
    }
}

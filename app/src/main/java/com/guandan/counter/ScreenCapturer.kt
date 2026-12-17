package com.guandan.counter

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.graphics.Point

/**
 * 基于 MediaProjection + ImageReader 的屏幕抓取。
 * 在 Service 中创建，captureFrame() 返回当前屏幕 Bitmap（含 stride 修正）。
 */
class ScreenCapturer(
    context: Context,
    resultCode: Int,
    data: Intent
) {
    private val mediaProjection: MediaProjection
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private val density: Int
    private var curW = 0
    private var curH = 0
    private val lock = Any()

    // 🔴 12-09 健壮性修复：必须注册 MediaProjection.Callback。
    //   Android 14+（API34）起，未注册回调时用户撤销授权 / 系统回收投影会直接抛
    //   IllegalStateException 崩进程；Android 11 上虽不致命，但授权被收回后
    //   VirtualDisplay 静默停帧，captureFrame 永远返回 null，浮窗看着像"死了"。
    //   注册后 onStop() 会走到这里，置位 stopped 并通知上层重建授权。
    @Volatile private var stopped = false
    private var stopNotified = false
    /** 授权被撤销/系统回收时回调（在主线程 Handler 上触发）。 */
    var onProjectionStopped: (() -> Unit)? = null

    private val projCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopped = true
            android.util.Log.w("GdSvc", "MediaProjection onStop：录屏授权被撤销或被系统回收")
            if (stopNotified) return
            stopNotified = true
            try { onProjectionStopped?.invoke() } catch (e: Exception) {
                android.util.Log.e("GdSvc", "onProjectionStopped 回调异常: ${e.message}", e)
            }
        }
    }

    init {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)
        // 🔴 必须在 createVirtualDisplay 之前注册（API34 硬要求），Handler 走主线程 Looper。
        try {
            mediaProjection.registerCallback(projCallback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            android.util.Log.e("GdSvc", "registerCallback 失败: ${e.message}", e)
        }
        val metrics = context.resources.displayMetrics
        density = metrics.densityDpi
        // v2.0 关键修复：旧版用 displayMetrics.widthPixels/heightPixels（竖屏 App 常返回
        // 1080×2400），而 ROI 换算/FloatingService 用 getRealSize（真机横屏 2400×1080）。
        // 两者不一致时 VirtualDisplay 按竖屏尺寸抓帧，所有归一化出牌框全部错位 →
        // 识别永远扫不到牌。这里统一成 getRealSize，保证「抓的帧」与「算的框」同坐标系。
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val real = android.graphics.Point()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(real)
        val w = real.x
        val h = real.y
        android.util.Log.d("GdSvc", "VirtualDisplay size=${w}x${h} density=$density " +
                "(metrics=${metrics.widthPixels}x${metrics.heightPixels})")
        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "GuandanCapture", w, h, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, null
        )
        curW = w
        curH = h
    }

    /**
     * v2.0.1 关键修复：屏幕方向会变（用户在竖屏 App 首页点「开始」，再切回横屏游戏），
     * 而 VirtualDisplay/ImageReader 的尺寸是**创建时固定**的。旧版永远停在 1080×2400，
     * 而三家 ROI 是按横屏 2400×1080 归一化标定的 → 识别框全部落在错误位置，命中恒 0。
     * 这里在每帧前用当前真实屏幕尺寸比对，必要时 resize + setSurface 重建缓冲区。
     * 注意：Android 14+ 的 MediaProjection 只允许 createVirtualDisplay 一次，
     * 所以只能 resize 现有 VirtualDisplay，不能重新创建。
     */
    fun ensureSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (stopped) return   // 🔴 12-09：授权已收回，别再对死掉的 VirtualDisplay 做 resize
        synchronized(lock) {
            if (w == curW && h == curH && imageReader != null) return
            // 🔴 16:53 双保险：只横竖互换（1080×2400 ↔ 2400×1080）时绝不 resize。
            // resize 会重建 ImageReader 缓冲区、清空所有在途帧，是「一帧拿不到自停」的根因。
            // 真正的尺寸变化（如分屏/多屏）才重建。
            if (curW > 0 && curH > 0 && w == curH && h == curW) {
                android.util.Log.w("GdSvc", "ensureSize 忽略纯方向互换 ${w}x${h}（保持 ${curW}x${curH}）")
                return
            }
            try {
                val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
                virtualDisplay?.resize(w, h, density)
                virtualDisplay?.setSurface(newReader.surface)
                val old = imageReader
                imageReader = newReader
                curW = w
                curH = h
                try { old?.close() } catch (_: Exception) { }
                android.util.Log.d("GdSvc", "VirtualDisplay 方向自适应 -> ${w}x${h}（横屏=${w > h}）")
            } catch (e: Exception) {
                android.util.Log.e("GdSvc", "ensureSize 失败 ${e.message}", e)
            }
        }
    }

    fun captureFrame(): Bitmap? {
        if (stopped) {
            // 授权已被收回：VirtualDisplay 不再产帧，直接返回 null，不再每帧刷日志。
            return null
        }
        val reader = synchronized(lock) { imageReader }
        if (reader == null) {
            android.util.Log.w("GdSvc", "CAPDBG reader=NULL (imageReader 为空)")
            return null
        }
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            android.util.Log.w("GdSvc", "CAPDBG acquireLatestImage EXCEPTION=${e.javaClass.simpleName}: ${e.message}")
            return null
        }
        if (image == null) {
            android.util.Log.d("GdSvc", "CAPDBG acquireLatestImage=NULL (缓冲区空, w=$curW h=$curH readerW=${reader.width} readerH=${reader.height})")
            return null
        }
        android.util.Log.d("GdSvc", "CAPDBG acquireLatestImage=OK w=${image.width} h=${image.height}")
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = image.width
        val h = image.height
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            if (rowStride == w * pixelStride) {
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                val pixels = IntArray(w)
                var offset = 0
                for (y in 0 until h) {
                    var idx = offset
                    for (x in 0 until w) {
                        val r = bytes[idx].toInt() and 0xff
                        val g = bytes[idx + 1].toInt() and 0xff
                        val b = bytes[idx + 2].toInt() and 0xff
                        val a = bytes[idx + 3].toInt() and 0xff
                        pixels[x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        idx += pixelStride
                    }
                    bitmap.setPixels(pixels, 0, w, 0, y, w, 1)
                    offset += rowStride
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("GdSvc", "CAPDBG copyPixels EXCEPTION=${e.javaClass.simpleName}: ${e.message}")
            image.close()
            return null
        }
        image.close()
        return bitmap
    }

    val projection: MediaProjection
        get() = mediaProjection

    /** 授权是否已被撤销/回收。 */
    val isStopped: Boolean
        get() = stopped

    fun release() {
        try { virtualDisplay?.release() } catch (_: Exception) { }
        try { mediaProjection.unregisterCallback(projCallback) } catch (_: Exception) { }
        try { mediaProjection.stop() } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
    }
}

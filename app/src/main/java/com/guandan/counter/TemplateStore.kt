package com.guandan.counter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * 各点数牌面模板（32x40 灰度图）按 rank key 存文件。
 *
 * 内置模板来自 `output/OCR库_斗地主掼蛋牌面/` 的真实游戏截图，
 * 打包在 assets/templates/ 下，首次启动自动导入，省掉手动采集。
 * 用户在「采集牌面模板」里采集的结果会覆盖同名内置模板。
 */
object TemplateStore {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "templates")
        if (!dir.exists()) dir.mkdirs()
    }

    /** 导入 assets 内置模板；已存在（用户采集过）的不覆盖。返回导入数量。 */
    fun importBuiltIn(ctx: Context): Int {
        var n = 0
        val names = try {
            ctx.assets.list("templates")?.toList() ?: emptyList()
        } catch (_: Exception) { emptyList() }
        for (name in names) {
            if (!name.endsWith(".png", ignoreCase = true)) continue
            val rank = name.removeSuffix(".png")
            if (!Constants.RANKS.any { it.key == rank }) continue
            if (has(rank)) continue
            try {
                ctx.assets.open("templates/$name").use { ins ->
                    val bmp = BitmapFactory.decodeStream(ins)
                    if (bmp != null) { save(rank, bmp); n++ }
                }
            } catch (_: Exception) { }
        }
        return n
    }

    /** 恢复全部内置模板（会覆盖同名用户模板）。 */
    fun restoreBuiltIn(ctx: Context): Int {
        var n = 0
        val names = try {
            ctx.assets.list("templates")?.toList() ?: emptyList()
        } catch (_: Exception) { emptyList() }
        for (name in names) {
            if (!name.endsWith(".png", ignoreCase = true)) continue
            val rank = name.removeSuffix(".png")
            if (!Constants.RANKS.any { it.key == rank }) continue
            try {
                ctx.assets.open("templates/$name").use { ins ->
                    val bmp = BitmapFactory.decodeStream(ins)
                    if (bmp != null) { save(rank, bmp); n++ }
                }
            } catch (_: Exception) { }
        }
        return n
    }

    fun save(rank: String, bmp: Bitmap) {
        File(dir, "$rank.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    fun load(rank: String): Bitmap? {
        val f = File(dir, "$rank.png")
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.absolutePath)
    }

    fun has(rank: String) = File(dir, "$rank.png").exists()
    fun count() = Constants.RANKS.count { has(it.key) }
    fun missing() = Constants.RANKS.filter { !has(it.key) }.map { it.label }
}

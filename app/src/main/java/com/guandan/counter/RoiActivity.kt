package com.guandan.counter

import android.graphics.Rect
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 设置识别区域：在 translucent 界面下把方框拖到「刚打出的那一排牌」上。
 * 默认框按真机横屏 1920x864 截图里的出牌区比例摆放：
 * 上家出牌约在 x=0.48W、y=0.17H，右家约 x=0.79W、y=0.33H。
 * 框的高度要刚好覆盖一排牌（约 110~150px），太高会把下方牌面也裁进去导致误识别。
 * ⚠️ 默认框 x 从 0.32W 起，已避开屏幕左上角 (0.045W~0.11W, 0.10H~0.22H) 的
 * 「级牌」图标区；级牌数字由 Constants.gradeRoi 单独读取，不能当出牌计入。
 */
class RoiActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_roi)

        val frame = findViewById<com.guandan.counter.RoiFrame>(R.id.roiFrame)
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        val saved = Constants.getRoi(this)
        if (saved != null) {
            frame.applyRect(saved)
        } else {
            val w = (sw * 0.36f).toInt()
            val h = (sh * 0.17f).toInt().coerceAtLeast(90)
            val left = (sw * 0.32f).toInt()
            val top = (sh * 0.15f).toInt()
            frame.applyRect(Rect(left, top, left + w, top + h))
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            Constants.setRoi(this, frame.getRect())
            Toast.makeText(this, "识别区域已保存（框住一排牌即可）", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}

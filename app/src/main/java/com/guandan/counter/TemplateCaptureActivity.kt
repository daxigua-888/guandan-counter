package com.guandan.counter

import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * 采集牌面模板：在游戏里把指定点数的牌单独放到「识别区域」正中央，
 * 选好点数后点「捕获当前屏幕」，程序裁剪左上角点数区域保存。
 * 需要一次录屏授权（与悬浮窗的授权相互独立）。
 */
class TemplateCaptureActivity : AppCompatActivity() {

    private lateinit var spinner: Spinner
    private lateinit var preview: ImageView
    private lateinit var progress: TextView
    private var capturer: ScreenCapturer? = null

    private val rankKeys = Constants.RANKS.map { it.key }
    private val rankLabels = Constants.RANKS.map { it.label }
    private var currentKey = rankKeys.first()

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            try {
                capturer = ScreenCapturer(this, result.resultCode, result.data!!)
                Toast.makeText(this, "录屏已就绪，可开始采集", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "录屏初始化失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_template_capture)

        spinner = findViewById(R.id.spinnerRank)
        preview = findViewById(R.id.preview)
        progress = findViewById(R.id.progress)

        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, rankLabels)
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>, v: View?, pos: Int, id: Long) {
                currentKey = rankKeys[pos]
                TemplateStore.load(currentKey)?.let { preview.setImageBitmap(it) }
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>) {}
        }

        findViewById<Button>(R.id.btnCapture).setOnClickListener { doCapture() }
        findViewById<Button>(R.id.btnDone).setOnClickListener { finish() }

        updateProgress()
        // 启动即请求一次录屏授权
        val mpm = getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun doCapture() {
        val frame: Bitmap = capturer?.captureFrame() ?: run {
            Toast.makeText(this, "请先授予录屏权限", Toast.LENGTH_SHORT).show()
            return
        }
        val roi = Constants.getRoi(this)
        if (roi == null) {
            frame.recycle()
            Toast.makeText(this, "请先到主界面「设置识别区域」", Toast.LENGTH_LONG).show()
            return
        }
        val glyph = Recognizer.extractCenterGlyph(frame, roi)
        frame.recycle()
        if (glyph == null) {
            Toast.makeText(this, "裁剪失败，请让该牌居于区域中央", Toast.LENGTH_SHORT).show()
            return
        }
        TemplateStore.save(currentKey, glyph)
        preview.setImageBitmap(glyph)
        updateProgress()
        Toast.makeText(this, "已保存：${Constants.def(currentKey).label}", Toast.LENGTH_SHORT).show()
    }

    private fun updateProgress() {
        progress.text = "已采集：${TemplateStore.count()}/${Constants.RANKS.size}"
    }

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        try { capturer?.release() } catch (_: Exception) { }
        super.onDestroy()
    }
}

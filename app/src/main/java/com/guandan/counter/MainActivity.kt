package com.guandan.counter

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        /** 浮窗按钮在录屏授权失效时拉起本 Activity，带此标志＝自动弹录屏授权框。 */
        const val EXTRA_AUTO_AUTH = "com.guandan.counter.AUTO_AUTH"
    }

    private lateinit var status: TextView
    private lateinit var mpm: android.media.projection.MediaProjectionManager
    /** 从浮窗跳回来请求自动授权：onResume 时消费一次。 */
    private var autoAuthPending = false

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            // 录屏授权成功：此刻才启动服务并带上授权数据，服务拿到后自动开始记牌。
            val i = Intent(this, FloatingService::class.java)
            i.putExtra(Constants.EXTRA_RESULT_CODE, result.resultCode)
            i.putExtra(Constants.EXTRA_RESULT_DATA, result.data!!)
            ContextCompat.startForegroundService(this, i)
            // 🔴 v2.3.4f：原来这条 Toast.LENGTH_LONG 会在用户切回游戏后继续悬浮约 3.5s，
            // 而系统 Toast 固定在屏幕底部（API 30+ setGravity 已失效），正好压住手牌区
            // y 0.55~0.90，被 MediaProjection 一起截进去 ⇒ 起手 27 张辨识不全。
            // 反馈改由首页 status + 浮窗本身给出，开局阶段绝不在游戏画面上盖任何系统窗口。
            status.text = "已授权，浮窗已启动；回游戏后点浮窗左侧「开始」才记录本局"
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "未授予录屏：无法自动记牌。请重新点「开始」并允许录屏", Toast.LENGTH_LONG).show()
        }
    }

    private val overlayLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // 悬浮窗权限刚授予：直接走录屏授权，无需用户再点一次。
        if (Settings.canDrawOverlays(this)) {
            captureLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            updateStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        CardState.init(this)
        CardState.deck = Constants.DECK_GUANDAN   // 掼蛋两副牌 108 张
        TemplateStore.init(this)
        TemplateStore.importBuiltIn(this)      // 每次启动补齐缺失的内置模板（共 15 个，含大小王）
        mpm = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        autoAuthPending = intent?.getBooleanExtra(EXTRA_AUTO_AUTH, false) ?: false
        // 🔴 12-08 用户令「点开程序直接显示浮窗」：冷启动即自动挂起录屏授权，
        //   onResume 复用既有 autoAuthPending 分支——有悬浮窗权限→直接弹录屏授权框，
        //   无权限→先引导悬浮窗权限。savedInstanceState==null 只认真正冷启动，
        //   后台恢复/配置变化不重复弹（首帧 onResume 已把标志清零）。
        if (savedInstanceState == null) autoAuthPending = true

        status = findViewById(R.id.status)
        findViewById<Button>(R.id.btnStart).setOnClickListener { onStartClick() }
        findViewById<Button>(R.id.btnReset).setOnClickListener {
            CardState.reset()
            updateStatus()
            // v2.3.4f：不弹底部 Toast，避免用户点完重置切回游戏时提示条压住手牌区。
        }

        if (Build.VERSION.SDK_INT >= 33) {
            if (ActivityCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100
                )
            }
        }
        updateStatus()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // 浮窗跳回来时 MainActivity 可能已在栈中复用，onNewIntent 接住自动授权标志。
        if (intent?.getBooleanExtra(EXTRA_AUTO_AUTH, false) == true) {
            autoAuthPending = true
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        if (autoAuthPending) {
            autoAuthPending = false
            // 浮窗「开始」发现录屏授权失效 → 跳回来自动弹录屏授权框，
            // 用户点「立即开始」后 captureLauncher 会重建服务并带回授权。
            if (Settings.canDrawOverlays(this)) {
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            } else {
                onStartClick()   // 悬浮窗权限也没了，走完整引导
            }
        }
    }

    private fun onStartClick() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayLauncher.launch(intent)
            return
        }
        // 直接请求录屏授权；授权成功后由 captureLauncher 启动服务并自动开始记牌。
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun updateStatus() {
        val t = TemplateStore.count()
        val canOverlay = Settings.canDrawOverlays(this)
        // 🔴 v2.4.0：界面版本改为读 APK 真实 versionName。旧版写死 "v2.3.4"，
        // gradle 一路升到 2.3.8 主界面仍显示 2.3.4，用户据此误判「版本没变」。
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) { "?" }
        status.text = "v${ver}　牌模板：$t/15　玩法：掼蛋 108 张（四人各 27）\n" +
                "浮窗权限：${if (canOverlay) "已授予" else "未授予（点开始会引导开启）"}\n" +
                "用法：\n" +
                "  ① 横屏握持，打开本App即自动弹录屏授权→点「立即开始」出浮窗\n" +
                "  ② 切回游戏，浮窗出现但默认不记录（授权弹窗系统强制，须手动点）\n" +
                "  ③ 开局点浮窗最左绿色「开始」＝清零并开始记录，按钮变红「结束」\n" +
                "  ④ 打完点「结束」＝终止记录并存档，按钮变回绿色「开始」\n" +
                "本版（v${ver}）改动：\n" +
                "  · 浮窗默认不录屏，改由「开始／结束」显式控制，一局一档；\n" +
                "  · 修记账死锁：余牌框首个有效读数即种基准，三家出牌正常扣减；\n" +
                "  · 起手大小王改用红/蓝配色判据，卡通皮肤大王不再认成小王；\n" +
                "  · 出牌区一张大王不再因跨 2 格被数成两张；\n" +
                "  · 余牌框剩余张数按形状读取，白字/橙字一视同仁。\n" +
                "浮窗 15 列一列一个牌点；逢人配并入级牌列。\n" +
                "状态行：「✓呼应」＝账本与三家剩余对得上；「⚠漏N张」＝漏记；\n" +
                "  右侧「○未记录」＝待开始／「●录N帧」＝记录中／「■已存N帧」＝已收档。\n" +
                "档案在应用私有目录（可 run-as 导出），打完一把在电脑上跑\n" +
                "  output/gd_session_pull.py 一键拉档并出复盘报告。"
    }
}

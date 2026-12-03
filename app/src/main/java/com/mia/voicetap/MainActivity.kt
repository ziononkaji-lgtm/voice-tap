package com.mia.voicetap

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvA11yStatus: TextView
    private lateinit var tvMicStatus: TextView
    private lateinit var tvCoords: TextView
    private lateinit var llButtons: LinearLayout
    private lateinit var etNewName: EditText
    private lateinit var etNewCommands: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvA11yStatus = findViewById(R.id.tvA11yStatus)
        tvMicStatus = findViewById(R.id.tvMicStatus)
        tvCoords = findViewById(R.id.tvCoords)
        llButtons = findViewById(R.id.llButtons)
        etNewName = findViewById(R.id.etNewName)
        etNewCommands = findViewById(R.id.etNewCommands)

        // 初回は v1 の固定3ボタンからボタンリストへ自動移行
        Prefs.loadButtons(this)

        findViewById<Button>(R.id.btnAddButton).setOnClickListener {
            addButtonFromForm()
        }

        findViewById<Button>(R.id.btnOverlaySettings).setOnClickListener {
            val i = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(i)
        }
        findViewById<Button>(R.id.btnA11ySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast("「インストール済みアプリ」から「ボイスタップ」を選んでONにしてください")
        }
        findViewById<Button>(R.id.btnMicPermission).setOnClickListener {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("先にオーバーレイ権限を許可してください")
                return@setOnClickListener
            }
            OverlayService.start(this)
            toast("オーバーレイを開始しました")
        }
        findViewById<Button>(R.id.btnStopOverlay).setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            toast("オーバーレイを停止しました")
        }
        findViewById<Button>(R.id.btnAlwaysOn).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("先にオーバーレイ権限を許可してください")
                return@setOnClickListener
            }
            OverlayService.startAlways(this)
            toast("常時聞き取りを開始しました。「タップ、ダウン」のように言ってください")
        }
        findViewById<Button>(R.id.btnAlwaysOff).setOnClickListener {
            OverlayService.stopAlways(this)
            toast("常時聞き取りを停止しました")
        }
        findViewById<Button>(R.id.btnRegister).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("先にオーバーレイ権限を許可してください")
                return@setOnClickListener
            }
            OverlayService.startRegistration(this)
            toast("ゲームを開いてマーカーを合わせてください")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) refreshStatus()
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        tvOverlayStatus.text = "オーバーレイ権限：" + if (overlayOk) "OK（許可済み）" else "未許可"

        val a11yOk = isAccessibilityEnabled()
        tvA11yStatus.text = "ユーザー補助：" + if (a11yOk) "OK（有効）" else "未有効"

        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        tvMicStatus.text = "マイク権限：" + if (micOk) "OK（許可済み）" else "未許可"

        refreshButtons()
    }

    private fun addButtonFromForm() {
        val name = etNewName.text.toString().trim()
        val commands = etNewCommands.text.toString()
            .split(',', '、', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (name.isEmpty()) {
            toast("ボタンの名前を入力してください")
            return
        }
        if (commands.isEmpty()) {
            toast("音声の言葉を入力してください")
            return
        }
        val buttons = Prefs.loadButtons(this)
        val pos = Prefs.defaultPosForNew(buttons.size)
        buttons.add(
            Prefs.TapButton(
                id = "btn_" + System.currentTimeMillis(),
                name = name,
                commands = commands,
                x = pos.x,
                y = pos.y,
                color = Prefs.nextColor(buttons)
            )
        )
        Prefs.saveButtons(this, buttons)
        etNewName.text.clear()
        etNewCommands.text.clear()
        refreshButtons()
        toast("「$name」を追加しました。「位置を登録する」で場所を合わせてください")
    }

    /** ボタン一覧と登録済み座標表示を再描画する。 */
    private fun refreshButtons() {
        val buttons = Prefs.loadButtons(this)
        llButtons.removeAllViews()
        if (buttons.isEmpty()) {
            val tv = TextView(this).apply {
                text = "ボタンがありません。下のフォームから追加してください。"
                textSize = 14f
            }
            llButtons.addView(tv)
        }
        for (b in buttons) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            val info = TextView(this).apply {
                text = String.format(
                    "%s\n音声：%s\n座標：%.3f, %.3f",
                    b.name, b.commands.joinToString("、"), b.x, b.y
                )
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val del = Button(this).apply {
                text = "削除"
                setOnClickListener {
                    val cur = Prefs.loadButtons(this@MainActivity)
                    cur.removeAll { it.id == b.id }
                    Prefs.saveButtons(this@MainActivity, cur)
                    refreshButtons()
                    toast("「${b.name}」を削除しました")
                }
            }
            row.addView(info)
            row.addView(del)
            llButtons.addView(row)
        }
        tvCoords.text = if (buttons.isEmpty()) {
            "登録済み座標：なし"
        } else {
            "登録済み座標\n" + buttons.joinToString("\n") {
                String.format("%s：%.3f, %.3f", it.name, it.x, it.y)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun isAccessibilityEnabled(): Boolean {
        if (TapAccessibilityService.isEnabled()) return true
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val expected = ComponentName(this, TapAccessibilityService::class.java)
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any {
            it.resolveInfo.serviceInfo.let { si ->
                si.packageName == expected.packageName && si.name == expected.className
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_MIC = 1001
    }
}

package com.mia.voicetap

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/**
 * オーバーレイ表示サービス。
 * - 小さなフローティング・マイクボタン（ドラッグ移動可、タップで音声認識）
 * - 座標登録モード（登録ボタン全件分のドラッグ可能なマーカー＋保存ボタン）
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var micButton: ImageView? = null
    private var micParams: WindowManager.LayoutParams? = null
    private var micBg: GradientDrawable? = null

    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    // ゲーム中は通常のToastが表示されない場合があるため、結果表示はオーバーレイでも出す
    private var statusView: TextView? = null
    private val statusHandler = Handler(Looper.getMainLooper())
    private val hideStatus = Runnable { statusView?.visibility = View.GONE }

    // 登録モード用ビュー（View, LayoutParams, ボタンID）
    private val markers = mutableListOf<Triple<TextView, WindowManager.LayoutParams, String>>()
    private var saveButton: Button? = null
    private var saveParams: WindowManager.LayoutParams? = null
    private var registering = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNotification()
        showMicButton()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_REGISTER -> startRegistration()
            ACTION_STOP -> {
                endRegistration(save = false)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        endRegistration(save = false)
        micButton?.let { runCatching { windowManager.removeView(it) } }
        micButton = null
        statusHandler.removeCallbacks(hideStatus)
        statusView?.let { runCatching { windowManager.removeView(it) } }
        statusView = null
        super.onDestroy()
    }

    // ---------- フォアグラウンド通知 ----------

    private fun startForegroundNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "ボイスタップ", NotificationManager.IMPORTANCE_MIN)
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ボイスタップ")
            .setContentText("オーバーレイ表示中です")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(NOTIF_ID, notification)
    }

    // ---------- フローティング・マイクボタン ----------

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }

    private fun showMicButton() {
        if (micButton != null) return
        val size = dp(56)
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC2E7D32"))
        }
        micBg = bg
        val view = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            background = bg
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val params = overlayParams(size, size, dp(16), dp(200))
        micParams = params
        attachDrag(view, params) { startListening() }
        windowManager.addView(view, params)
        micButton = view
    }

    /** ドラッグで移動、あまり動かさず離したらタップ扱いにするタッチリスナ。 */
    private fun attachDrag(view: View, params: WindowManager.LayoutParams, onTap: () -> Unit) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startX = params.x; startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(8)) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager.updateViewLayout(v, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap()
                    true
                }
                else -> false
            }
        }
    }

    // ---------- 音声認識 ----------

    private fun startListening() {
        if (listening) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("マイク権限がありません。ボイスタップの画面から許可してください")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("この端末では音声認識が使えません")
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(listener)
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        listening = true
        setMicColor(listening = true)
        runCatching { recognizer?.startListening(intent) }
            .onFailure {
                listening = false
                setMicColor(listening = false)
                toast("音声認識を開始できませんでした")
            }
    }

    private fun setMicColor(listening: Boolean) {
        micBg?.setColor(
            Color.parseColor(if (listening) "#CCB71C1C" else "#CC2E7D32")
        )
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onError(error: Int) {
            listening = false
            setMicColor(listening = false)
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "聞き取れませんでした"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "音声が入力されませんでした"
                SpeechRecognizer.ERROR_AUDIO -> "録音エラーです"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "ネットワークエラーです（音声認識は通信が必要な場合があります）"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "マイク権限がありません"
                else -> "音声認識エラー（$error）"
            }
            toast(msg)
        }

        override fun onResults(results: Bundle?) {
            listening = false
            setMicColor(listening = false)
            val texts = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?: arrayListOf()
            handleResults(texts)
        }
    }

    /**
     * 認識テキストと比較用コマンドを「読み」に寄せて正規化する。
     * 空白・句読点除去、ひらがな→カタカナ、全角数字→半角に加えて、
     * 数字（半角/全角/漢数字）と「倍」を読みのカタカナに変換する。
     * これにより「2倍」「２倍」「二倍」「ニバイ」が全て「ニバイ」に揃い、
     * 登録した表記と認識結果の表記が違っても一致するようになる。
     */
    private fun normalize(raw: String): String {
        val digitReading = mapOf(
            '0' to "ゼロ", '1' to "イチ", '2' to "ニ", '3' to "サン", '4' to "ヨン",
            '5' to "ゴ", '6' to "ロク", '7' to "ナナ", '8' to "ハチ", '9' to "キュウ",
            '一' to "イチ", '二' to "ニ", '三' to "サン", '四' to "ヨン", '五' to "ゴ",
            '六' to "ロク", '七' to "ナナ", '八' to "ハチ", '九' to "キュウ",
            '十' to "ジュウ", '百' to "ヒャク", '千' to "セン", '万' to "マン"
        )
        val sb = StringBuilder()
        for (ch in raw) {
            when {
                ch == ' ' || ch == '　' || ch == '、' || ch == '。' ||
                    ch == '!' || ch == '?' || ch == '！' || ch == '？' || ch == '・' -> Unit
                ch in 'ぁ'..'ゖ' -> sb.append(ch + 0x60)
                // 英字は全角→半角・小文字に統一（two/Two/TWO の揺れを吸収）
                ch in 'Ａ'..'Ｚ' -> sb.append('a' + (ch - 'Ａ'))
                ch in 'ａ'..'ｚ' -> sb.append('a' + (ch - 'ａ'))
                ch in 'A'..'Z' -> sb.append(ch + 32)
                ch in '０'..'９' -> sb.append(digitReading['0' + (ch - '０')])
                ch in '0'..'9' -> sb.append(digitReading[ch])
                digitReading.containsKey(ch) -> sb.append(digitReading[ch])
                ch == '倍' -> sb.append("バイ")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun handleResults(texts: List<String>) {
        if (texts.isEmpty()) {
            toast("聞き取れませんでした")
            return
        }
        val buttons = Prefs.loadButtons(this)
        for (raw in texts) {
            val t = normalize(raw)
            if (t.isEmpty()) continue
            for (b in buttons) {
                val hit = b.commands.any { cmd ->
                    val c = normalize(cmd)
                    c.isNotEmpty() && t.contains(c)
                }
                if (hit) {
                    executeTap(b)
                    return
                }
            }
        }
        toast("コマンドに一致しませんでした：「${texts.first()}」")
    }

    private fun executeTap(button: Prefs.TapButton) {
        if (!TapAccessibilityService.isEnabled()) {
            toast("ユーザー補助が未有効です。ボイスタップの画面から設定してください")
            return
        }
        val ok = TapAccessibilityService.tap(button.x, button.y)
        toast(if (ok) "${button.name}をタップしました" else "タップに失敗しました")
    }

    // ---------- 座標登録モード ----------

    private fun startRegistration() {
        if (registering) return
        if (!android.provider.Settings.canDrawOverlays(this)) {
            toast("オーバーレイ権限がありません")
            return
        }
        registering = true
        micButton?.visibility = View.GONE

        val (screenW, screenH) = screenSize()
        val items = Prefs.loadButtons(this)
        if (items.isEmpty()) {
            registering = false
            micButton?.visibility = View.VISIBLE
            toast("ボタンがありません。ボイスタップの画面からボタンを追加してください")
            return
        }
        // マーカーは小さめ（従来の半分）にして、ゲーム側のボタンを隠さず中心を合わせやすくする
        val mw = dp(55)
        val mh = dp(32)
        for (b in items) {
            val tv = TextView(this).apply {
                text = b.name
                setTextColor(Color.WHITE)
                textSize = 11f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(runCatching { Color.parseColor(b.color) }.getOrDefault(Color.DKGRAY))
                    alpha = 210
                }
            }
            val params = overlayParams(
                mw, mh,
                (b.x * screenW).toInt() - mw / 2,
                (b.y * screenH).toInt() - mh / 2
            )
            attachDrag(tv, params) { /* マーカーのタップでは何もしない */ }
            windowManager.addView(tv, params)
            markers.add(Triple(tv, params, b.id))
        }

        val btn = Button(this).apply {
            text = "保存して終了"
            setOnClickListener { endRegistration(save = true) }
        }
        val bp = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            screenW / 2 - dp(90), dp(48)
        )
        windowManager.addView(btn, bp)
        saveButton = btn
        saveParams = bp
        toast("マーカーをドラッグしてボタンの位置に合わせてください")
    }

    private fun endRegistration(save: Boolean) {
        if (!registering) return
        registering = false
        if (save) {
            val (screenW, screenH) = screenSize()
            val buttons = Prefs.loadButtons(this)
            val byId = buttons.associateBy { it.id }.toMutableMap()
            for ((view, params, id) in markers) {
                val old = byId[id] ?: continue
                val cx = ((params.x + view.width / 2f) / screenW).coerceIn(0f, 1f)
                val cy = ((params.y + view.height / 2f) / screenH).coerceIn(0f, 1f)
                byId[id] = old.copy(x = cx, y = cy)
            }
            Prefs.saveButtons(this, buttons.map { byId[it.id] ?: it })
            toast("位置を保存しました")
        }
        for ((view, _, _) in markers) runCatching { windowManager.removeView(view) }
        markers.clear()
        saveButton?.let { runCatching { windowManager.removeView(it) } }
        saveButton = null
        saveParams = null
        micButton?.visibility = View.VISIBLE
    }

    // ---------- ユーティリティ ----------

    private fun screenSize(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        showStatus(msg)
    }

    /** 結果メッセージを画面上部のオーバーレイラベルに3秒間表示する（タッチは素通し）。 */
    private fun showStatus(msg: String) {
        statusHandler.removeCallbacks(hideStatus)
        var view = statusView
        if (view == null) {
            view = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#E6000000"))
                }
            }
            val params = overlayParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                0, dp(56)
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            runCatching { windowManager.addView(view, params) }
            statusView = view
        }
        view.text = msg
        view.visibility = View.VISIBLE
        statusHandler.postDelayed(hideStatus, 3000)
    }

    companion object {
        const val ACTION_REGISTER = "com.mia.voicetap.REGISTER"
        const val ACTION_STOP = "com.mia.voicetap.STOP"
        private const val CHANNEL_ID = "voicetap_fg"
        private const val NOTIF_ID = 1

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, OverlayService::class.java))
        }

        fun startRegistration(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).apply { action = ACTION_REGISTER }
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, OverlayService::class.java).apply { action = ACTION_STOP }
            ctx.startService(i)
        }
    }
}

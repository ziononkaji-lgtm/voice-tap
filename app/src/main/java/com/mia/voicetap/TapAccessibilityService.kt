package com.mia.voicetap

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

/**
 * 登録座標へのタップを実行するだけのユーザー補助サービス。
 * 画面内容の取得は行わない（canRetrieveWindowContent=false）。
 */
class TapAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // イベント処理はしない
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** 割合座標 (0.0〜1.0) をタップする。成功したら true。 */
    fun tapRatio(xRatio: Float, yRatio: Float): Boolean {
        val metrics = resources.displayMetrics
        val x = (metrics.widthPixels * xRatio).coerceIn(0f, metrics.widthPixels - 1f)
        val y = (metrics.heightPixels * yRatio).coerceIn(0f, metrics.heightPixels - 1f)
        val path = Path().apply { moveTo(x, y) }
        // ゲーム側がタッチを取りこぼさないよう、通常のタップより長めに押す（80ms→180ms）。
        // 倍率ボタンを二重に押す事故を避けるため、回数は1回のままにする
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 180))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile
        var instance: TapAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null

        fun tap(xRatio: Float, yRatio: Float): Boolean =
            instance?.tapRatio(xRatio, yRatio) ?: false
    }
}

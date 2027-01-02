package com.example.mactvlauncher

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView

class MacTvRemoteService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MacTvRemoteService? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentOverlayView: View? = null
    private var removeOverlayRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        WebServerForegroundService.start(applicationContext)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        removeCurrentOverlay()
        if (instance == this) instance = null
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun showBigOverlayMessage(text: String, durationMs: Long = 5000L) {
        mainHandler.post {
            val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return@post
            removeCurrentOverlay()

            val card = buildStyledTvOverlayCard(this, text)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            try {
                card.alpha = 0f
                card.scaleX = 0.9f
                card.scaleY = 0.9f
                wm.addView(card, params)
                currentOverlayView = card
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).start()

                val r = Runnable {
                    val v = currentOverlayView ?: return@Runnable
                    v.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(220).withEndAction {
                        removeCurrentOverlay()
                    }.start()
                }
                removeOverlayRunnable = r
                mainHandler.postDelayed(r, durationMs)
            } catch (_: Exception) {}
        }
    }

    private fun removeCurrentOverlay() {
        removeOverlayRunnable?.let { mainHandler.removeCallbacks(it) }
        removeOverlayRunnable = null
        val view = currentOverlayView ?: return
        currentOverlayView = null
        try {
            val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
            wm?.removeView(view)
        } catch (_: Exception) {}
    }
}

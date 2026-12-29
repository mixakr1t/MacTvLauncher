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
        if (LauncherPrefs(applicationContext).load().alwaysOnServer) {
            WebServerManager.start(applicationContext)
        }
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

            val density = resources.displayMetrics.density
            val padH = (44 * density).toInt()
            val padV = (28 * density).toInt()

            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28 * density
                setColor(Color.parseColor("#EB14141E"))
                setStroke((2 * density).toInt(), Color.parseColor("#990A84FF"))
            }

            val tv = TextView(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 38f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = bg
                setPadding(padH, padV, padH, padV)
                maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            }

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
                wm.addView(tv, params)
                currentOverlayView = tv
                val r = Runnable { removeCurrentOverlay() }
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

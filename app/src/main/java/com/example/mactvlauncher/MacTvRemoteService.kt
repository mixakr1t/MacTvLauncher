package com.example.mactvlauncher

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class MacTvRemoteService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MacTvRemoteService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Держим веб-сервер живым в фоне, пока ты смотришь кино
        if (LauncherPrefs(applicationContext).load().alwaysOnServer) {
            WebServerManager.start(applicationContext)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
}

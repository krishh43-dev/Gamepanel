package com.krish.advancegamespace

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

// Reports which app is in front, only when the window changes (no polling, no screen content read).
class AccessService : AccessibilityService() {

    override fun onServiceConnected() {
        FocusTracker.connected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // Our own windows and the status bar / shade are not "the app in front".
        if (pkg == packageName || pkg == "com.android.systemui") return
        // Keyboards and permission dialogs pop up over a game; they are not "leaving the game".
        if (pkg.contains("inputmethod") || pkg.contains("permissioncontroller")) return
        FocusTracker.fg = pkg
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        FocusTracker.connected = false
        FocusTracker.fg = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        FocusTracker.connected = false
        super.onDestroy()
    }
}

package com.openjarvis.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

class PhoneControlService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onServiceConnected() { instance = this }

    fun launchApp(packageName: String): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun runAction(action: String): Boolean = when (action) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        else -> false
    }

    fun swipe(direction: String): Boolean {
        // Use the actual display dimensions instead of fixed 1080p coordinates.
        // This keeps gestures usable across Redmi and other Android screen sizes.
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        val cx = width * 0.5f
        val cy = height * 0.55f
        val marginX = width * 0.16f
        val top = height * 0.22f
        val bottom = height * 0.82f
        val points = when (direction) {
            "up" -> floatArrayOf(cx, bottom, cx, top)
            "down" -> floatArrayOf(cx, top, cx, bottom)
            "left" -> floatArrayOf(width - marginX, cy, marginX, cy)
            "right" -> floatArrayOf(marginX, cy, width - marginX, cy)
            else -> return false
        }
        val path = Path().apply { moveTo(points[0], points[1]); lineTo(points[2], points[3]) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: PhoneControlService? = null
            private set
    }
}
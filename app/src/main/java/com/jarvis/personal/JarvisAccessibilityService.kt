package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Opt-in accessibility bridge for voice-driven navigation.
 * Android requires the user to enable this service manually in Settings.
 */
class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: JarvisAccessibilityService? = null

        fun isEnabled(): Boolean = active != null

        fun global(action: String): Boolean {
            val service = active ?: return false
            val globalAction = when (action) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                "recents" -> GLOBAL_ACTION_RECENTS
                "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                "power" -> GLOBAL_ACTION_POWER_DIALOG
                else -> return false
            }
            return service.performGlobalAction(globalAction)
        }

        fun clickVisibleText(text: String): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow ?: return false
            fun clean(value: CharSequence?): String = java.text.Normalizer
                .normalize(value?.toString()?.lowercase(java.util.Locale.ROOT).orEmpty(), java.text.Normalizer.Form.NFD)
                .replace("\\p{Mn}+".toRegex(), "")
                .replace("[^a-z0-9 ]".toRegex(), " ")
                .replace("\\s+".toRegex(), " ").trim()
            val target = clean(text)
            if (target.isBlank()) return false
            var best: AccessibilityNodeInfo? = null
            var bestScore = 0
            fun inspect(node: AccessibilityNodeInfo) {
                val label = clean(node.text).ifBlank { clean(node.contentDescription) }
                if (label.isNotBlank() && (label == target || label.contains(target) || target.contains(label))) {
                    val score = (if (label == target) 100 else 50) +
                        (if (node.isClickable) 20 else 0) + (if (node.isEnabled) 10 else 0)
                    if (score > bestScore) {
                        bestScore = score
                        best = AccessibilityNodeInfo.obtain(node)
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(::inspect)
            }
            inspect(root)
            var node = best
            while (node != null) {
                if (node.isEnabled && node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                val parent = node.parent
                node.recycle()
                node = parent
            }
            val bounds = android.graphics.Rect()
            best?.getBoundsInScreen(bounds)
            best?.recycle()
            if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
                .build()
            return service.dispatchGesture(gesture, null, null)
        }

        fun swipe(direction: String): Boolean {
            val service = active ?: return false
            val width = service.resources.displayMetrics.widthPixels.toFloat()
            val height = service.resources.displayMetrics.heightPixels.toFloat()
            val x = width * 0.5f
            val y = height * 0.5f
            val path = Path().apply {
                when (direction) {
                    "down" -> { moveTo(x, height * 0.78f); lineTo(x, height * 0.28f) }
                    "up" -> { moveTo(x, height * 0.28f); lineTo(x, height * 0.78f) }
                    "left" -> { moveTo(width * 0.82f, y); lineTo(width * 0.18f, y) }
                    "right" -> { moveTo(width * 0.18f, y); lineTo(width * 0.82f, y) }
                    else -> return false
                }
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
                .build()
            return service.dispatchGesture(gesture, null, null)
        }

        fun scroll(forward: Boolean): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow
            if (root != null) {
                val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                fun visit(node: AccessibilityNodeInfo): Boolean {
                    if (node.isScrollable && node.performAction(action)) return true
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        if (visit(child)) return true
                    }
                    return false
                }
                if (visit(root)) return true
            }
            return swipe(if (forward) "down" else "up")

        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }

    override fun onInterrupt() { }

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}

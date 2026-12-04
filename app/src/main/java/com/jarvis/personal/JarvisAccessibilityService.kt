package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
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
            val matches = root.findAccessibilityNodeInfosByText(text)
            for (match in matches) {
                var node: AccessibilityNodeInfo? = match
                while (node != null) {
                    if (node.isClickable && node.isEnabled) {
                        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    node = node.parent
                }
            }
            return false
        }

        fun scroll(forward: Boolean): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow ?: return false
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
            return visit(root)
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

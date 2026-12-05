package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Opt-in accessibility bridge for voice-driven navigation.
 * Android requires the user to enable this service manually in Settings.
 */
class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var active: JarvisAccessibilityService? = null
        private val gestureHandler = Handler(Looper.getMainLooper())

        private fun dispatchWithRetry(
            service: JarvisAccessibilityService,
            gesture: GestureDescription,
            retriesLeft: Int = 1
        ): Boolean {
            return service.dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) { }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (retriesLeft > 0) {
                        gestureHandler.postDelayed({
                            if (active === service) {
                                dispatchWithRetry(service, gesture, retriesLeft - 1)
                            }
                        }, 250)
                    }
                }
            }, null)
        }

        fun isEnabled(): Boolean = active != null

        /** Lee solo el texto que la aplicación actualmente visible expone mediante Accesibilidad. */
        fun captureVisibleScreen(): Pair<String, String>? {
            val service = active ?: return null
            val root = service.rootInActiveWindow ?: return null
            val packageName = root.packageName?.toString().orEmpty()
            if (packageName.isBlank() || packageName == service.packageName) return null
            val values = LinkedHashSet<String>()
            var total = 0
            fun inspect(node: AccessibilityNodeInfo) {
                if (values.size >= 180 || total >= 9000) return
                if (node.isVisibleToUser) {
                    val text = node.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    for (value in listOf(text, desc)) {
                        if (value.length in 3..500 && values.add(value)) total += value.length
                    }
                }
                for (i in 0 until node.childCount) {
                    if (values.size >= 180 || total >= 9000) break
                    node.getChild(i)?.let(::inspect)
                }
            }
            inspect(root)
            if (values.isEmpty()) return null
            val appName = try {
                service.packageManager.getApplicationLabel(service.packageManager.getApplicationInfo(packageName, 0)).toString()
            } catch (_: Exception) { packageName.substringAfterLast('.') }
            return appName to values.joinToString("\n").take(9000)
        }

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

        fun clickVisibleTextAny(labels: Array<String>): Boolean {
            for (label in labels) {
                if (clickVisibleText(label)) return true
            }
            return false
        }

        fun clickWhatsAppSendButton(): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != "com.whatsapp") return false

            fun clean(value: CharSequence?): String = java.text.Normalizer
                .normalize(value?.toString()?.lowercase(java.util.Locale.ROOT).orEmpty(), java.text.Normalizer.Form.NFD)
                .replace("\\p{Mn}+".toRegex(), "")
                .replace("[^a-z0-9 ]".toRegex(), " ")
                .replace("\\s+".toRegex(), " ").trim()

            var target: AccessibilityNodeInfo? = null
            var score = 0
            fun inspect(node: AccessibilityNodeInfo) {
                val id = node.viewIdResourceName?.lowercase(java.util.Locale.ROOT).orEmpty()
                val label = clean(node.contentDescription).ifBlank { clean(node.text) }
                val idMatch = id.endsWith(":id/send") || id.endsWith(":id/send_button") ||
                    id.endsWith(":id/send_btn") || id.contains("send_message")
                val labelMatch = label in setOf("enviar", "send", "mandar", "send message", "enviar mensaje")
                val candidateScore = (if (idMatch) 100 else 0) + (if (labelMatch) 50 else 0) +
                    (if (node.isClickable) 20 else 0) + (if (node.isEnabled) 10 else 0)
                if (candidateScore > score) {
                    score = candidateScore
                    target = AccessibilityNodeInfo.obtain(node)
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(::inspect)
            }
            inspect(root)
            if (score == 0) return false

            val bounds = android.graphics.Rect()
            target?.getBoundsInScreen(bounds)
            var node = target
            while (node != null) {
                if (node.isEnabled && node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                node = node.parent
            }
            if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
                .build()
            return dispatchWithRetry(service, gesture)
        }

        fun controlWhatsAppCall(answer: Boolean): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != "com.whatsapp" &&
                root.packageName?.toString() != "com.whatsapp.w4b") return false

            fun clean(value: CharSequence?): String = java.text.Normalizer
                .normalize(value?.toString()?.lowercase(java.util.Locale.ROOT).orEmpty(), java.text.Normalizer.Form.NFD)
                .replace("\\p{Mn}+".toRegex(), "")
                .replace("[^a-z0-9 ]".toRegex(), " ")
                .replace("\\s+".toRegex(), " ").trim()

            val labels = if (answer) setOf("contestar", "responder", "aceptar", "answer", "accept", "unirse")
                else setOf("colgar", "finalizar llamada", "terminar llamada", "end call", "hang up", "finalizar")
            val idHints = if (answer) listOf("answer", "accept", "incoming_call")
                else listOf("hangup", "hang_up", "end_call", "endcall")
            var target: AccessibilityNodeInfo? = null
            var bestScore = 0
            fun inspect(node: AccessibilityNodeInfo) {
                val id = node.viewIdResourceName?.lowercase(java.util.Locale.ROOT).orEmpty()
                val label = clean(node.contentDescription).ifBlank { clean(node.text) }
                val idMatch = idHints.any { id.contains(it) }
                val labelMatch = labels.any { label == it || label.contains(it) }
                val score = (if (idMatch) 100 else 0) + (if (labelMatch) 60 else 0) +
                    (if (node.isClickable) 20 else 0) + (if (node.isEnabled) 10 else 0)
                if (score > bestScore) {
                    bestScore = score
                    target = AccessibilityNodeInfo.obtain(node)
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(::inspect)
            }
            inspect(root)
            if (bestScore == 0) return false
            val bounds = android.graphics.Rect()
            target?.getBoundsInScreen(bounds)
            var node = target
            while (node != null) {
                if (node.isEnabled && node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                node = node.parent
            }
            if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
                .build()
            return dispatchWithRetry(service, gesture)
        }

        fun playFirstYouTubeMusicResult(): Boolean {
            val service = active ?: return false
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != "com.google.android.apps.youtube.music") return false
            val metrics = service.resources.displayMetrics
            val screenArea = metrics.widthPixels.toLong() * metrics.heightPixels.toLong()
            var best: AccessibilityNodeInfo? = null
            var bestTop = Int.MAX_VALUE
            var bestArea = 0L
            fun inspect(node: AccessibilityNodeInfo) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                val area = bounds.width().toLong() * bounds.height().toLong()
                val label = (node.text?.toString() + " " + node.contentDescription?.toString()).trim()
                val inResults = bounds.top > metrics.heightPixels * 0.16 &&
                    bounds.top < metrics.heightPixels * 0.78 &&
                    bounds.width() > metrics.widthPixels * 0.45 &&
                    area > screenArea / 18 &&
                    label.isNotBlank()
                if (node.isVisibleToUser && node.isEnabled && node.isClickable && inResults &&
                    (bounds.top < bestTop || (bounds.top == bestTop && area > bestArea))) {
                    best = AccessibilityNodeInfo.obtain(node)
                    bestTop = bounds.top
                    bestArea = area
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(::inspect)
            }
            inspect(root)
            var target = best
            while (target != null) {
                if (target.isEnabled && target.isClickable &&
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                target = target.parent
            }
            val bounds = android.graphics.Rect()
            best?.getBoundsInScreen(bounds)
            if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
                .build()
            return dispatchWithRetry(service, gesture)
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
            val bounds = android.graphics.Rect()
            best?.getBoundsInScreen(bounds)
            var node = best
            while (node != null) {
                if (node.isEnabled && node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                node = node.parent
            }
            if (bounds.isEmpty || bounds.width() <= 0 || bounds.height() <= 0) return false
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
                .build()
            return dispatchWithRetry(service, gesture)
        }

        fun swipe(direction: String): Boolean {
            val service = active ?: return false
            val width = service.resources.displayMetrics.widthPixels.toFloat()
            val height = service.resources.displayMetrics.heightPixels.toFloat()
            val x = width * 0.5f
            val y = height * 0.5f
            val path = Path().apply {
                when (direction) {
                    // La dirección describe el movimiento del dedo, no el desplazamiento del contenido.
                    "down" -> { moveTo(x, height * 0.28f); lineTo(x, height * 0.78f) }
                    "up" -> { moveTo(x, height * 0.78f); lineTo(x, height * 0.28f) }
                    "left" -> { moveTo(width * 0.82f, y); lineTo(width * 0.18f, y) }
                    "right" -> { moveTo(width * 0.18f, y); lineTo(width * 0.82f, y) }
                    else -> return false
                }
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 450))
                .build()
            return dispatchWithRetry(service, gesture)
        }

        fun scroll(forward: Boolean): Boolean {
            // A direct swipe works across more app layouts than ACTION_SCROLL, which
            // can report success even when the visible screen does not move.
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

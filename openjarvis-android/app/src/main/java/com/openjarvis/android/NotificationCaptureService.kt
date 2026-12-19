package com.openjarvis.android

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Optional notification access. Keeps a short local-only digest. */
class NotificationCaptureService : NotificationListenerService() {
    override fun onNotificationPosted(item: StatusBarNotification) {
        if (item.packageName == packageName || item.isOngoing) return
        val extras = item.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        if (item.notification.category == Notification.CATEGORY_TRANSPORT) return
        val entry = JSONObject()
            .put("app", item.packageName.take(80))
            .put("title", title.take(180))
            .put("text", text.take(500))
            .put("time", System.currentTimeMillis())
        synchronized(LOCK) {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = runCatching { JSONArray(prefs.getString(KEY_ITEMS, "[]") ?: "[]") }.getOrDefault(JSONArray())
            val next = JSONArray()
            val start = (old.length() - MAX_ITEMS + 1).coerceAtLeast(0)
            for (i in start until old.length()) next.put(old.getJSONObject(i))
            next.put(entry)
            prefs.edit().putString(KEY_ITEMS, next.toString()).apply()
        }
    }

    companion object {
        private const val PREFS = "openjarvis_notifications"
        private const val KEY_ITEMS = "items"
        private const val MAX_ITEMS = 40
        private val LOCK = Any()

        fun clear(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ITEMS).apply()
        }

        fun summary(context: Context, limit: Int = 12): String {
            val array = runCatching {
                JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ITEMS, "[]") ?: "[]")
            }.getOrDefault(JSONArray())
            if (array.length() == 0) return "No tengo notificaciones recientes guardadas. Activa el acceso a notificaciones de OpenJarvis y espera a recibir alguna."
            val formatter = SimpleDateFormat("HH:mm", Locale("es", "SV"))
            val lines = (maxOf(0, array.length() - limit) until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val title = item.optString("title")
                val body = item.optString("text")
                val app = item.optString("app").substringAfterLast('.')
                val time = formatter.format(Date(item.optLong("time")))
                val bodySuffix = if (body.isNotBlank()) ": " + body else ""
                "[$time · $app] " + title + bodySuffix
            }
            return "Notificaciones recientes guardadas localmente:\n" + lines.joinToString("\n")
        }
    }
}

package com.jarvis.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro local y privado de notificaciones recibidas desde las aplicaciones
 * que Android permite a JARVIS observar. No lee bases de datos internas de apps.
 */
object DailyPlanJournal {
    private const val PREFS = "jarvis_daily_plan"
    private const val KEY = "notification_history"
    private const val MAX_ITEMS = 250

    @Synchronized
    fun remember(context: Context, app: String, sender: String, message: String, timestamp: Long = System.currentTimeMillis()) {
        val clean = message.replace(Regex("\\s+"), " ").trim().take(700)
        if (clean.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        val start = (old.length() - MAX_ITEMS + 1).coerceAtLeast(0)
        for (i in start until old.length()) next.put(old.getJSONObject(i))
        val item = JSONObject()
            .put("app", app.take(80))
            .put("sender", sender.take(100))
            .put("message", clean)
            .put("time", timestamp)
        next.put(item)
        prefs.edit().putString(KEY, next.toString()).apply()
    }

    fun summarizeVisibleScreen(appName: String, visibleText: String): String {
        val keywords = listOf(
            "pendiente", "tienes que", "debes", "recuerda", "no olvides", "entregar",
            "recoger", "pagar", "comprar", "llevar", "hacer", "fecha limite", "fecha límite",
            "vence", "vencimiento", "mañana", "hoy", "cita", "reunion", "reunión",
            "turno", "trabajo", "reservacion", "reserva", "confirmar", "por hacer",
            "to do", "task", "due", "deadline", "reminder", "assignment"
        )
        val candidates = visibleText.split(Regex("[\\n•|]+"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { line -> line.length in 5..260 &&
                keywords.any { line.contains(it, ignoreCase = true) } &&
                !line.equals(appName, ignoreCase = true) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(12)
        if (candidates.isEmpty()) {
            return "He revisado el texto visible de $appName, pero no encontré tareas o fechas claras. Abre la sección de tareas, calendario o mensajes y vuelve a intentarlo."
        }
        return buildString {
            append("En $appName encontré estos posibles pendientes en la pantalla actual. ")
            candidates.forEachIndexed { index, line -> append(index + 1).append(". ").append(line).append(". ") }
            append("Son coincidencias del texto visible; comprueba los detalles antes de actuar.")
        }.take(1700)
    }

    @Synchronized
    fun summaryToday(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val history = try { JSONArray(prefs.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        val day = SimpleDateFormat("yyyyMMdd", Locale("es", "SV")).format(Date())
        val seen = LinkedHashSet<String>()
        val urgent = mutableListOf<String>()
        val tasks = mutableListOf<String>()
        val appointments = mutableListOf<String>()
        val work = mutableListOf<String>()
        val relevant = mutableListOf<String>()
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            if (SimpleDateFormat("yyyyMMdd", Locale("es", "SV")).format(Date(item.optLong("time"))) != day) continue
            val msg = item.optString("message").trim()
            if (msg.isBlank()) continue
            val key = msg.lowercase(Locale.ROOT)
            if (!seen.add(key)) continue
            val app = item.optString("app", "una aplicación")
            val sender = item.optString("sender")
            val line = buildString {
                if (sender.isNotBlank()) append("$sender: ")
                append(msg)
                append(" (")
                append(app)
                append(")")
            }.take(260)
            val lower = msg.lowercase(Locale.ROOT)
            when {
                listOf("urgente", "asap", "inmediatamente", "lo antes posible", "emergencia", "ahora mismo").any { lower.contains(it) } -> urgent.add(line)
                listOf("trabajo", "trabajar", "turno", "jefe", "oficina", "entrada laboral").any { lower.contains(it) } -> work.add(line)
                listOf("cita", "reunion", "reunión", "consulta", "doctor", "dentista", "entrevista").any { lower.contains(it) } -> appointments.add(line)
                listOf("tienes que", "debes", "recuerda", "no olvides", "pendiente", "entregar", "recoger", "pagar", "comprar", "llevar", "hacer").any { lower.contains(it) } -> tasks.add(line)
                else -> relevant.add(line)
            }
        }
        if (urgent.isEmpty() && tasks.isEmpty() && appointments.isEmpty() && work.isEmpty() && relevant.isEmpty()) {
            return "Hoy no encuentro compromisos en las notificaciones que he recibido. Si esperabas algo, revisa que JARVIS tenga acceso a las notificaciones de tus aplicaciones."
        }
        return buildString {
            append("Esto es lo que encuentro para hoy. ")
            fun addSection(label: String, values: List<String>) {
                if (values.isNotEmpty()) {
                    append(label).append(". ")
                    values.take(4).forEachIndexed { index, value ->
                        append(index + 1).append(". ").append(value).append(". ")
                    }
                }
            }
            addSection("Primero, lo urgente", urgent)
            addSection("Trabajo", work)
            addSection("Citas y reuniones", appointments)
            addSection("Tareas y pendientes", tasks)
            if (relevant.isNotEmpty()) append("Otros mensajes de hoy que podrían ser importantes. ").append(relevant.take(2).joinToString(". ")).append(". ")
            append("Este resumen se basa en notificaciones recibidas hoy, no en el contenido completo de todas tus aplicaciones.")
        }.take(1800)
    }
}

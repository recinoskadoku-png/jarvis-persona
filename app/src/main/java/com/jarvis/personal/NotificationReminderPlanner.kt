package com.jarvis.personal

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Programa recordatorios locales a partir de horas explícitas en notificaciones. */
object NotificationReminderPlanner {
    private val locale = Locale("es", "SV")
    private val timePattern = Regex(
        "(?:a las|para las|a la|para la|hora)\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|de la manana|de la tarde|de la noche|de la madrugada)?|\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b"
    )

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(locale), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("[^a-z0-9: ]".toRegex(), " ")
            .replace("\\s+".toRegex(), " ")
            .trim()

    fun isWorkInstruction(message: String): Boolean {
        if (message.isBlank() || message.length > 1200) return false
        val text = normalize(message)
        val workTerms = listOf("trabajo", "trabajar", "turno", "oficina", "horario laboral", "entrar a trabajar", "salir del trabajo")
        val actionTerms = listOf("tienes que", "debes", "te toca", "vas a", "entra", "entrar", "ir a", "presentate", "presentarse", "manana", "hoy", "recuerda")
        return workTerms.any { text.contains(it) } && actionTerms.any { text.contains(it) }
    }

    private fun isWorkRelated(text: String): Boolean {
        val words = listOf("trabajo", "trabajar", "turno", "jefe", "jefa", "oficina", "entrada", "salida", "horario", "empleo", "marcar entrada", "marcar salida", "reunion laboral")
        return words.any { text.contains(it) }
    }

    private fun resolveDate(text: String, hourValue: Int, minute: Int, period: String): Calendar? {
        var hour = hourValue
        if (period == "pm" || period == "de la tarde" || period == "de la noche") {
            if (hour in 1..11) hour += 12
        } else if (period == "am" || period == "de la manana" || period == "de la madrugada") {
            if (hour == 12) hour = 0
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        val result = Calendar.getInstance()
        result.set(Calendar.HOUR_OF_DAY, hour)
        result.set(Calendar.MINUTE, minute)
        result.set(Calendar.SECOND, 0)
        result.set(Calendar.MILLISECOND, 0)
        when {
            text.contains("pasado manana") -> result.add(Calendar.DAY_OF_YEAR, 2)
            text.contains("manana") -> result.add(Calendar.DAY_OF_YEAR, 1)
            text.contains("hoy") -> Unit
            else -> {
                val days = listOf("domingo", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado")
                val target = days.indexOfFirst { text.contains(it) }
                if (target >= 0) {
                    val today = result.get(Calendar.DAY_OF_WEEK) - 1
                    var offset = (target - today + 7) % 7
                    if (offset == 0 && result.timeInMillis <= System.currentTimeMillis()) offset = 7
                    result.add(Calendar.DAY_OF_YEAR, offset)
                } else if (result.timeInMillis <= System.currentTimeMillis()) return null
            }
        }
        return result.takeIf { it.timeInMillis > System.currentTimeMillis() }
    }

    @Synchronized
    fun scheduleFromMessage(context: Context, packageName: String, conversationKey: String, sender: String, message: String): String? {
        if (message.isBlank() || message.length > 1200) return null
        val normalized = normalize(message)
        val match = timePattern.find(normalized) ?: return null
        val prefixed = match.groupValues[1].isNotBlank()
        val hour = (if (prefixed) match.groupValues[1] else match.groupValues[4]).toIntOrNull() ?: return null
        val minute = (if (prefixed) match.groupValues[2] else match.groupValues[5]).toIntOrNull() ?: 0
        val period = if (prefixed) match.groupValues[3] else ""
        val calendar = resolveDate(normalized, hour, minute, period) ?: return null
        val work = isWorkRelated(normalized)
        val label = if (work) "Trabajo" else "Hora importante"
        val from = sender.take(50).ifBlank { "un mensaje" }
        val snippet = message.replace(Regex("\\s+"), " ").take(180)
        val reminder = "$label · $from: $snippet"
        val stableId = (packageName + "|" + conversationKey + "|" + message + "|" + calendar.timeInMillis).hashCode()
        val preferences = context.getSharedPreferences("jarvis_message_reminders", Context.MODE_PRIVATE)
        if (preferences.getBoolean(stableId.toString(), false)) return null
        val intent = Intent(context, ReminderReceiver::class.java)
            .putExtra(ReminderReceiver.EXTRA_TEXT, reminder)
            .setData(Uri.parse("jarvis-reminder://message/$stableId"))
        val pending = PendingIntent.getBroadcast(context, stableId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pending)
        preferences.edit().putBoolean(stableId.toString(), true).apply()
        val whenText = SimpleDateFormat("EEEE d 'de' MMMM 'a las' HH:mm", locale).format(calendar.time)
        val kind = if (work) "un horario de trabajo" else "una hora importante"
        val wakeAt = calendar.timeInMillis - 2L * 60L * 60L * 1000L
        val wakeScheduled = work && WakeUpAlarmScheduler.scheduleAt(
            context, wakeAt, "Tienes que ir a trabajar a las " +
                SimpleDateFormat("HH:mm", locale).format(calendar.time)
        )
        val wakeText = if (wakeScheduled) {
            " También programé que JARVIS te despierte dos horas antes, a las " +
                SimpleDateFormat("HH:mm", locale).format(Date(wakeAt)) +
                " y te lea tus pendientes."
        } else if (work) {
            " No pude programar el despertador porque la hora de levantarte ya pasó o Android no permitió crear la alarma."
        } else ""
        return "Detecté $kind en un mensaje. Te recordaré: $whenText.$wakeText."
    }
}

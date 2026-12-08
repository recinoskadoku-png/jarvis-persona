package com.jarvis.personal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Publica un aviso local cuando llega una instrucción laboral sin hora definida. */
object WorkMessageAlert {
    private const val CHANNEL_ID = "jarvis_work_messages"

    @Synchronized
    fun notify(context: Context, packageName: String, conversationKey: String, sender: String, message: String) {
        val fingerprint = (packageName + "|" + conversationKey + "|" + sender + "|" + message).hashCode()
        val prefs = context.getSharedPreferences("jarvis_work_alerts", Context.MODE_PRIVATE)
        if (prefs.getBoolean(fingerprint.toString(), false)) return

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Avisos de trabajo de JARVIS",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Avisos cuando un mensaje indica que tienes que ir a trabajar sin especificar la hora."
                }
            )
        }

        val open = PendingIntent.getActivity(
            context,
            fingerprint,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val detail = buildString {
            append("Detecté un mensaje que parece indicar que tienes que ir a trabajar, pero no especifica una hora. ")
            if (sender.isNotBlank()) append("Remitente: ").append(sender).append(". ")
            append(message.replace(Regex("\\s+"), " ").take(240))
            append(" Dime a qué hora quieres que te lo recuerde.")
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("JARVIS · Posible turno de trabajo")
            .setContentText("Hay un mensaje sobre trabajo sin hora definida.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(fingerprint, notification)
            prefs.edit().putBoolean(fingerprint.toString(), true).apply()
        } catch (_: SecurityException) {
            // Si Android bloquea las notificaciones, el servicio aún puede avisar por voz.
        }
    }
}

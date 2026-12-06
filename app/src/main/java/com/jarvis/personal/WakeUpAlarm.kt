package com.jarvis.personal

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object WakeUpAlarmScheduler {
    fun scheduleAt(context: Context, triggerAtMillis: Long, label: String): Boolean {
        if (triggerAtMillis <= System.currentTimeMillis()) return false
        val requestCode = (triggerAtMillis / 60000L).hashCode()
        val showIntent = PendingIntent.getActivity(
            context, requestCode,
            Intent(context, WakeUpActivity::class.java)
                .putExtra(WakeUpActivity.EXTRA_LABEL, label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmIntent = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, WakeUpAlarmReceiver::class.java)
                .putExtra(WakeUpActivity.EXTRA_LABEL, label)
                .setAction("com.jarvis.personal.WAKE_UP_$requestCode"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return try {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent), alarmIntent)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}

class WakeUpAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val label = intent?.getStringExtra(WakeUpActivity.EXTRA_LABEL) ?: "Tu alarma"
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "jarvis_wakeup"
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "Despertador hablado de JARVIS", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val fullScreen = PendingIntent.getActivity(
            context, 901,
            Intent(context, WakeUpActivity::class.java)
                .putExtra(WakeUpActivity.EXTRA_LABEL, label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("¡Buenos días! · JARVIS")
            .setContentText("Es hora de levantarte. Preparando tus pendientes.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$label. Es hora de levantarte. Toca para escuchar tus pendientes."))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(fullScreen)
            .setAutoCancel(true)
            .build()
        manager.notify(901, notification)
    }
}

class WakeUpActivity : android.app.Activity() {
    companion object {
        const val EXTRA_LABEL = "jarvis_wakeup_label"
    }

    private var tts: TextToSpeech? = null
    private var spokenText = ""

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "Tu alarma"
        val summary = DailyPlanJournal.summaryToday(this)
        spokenText = "¡Buenos días! Es hora de levantarte. $label. Estos son tus pendientes de hoy. $summary"
        setContentView(TextView(this).apply {
            text = spokenText
            textSize = 21f
            setPadding(32, 48, 32, 48)
            setTextIsSelectable(true)
        })
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("es", "SV")
                tts?.setSpeechRate(0.96f)
                tts?.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, "jarvis_wakeup_summary")
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}

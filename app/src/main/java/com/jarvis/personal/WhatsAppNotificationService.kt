package com.jarvis.personal

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.os.Bundle
import java.util.Locale

class WhatsAppNotificationService : NotificationListenerService() {
    private var tts: TextToSpeech? = null
    private var ready = false

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.language = Locale("es", "SV")
                tts?.setSpeechRate(0.92f)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.whatsapp" && sbn.packageName != "com.whatsapp.w4b") return
        val extras: Bundle = sbn.notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (sender.isBlank() || text.isBlank()) return
        if (text.equals("新消息", ignoreCase = true)) return
        WhatsAppReplyBridge.rememberNotification(sender, text)

        val replyAction = sbn.notification.actions
            ?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
        if (replyAction != null) WhatsAppReplyBridge.remember(replyAction, sender)

        val announcement = "Jonathan, tienes un WhatsApp. Mensaje de $sender. $text"
        if (ready) {
            tts?.speak(announcement, TextToSpeech.QUEUE_ADD, null, "wa-${sbn.key}")
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}

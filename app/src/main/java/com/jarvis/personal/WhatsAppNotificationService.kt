package com.jarvis.personal

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification
import android.app.RemoteInput
import android.os.Bundle
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Local, opt-in notification reader.
 * Notification access is granted/revoked by the user in Android Settings.
 * Notification text is spoken locally and is not forwarded to the cloud.
 */
class WhatsAppNotificationService : NotificationListenerService() {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val recentlyAnnounced = LinkedHashSet<String>()

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.language = Locale("es", "SV")
                tts?.setSpeechRate(0.96f)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Ignore JARVIS's own foreground/service notifications and silent group summaries.
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras: Bundle = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = buildString {
            val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val normal = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.map { it.toString().trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            val primary = big.ifBlank { normal }
            if (primary.isNotBlank()) append(primary)
            else if (lines.isNotEmpty()) append(lines.joinToString(". "))
        }.trim()

        if (title.isBlank() && body.isBlank()) return
        val fingerprint = "${sbn.key}|${sbn.postTime}|${title}|${body}"
        synchronized(recentlyAnnounced) {
            if (!recentlyAnnounced.add(fingerprint)) return
            while (recentlyAnnounced.size > 100) {
                recentlyAnnounced.remove(recentlyAnnounced.first())
            }
        }

        val isWhatsApp = sbn.packageName == "com.whatsapp" ||
            sbn.packageName == "com.whatsapp.w4b"
        val replyAction = notification.actions
            ?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
        if (isWhatsApp) {
            if (title.isNotBlank() && body.isNotBlank()) {
                WhatsAppReplyBridge.rememberNotification(title, body)
            }
            if (replyAction != null && title.isNotBlank()) {
                WhatsAppReplyBridge.remember(replyAction, title)
            }
        }

        // Guardar un historial local para responder preguntas sobre el día.
        // Solo contiene el texto visible en notificaciones permitidas por Android.
        if (body.isNotBlank()) {
            val appLabel = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (_: Exception) { sbn.packageName.substringAfterLast('.') }
            DailyPlanJournal.remember(this, appLabel, title, body, sbn.postTime)
        }

        // Guardar acción de respuesta rápida para comandos de voz confirmados.
        if (replyAction != null && title.isNotBlank()) {
            GenericReplyBridge.remember(sbn.packageName, title, replyAction)
        }

        // Auto-reply only to clear availability questions, in message notifications
        // that expose an explicit RemoteInput action. One reply per conversation/hour.
        if (replyAction != null && body.isNotBlank()) {
            JarvisAutoReply.tryReply(
                context = this,
                packageName = sbn.packageName,
                conversationKey = sbn.key,
                category = notification.category,
                action = replyAction,
                message = body
            )
        }

        // Detectar horas y horarios laborales en mensajes de cualquier app notificada.
        // Solo se programa si la fecha/hora futura puede determinarse sin adivinar.
        if (body.isNotBlank()) {
            val reminderAnnouncement = NotificationReminderPlanner.scheduleFromMessage(
                context = this,
                packageName = sbn.packageName,
                conversationKey = sbn.key,
                sender = title,
                message = body
            )
            if (reminderAnnouncement != null && ready) {
                tts?.speak(reminderAnnouncement, TextToSpeech.QUEUE_ADD, null, "message-reminder-${sbn.key}")
            } else if (NotificationReminderPlanner.isWorkInstruction(body)) {
                // Aviso persistente aunque el mensaje no incluya una hora concreta.
                WorkMessageAlert.notify(this, sbn.packageName, sbn.key, title, body)
                if (ready) {
                    tts?.speak(
                        "Atención. Este mensaje parece indicar que tienes que ir a trabajar, pero no veo una hora clara. Dime cuándo quieres que te lo recuerde.",
                        TextToSpeech.QUEUE_ADD,
                        null,
                        "work-message-${sbn.key}"
                    )
                }
            }
        }

        val appName = try {
            val appInfo = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            sbn.packageName.substringAfterLast('.')
        }
        val announcement = buildString {
            append("Notificación de ")
            append(appName)
            if (title.isNotBlank()) {
                append(". ")
                append(title)
            }
            if (body.isNotBlank() && !body.equals(title, ignoreCase = true)) {
                append(". ")
                append(body)
            }
        }
        if (ready) {
            tts?.speak(announcement, TextToSpeech.QUEUE_ADD, null, "notification-${sbn.key}")
        }
    }

    override fun onDestroy() {
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}

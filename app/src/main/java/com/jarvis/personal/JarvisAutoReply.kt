package com.jarvis.personal

import android.app.Notification
import android.app.RemoteInput
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.text.Normalizer
import java.util.Locale

/**
 * Respuestas automáticas muy limitadas y locales.
 * Solo contesta preguntas claras sobre disponibilidad, usando una plantilla fija.
 */
object JarvisAutoReply {
    private const val COOLDOWN_MS = 60L * 60L * 1000L
    private const val TEMPLATE =
        "¡Hola! Ahora estoy ocupado. Ya recibí tu mensaje y te responderé en cuanto pueda."

    private val lastReplyAt = LinkedHashMap<String, Long>()

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("[^a-z0-9 ]".toRegex(), " ")
            .replace("\\s+".toRegex(), " ")
            .trim()

    private fun isMessagingNotification(packageName: String, category: String?): Boolean {
        val knownMessagingApps = setOf(
            "com.whatsapp", "com.whatsapp.w4b",
            "org.telegram.messenger", "org.thoughtcrime.securesms",
            "com.facebook.orca", "com.google.android.apps.messaging"
        )
        return category == Notification.CATEGORY_MESSAGE ||
            category == Notification.CATEGORY_SOCIAL ||
            packageName in knownMessagingApps
    }

    private fun isClearAvailabilityQuestion(message: String): Boolean {
        val text = normalize(message)
        if (text.isBlank() || text.length > 500) return false

        // Nunca automatizar códigos, contraseñas, asuntos financieros o mensajes urgentes.
        val sensitive = listOf(
            "codigo", "verification", "verificacion", "otp", "contrasena", "password",
            "banco", "transferencia", "pago", "dinero", "urgente", "emergencia",
            "hospital", "accidente", "policia", "fallecio", " fallecimiento "
        )
        if (sensitive.any { text.contains(it) }) return false

        val availabilityPhrases = listOf(
            "estas disponible", "estas libre", "estas ocupado",
            "puedes hablar", "puedo hablar contigo", "tienes un momento",
            "me puedes atender", "puedes contestar", "puedes responder",
            "te puedo llamar", "puedo llamarte", "puedes tomar mi llamada",
            "estas ahi", "puedes conversar"
        )
        return availabilityPhrases.any { text.contains(it) }
    }

    @Synchronized
    fun tryReply(
        context: Context,
        packageName: String,
        conversationKey: String,
        category: String?,
        action: Notification.Action,
        message: String
    ): Boolean {
        if (!isMessagingNotification(packageName, category)) return false
        if (!isClearAvailabilityQuestion(message)) return false
        val inputs = action.remoteInputs?.takeIf { it.isNotEmpty() } ?: return false
        val now = System.currentTimeMillis()
        val key = "$packageName|$conversationKey"
        val previous = lastReplyAt[key] ?: 0L
        if (now - previous < COOLDOWN_MS) return false

        return try {
            val fillInIntent = Intent()
            val results = Bundle().apply {
                inputs.forEach { putCharSequence(it.resultKey, TEMPLATE) }
            }
            RemoteInput.addResultsToIntent(inputs, fillInIntent, results)
            action.actionIntent.send(context, 0, fillInIntent)
            lastReplyAt[key] = now
            while (lastReplyAt.size > 200) {
                val oldest = lastReplyAt.entries.minByOrNull { it.value }?.key ?: break
                lastReplyAt.remove(oldest)
            }
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}

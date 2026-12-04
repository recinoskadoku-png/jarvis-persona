package com.jarvis.personal

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Mantiene la acción de respuesta rápida de la notificación más reciente de WhatsApp.
 * La respuesta solo se envía después de que el usuario la dicta y confirma en JARVIS.
 */
object WhatsAppReplyBridge {
    @Volatile private var replyPendingIntent: PendingIntent? = null
    @Volatile private var remoteInput: RemoteInput? = null
    @Volatile var sender: String = ""
        private set
    @Volatile var latestMessage: String = ""
        private set

    @Synchronized
    fun rememberNotification(contact: String, message: String) {
        if (contact.isNotBlank() && message.isNotBlank()) {
            sender = contact
            latestMessage = message
        }
    }

    fun latestNotification(): Pair<String, String>? {
        val contact = sender
        val message = latestMessage
        return if (contact.isNotBlank() && message.isNotBlank()) contact to message else null
    }

    @Synchronized
    fun remember(action: android.app.Notification.Action, contact: String) {
        val input = action.remoteInputs?.firstOrNull() ?: return
        replyPendingIntent = action.actionIntent
        remoteInput = input
        sender = contact
    }

    fun hasReplyAction(): Boolean = replyPendingIntent != null && remoteInput != null

    @Synchronized
    fun sendReply(context: Context, message: String): Boolean {
        val pending = replyPendingIntent ?: return false
        val input = remoteInput ?: return false
        if (message.isBlank()) return false
        return try {
            val fillInIntent = Intent()
            val results = Bundle().apply { putCharSequence(input.resultKey, message) }
            RemoteInput.addResultsToIntent(arrayOf(input), fillInIntent, results)
            pending.send(context, 0, fillInIntent)
            replyPendingIntent = null
            remoteInput = null
            true
        } catch (_: Exception) {
            false
        }
    }
}

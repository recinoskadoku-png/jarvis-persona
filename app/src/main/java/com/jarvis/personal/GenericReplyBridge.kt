package com.jarvis.personal

import android.app.Notification
import android.app.RemoteInput
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** Mantiene temporalmente una acción de respuesta rápida de la última conversación notificada. */
object GenericReplyBridge {
    private data class Target(
        val packageName: String,
        val sender: String,
        val action: Notification.Action,
        val receivedAt: Long
    )

    @Volatile private var target: Target? = null
    private const val MAX_AGE_MS = 10L * 60L * 1000L

    @Synchronized
    fun remember(packageName: String, sender: String, action: Notification.Action) {
        if (action.remoteInputs.isNullOrEmpty()) return
        target = Target(packageName, sender, action, System.currentTimeMillis())
    }

    @Synchronized
    fun currentSender(): String? {
        val current = target ?: return null
        if (System.currentTimeMillis() - current.receivedAt > MAX_AGE_MS) {
            target = null
            return null
        }
        return current.sender
    }

    @Synchronized
    fun send(context: Context, message: String): Boolean {
        if (message.isBlank() || message.length > 2000) return false
        val current = target ?: return false
        if (System.currentTimeMillis() - current.receivedAt > MAX_AGE_MS) {
            target = null
            return false
        }
        val inputs = current.action.remoteInputs?.takeIf { it.isNotEmpty() } ?: return false
        return try {
            val fillInIntent = Intent()
            val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, message) } }
            RemoteInput.addResultsToIntent(inputs, fillInIntent, results)
            current.action.actionIntent.send(context, 0, fillInIntent)
            target = null
            true
        } catch (_: PendingIntent.CanceledException) {
            target = null
            false
        } catch (_: Exception) {
            target = null
            false
        }
    }
}

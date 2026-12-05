package com.jarvis.personal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.VideoProfile
import androidx.core.app.NotificationCompat

class JarvisInCallService : InCallService() {
    companion object {
        @Volatile private var currentCall: Call? = null
        private const val CHANNEL_ID = "jarvis_calls"
        private const val NOTIFICATION_ID = 4201

        fun activeCall(): Call? = currentCall

        fun answerCall(): Boolean {
            val call = currentCall ?: return false
            if (call.state != Call.STATE_RINGING) return false
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
            return true
        }

        fun endCall(): Boolean {
            val call = currentCall ?: return false
            if (call.state == Call.STATE_DISCONNECTED || call.state == Call.STATE_DISCONNECTING) return false
            call.disconnect()
            return true
        }
    }

    private var trackedCallback: Call.Callback? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Llamadas de JARVIS",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Avisos y controles de llamadas telefónicas"
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        currentCall = call
        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state == Call.STATE_DISCONNECTED) clearCall(call)
                else showCallNotification(call, state)
            }
        }
        trackedCallback = callback
        call.registerCallback(callback)
        showCallNotification(call, call.state)
    }

    override fun onCallRemoved(call: Call) {
        trackedCallback?.let { call.unregisterCallback(it) }
        if (currentCall === call) currentCall = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onCallRemoved(call)
    }

    private fun clearCall(call: Call) {
        if (currentCall === call) currentCall = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun showCallNotification(call: Call, state: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        val openCall = PendingIntent.getActivity(
            this, 10, Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val number = call.details?.handle?.schemeSpecificPart ?: "Llamada telefónica"
        val ringing = state == Call.STATE_RINGING
        val active = state != Call.STATE_DISCONNECTED && state != Call.STATE_DISCONNECTING
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(if (ringing) "Llamada entrante" else "Llamada en curso")
            .setContentText(number)
            .setContentIntent(openCall)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(active)
            .setAutoCancel(false)

        if (ringing) {
            builder.setFullScreenIntent(openCall, true)
            builder.addAction(
                android.R.drawable.sym_action_call, "Contestar",
                actionIntent(this, CallActionReceiver.ACTION_ANSWER, 11)
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel, "Rechazar",
                actionIntent(this, CallActionReceiver.ACTION_END, 12)
            )
        } else if (active) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel, "Colgar",
                actionIntent(this, CallActionReceiver.ACTION_END, 12)
            )
        }
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, CallActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class CallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_ANSWER = "com.jarvis.personal.call.ANSWER"
        const val ACTION_END = "com.jarvis.personal.call.END"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_ANSWER -> JarvisInCallService.answerCall()
            ACTION_END -> JarvisInCallService.endCall()
        }
    }
}

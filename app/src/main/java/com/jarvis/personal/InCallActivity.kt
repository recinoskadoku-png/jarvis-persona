package com.jarvis.personal

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color

class InCallActivity : Activity() {
    private lateinit var stateText: TextView
    private lateinit var actions: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        stateText = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32)
            setBackgroundColor(Color.rgb(5, 16, 29))
            addView(TextView(this@InCallActivity).apply {
                text = "JARVIS · LLAMADA"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(53, 217, 255))
            })
            addView(stateText, LinearLayout.LayoutParams(-1, 120))
            addView(actions)
        }
        setContentView(root)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val call = JarvisInCallService.activeCall()
        if (call == null) {
            stateText.text = "No hay una llamada activa"
            actions.removeAllViews()
            actions.addView(Button(this).apply {
                text = "Cerrar"
                setOnClickListener { finish() }
            })
            return
        }
        val number = call.details?.handle?.schemeSpecificPart ?: "Llamada"
        val ringing = call.state == android.telecom.Call.STATE_RINGING
        stateText.text = if (ringing) "Llamada entrante\n$number" else "En llamada\n$number"
        actions.removeAllViews()
        if (ringing) {
            actions.addView(Button(this).apply {
                text = "CONTESTAR"
                setOnClickListener {
                    JarvisInCallService.answerCall()
                    refresh()
                }
            })
            actions.addView(Button(this).apply {
                text = "RECHAZAR"
                setOnClickListener { JarvisInCallService.endCall(); finish() }
            })
        } else {
            actions.addView(Button(this).apply {
                text = "COLGAR"
                setOnClickListener { JarvisInCallService.endCall(); finish() }
            })
        }
    }
}

package com.jarvis.personal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

class DialerActivity : Activity() {
    private lateinit var number: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 36, 28, 28)
            setBackgroundColor(android.graphics.Color.rgb(5, 16, 29))
        }
        val title = TextView(this).apply {
            text = "JARVIS · TELÉFONO"
            textSize = 22f
            setTextColor(android.graphics.Color.rgb(53, 217, 255))
            gravity = Gravity.CENTER
        }
        number = EditText(this).apply {
            textSize = 28f
            setSingleLine(true)
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(android.graphics.Color.GRAY)
            hint = "Escribe un número"
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setSelectAllOnFocus(false)
        }
        intent.data?.schemeSpecificPart?.let { number.setText(it) }
        root.addView(title, LinearLayout.LayoutParams(-1, 64))
        root.addView(number, LinearLayout.LayoutParams(-1, 72))

        val grid = GridLayout(this).apply { columnCount = 3 }
        val keys = listOf("1","2","3","4","5","6","7","8","9","*","0","#")
        keys.forEach { key ->
            val button = Button(this).apply {
                text = key
                textSize = 22f
                setOnClickListener { number.append(key) }
            }
            grid.addView(button, ViewGroup.LayoutParams(0, 76).apply {
                width = resources.displayMetrics.widthPixels / 3 - 28
            })
        }
        root.addView(grid)
        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        val erase = Button(this).apply {
            text = "Borrar"
            setOnClickListener {
                val value = number.text
                if (value.isNotEmpty()) value.delete(value.length - 1, value.length)
            }
        }
        val call = Button(this).apply {
            text = "LLAMAR"
            setOnClickListener { placeCall() }
        }
        actions.addView(erase)
        actions.addView(call)
        root.addView(actions)
        setContentView(root)
    }

    private fun placeCall() {
        val digits = number.text.toString().trim()
        if (digits.isBlank()) {
            number.error = "Escribe un número"
            return
        }
        try {
            val telecom = getSystemService(TelecomManager::class.java)
            telecom.placeCall(Uri.fromParts("tel", digits, null), Bundle())
        } catch (_: SecurityException) {
            startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", digits, null)))
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", digits, null)))
        }
    }
}

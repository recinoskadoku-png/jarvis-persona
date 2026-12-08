package com.jarvis.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Historial conversacional privado en SharedPreferences.
 * Conserva hasta 20 intercambios y limita el contexto enviado al modelo local.
 */
object ConversationMemory {
    private const val PREFS = "jarvis_conversation_memory"
    private const val KEY = "turns"
    private const val MAX_TURNS = 20
    private const val MAX_CONTEXT_CHARS = 1800

    @Synchronized
    fun buildLocalPrompt(context: Context, currentMessage: String): String {
        val history = read(context)
        val selected = mutableListOf<JSONObject>()
        var chars = 0
        for (index in history.length() - 1 downTo 0) {
            val turn = history.optJSONObject(index) ?: continue
            val user = turn.optString("user").take(500)
            val assistant = turn.optString("assistant").take(700)
            val size = user.length + assistant.length
            if (chars + size > MAX_CONTEXT_CHARS && selected.isNotEmpty()) break
            selected.add(turn)
            chars += size
        }
        selected.reverse()
        val transcript = selected.joinToString("\n") { turn ->
            "Usuario: ${turn.optString("user")}\nJARVIS: ${turn.optString("assistant")}"
        }
        return buildString {
            append("Eres JARVIS 3.0, asistente personal en español. ")
            append("Usa el historial para mantener continuidad y recordar datos mencionados. ")
            append("Si no sabes algo, dilo con honestidad.\n")
            if (transcript.isNotBlank()) {
                append("Historial reciente:\n")
                append(transcript)
                append("\n")
            }
            append("Mensaje actual del usuario: ")
            append(currentMessage.take(700))
            append("\nResponde de forma clara y natural.")
        }
    }

    @Synchronized
    fun rememberExchange(context: Context, userMessage: String, assistantReply: String) {
        val user = userMessage.replace(Regex("\\s+"), " ").trim().take(700)
        val assistant = assistantReply.replace(Regex("\\s+"), " ").trim().take(900)
        if (user.isBlank() || assistant.isBlank()) return
        if (assistant.startsWith("No pude responder con el modelo local:", true)) return
        val history = read(context)
        history.put(JSONObject().put("user", user).put("assistant", assistant)
            .put("time", System.currentTimeMillis()))
        val trimmed = JSONArray()
        val start = (history.length() - MAX_TURNS).coerceAtLeast(0)
        for (i in start until history.length()) trimmed.put(history.getJSONObject(i))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, trimmed.toString()).apply()
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun read(context: Context): JSONArray {
        return try {
            JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
    }
}

package com.jarvis.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Memoria local privada de JARVIS.
 * Mantiene historial corto y recuerdos duraderos solicitados explícitamente.
 * Los datos se guardan en SharedPreferences privado de la aplicación.
 */
object ConversationMemory {
    private const val PREFS = "jarvis_conversation_memory"
    private const val KEY_TURNS = "turns"
    private const val KEY_FACTS = "facts"
    private const val MAX_TURNS = 20
    private const val MAX_CONTEXT_CHARS = 1800
    private const val MAX_FACTS = 25
    private const val MAX_FACT_CONTEXT_CHARS = 1200

    @Synchronized
    fun buildLocalPrompt(context: Context, currentMessage: String): String {
        val history = readTurns(context)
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
        val facts = readFacts(context)
        val remembered = mutableListOf<String>()
        var factChars = 0
        for (index in facts.length() - 1 downTo 0) {
            val fact = facts.optString(index)
            if (fact.isBlank()) continue
            if (factChars + fact.length > MAX_FACT_CONTEXT_CHARS && remembered.isNotEmpty()) break
            remembered.add(fact)
            factChars += fact.length
        }
        remembered.reverse()
        return buildString {
            append("<|im_start|>system\\n")
            append("Eres JARVIS 3.0, asistente personal en español. ")
            append("Responde de forma clara, directa y natural. ")
            append("Usa los recuerdos y el historial para mantener continuidad. ")
            append("No inventes datos ni afirmes haber realizado acciones en el teléfono. ")
            append("Si no sabes algo, dilo con honestidad.\\n")
            if (remembered.isNotEmpty()) {
                append("Recuerdos importantes guardados por el usuario:\\n")
                remembered.forEach { append("- ").append(it).append("\\n") }
            }
            append("<|im_end|>\\n")
            selected.forEach { turn ->
                append("<|im_start|>user\\n")
                append(turn.optString("user").take(500))
                append("<|im_end|>\\n")
                append("<|im_start|>assistant\\n")
                append(turn.optString("assistant").take(700))
                append("<|im_end|>\\n")
            }
            append("<|im_start|>user\\n")
            append(currentMessage.take(700))
            append("\\n/no_think<|im_end|>\\n")
            append("<|im_start|>assistant\\n")
        }    }
        val facts = readFacts(context)
        val remembered = mutableListOf<String>()
        var factChars = 0
        for (index in facts.length() - 1 downTo 0) {
            val fact = facts.optString(index)
            if (fact.isBlank()) continue
            if (factChars + fact.length > MAX_FACT_CONTEXT_CHARS && remembered.isNotEmpty()) break
            remembered.add(fact)
            factChars += fact.length
        }
        remembered.reverse()
        return buildString {
            append("Eres JARVIS 3.0, asistente personal en español. ")
            append("Usa los recuerdos guardados y el historial para mantener continuidad. ")
            append("No inventes datos ni afirmes recordar algo que no aparezca aquí. ")
            append("Si no sabes algo, dilo con honestidad.\n")
            if (remembered.isNotEmpty()) {
                append("Recuerdos importantes guardados por el usuario:\n")
                remembered.forEach { append("- ").append(it).append("\n") }
            }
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
        rememberExplicitFact(context, userMessage)
        val user = userMessage.replace(Regex("\\s+"), " ").trim().take(700)
        val assistant = assistantReply.replace(Regex("\\s+"), " ").trim().take(900)
        if (user.isBlank() || assistant.isBlank()) return
        if (assistant.startsWith("No pude responder con el modelo local:", true)) return
        val history = readTurns(context)
        history.put(JSONObject().put("user", user).put("assistant", assistant)
            .put("time", System.currentTimeMillis()))
        val trimmed = JSONArray()
        val start = (history.length() - MAX_TURNS).coerceAtLeast(0)
        for (i in start until history.length()) trimmed.put(history.getJSONObject(i))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TURNS, trimmed.toString()).apply()
    }

    /**
     * Solo guarda recuerdos cuando el usuario lo pide claramente
     * ("recuerda que", "guarda que", "anota que") o expresa una preferencia
     * ("prefiero"). Se excluyen posibles secretos y categorías sensibles.
     */
    @Synchronized
    private fun rememberExplicitFact(context: Context, rawMessage: String) {
        val message = rawMessage.replace(Regex("\\s+"), " ").trim()
        val match = Regex(
            "^(?:jarvis[, ]*)?(recuerda que|guarda que|anota que|recuerda|guarda|anota|mi preferencia es|prefiero)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(message) ?: return
        val trigger = match.groupValues[1].lowercase()
        val value = match.groupValues[2].trim().trimEnd('.', '!', '?').take(240)
        if (value.length < 3 || containsSensitiveContent(value)) return
        val fact = if (trigger == "prefiero" || trigger == "mi preferencia es") {
            "Preferencia: $value"
        } else value
        val facts = readFacts(context)
        for (i in 0 until facts.length()) {
            if (facts.optString(i).equals(fact, ignoreCase = true)) return
        }
        facts.put(fact)
        val trimmed = JSONArray()
        val start = (facts.length() - MAX_FACTS).coerceAtLeast(0)
        for (i in start until facts.length()) trimmed.put(facts.getString(i))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FACTS, trimmed.toString()).apply()
    }

    private fun containsSensitiveContent(value: String): Boolean {
        val normalized = value.lowercase()
        val blocked = listOf(
            "contraseña", "contrasena", "password", "clave", "pin ", "nip ",
            "tarjeta bancaria", "numero de tarjeta", "número de tarjeta",
            "cuenta bancaria", "cvv", "diagnostico", "diagnóstico", "enfermedad",
            "medicamento", "medicación", "medicacion", "tratamiento médico",
            "religion", "religión", "partido politico", "partido político",
            "orientacion sexual", "orientación sexual", "vida sexual",
            "documento de identidad", "numero de dui", "número de dui"
        )
        return blocked.any { normalized.contains(it) }
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_TURNS)
            .remove(KEY_FACTS)
            .apply()
    }

    @Synchronized
    fun rememberedFactCount(context: Context): Int = readFacts(context).length()

    private fun readTurns(context: Context): JSONArray = readArray(context, KEY_TURNS)
    private fun readFacts(context: Context): JSONArray = readArray(context, KEY_FACTS)

    private fun readArray(context: Context, key: String): JSONArray {
        return try {
            JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
    }
}

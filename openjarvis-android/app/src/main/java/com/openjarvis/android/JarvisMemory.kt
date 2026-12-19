package com.openjarvis.android

import android.content.Context
import org.json.JSONArray

/** User-controlled on-device memory. Only short context is sent with an AI request. */
object JarvisMemory {
    private const val PREFS = "openjarvis_memory"
    private const val KEY_FACTS = "facts"
    private const val MAX_FACTS = 30

    @Synchronized
    fun remember(context: Context, fact: String): String {
        val clean = fact.trim().replace(Regex("\\s+"), " ").take(240)
        if (clean.length < 3) return "Dime qué dato quieres que recuerde."
        val facts = read(context).filterNot { it.equals(clean, ignoreCase = true) }.toMutableList()
        facts.add(clean)
        write(context, facts.takeLast(MAX_FACTS))
        return "Lo recordaré: " + clean
    }

    @Synchronized
    fun forget(context: Context, query: String): String {
        val clean = query.trim()
        if (clean.isBlank() || clean.equals("todo", true) || clean.equals("todo lo que sabes", true)) {
            write(context, emptyList())
            return "He borrado la memoria personal guardada en este teléfono."
        }
        val facts = read(context)
        val remaining = facts.filterNot { it.contains(clean, ignoreCase = true) }
        if (remaining.size == facts.size) return "No encontré ese dato en mi memoria."
        write(context, remaining)
        return "He olvidado el dato relacionado con: " + clean
    }

    fun summary(context: Context): String {
        val facts = read(context)
        return if (facts.isEmpty()) "Todavía no tengo datos guardados en mi memoria personal."
        else "Esto es lo que recuerdo:\n" + facts.joinToString("\n") { "• " + it }
    }

    fun contextTurns(context: Context, turns: List<Pair<String, String>>): List<Pair<String, String>> {
        val facts = read(context)
        if (facts.isEmpty()) return turns.takeLast(6)
        val memory = facts.joinToString("; ").take(1800)
        val memoryTurn = "MEMORIA PERSONAL GUARDADA POR EL USUARIO: " + memory to
            "Usa estos datos solo cuando sean pertinentes. No inventes datos y respeta cualquier petición de olvidarlos."
        return (turns + memoryTurn).takeLast(6)
    }

    private fun read(context: Context): List<String> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FACTS, "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf { it.isNotBlank() } }.takeLast(MAX_FACTS)
    }.getOrDefault(emptyList())

    private fun write(context: Context, facts: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_FACTS, JSONArray(facts).toString()).apply()
    }
}

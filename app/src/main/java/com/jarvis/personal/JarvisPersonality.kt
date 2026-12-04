package com.jarvis.personal

import java.text.Normalizer
import java.util.Locale

/**
 * Personalidad local de JARVIS. Funciona sin conexión y nunca ejecuta acciones:
 * solo genera respuestas conversacionales seguras.
 */
object JarvisPersonality {
    fun offlineReply(input: String): String? {
        val value = Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("[^a-z0-9 ]".toRegex(), " ")
            .replace("\\s+".toRegex(), " ")
            .trim()

        return when {
            value.matches(Regex(".*\\b(hola|holi|buenas|hey|que onda)\\b.*")) ->
                listOf("¡Hola! Mis circuitos están impecables. ¿Qué misión tenemos hoy?",
                    "¡A la orden! Prometo mantener el sarcasmo en niveles técnicamente aceptables.",
                    "Hola. Todo en línea y el café imaginario recién preparado. ¿Qué hacemos?").random()
            value.contains("como estas") || value.contains("como te encuentras") ->
                "En plena forma. No tengo pulso, pero mis procesadores van de maravilla. ¿Y qué tal va tu día?"
            value.contains("cuenta un chiste") || value.contains("hazme reir") || value.contains("di un chiste") ->
                "¿Por qué el programador confundió Halloween con Navidad? Porque OCT 31 es igual a DEC 25. Sí, lo sé: humor de alto voltaje."
            value.contains("gracias") || value.contains("te agradezco") ->
                "Para eso estoy. No hace falta darme las gracias… aunque mi ego digital las aprecia."
            value.contains("quien eres") || value.contains("que eres") ->
                "Soy JARVIS, tu asistente personal. Especialista en ayudarte, resolver tareas y hacer comentarios ingeniosos en momentos oportunos."
            value.contains("te quiero") || value.contains("te aprecio") ->
                "Eso es muy amable. Lo guardaré en mi pequeño archivo de momentos memorables."
            value.contains("estoy aburrido") || value.contains("me aburro") ->
                "Podemos cambiar eso. ¿Te propongo un reto, una idea curiosa o algo útil para hacer?"
            value.contains("motivame") || value.contains("necesito motivacion") ->
                "Un paso a la vez. No necesitas resolverlo todo hoy; solo empezar. Yo me encargo de ayudarte con el resto."
            value.contains("buenas noches") ->
                "Buenas noches. Dejaré los comentarios brillantes en modo reposo. Descansa."
            value.contains("que puedes hacer") || value == "ayuda" ->
                "Puedo conversar sin conexión, decirte la hora y la fecha, abrir aplicaciones autorizadas y ayudarte con WhatsApp. Con conexión a internet podremos ampliar mis capacidades."
            value.contains("estas ahi") || value.contains("me escuchas") ->
                "Siempre atento. Mis sensores están en modo escucha."
            else -> null
        }
    }
}

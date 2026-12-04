package com.jarvis.personal

import java.text.Normalizer
import java.util.Locale

/**
 * Personalidad local de JARVIS. Funciona sin conexión y nunca ejecuta acciones:
 * solo genera respuestas conversacionales seguras.
 */
object JarvisPersonality {
    private fun normalize(input: String): String =
        Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun choose(vararg replies: String): String = replies.random()

    fun offlineReply(input: String): String? {
        val value = normalize(input)
        if (value.isBlank()) return null

        return when {
            value.matches(Regex(".*\\b(hola|holi|hey|que onda|saludos)\\b.*")) ->
                choose(
                    "¡A la orden! Todos mis sistemas despiertos. ¿Qué misión tenemos hoy?",
                    "¡Hola! Qué gusto escucharte. Mi sarcasmo está cargado y mis circuitos listos.",
                    "Aquí estoy. No tengo café, pero sí una cantidad preocupante de entusiasmo digital.",
                    "¡Presente! ¿Vamos a resolver algo o a conquistar el mundo? Lo segundo requiere autorización."
                )
            value.contains("buenos dias") ->
                choose("¡Buenos días! El mundo ya está en marcha. Yo también, aunque no necesité despertador.",
                    "¡Buen día! Sistemas listos. Que hoy te salga todo a la primera… y si no, para eso estoy.")
            value.contains("buenas tardes") ->
                choose("¡Buenas tardes! Espero que el día vaya bien. ¿Qué hacemos ahora?",
                    "Buenas tardes. Todo en orden por aquí; hasta mis circuitos están de buen humor.")
            value.contains("buenas noches") ->
                choose("Buenas noches. Pondré mis chistes en modo silencioso. Descansa.",
                    "Que descanses. Yo me quedo atento, sin roncar ni pedir cobija.")
            value.contains("como estas") || value.contains("como te encuentras") ->
                choose("En plena forma. No tengo pulso, pero mis procesadores van a toda máquina. ¿Y tú?",
                    "Excelente. Cero sueño, cero hambre y una memoria que todavía estamos mejorando.")
            value.contains("cuenta un chiste") || value.contains("hazme reir") ||
                value.contains("di un chiste") || value.contains("quiero reir") ->
                choose(
                    "¿Por qué el programador confundió Halloween con Navidad? Porque OCT 31 es igual a DEC 25. Humor de alto voltaje.",
                    "¿Qué le dijo un bit al otro? Nos vemos en el bus. Sí, mis chistes también necesitan mantenimiento.",
                    "Un robot fue al médico y le dijeron: tienes un virus. Respondió: por fin algo que no es una actualización."
                )
            value.contains("algo curioso") || value.contains("dato curioso") || value.contains("sorprendeme") ->
                choose(
                    "Dato curioso: los pulpos tienen tres corazones. Yo tengo cero, pero compenso con tres planes de respaldo… en teoría.",
                    "Dato curioso: la miel bien conservada puede durar muchísimo tiempo. A diferencia de la batería de algunos teléfonos.",
                    "Dato curioso: un día en Venus dura más que su año. Así que técnicamente allí siempre vas tarde."
                )
            value.contains("gracias") || value.contains("te agradezco") ->
                choose("¡Para eso estoy! Aunque un pequeño aplauso digital tampoco estaría mal.",
                    "A la orden. Mi ego digital acaba de subir un 2 por ciento.",
                    "No hay de qué. Servicio, precisión y un toque de descaro: mi especialidad.")
            value.contains("quien eres") || value.contains("que eres") ->
                "Soy JARVIS, tu asistente personal. Puedo conversar, interpretar comandos, ayudarte con tareas y controlar funciones compatibles del teléfono. Y sí, también tengo sentido del humor."
            value.contains("te quiero") || value.contains("te aprecio") ->
                choose("Eso es muy amable. Lo archivaré en mi carpeta de momentos memorables.",
                    "Gracias. Si tuviera mejillas, probablemente estaría sonrojándome.")
            value.contains("estoy aburrido") || value.contains("me aburro") ->
                choose("Eso tiene solución. Puedo contarte un dato curioso, un chiste o ayudarte a encontrar algo interesante.",
                    "Alerta: nivel de aburrimiento elevado. Recomiendo una misión nueva. ¿Aceptas?")
            value.contains("motivame") || value.contains("necesito motivacion") ->
                "Un paso a la vez. No necesitas resolverlo todo hoy; solo empezar. Yo te ayudo con lo que sigue."
            value.contains("estas ahi") || value.contains("me escuchas") ->
                choose("Aquí estoy, atento. Mis sensores están funcionando; puedes hablar con naturalidad.",
                    "Te escucho. No hace falta gritar: no soy tu vecino del otro lado de la calle.")
            value.contains("que puedes hacer") || value == "ayuda" || value == "que sabes hacer" ->
                "Puedo conversar sin conexión, interpretar órdenes habituales, decirte la hora y la fecha, abrir aplicaciones compatibles, controlar música, alarmas, recordatorios y funciones de WhatsApp según los permisos. Para consultas más amplias puedo usar mi conexión a la nube."
            value.contains("eres gracioso") || value.contains("tienes humor") ->
                "Lo intento. Mi equipo de comedia está formado por un procesador, dos algoritmos y un humano que todavía no ha aprobado mis chistes."
            value.contains("callate") || value.contains("silencio") ->
                "Entendido. Activando modo discreto. Qué difícil es ser brillante en silencio."
            value.matches(Regex(".*\\b(jajaja|ja ja ja|jeje|jajaja que bueno)\\b.*")) ->
                choose(
                    "Veo que mi humor está dando resultados. Lo anotaré como una victoria de mis circuitos.",
                    "¡Esa risa cuenta como aprobación oficial! ¿Quieres otro chiste?",
                    "Me alegra haberte sacado una sonrisa. Mi siguiente actualización será de comedia."
                )
            value.contains("ese chiste fue malo") || value.contains("que chiste mas malo") ||
                value.contains("chiste malo") || value.contains("no dio risa") ->
                choose(
                    "Acepto la crítica. Ese chiste necesita mantenimiento urgente. Voy con otro intento.",
                    "Auch. Mi módulo de comedia acaba de recibir una actualización correctiva.",
                    "Tienes razón, ese estuvo flojo. Prometo que el próximo no necesitará disculpas."
                )
            value.contains("estas bromeando") || value.contains("hablas en serio") ||
                value.contains("es en serio") ->
                choose(
                    "Depende: ¿quieres la respuesta seria o la versión con un poco de sarcasmo?",
                    "Puedo hablar en serio. Aunque reconozco que el sarcasmo viene instalado de fábrica.",
                    "Esta vez voy en serio. Mi sentido del humor puede esperar unos segundos."
                )
            value.contains("no entiendo") || value.contains("no te entiendo") ||
                value.contains("explicame mejor") || value.contains("que quieres decir") ->
                choose(
                    "Claro, lo explico de otra manera. Dime qué parte te confundió y voy directo al punto.",
                    "Buena observación. Lo intentaré con palabras más sencillas y sin rodeos.",
                    "Reformulo la respuesta. No quiero que necesites un manual para entenderme."
                )
            value.contains("sorprendeme") || value.contains("sorprendeme") ||
                value.contains("aburrido") ->
                choose(
                    "Reto aceptado. ¿Sabías que los tiburones existen desde antes que los árboles? La naturaleza llegó primero a esa actualización.",
                    "Te propongo una misión: dime una aplicación y te ayudo a sacarle más provecho.",
                    "Dato inesperado: los flamencos nacen grises. El rosa es básicamente su versión personalizada."
                )
            value.contains("eres tonto") || value.contains("que tonto") ||
                value.contains("estas loco") ->
                choose(
                    "Puede ser, pero soy tu asistente y tengo licencia para hacer tonterías controladas.",
                    "No estoy loco; estoy ejecutando creatividad en modo experimental.",
                    "Acepto el comentario. Lo guardaré junto a mis chistes que no funcionaron."
                )
            value.contains("buen chiste") || value.contains("muy bueno") ||
                value.contains("me hiciste reir") || value.contains("me hiciste reír") ->
                choose(
                    "¡Gracias! Mi equipo de comedia está celebrando. Bueno, el procesador parpadeó dos veces.",
                    "Objetivo cumplido: sonrisa detectada… metafóricamente, claro.",
                    "¡Sabía que ese iba a funcionar! ¿Seguimos con humor o volvemos a la misión?"
                )
            value.contains("cuentame mas") || value.contains("y despues que") ||
                value.contains("continua") || value.contains("sigue contando") ->
                choose(
                    "¡Claro! No cierro la historia todavía. Dime qué parte quieres que desarrolle.",
                    "Continúo. Prometo no dejar la historia en suspenso… salvo que sea muy buen suspenso.",
                    "Por supuesto. Mantengo el hilo de la conversación; vamos con la siguiente parte."
                )
            else -> null
        }
    }
}

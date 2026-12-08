package com.jarvis.personal

import java.text.Normalizer
import java.util.Locale

/**
 * Interpreta expresiones naturales frecuentes y las convierte en intenciones
 * compatibles con los controladores locales existentes. No realiza acciones:
 * solo normaliza el lenguaje para que VoiceWakeService aplique permisos y
 * confirmaciones como antes.
 */
object OfflineCommandInterpreter {
    fun expand(input: String): String {
        val text = normalize(input)
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isBlank()) return text

        val polite = text
            .replace(Regex("^(por favor |oye |puedes |podrias |me puedes |quisiera |necesito |me gustaria que |quiero que )"), "")
            .replace(Regex(" (por favor|cuando puedas|si puedes)$"), "")
            .trim()

        // Abrir aplicaciones: "quiero entrar a WhatsApp", "puedes iniciar YouTube".
        Regex("^(?:quiero abrir|me gustaria abrir|entrar a|ir a|abreme|abre|inicia|iniciar|abrir|necesito abrir|quiero entrar a|lanzar|lanza|ejecuta|pon en marcha) (?:la app de |la aplicacion de |la aplicacion |app )?(.+)$")
            .find(polite)?.let { return "abre la aplicacion " + it.groupValues[1].trim() }

        // Alarmas y llamadas, ejecutadas mediante las APIs locales de Android.
        if (polite.startsWith("despiertame ") || polite.startsWith("levantame ") ||
            polite.startsWith("quiero despertarme ") || polite.startsWith("ponme una alarma ")) {
            val time = Regex("(?:a las|para las) .+$").find(polite)?.value.orEmpty()
            if (time.isNotBlank()) return "programa una alarma " + time
        }

        // Las búsquedas de tareas dentro de la pantalla tienen prioridad sobre
        // "busca ..." musical; de lo contrario "busca pendientes..." se convierte
        // accidentalmente en "reproduce música de pendientes...".
        if (polite.contains("busca pendientes en esta aplicacion") ||
            polite.contains("revisa esta aplicacion") ||
            polite.contains("busca tareas en esta pantalla") ||
            polite.contains("que tengo pendiente en esta aplicacion") ||
            polite.contains("revisa lo que tengo que hacer aqui")) {
            return polite
        }

        // Música y reproducción: conserva el nombre solicitado como búsqueda.
        Regex("^(?:ponme|pon|reproduce|busca|quiero escuchar|me gustaria escuchar|pon a sonar|me pones|pon algo de|quiero oir|ponme algo de) (.+)$")
            .find(polite)?.let { match ->
                val item = match.groupValues[1].trim()
                if (item in setOf("musica", "algo de musica", "canciones", "algo")) return "reproduce musica"
                if (item.startsWith("musica ") || item.startsWith("cancion ") ||
                    item.startsWith("la musica ") || item.startsWith("la cancion ")) return "reproduce " + item
                return "reproduce musica de " + item.removePrefix("la ")
            }

        if (polite in setOf("deten", "detenlo", "para", "deten lo que suena", "deja de sonar", "para la reproduccion", "quita la musica", "ya no quiero musica", "apaga la musica", "silencia la musica"))
            return "pausa musica"
        if (polite in setOf("sigue", "continua", "sigue sonando", "continua reproduciendo", "reanuda", "ponla otra vez", "continua la musica", "que siga la musica"))
            return "reanuda video"
        if (polite in setOf("pasa la siguiente", "siguiente", "otra cancion", "pon la siguiente"))
            return "siguiente cancion"
        if (polite in setOf("regresa la cancion", "la anterior", "pon la anterior"))
            return "cancion anterior"

        // Volumen multimedia y volumen propio del asistente se mantienen separados.
        if (polite.contains("mi voz") || polite.contains("tu voz") || polite.contains("voz de jarvis") ||
            polite.contains("volumen de jarvis") || polite.contains("volumen del asistente")) {
            val amount = Regex("\\b\\d{1,3}\\b").find(polite)?.value
            return when {
                polite.contains("silencia") || polite.contains("callate") -> "silencia volumen de jarvis"
                polite.contains("baja") || polite.contains("reduce") || polite.contains("suave") || polite.contains("mas bajo") ->
                    "baja volumen de jarvis" + (amount?.let { " $it" } ?: "")
                amount != null -> "volumen de jarvis $amount"
                else -> "sube volumen de jarvis"
            }
        }
        if (polite.contains("volumen") || polite.contains("sonido")) {
            val amount = Regex("\\b\\d+\\b").find(polite)?.value
            return when {
                polite.contains("baja") || polite.contains("reduce") || polite.contains("mas bajo") ->
                    "baja volumen" + (amount?.let { " $it" } ?: "")
                polite.contains("sube") || polite.contains("aumenta") || polite.contains("mas fuerte") ||
                    polite.contains("no se escucha") -> "sube volumen" + (amount?.let { " $it" } ?: "")
                else -> text
            }
        }

        // Navegación, gestos y controles de pantalla.
        if (polite in setOf("vuelve a la pantalla anterior", "regresa a la pagina anterior", "retrocede", "vuelve atras"))
            return "atras"
        if (polite in setOf("vuelve al escritorio", "muestrame el inicio", "ve a inicio", "pantalla de inicio"))
            return "inicio"
        if (polite.contains("desliza") || polite.contains("desplaza") || polite.contains("mueve la pantalla") ||
            polite.contains("haz scroll") || polite.contains("desplazate")) {
            return when {
                polite.contains("abajo") -> "desliza hacia abajo"
                polite.contains("arriba") -> "desliza hacia arriba"
                polite.contains("izquierda") -> "desliza a la izquierda"
                polite.contains("derecha") -> "desliza a la derecha"
                else -> text
            }
        }

        Regex("^(?:quiero llamar|llama|llamar|comunicate|marca) (?:por telefono )?(?:a )?(.+)$")
            .find(polite)?.let { return "llama a " + it.groupValues[1].trim() }

        if (polite.startsWith("manda un whatsapp a ") || polite.startsWith("envia un whatsapp a ") ||
            polite.startsWith("escribe por whatsapp a ")) {
            val contact = polite.substringAfterLast(" a ").trim()
            return "envia whatsapp a $contact"
        }

        return text
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
}

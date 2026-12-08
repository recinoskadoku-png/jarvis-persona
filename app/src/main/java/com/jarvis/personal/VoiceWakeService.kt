package com.jarvis.personal

import android.app.Notification
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.provider.AlarmClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.Intent
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.view.KeyEvent
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipInputStream
import java.util.concurrent.Executors

private fun configureNaturalSpanishVoice(tts: TextToSpeech?) {
    if (tts == null) return
    val spanishVoices = tts.voices.orEmpty().filter { it.locale.language == "es" }
    val masculine = spanishVoices.firstOrNull { voice ->
        val name = voice.name.lowercase(Locale.ROOT)
        name.contains("male") || name.contains("masculino") || name.contains("hombre")
    }
    val selected = masculine
        ?: spanishVoices.filterNot { it.isNetworkConnectionRequired }.maxByOrNull { it.quality }
        ?: spanishVoices.maxByOrNull { it.quality }
    if (selected != null) tts.voice = selected else tts.language = Locale("es", "SV")
    tts.setSpeechRate(1.0f)
    tts.setPitch(0.96f)
}

class VoiceWakeService : Service(), RecognitionListener {
    companion object {
        const val ACTION_START = "com.jarvis.personal.VOICE_START"
        const val ACTION_STOP = "com.jarvis.personal.VOICE_STOP"
        private const val CHANNEL_ID = "jarvis_voice_channel"
        private const val NOTIFICATION_ID = 3103
        private const val MODEL_URL = "https://huggingface.co/localstack/vosk-models/resolve/main/vosk-model-small-es-0.42.zip"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private var model: Model? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var speech: SpeechService? = null
    private var tts: TextToSpeech? = null
    @Volatile private var waitingForCommand = false
    @Volatile private var conversationActive = false
    @Volatile private var speaking = false
    @Volatile private var ttsReady = false
    private var lastRecognizedText = ""
    private var lastRecognizedAt = 0L
    private var whatsappStep = 0
    private var whatsappContactName = ""
    private var whatsappPhone = ""
    private var whatsappMessage = ""
    private var genericReplyStep = 0
    private var genericReplyMessage = ""
    private var callStep = 0
    @Volatile private var sequenceRunning = false
    private val commandSequence = mutableListOf<String>()
    private val conversationHistory = mutableListOf<Pair<String, String>>()
    private var sequenceIndex = 0
    private var windowManager: WindowManager? = null
    private var floatingIndicator: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createChannel()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                configureNaturalSpanishVoice(tts)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { speaking = true }
                    override fun onDone(id: String?) {
                        speaking = false
                        speech?.setPause(false)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        speaking = false
                        speech?.setPause(false)
                    }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification("Preparando reconocimiento de voz…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        showFloatingIndicator()
        if (speech == null) executor.execute { prepareModelAndListen() }
        return START_STICKY
    }

    private fun prepareModelAndListen() {
        try {
            val modelDir = File(filesDir, "vosk-model-small-es-0.42")
            if (!File(modelDir, "conf").exists()) downloadAndExtract(modelDir)
            model = Model(modelDir.absolutePath)
            val recognizer = Recognizer(model, 16000.0f)
            // Modo MEDIUM: reduce la espera al final de cada orden sin ser tan
            // agresivo como SHORT, que puede cortar frases con pausas naturales.
            recognizer.setEndpointerMode(1) // MEDIUM
            speech = SpeechService(recognizer, 16000.0f)
            attachAudioFilters(speech)
            speech?.startListening(this)
            updateNotification("Escuchando «JARVIS» · filtros de eco y ruido activados cuando el dispositivo los admite")
        } catch (e: Exception) {
            updateNotification("No se pudo iniciar: " + (e.message ?: "error del modelo"))
        }
    }

    private fun downloadAndExtract(destination: File) {
        val zipFile = File(cacheDir, "vosk-es-model.zip")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) error("Descarga del modelo: HTTP " + connection.responseCode)
            connection.inputStream.use { input ->
                FileOutputStream(zipFile).use { output -> input.copyTo(output) }
            }
        } finally { connection.disconnect() }

        val temp = File(filesDir, "vosk-model-temp").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val parts = entry.name.replace('\\', '/').split('/').filter { it.isNotBlank() }
                val relative = if (parts.size > 1) parts.drop(1).joinToString("/") else parts.firstOrNull().orEmpty()
                if (relative.isNotBlank()) {
                    val out = File(temp, relative).canonicalFile
                    require(out.path.startsWith(temp.canonicalPath + File.separator)) { "Archivo de modelo no válido" }
                    if (entry.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        require(File(temp, "conf").exists()) { "El modelo descargado está incompleto" }
        destination.deleteRecursively()
        check(temp.renameTo(destination)) { "No se pudo instalar el modelo" }
        zipFile.delete()
    }


    /**
     * Conecta los efectos nativos de Android a la sesión de AudioRecord que usa Vosk.
     * La librería Vosk incluida no expone el ID públicamente, por eso se obtiene
     * de forma reflectiva; si el fabricante no ofrece el efecto, la escucha continúa.
     */
    private fun attachAudioFilters(service: SpeechService?) {
        if (service == null) return
        try {
            val field = SpeechService::class.java.getDeclaredField("recorder")
            field.isAccessible = true
            val recorder = field.get(service) as? AudioRecord ?: return
            val sessionId = recorder.audioSessionId
            if (sessionId <= 0) return

            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
            // Los filtros son opcionales: nunca deben impedir que JARVIS escuche.
        }
    }

    override fun onResult(hypothesis: String?) {
        val text = parseText(hypothesis) ?: return
        handleRecognized(text)
    }
    // Detecta la palabra de activación en cuanto aparece en el resultado parcial.
    // Así JARVIS puede empezar a responder sin esperar el cierre completo de la frase.
    override fun onPartialResult(hypothesis: String?) {
        val partial = parsePartialText(hypothesis) ?: return
        val normalized = normalize(partial)
        if (!conversationActive && !waitingForCommand && !speaking &&
            (normalized == "jarvis" || normalized.endsWith(" jarvis"))) {
            activateWakeWord()
        }
    }

    @Synchronized
    private fun activateWakeWord() {
        if (conversationActive || waitingForCommand || speaking) return
        synchronized(conversationHistory) { conversationHistory.clear() }
        waitingForCommand = true
        conversationActive = true
        say("Te escucho.")
        updateNotification("JARVIS está activo · conversación continua")
    }
    override fun onFinalResult(hypothesis: String?) {
        val text = parseText(hypothesis) ?: return
        handleRecognized(text)
    }
    override fun onError(exception: Exception?) { updateNotification("Error de reconocimiento; revisa el micrófono") }
    override fun onTimeout() { }

    @Synchronized
    private fun handleRecognized(original: String) {
        if (speaking) return
        var text = normalize(original)
        // Vosk puede entregar la misma frase por onResult y onFinalResult.
        // Ignora únicamente duplicados inmediatos; permite repetir el comando después.
        val now = SystemClock.elapsedRealtime()
        if (text == lastRecognizedText && now - lastRecognizedAt < 1200L) return
        lastRecognizedText = text
        lastRecognizedAt = now


        if (text in setOf("terminar conversacion", "cerrar conversacion", "finalizar conversacion", "adios jarvis", "hasta luego jarvis", "duerme jarvis")) {
            conversationActive = false
            waitingForCommand = false
            synchronized(conversationHistory) { conversationHistory.clear() }
            whatsappStep = 0
            genericReplyStep = 0
            say("De acuerdo. Cierro la conversación y vuelvo a esperar la palabra Jarvis.")
            updateNotification("Esperando «JARVIS» · reconocimiento rápido sin conexión")
            return
        }
        if (text in setOf("cancela la secuencia", "cancela secuencia", "deten la secuencia", "para la secuencia", "cancelar acciones")) {
            val hadSequence = sequenceRunning
            sequenceRunning = false
            commandSequence.clear()
            sequenceIndex = 0
            say(if (hadSequence) "Secuencia cancelada. No ejecutaré los pasos que faltan."
                else "No hay ninguna secuencia en curso.")
            updateNotification("Secuencia de acciones detenida")
            return
        }
        if (callStep > 0) {
            handleCallConversation(text)
            return
        }
        if (genericReplyStep > 0) {
            handleGenericReplyConversation(original, text)
            return
        }
        if (whatsappStep > 0) {
            handleWhatsAppConversation(original, text)
            return
        }
        if (!conversationActive && !waitingForCommand) {
            if (text == "jarvis" || text.endsWith(" jarvis")) {
                activateWakeWord()
            }
            return
        }
        // El resultado final puede repetir la palabra que ya activó la escucha parcial.
        if (text == "jarvis") return
        if (text.startsWith("jarvis ")) text = text.removePrefix("jarvis ").trim()
        if (!sequenceRunning) {
            val steps = splitSafeCommandSequence(text)
            if (steps.size >= 2) {
                startCommandSequence(steps)
                return
            }
        }
        text = OfflineCommandInterpreter.expand(text)
        if (text.isBlank()) return
        waitingForCommand = false
        var statusMessage = "Escuchando «JARVIS» · reconocimiento rápido sin conexión"
        when {
            text.contains("busca pendientes en esta aplicacion") ||
                text.contains("revisa esta aplicacion") || text.contains("busca tareas en esta pantalla") ||
                text.contains("que tengo pendiente en esta aplicacion") ||
                text.contains("revisa lo que tengo que hacer aqui") -> {
                val screen = JarvisAccessibilityService.captureVisibleScreen()
                if (screen == null) {
                    say(if (!JarvisAccessibilityService.isEnabled())
                        "Para revisar lo que aparece en otras aplicaciones, activa Accesibilidad de JARVIS en Ajustes y vuelve a intentarlo."
                    else "No puedo leer el contenido de esta pantalla. Abre la sección que quieres revisar y vuelve a pedírmelo.")
                } else {
                    say(DailyPlanJournal.summarizeVisibleScreen(screen.first, screen.second))
                }
                statusMessage = "Buscando pendientes en la aplicación visible"
            }
            text.contains("que tengo que hacer hoy") || text.contains("que debo hacer hoy") ||
                text.contains("que planes hay hoy") || text.contains("cuales son mis planes hoy") ||
                text.contains("resumen de mi dia") || text.contains("resumen del dia") ||
                text.contains("organiza mi dia") || text.contains("que tengo pendiente hoy") -> {
                say(DailyPlanJournal.summaryToday(this))
                statusMessage = "Revisando notificaciones para organizar tu día"
            }
            text.contains("responde ese mensaje") || text.contains("responde el ultimo mensaje") ||
                text.contains("responde el último mensaje") || text.contains("contesta ese mensaje") -> {
                val sender = GenericReplyBridge.currentSender()
                if (sender.isNullOrBlank()) {
                    say("No tengo una respuesta rápida reciente disponible. Espera a que llegue una notificación de una aplicación compatible.")
                } else {
                    genericReplyStep = 1
                    say("Puedo responder a $sender sin abrir la aplicación. Dime qué quieres contestar.")
                    statusMessage = "Preparando respuesta en segundo plano"
                }
            }
            text.contains("lee") && (text.contains("whatsapp") || text.contains("notificacion") || text.contains("mensaje")) -> {
                val latest = WhatsAppReplyBridge.latestNotification()
                if (latest == null) say("Todavía no tengo una notificación reciente de WhatsApp. Cuando llegue un mensaje y estén activadas las notificaciones, podré leértelo.")
                else say("El último WhatsApp de ${latest.first} dice: ${latest.second}")
            }
            text.contains("whatsapp") &&
                (text.contains("contesta") || text.contains("responde") || text.contains("responder")) -> {
                say(if (JarvisAccessibilityService.controlWhatsAppCall(true)) "Contestando la llamada de WhatsApp."
                    else "No encuentro el botón para contestar. Comprueba que la llamada entrante de WhatsApp esté visible y que accesibilidad siga activa.")
            }
            text.contains("whatsapp") &&
                (text.contains("cuelga") || text.contains("termina") || text.contains("finaliza") || text.contains("rechaza")) -> {
                say(if (JarvisAccessibilityService.controlWhatsAppCall(false)) "Finalizando la llamada de WhatsApp."
                    else "No encuentro el botón para colgar. Comprueba que la llamada de WhatsApp esté visible.")
            }
            text.contains("contesta llamada") || text.contains("responde llamada") || text.contains("responder llamada") -> {
                say(if (JarvisInCallService.answerCall()) "Contestando la llamada." else "No hay una llamada entrante que pueda contestar.")
            }
            text.contains("rechaza llamada") || text.contains("cuelga llamada") || text == "cuelga" || text.contains("termina llamada") -> {
                say(if (JarvisInCallService.endCall()) "De acuerdo, llamada finalizada." else "No hay una llamada activa para colgar.")
            }
            text.startsWith("llama por whatsapp a ") || text.startsWith("llamar por whatsapp a ") ||
                text.startsWith("haz una llamada por whatsapp a ") -> {
                val contact = text.substringAfterLast(" a ").trim()
                if (contact.isBlank()) say("Dime a quién quieres llamar por WhatsApp.")
                else startWhatsAppCall(contact)
                statusMessage = "Preparando llamada de WhatsApp"
            }
            text.startsWith("llama a ") && text.contains(" por whatsapp") -> {
                val contact = text.removePrefix("llama a ").substringBefore(" por whatsapp").trim()
                if (contact.isBlank()) say("Dime a quién quieres llamar por WhatsApp.")
                else startWhatsAppCall(contact)
                statusMessage = "Preparando llamada de WhatsApp"
            }
            text.startsWith("llama a ") || text.startsWith("llamar a ") ||
                text.startsWith("haz una llamada a ") || text.startsWith("quiero llamar a ") ||
                text.startsWith("puedes llamar a ") || text.startsWith("llama por telefono a ") ||
                text.startsWith("marca a ") || text.startsWith("comunicate con ") -> {
                val contactQuery = text.substringAfterLast(" a ").trim()
                    .ifBlank { text.removePrefix("comunicate con ").trim() }
                if (contactQuery.isBlank()) say("Dime el nombre del contacto al que quieres llamar.")
                else handleCallConversation(contactQuery)
                statusMessage = "Preparando llamada telefónica"
            }
            (text.startsWith("programa una alarma") || text.startsWith("pon una alarma") ||
                text.startsWith("establece una alarma") || text.startsWith("crea una alarma") ||
                text.startsWith("alarma para") || text.startsWith("alarma a las") ||
                text.startsWith("levantame") || text.startsWith("despiertame") ||
                text.startsWith("despierta me")) -> setAlarm(text)
            text.contains("recuérdame") || text.contains("recuerdame") || text.contains("recordatorio") -> createReminder(original)
            text.contains("clima") || text.contains("pronostico") || text.contains("pronóstico") || text.contains("tiempo") -> {
                val city = Regex("(?:en|de) (.+)$").find(text)?.groupValues?.getOrNull(1)?.trim()
                if (city.isNullOrBlank()) say("Dime la ciudad para consultar el clima.")
                else fetchWeather(city)
            }
            text == "estado de accesibilidad" || text == "verifica accesibilidad" ||
                text == "comprueba accesibilidad" || text == "tengo accesibilidad" -> {
                if (JarvisAccessibilityService.isEnabled()) {
                    say("Accesibilidad está activa. Puedo interactuar con los elementos visibles y realizar gestos táctiles.")
                } else {
                    say("El servicio de accesibilidad de JARVIS está apagado. Voy a abrir los ajustes para que puedas activarlo.")
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) { say("No pude abrir los ajustes de accesibilidad.") }
                }
            }
            text.contains("activar control del telefono") || text.contains("activar control del teléfono") ||
                text.contains("configurar accesibilidad") || text.contains("controlar mis aplicaciones") -> {
                if (JarvisAccessibilityService.isEnabled()) {
                    say("Accesibilidad ya está activa. Estoy listo para controlar los elementos permitidos de la pantalla.")
                } else {
                    say("Abriendo accesibilidad. Busca JARVIS, activa el servicio y acepta el permiso para controlar la pantalla.")
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) { say("No pude abrir los ajustes de accesibilidad.") }
                }
            }
            text == "atras" || text == "volver atras" || text == "vuelve atras" || text == "retrocede" || text == "regresa" -> {
                say(if (JarvisAccessibilityService.global("back")) "Volviendo atrás." else "Activa el servicio de accesibilidad de JARVIS para usar ese control.")
            }
            text == "inicio" || text == "ir al inicio" || text == "pantalla principal" -> {
                say(if (JarvisAccessibilityService.global("home")) "Volviendo al inicio." else "Activa el servicio de accesibilidad de JARVIS para usar ese control.")
            }
            text.contains("abre notificaciones") || text.contains("muestra notificaciones") -> {
                say(if (JarvisAccessibilityService.global("notifications")) "Aquí tienes tus notificaciones." else "Activa el servicio de accesibilidad de JARVIS para usar ese control.")
            }
            text.contains("ajustes rapidos") || text.contains("panel rapido") -> {
                say(if (JarvisAccessibilityService.global("quick_settings")) "Abriendo los ajustes rápidos." else "Activa el servicio de accesibilidad de JARVIS para usar ese control.")
            }
            text.contains("desplazate hacia abajo") || text == "baja la pantalla" ||
                text == "desliza hacia abajo" || text == "desliza abajo" || text == "mueve abajo" ||
                text == "haz un deslizamiento hacia abajo" -> {
                say(if (JarvisAccessibilityService.swipe("down")) "Deslizando hacia abajo." else "No pude realizar el gesto táctil.")
            }
            text.contains("desplazate hacia arriba") || text == "sube la pantalla" ||
                text == "desliza hacia arriba" || text == "desliza arriba" || text == "mueve arriba" ||
                text == "haz un deslizamiento hacia arriba" -> {
                say(if (JarvisAccessibilityService.swipe("up")) "Deslizando hacia arriba." else "No pude realizar el gesto táctil.")
            }
            text.contains("desliza a la izquierda") || text.contains("desliza hacia la izquierda") ||
                text == "desliza izquierda" || text == "mueve a la izquierda" || text == "mueve izquierda" -> {
                say(if (JarvisAccessibilityService.swipe("left")) "Deslizando hacia la izquierda." else "No pude realizar el gesto táctil.")
            }
            text.contains("desliza a la derecha") || text.contains("desliza hacia la derecha") ||
                text == "desliza derecha" || text == "mueve a la derecha" || text == "mueve derecha" -> {
                say(if (JarvisAccessibilityService.swipe("right")) "Deslizando hacia la derecha." else "No pude realizar el gesto táctil.")
            }
            text.startsWith("pulsa ") || text.startsWith("toca ") ||
                text.startsWith("presiona ") || text.startsWith("haz clic en ") -> {
                val label = text.removePrefix("pulsa ").removePrefix("toca ")
                    .removePrefix("presiona ").removePrefix("haz clic en ")
                    .removePrefix("el boton ").removePrefix("el botón ").trim()
                say(if (label.isNotBlank() && JarvisAccessibilityService.clickVisibleText(label)) "Hecho." else "No encontré ese botón o elemento en la pantalla.")
            }
            text.contains("siguiente video") || text.contains("siguiente vídeo") || text.contains("pasa al siguiente video") -> {
                if (!JarvisAccessibilityService.clickVisibleText("Siguiente")) {
                    dispatchMedia(KeyEvent.KEYCODE_MEDIA_NEXT)
                }
                say("Pasando al siguiente video, si la aplicación lo permite.")
            }
            text.contains("video anterior") || text.contains("vídeo anterior") || text.contains("vuelve al video anterior") -> {
                if (!JarvisAccessibilityService.clickVisibleText("Anterior")) {
                    dispatchMedia(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                }
                say("Volviendo al video anterior, si la aplicación lo permite.")
            }
            text.contains("pausa video") || text.contains("pausa el video") || text.contains("pausar video") ||
                text.contains("pausa musica") || text.contains("pausar musica") || text.contains("deten la musica") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_PAUSE)
                say("Pausando la reproducción.")
            }
            (text.contains("musica") || text.contains("cancion")) &&
                (text.contains("de ") || text.contains("busca ") || text.contains("pon ") ||
                    text.contains("reproduce ") || text.contains("quiero escuchar ")) &&
                !text.contains("pausa") && !text.contains("deten") -> {
                val query = text.replace(Regex("^(jarvis )?(por favor )?(pon|reproduce|busca|quiero escuchar|quiero oir|quiero oír) "), "")
                    .replace(Regex("^(la )?(musica|cancion) (de )?"), "").trim()
                openMusicSearch(query)
            }
            text.contains("reanuda video") || text.contains("continua video") ||
                text.contains("reproduce video") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_PLAY)
                say("Reanudando el video.")
            }
            (text.contains("musica") || text.contains("cancion") || text.contains("canciones")) &&
                (text.contains("pausa") || text.contains("deten") || text.contains("para la")) -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_PAUSE)
                say("Pausando la música.")
            }
            (text.contains("musica") || text.contains("cancion") || text.contains("canciones") ||
                text.contains("reproductor") || text == "pon algo") &&
                (text.contains("reanuda") || text.contains("continua") || text.contains("reproduce") ||
                    text.contains("pon ") || text.contains("quiero escuchar") || text == "musica" || text == "canciones") -> {
                playMusic()
            }
            text.contains("adelanta") || text.contains("avanza el video") || text.contains("avanza el vídeo") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                say("Intentando adelantar el video.")
            }
            text.contains("retrocede el video") || text.contains("retrocede el vídeo") || text.contains("vuelve unos segundos") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_REWIND)
                say("Intentando retroceder el video.")
            }
            text.contains("siguiente cancion") || text.contains("siguiente canción") || text.contains("pasa la cancion") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_NEXT)
                say("Siguiente canción.")
            }
            text.contains("cancion anterior") || text.contains("canción anterior") -> {
                dispatchMedia(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                say("Canción anterior.")
            }
            (text.contains("volumen de jarvis") || text.contains("voz de jarvis") ||
                text.contains("volumen del asistente") || text.contains("voz del asistente")) &&
                (text.contains("sube") || text.contains("subir") || text.contains("aumenta") ||
                    text.contains("mas fuerte") || text.contains("mas alto") || text.contains("eleva")) -> {
                val steps = Regex("(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 1
                val level = CloudJarvisClient.changeVoiceVolume(this, steps * 10)
                say("Volumen de mi voz al $level por ciento.")
            }
            (text.contains("volumen de jarvis") || text.contains("voz de jarvis") ||
                text.contains("volumen del asistente") || text.contains("voz del asistente")) &&
                (text.contains("baja") || text.contains("bajar") || text.contains("disminuye") ||
                    text.contains("mas bajo") || text.contains("mas suave") || text.contains("reduce")) -> {
                val steps = Regex("(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 1
                val level = CloudJarvisClient.changeVoiceVolume(this, -steps * 10)
                say("Volumen de mi voz al $level por ciento.")
            }
            (text.contains("volumen de jarvis") || text.contains("voz de jarvis") ||
                text.contains("volumen del asistente") || text.contains("voz del asistente")) &&
                (text.contains("silencia") || text.contains("silenciar") || text.contains("mute")) -> {
                CloudJarvisClient.setVoiceVolume(this, 0)
                say("He silenciado únicamente mi voz.")
            }
            (text.contains("volumen de jarvis") || text.contains("voz de jarvis") ||
                text.contains("volumen del asistente") || text.contains("voz del asistente")) &&
                Regex("\\b\\d{1,3}\\b").containsMatchIn(text) -> {
                val requested = Regex("\\b(\\d{1,3})\\b").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 100
                val level = CloudJarvisClient.setVoiceVolume(this, requested)
                say("Volumen de mi voz ajustado al $level por ciento.")
            }
            (text.contains("volumen") || text.contains("sonido")) &&
                (text.contains("sube") || text.contains("subir") || text.contains("aumenta") ||
                    text.contains("mas fuerte") || text.contains("mas alto") || text.contains("eleva")) -> {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                val steps = Regex("(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 2
                repeat(steps) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0) }
                say("Subiendo el volumen.")
            }
            (text.contains("volumen") || text.contains("sonido") || text.contains("baja") || text.contains("bajar")) &&
                (text.contains("baja") || text.contains("bajar") || text.contains("disminuye") ||
                    text.contains("mas bajo") || text.contains("mas suave") || text.contains("reduce")) -> {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                val steps = Regex("(\\d+)").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 2
                repeat(steps) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0) }
                say("Bajando el volumen.")
            }
            text.contains("silencia el telefono") || text.contains("silencia el teléfono") -> {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                say("Silenciando el audio multimedia.")
            }
            text.startsWith("busca video ") || text.startsWith("pon video ") || text.startsWith("reproduce video ") -> {
                val query = text.substringAfter("video").trim()
                openVideoSearch(query)
            }
            text.contains("hora") -> say("Son las " + java.text.SimpleDateFormat("h:mm a", Locale("es", "SV")).format(java.util.Date()))
            text.contains("fecha") || text.contains("que dia") -> say("Hoy es " + java.text.SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", Locale("es", "SV")).format(java.util.Date()))
            (text.contains("whatsapp") || text.contains("mensaje") || text.contains("mensajito")) &&
                (text.contains("enviar") || text.contains("envia") || text.contains("enviale") ||
                    text.contains("manda") || text.contains("mandale") || text.contains("escribe") ||
                    text.contains("escribile") || text.contains("dile")) -> {
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    say("Necesito permiso de contactos. Abre JARVIS y concede ese permiso para buscar a quién enviar el mensaje.")
                    statusMessage = "Falta permiso de contactos para WhatsApp por voz"
                } else {
                    val contact = Regex("(?:a|para) (.+)$").find(text)?.groupValues?.getOrNull(1).orEmpty()
                    if (contact.isBlank()) {
                        whatsappStep = 1
                        say("¿A qué contacto quieres enviar el WhatsApp? Dime su nombre.")
                    } else resolveWhatsAppContact(contact)
                    statusMessage = "Preparando WhatsApp por voz"
                }
            }
            text.contains("whatsapp") || text.contains("modo comunicacion") -> {
                if (Settings.canDrawOverlays(this) && floatingIndicator != null) {
                    say("Abriendo WhatsApp.")
                    mainHandler.postDelayed({
                        try {
                            val launch = packageManager.getLaunchIntentForPackage("com.whatsapp")
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                startActivity(launch)
                            } else {
                                say("No encuentro WhatsApp instalado.")
                                updateNotification("No encuentro WhatsApp instalado")
                            }
                        } catch (_: Exception) {
                            say("No pude abrir WhatsApp automáticamente. Usa el botón de la notificación.")
                            updateNotification("No se pudo abrir automáticamente · toca Abrir WhatsApp")
                        }
                    }, 350)
                    statusMessage = "Abriendo WhatsApp por comando de voz"
                } else {
                    say("Necesito el permiso del indicador flotante para abrir WhatsApp desde segundo plano.")
                    statusMessage = "Activa «Mostrar sobre otras aplicaciones» para abrir WhatsApp por voz"
                }
            }
            text.contains("comienza mi dia") || text.contains("inicia mi dia") ||
                text.contains("buenos dias") || text.contains("que tengo pendiente") -> {
                val date = java.text.SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", Locale("es", "SV")).format(java.util.Date())
                val time = java.text.SimpleDateFormat("h:mm a", Locale("es", "SV")).format(java.util.Date())
                say("¡Buenos días! Hoy es " + date + ". Son las " + time + ". " +
                    DailyPlanJournal.summaryToday(this))
            }
            else -> {
                if (!openAuthorizedApp(text)) {
                    val localReply = JarvisPersonality.offlineReply(original)
                    if (localReply != null) {
                        rememberConversationTurn(original, localReply)
                        say(localReply)
                    } else if (LocalModelManager.isModelReady(this)) {
                        answerWithLocalModel(original)
                    } else {
                        speaking = true
                        speech?.setPause(true)
                        tts?.speak("Un momento, estoy consultando.", TextToSpeech.QUEUE_FLUSH, null, "jarvis_thinking")
                        val recentContext = synchronized(conversationHistory) { conversationHistory.toList() }
                        CloudJarvisClient.ask(original, recentContext) { cloudReply ->
                            mainHandler.post {
                                if (!cloudReply.isNullOrBlank()) {
                                    rememberConversationTurn(original, cloudReply)
                                    say(cloudReply)
                                }
                                else say("No pude conectar con mi cerebro en la nube. Inténtalo de nuevo cuando tengas internet.")
                            }
                        }
                    }
                }
            }
        }
        updateNotification(statusMessage)
    }


    /**
     * Divide únicamente cadenas explícitas de acciones sencillas.
     * No encadena envío de mensajes, llamadas ni otras acciones sensibles.
     */
    private fun splitSafeCommandSequence(command: String): List<String> {
        // Acepta conectores hablados y pausas naturales: "y luego", "después",
        // "luego" y comas. El segundo fragmento debe comenzar con una acción.
        val separators = Regex(
            "\\s*(?:,|;|\\b y luego \\b|\\b despues \\b|\\b luego \\b)\\s*|\\s+y\\s+(?=(?:abre|abri|reproduce|pon|busca|sube|baja|pausa|deten|desliza|vuelve|regresa|entra|ve)\\b)"
        )
        val rawParts = command.split(separators).map { it.trim().trimEnd('.', '!', '?') }.filter { it.isNotBlank() }
        if (rawParts.size !in 2..4) return emptyList()

        // Normaliza cada paso por separado para aceptar frases naturales
        // como "quiero abrir WhatsApp y luego ponme música".
        val parts = rawParts.map { OfflineCommandInterpreter.expand(it) }
        val allowed = listOf(
            "abre la aplicacion ", "reproduce ", "pausa musica", "reanuda video",
            "siguiente cancion", "cancion anterior", "sube volumen", "baja volumen",
            "sube volumen de jarvis", "baja volumen de jarvis", "silencia volumen de jarvis",
            "volumen de jarvis ", "desliza hacia ", "desliza a la ",
            "atras", "inicio", "busca video ", "pon video "
        )
        if (parts.any { part -> allowed.none { part.startsWith(it) } }) return emptyList()

        // Nunca encadenar comunicaciones, envíos, llamadas, alarmas o recordatorios.
        val sensitive = Regex(
            "\\b(?:envia|enviar|manda|mandar|mensaje|mensajito|llama|llamar|llamada|marca|programa una alarma|pon una alarma|crea una alarma|recordatorio|recuerdame)\\b"
        )
        if (rawParts.any { sensitive.containsMatchIn(it) } ||
            parts.any { sensitive.containsMatchIn(it) }) return emptyList()

        return parts
    }

    private fun startCommandSequence(steps: List<String>) {
        commandSequence.clear()
        commandSequence.addAll(steps)
        sequenceIndex = 0
        sequenceRunning = true
        say("Entendido. Haré " + steps.size + " pasos en orden.")
        mainHandler.postDelayed({ runNextCommandStep() }, 900)
    }

    private fun runNextCommandStep() {
        if (!sequenceRunning) return
        if (sequenceIndex >= commandSequence.size) {
            sequenceRunning = false
            commandSequence.clear()
            sequenceIndex = 0
            say("He terminado la secuencia.")
            return
        }
        if (speaking) {
            mainHandler.postDelayed({ runNextCommandStep() }, 250)
            return
        }
        val step = commandSequence[sequenceIndex++]
        updateNotification("Secuencia: paso $sequenceIndex de ${commandSequence.size}")
        handleRecognized(step)
        // Da margen a las acciones que abren aplicaciones o inician búsquedas.
        // Si JARVIS sigue hablando, runNextCommandStep espera antes de continuar.
        val normalizedStep = normalize(step)
        val waitMs = if (normalizedStep.contains("musica") || normalizedStep.contains("cancion")) 4200L else 1600L
        mainHandler.postDelayed({ runNextCommandStep() }, waitMs)
    }

    private fun setAlarm(command: String) {
        val normalized = normalize(command)
        val match = Regex("(?:a las|para las|alarma las)\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|de la manana|de la tarde|de la noche|de la madrugada)?").find(normalized)
        if (match == null) {
            say("Dime la hora. Por ejemplo: Jarvis, levántame a las 6 de la mañana.")
            return
        }
        var hour = match.groupValues[1].toIntOrNull() ?: -1
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val period = match.groupValues[3]
        if (period == "pm" || period == "de la tarde" || period == "de la noche") {
            if (hour in 1..11) hour += 12
        } else if (period == "am" || period == "de la manana" || period == "de la madrugada") {
            if (hour == 12) hour = 0
        }
        if (hour !in 0..23 || minute !in 0..59) {
            say("Esa hora no es válida. Inténtalo de nuevo.")
            return
        }
        val wake = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        val label = "Alarma solicitada por voz"
        if (WakeUpAlarmScheduler.scheduleAt(this, wake.timeInMillis, label)) {
            val whenText = java.text.SimpleDateFormat("HH:mm", Locale("es", "SV")).format(wake.time)
            say("Listo. Te despertaré a las $whenText. Cuando suene, te saludaré y te diré tus pendientes.")
        } else {
            say("No pude programar el despertador. Comprueba los permisos de alarmas y notificaciones de JARVIS.")
        }
    }

    private fun playMusic() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        if (audio.isMusicActive) {
            dispatchMedia(KeyEvent.KEYCODE_MEDIA_PLAY)
            say("Reanudando la música.")
            return
        }
        // Sin una sesión activa, buscamos una mezcla y pedimos a Accesibilidad
        // que abra el primer resultado visible de YouTube Music.
        openMusicSearch("Mix de música")
    }

    private fun openMusicSearch(query: String) {
        val search = query.ifBlank { "Mix de música" }
        try {
            val uri = Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(search))
            val intent = Intent(Intent.ACTION_VIEW, uri)
                .setPackage("com.google.android.apps.youtube.music")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (intent.resolveActivity(packageManager) == null) {
                say("No encuentro YouTube Music instalado.")
                return
            }
            startActivity(intent)
            say("Buscando " + search + ". Intentaré iniciar el primer resultado.")
            mainHandler.postDelayed({
                val started = JarvisAccessibilityService.playFirstYouTubeMusicResult()
                if (started) say("Iniciando la reproducción.")
                else say("Ya abrí los resultados. No pude seleccionar automáticamente una canción; comprueba que Accesibilidad de JARVIS esté activa.")
            }, 3200)
        } catch (_: Exception) {
            say("No pude abrir la búsqueda de música en YouTube Music.")
        }
    }

    private fun createReminder(command: String) {
        val normalized = normalize(command)
        val match = Regex("(?:a las|las) (\\d{1,2})(?::(\\d{2}))?").find(normalized)
        if (match == null) {
            say("Dime la hora con números. Por ejemplo: recuérdame la reunión mañana a las 9.")
            return
        }
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) {
            say("Esa hora no es válida. Inténtalo de nuevo.")
            return
        }
        val calendar = java.util.Calendar.getInstance()
        calendar.set(java.util.Calendar.HOUR_OF_DAY, hour)
        calendar.set(java.util.Calendar.MINUTE, minute)
        calendar.set(java.util.Calendar.SECOND, 0)
        calendar.set(java.util.Calendar.MILLISECOND, 0)
        if (normalized.contains("manana")) calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
        else if (calendar.timeInMillis <= System.currentTimeMillis()) calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
        val task = command
            .replace(Regex("(?i)jarvis[, ]*"), "")
            .replace(Regex("(?i)recuérdame|recuerdame|pon un recordatorio|recordatorio"), "")
            .replace(Regex("(?i)mañana|manana|hoy|a las \\d{1,2}(?::\\d{2})?"), "")
            .trim(' ', ',', '.', 'a')
            .ifBlank { "Tu recordatorio" }
        val intent = Intent(this, ReminderReceiver::class.java).putExtra(ReminderReceiver.EXTRA_TEXT, task)
        val pending = PendingIntent.getBroadcast(
            this, (System.currentTimeMillis() % Int.MAX_VALUE).toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = getSystemService(ALARM_SERVICE) as AlarmManager
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pending)
        val whenText = java.text.SimpleDateFormat("EEEE d 'de' MMMM 'a las' h:mm a", Locale("es", "SV")).format(calendar.time)
        say("Listo. Te recordaré " + task + " " + whenText + ".")
    }

    private fun fetchWeather(city: String) {
        say("Consultando el clima de " + city + ".")
        Thread {
            var forecast: HttpURLConnection? = null
            try {
                val encoded = java.net.URLEncoder.encode(city, "UTF-8")
                val geoConnection = URL("https://geocoding-api.open-meteo.com/v1/search?name=" + encoded + "&count=1&language=es&format=json").openConnection() as HttpURLConnection
                geoConnection.connectTimeout = 8000
                geoConnection.readTimeout = 8000
                val geo = geoConnection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                geoConnection.disconnect()
                val places = geo.optJSONArray("results")
                if (places == null || places.length() == 0) throw IllegalArgumentException("No encontré esa ciudad.")
                val place = places.getJSONObject(0)
                val name = place.optString("name", city)
                val lat = place.getDouble("latitude")
                val lon = place.getDouble("longitude")
                forecast = URL("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code&timezone=auto").openConnection() as HttpURLConnection
                forecast.connectTimeout = 8000
                forecast.readTimeout = 8000
                val data = forecast.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                val current = data.getJSONObject("current")
                val temp = current.optDouble("temperature_2m")
                val feels = current.optDouble("apparent_temperature")
                val humidity = current.optInt("relative_humidity_2m")
                val code = current.optInt("weather_code")
                val condition = when (code) {
                    0 -> "despejado"
                    1, 2 -> "poco nuboso"
                    3 -> "nublado"
                    45, 48 -> "con niebla"
                    51, 53, 55, 56, 57 -> "con llovizna"
                    61, 63, 65, 66, 67 -> "con lluvia"
                    71, 73, 75, 77 -> "con nieve"
                    80, 81, 82 -> "con chubascos"
                    95, 96, 99 -> "con tormenta"
                    else -> "con condiciones variables"
                }
                val reply = "En " + name + " está " + condition + ", hay " + temp + " grados y sensación de " + feels + " grados. Humedad: " + humidity + " por ciento."
                mainHandler.post { say(reply) }
            } catch (e: Exception) {
                mainHandler.post { say("No pude consultar el clima de " + city + ". Comprueba tu conexión o el nombre de la ciudad.") }
            } finally {
                forecast?.disconnect()
            }
        }.start()
    }

    private fun dispatchMedia(keyCode: Int) {
        try {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        } catch (_: Exception) {
            say("No pude controlar el reproductor actual.")
        }
    }

    private fun openVideoSearch(query: String) {
        if (query.isBlank()) {
            say("Dime qué video quieres buscar.")
            return
        }
        try {
            val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            say("Buscando " + query + " en YouTube.")
        } catch (_: Exception) {
            say("No pude abrir YouTube.")
        }
    }

    private fun handleCallConversation(contactQuery: String) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            callStep = 0
            say("Necesito permiso de contactos. Abre JARVIS y concede ese permiso para buscar a quién llamar.")
            return
        }
        val matches = mutableListOf<Pair<String, String>>()
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(contactQuery))
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            contentResolver.query(uri, projection, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex) ?: continue
                    val number = cursor.getString(numberIndex) ?: continue
                    if (matches.none { it.second == number }) matches.add(name to number)
                }
            }
        } catch (_: SecurityException) {
            callStep = 0
            say("No tengo permiso para consultar tus contactos.")
            return
        }
        when {
            matches.isEmpty() -> {
                callStep = 0
                say("No encontré ese contacto. Dime su nombre completo.")
            }
            matches.size > 1 -> {
                callStep = 1
                say("Encontré varios contactos. Dime el nombre y apellido exactos.")
            }
            else -> {
                callStep = 0
                val (name, phone) = matches.first()
                if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                    say("Para llamar por voz, abre JARVIS y concede el permiso de llamadas telefónicas.")
                    return
                }
                try {
                    val callIntent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", phone, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(callIntent)
                    say("Llamando a $name.")
                } catch (_: Exception) {
                    say("No pude iniciar la llamada. Comprueba el permiso de teléfono.")
                }
            }
        }
    }

    private fun openAuthorizedApp(command: String): Boolean {
        val prefix = when {
            command.startsWith("abre la aplicacion de ") -> "abre la aplicacion de "
            command.startsWith("abre la aplicacion ") -> "abre la aplicacion "
            command.startsWith("abre ") -> "abre "
            command.startsWith("abrir ") -> "abrir "
            command.startsWith("inicia ") -> "inicia "
            command.startsWith("iniciar ") -> "iniciar "
            else -> return false
        }
        val requestedName = command.removePrefix(prefix).trim()
            .removePrefix("la aplicacion ").removePrefix("la aplicación ")
            .removePrefix("aplicacion ").removePrefix("aplicación ")
            .removePrefix("app ").removePrefix("la app ").trim()
        if (requestedName.isBlank()) {
            say("Dime qué aplicación quieres abrir.")
            return true
        }
        val allowed = getSharedPreferences("jarvis_authorized_apps", MODE_PRIVATE)
            .getStringSet("packages", emptySet()).orEmpty()
        if (allowed.isEmpty()) {
            say("Todavía no has autorizado aplicaciones. Abre JARVIS y entra en Aplicaciones autorizadas.")
            return true
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo?.packageName in allowed }
            .map { info -> info to normalize(info.loadLabel(packageManager).toString()) }
        val wanted = normalize(requestedName)
        fun score(label: String): Int {
            if (label == wanted) return 1000
            if (label.startsWith(wanted) || wanted.startsWith(label)) return 700
            if (label.contains(wanted) || wanted.contains(label)) return 500
            val wantedWords = wanted.split(" ").filter { it.length > 1 }.toSet()
            val labelWords = label.split(" ").filter { it.length > 1 }.toSet()
            if (wantedWords.isEmpty() || labelWords.isEmpty()) return 0
            val overlap = wantedWords.intersect(labelWords).size
            return (overlap * 100) / maxOf(wantedWords.size, labelWords.size)
        }
        val ranked = candidates.map { it.first to score(it.second) }
            .filter { it.second >= 50 }.sortedByDescending { it.second }
        val target = ranked.firstOrNull()?.first
        if (target == null || (ranked.size > 1 && ranked[0].second == ranked[1].second)) {
            say(if (ranked.size > 1) "Encontré varias aplicaciones parecidas. Di el nombre más completo." else "No encuentro una aplicación autorizada con ese nombre. Revisa la lista en JARVIS.")
            return true
        }
        if (!Settings.canDrawOverlays(this) || floatingIndicator == null) {
            say("Necesito que el indicador flotante de JARVIS esté activo para abrir aplicaciones desde segundo plano.")
            return true
        }
        val appPackage = target.activityInfo.packageName
        val appName = target.loadLabel(packageManager).toString()
        val launch = packageManager.getLaunchIntentForPackage(appPackage)
        if (launch == null) {
            say("No pude abrir " + appName + ".")
            return true
        }
        say("Abriendo " + appName + ".")
        mainHandler.postDelayed({
            try {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                startActivity(launch)
            } catch (_: Exception) { say("No pude abrir " + appName + ".") }
        }, 350)
        return true
    }

    private fun handleGenericReplyConversation(original: String, text: String) {
        when (genericReplyStep) {
            1 -> {
                genericReplyMessage = original.trim()
                if (genericReplyMessage.isBlank()) {
                    say("No entendí la respuesta. Dímela otra vez.")
                } else {
                    genericReplyStep = 2
                    val sender = GenericReplyBridge.currentSender() ?: "ese contacto"
                    say("Voy a enviar a $sender: $genericReplyMessage. ¿Lo autorizas? Di sí o no.")
                }
            }
            2 -> when {
                text == "si" || text.contains("autorizo") || text.contains("confirmo") -> {
                    val sent = GenericReplyBridge.send(this, genericReplyMessage)
                    say(if (sent) "Respuesta enviada sin abrir la aplicación." else "No pude enviar la respuesta. La acción rápida pudo caducar o la aplicación no la aceptó.")
                    genericReplyStep = 0
                    genericReplyMessage = ""
                }
                text == "no" || text.contains("cancelar") -> {
                    genericReplyStep = 0
                    genericReplyMessage = ""
                    say("De acuerdo. No envié nada.")
                }
                else -> say("Di sí para enviar la respuesta o no para cancelarla.")
            }
        }
        updateNotification(if (genericReplyStep == 0) "Escuchando «JARVIS» · reconocimiento rápido sin conexión" else "Preparando respuesta en segundo plano")
    }

    private fun handleWhatsAppConversation(original: String, text: String) {
        when (whatsappStep) {
            1 -> resolveWhatsAppContact(text)
            2 -> {
                whatsappMessage = original.trim()
                if (whatsappMessage.isBlank()) say("No entendí el mensaje. Dímelo otra vez.")
                else {
                    whatsappStep = 3
                    say("El mensaje para $whatsappContactName dice: $whatsappMessage. ¿Autorizas que lo envíe? Di sí, autorizo, o no.")
                }
            }
            3 -> when {
                text == "si" || text.contains("autorizo") || text.contains("confirmo") -> {
                    val currentSender = normalize(WhatsAppReplyBridge.sender)
                    val target = normalize(whatsappContactName)
                    val sentByNotification = WhatsAppReplyBridge.hasReplyAction() &&
                        currentSender.isNotBlank() && (currentSender == target || currentSender.contains(target) || target.contains(currentSender)) &&
                        WhatsAppReplyBridge.sendReply(this, whatsappMessage)
                    if (sentByNotification) {
                        say("Mensaje enviado a $whatsappContactName.")
                    } else {
                        val opened = openPreparedWhatsApp(whatsappPhone, whatsappMessage)
                        if (opened) {
                            say("Abriendo el chat y pulsando Enviar si WhatsApp muestra el botón.")
                            mainHandler.postDelayed({
                                val sent = JarvisAccessibilityService.clickWhatsAppSendButton() ||
                                    JarvisAccessibilityService.clickVisibleTextAny(arrayOf("Enviar", "Send", "Mandar"))
                                if (sent) {
                                    say("Listo. Pulsé Enviar en WhatsApp.")
                                } else {
                                    mainHandler.postDelayed({
                                        val retry = JarvisAccessibilityService.clickWhatsAppSendButton() ||
                                            JarvisAccessibilityService.clickVisibleTextAny(arrayOf("Enviar", "Send", "Mandar"))
                                        say(if (retry) "Listo. Pulsé Enviar en WhatsApp." else "El mensaje está preparado, pero WhatsApp no permitió pulsar Enviar. Puedes tocar el botón de envío.")
                                    }, 900)
                                }
                            }, 2600)
                        } else say("No pude preparar el mensaje en WhatsApp.")
                    }
                    resetWhatsAppConversation()
                }
                text == "no" || text.contains("cancelar") -> {
                    resetWhatsAppConversation()
                    say("De acuerdo. No envié el mensaje.")
                }
                else -> say("Di sí, autorizo, para enviarlo, o no para cancelar.")
            }
        }
        updateNotification(if (whatsappStep == 0) "Escuchando «JARVIS» · reconocimiento rápido sin conexión" else "JARVIS está preparando un WhatsApp")
    }

    private fun resolveWhatsAppContact(query: String) {
        val matches = mutableListOf<Pair<String, String>>()
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(query))
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        try {
            contentResolver.query(uri, projection, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex) ?: continue
                    val number = cursor.getString(numberIndex) ?: continue
                    if (matches.none { it.second == number }) matches.add(name to number)
                }
            }
        } catch (_: SecurityException) {
            whatsappStep = 0
            say("No tengo permiso para leer tus contactos. Abre JARVIS y concede el permiso de contactos.")
            return
        }
        when {
            matches.isEmpty() -> { whatsappStep = 1; say("No encontré ese contacto. Dime su nombre completo.") }
            matches.size > 1 -> { whatsappStep = 1; say("Encontré varios contactos. Dime su nombre y apellido.") }
            else -> {
                whatsappContactName = matches[0].first
                whatsappPhone = matches[0].second
                whatsappStep = 2
                say("Encontré a $whatsappContactName. ¿Qué mensaje quieres enviarle?")
            }
        }
    }

    private fun startWhatsAppCall(contactQuery: String) {
        if (!JarvisAccessibilityService.isEnabled()) {
            say("Para llamar por WhatsApp necesito que actives Accesibilidad de JARVIS en Ajustes.")
            return
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            say("Necesito permiso de contactos para encontrar a esa persona.")
            return
        }
        val matches = mutableListOf<Pair<String, String>>()
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(contactQuery))
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        try {
            contentResolver.query(uri, projection, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                val ni = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val pi = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(ni) ?: continue
                    val phone = cursor.getString(pi) ?: continue
                    if (matches.none { it.second == phone }) matches.add(name to phone)
                }
            }
        } catch (_: SecurityException) {
            say("No tengo permiso para leer tus contactos.")
            return
        }
        if (matches.size != 1) {
            say(if (matches.isEmpty()) "No encontré ese contacto." else "Encontré varios contactos. Dime su nombre completo.")
            return
        }
        val (name, phone) = matches.first()
        val digits = phone.filter { it.isDigit() }
        val international = if (digits.length == 8) "503$digits" else digits
        if (international.isBlank()) {
            say("El número de ese contacto no parece válido.")
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$international"))
                .setPackage("com.whatsapp")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (intent.resolveActivity(packageManager) == null) {
                say("No encuentro WhatsApp instalado.")
                return
            }
            say("Abriendo el chat de $name. Intentaré iniciar la llamada de voz.")
            startActivity(intent)
            mainHandler.postDelayed({
                val clicked = JarvisAccessibilityService.clickVisibleTextAny(
                    arrayOf("Llamada de voz", "Voice call", "Llamar", "Call")
                )
                if (clicked) {
                    mainHandler.postDelayed({
                        JarvisAccessibilityService.clickVisibleTextAny(arrayOf("Llamar", "Call"))
                    }, 700)
                    say("He pulsado la opción de llamada. Comprueba que WhatsApp haya iniciado la llamada.")
                } else {
                    say("Abrí el chat de $name, pero no encontré el botón de llamada. Puedes tocar el teléfono en la parte superior.")
                }
            }, 1700)
        } catch (_: Exception) {
            say("No pude abrir el chat de WhatsApp.")
        }
    }

    private fun openPreparedWhatsApp(phone: String, message: String): Boolean {
        val digits = phone.filter { it.isDigit() }
        val international = when { digits.length == 8 -> "503$digits"; digits.startsWith("503") -> digits; else -> digits }
        if (international.isBlank() || message.isBlank()) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$international?text=" + Uri.encode(message)))
                .setPackage("com.whatsapp")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (intent.resolveActivity(packageManager) == null) false else { startActivity(intent); true }
        } catch (_: Exception) { false }
    }

    private fun resetWhatsAppConversation() {
        whatsappStep = 0
        whatsappContactName = ""
        whatsappPhone = ""
        whatsappMessage = ""
    }

    private fun showFloatingIndicator() {
        if (!Settings.canDrawOverlays(this) || floatingIndicator != null) return
        try {
            val density = resources.displayMetrics.density
            val bubble = TextView(this).apply {
                text = "J"
                textSize = 18f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                contentDescription = "JARVIS está escuchando"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(35, 105, 190))
                    setStroke((2 * density).toInt(), Color.WHITE)
                }
                elevation = 8 * density
            }
            val params = WindowManager.LayoutParams(
                (48 * density).toInt(),
                (48 * density).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (12 * density).toInt()
                y = (150 * density).toInt()
            }
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            windowManager?.addView(bubble, params)
            floatingIndicator = bubble
        } catch (_: Exception) {
            floatingIndicator = null
        }
    }

    private fun removeFloatingIndicator() {
        val bubble = floatingIndicator ?: return
        try { windowManager?.removeView(bubble) } catch (_: Exception) { }
        floatingIndicator = null
        windowManager = null
    }

    private fun say(message: String) {
        // Bloquea el reconocimiento ANTES de iniciar el audio: onStart de TTS
        // puede llegar unos milisegundos tarde y el micrófono podría oír a JARVIS.
        speaking = true
        speech?.setPause(true)

        // Respuestas operativas breves se dicen localmente: no esperan a Gemini,
        // Supabase ni a la conexión de datos.
        if (ttsReady && message.length <= 110) {
            val result = tts?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                android.os.Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, CloudJarvisClient.voiceVolume(this@VoiceWakeService))
                },
                "jarvis_fast_reply"
            ) ?: TextToSpeech.ERROR
            if (result == TextToSpeech.SUCCESS) return
        }

        val voice = getSharedPreferences("jarvis_voice_settings", MODE_PRIVATE)
            .getString("voice", "Charon") ?: "Charon"
        CloudJarvisClient.speak(
            this,
            message,
            voice,
            fallback = {
                val result = tts?.speak(
                    message,
                    TextToSpeech.QUEUE_FLUSH,
                    android.os.Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, CloudJarvisClient.voiceVolume(this@VoiceWakeService))
                    },
                    "jarvis_wake_reply"
                ) ?: TextToSpeech.ERROR
                if (result == TextToSpeech.ERROR) {
                    speaking = false
                    speech?.setPause(false)
                }
            },
            onFinished = {
                mainHandler.post {
                    speaking = false
                    speech?.setPause(false)
                }
            }
        )
    }


    private fun parseText(json: String?): String? = try {
        if (json.isNullOrBlank()) null else JSONObject(json).optString("text").takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    private fun parsePartialText(json: String?): String? = try {
        if (json.isNullOrBlank()) null else JSONObject(json).optString("partial").takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    /**
     * Usa el GGUF verificado para responder desde el servicio de voz.
     * Si el modelo ya está cargado por MainActivity, reutiliza el runtime JNI.
     * Si no, lo carga en el executor para no bloquear reconocimiento ni UI.
     */
    private fun answerWithLocalModel(userText: String) {
        speaking = true
        speech?.setPause(true)
        if (ttsReady) {
            tts?.speak("Un momento, estoy pensando aquí en el teléfono.", TextToSpeech.QUEUE_FLUSH, null, "jarvis_local_thinking")
        }
        updateNotification("JARVIS está pensando con su modelo local")
        executor.execute {
            val response = try {
                val prompt = ConversationMemory.buildLocalPrompt(this, userText)
                var answer = NativeLlamaBridge.generate(prompt, 160)
                if (answer.startsWith("ERROR: El modelo local todavía no está cargado")) {
                    val loadError = NativeLlamaBridge.loadModel(LocalModelManager.modelFile(this).absolutePath)
                    if (loadError != null) {
                        "No pude cargar el modelo local: $loadError"
                    } else {
                        answer = NativeLlamaBridge.generate(prompt, 160)
                        answer
                    }
                } else answer
            } catch (error: Exception) {
                "No pude responder con el modelo local: ${error.message ?: "error desconocido"}"
            } catch (error: UnsatisfiedLinkError) {
                "No está disponible el motor local de inteligencia en este momento."
            }
            mainHandler.post {
                if (response.startsWith("ERROR:") || response.startsWith("No pude")) {
                    sayOffline(response)
                } else {
                    rememberConversationTurn(userText, response)
                    sayOffline(response)
                }
                updateNotification("Escuchando «JARVIS» · respuesta procesada en el teléfono")
            }
        }
    }

    /** Lee respuestas del motor local con Android TTS, sin solicitar voz en la nube. */
    private fun sayOffline(message: String) {
        speaking = true
        speech?.setPause(true)
        val result = if (ttsReady) {
            tts?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                android.os.Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, CloudJarvisClient.voiceVolume(this@VoiceWakeService))
                },
                "jarvis_offline_reply"
            ) ?: TextToSpeech.ERROR
        } else TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) {
            speaking = false
            speech?.setPause(false)
            updateNotification("Respuesta local lista; el motor de voz del teléfono no está disponible")
        }
    }

    private fun rememberConversationTurn(userText: String, assistantText: String) {
        synchronized(conversationHistory) {
            conversationHistory.add(userText.take(1000) to assistantText.take(1500))
            while (conversationHistory.size > 6) conversationHistory.removeAt(0)
        }
        ConversationMemory.rememberExchange(this, userText, assistantText)
    }
    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("[^a-z0-9 ]".toRegex(), " ")
            .replace("\\s+".toRegex(), " ").trim()

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "JARVIS manos libres", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = PendingIntent.getService(this, 0,
            Intent(this, VoiceWakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val openIntent = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val whatsappLaunch = packageManager.getLaunchIntentForPackage("com.whatsapp")
        val whatsappPendingIntent = whatsappLaunch?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            PendingIntent.getActivity(this, 2, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("JARVIS · manos libres")
            .setContentText(message)
            .setContentIntent(openIntent)
            .setOngoing(true)
        if (whatsappPendingIntent != null) {
            builder.addAction(android.R.drawable.sym_action_chat, "Abrir WhatsApp", whatsappPendingIntent)
        }
        return builder
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopIntent)
            .build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        synchronized(conversationHistory) { conversationHistory.clear() }
        removeFloatingIndicator()
        mainHandler.removeCallbacksAndMessages(null)
        speech?.stop()
        speech?.shutdown()
        speech = null
        model?.close()
        model = null
        try { echoCanceler?.release() } catch (_: Exception) { }
        try { noiseSuppressor?.release() } catch (_: Exception) { }
        echoCanceler = null
        noiseSuppressor = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        executor.shutdownNow()
        super.onDestroy()
    }
}

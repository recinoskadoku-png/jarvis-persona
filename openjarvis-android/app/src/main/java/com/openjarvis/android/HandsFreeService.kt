package com.openjarvis.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import org.json.JSONObject
import android.view.KeyEvent
import android.provider.AlarmClock
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.UUID
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Opt-in hands-free session. It must be started by the visible Activity after
 * the user grants microphone permission. Android displays a persistent notification.
 */
class HandsFreeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(100, TimeUnit.SECONDS)
        .build()

    private var speech: SpeechService? = null
    private var model: Model? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var lastRecognizedText = ""
    @Volatile private var lastRecognizedAt = 0L
    @Volatile private var audioRunning = false
    private var restartListening: Runnable? = null
    @Volatile private var cachedToken: String? = null
    @Volatile private var stopAfterSpeech = false
    @Volatile private var speaking = false
    @Volatile private var processingCommand = false
    @Volatile private var armed = false
    @Volatile private var endConversationAfterSpeech = false
    private val disarmAfterSilence = Runnable {
        if (!processingCommand && !speaking && !isStopped) {
            armed = false
            updateNotification("Di «Jarvis» para comenzar.")
        }
    }
    private val conversationContext = mutableListOf<Pair<String, String>>()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        loadConversationContext()
        JarvisVoice.preload(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!audioRunning) {
            isStopped = false
            audioRunning = true
            executor.execute { prepareModelAndListen() }
        }
        return START_NOT_STICKY
    }

    /**
     * Reconocimiento continuo mediante el servicio de voz de Android.
     * Usa el mismo motor del dictado del teléfono, configurado en español.
     */
    /** Vosk de Jarvis 3.0: escucha en español sin conexión y palabra de activación parcial. */
    private fun prepareModelAndListen() {
        try {
            val modelDir = File(filesDir, "vosk-model-small-es-0.42")
            if (!File(modelDir, "conf").exists()) downloadAndExtract(modelDir)
            if (isStopped || !audioRunning) return
            model = Model(modelDir.absolutePath)
            val recognizer = Recognizer(model, 16000.0f)
            recognizer.setEndpointerMode(1)
            speech = SpeechService(recognizer, 16000.0f)
            attachAudioFilters(speech)
            speech?.startListening(object : RecognitionListener {
                override fun onResult(hypothesis: String?) { parseVoskText(hypothesis)?.let { processVoskPhrase(it) } }
                override fun onFinalResult(hypothesis: String?) { parseVoskText(hypothesis)?.let { processVoskPhrase(it) } }
                override fun onPartialResult(hypothesis: String?) {
                    val partial = parseVoskPartial(hypothesis) ?: return
                    val normalized = normalizeWake(partial)
                    if (!armed && !speaking && !processingCommand &&
                        (normalized == "jarvis" || normalized.endsWith(" jarvis"))) {
                        handler.post { processPhrase("Jarvis") }
                    }
                }
                override fun onError(exception: Exception?) {
                    android.util.Log.e("OpenJarvisASR", "Vosk error", exception)
                    updateNotification("Error del micrófono. Reintentando reconocimiento.")
                    stopVoskStream()
                    scheduleListeningRestart(900L)
                }
                override fun onTimeout() { scheduleListeningRestart(300L) }
            })
            updateNotification("Escuchando «JARVIS» · Vosk sin conexión · filtros de audio disponibles")
        } catch (error: Exception) {
            android.util.Log.e("OpenJarvisASR", "No se pudo iniciar Vosk", error)
            updateNotification("No se pudo preparar la escucha: ${error.message ?: "error del modelo"}")
        }
    }

    private fun downloadAndExtract(destination: File) {
        val zipFile = File(cacheDir, "vosk-es-model.zip")
        val connection = (URL("https://huggingface.co/localstack/vosk-models/resolve/main/vosk-model-small-es-0.42.zip").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) error("Descarga del modelo: HTTP ${connection.responseCode}")
            connection.inputStream.use { input -> FileOutputStream(zipFile).use { output -> input.copyTo(output) } }
        } finally { connection.disconnect() }
        val temp = File(filesDir, "vosk-model-temp").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val parts = entry.name.replace('\\\\', '/').split('/').filter { it.isNotBlank() }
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

    private fun attachAudioFilters(service: SpeechService?) {
        if (service == null) return
        try {
            val field = SpeechService::class.java.getDeclaredField("recorder")
            field.isAccessible = true
            val recorder = field.get(service) as? AudioRecord ?: return
            val sessionId = recorder.audioSessionId
            if (sessionId <= 0) return
            if (AcousticEchoCanceler.isAvailable()) echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            if (NoiseSuppressor.isAvailable()) noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        } catch (error: Exception) {
            android.util.Log.w("OpenJarvisASR", "Filtros de audio no disponibles", error)
        }
    }

    private fun parseVoskText(json: String?): String? = runCatching {
        if (json.isNullOrBlank()) null else JSONObject(json).optString("text").takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun parseVoskPartial(json: String?): String? = runCatching {
        if (json.isNullOrBlank()) null else JSONObject(json).optString("partial").takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun normalizeWake(value: String): String =
        java.text.Normalizer.normalize(value.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun processVoskPhrase(phrase: String) {
        if (phrase.isBlank() || isStopped || speaking || processingCommand) return
        val now = android.os.SystemClock.elapsedRealtime()
        val normalized = normalizeWake(phrase)
        if (normalized == lastRecognizedText && now - lastRecognizedAt < 1100L) return
        lastRecognizedText = normalized
        lastRecognizedAt = now
        handler.post { processPhrase(phrase) }
    }

    private fun scheduleListeningRestart(delayMs: Long) {
        if (!audioRunning || isStopped) return
        restartListening?.let(handler::removeCallbacks)
        val task = Runnable {
            if (audioRunning && !isStopped && !speaking && !processingCommand && speech == null) {
                executor.execute { prepareModelAndListen() }
            }
        }
        restartListening = task
        handler.postDelayed(task, delayMs)
    }

    private fun pauseVoskListening() {
        runCatching { speech?.stop() }
        runCatching { speech?.shutdown() }
        speech = null
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null
    }

    private fun stopVoskStream() {
        pauseVoskListening()
    }

    private fun stopAndroidListening() {
        restartListening?.let(handler::removeCallbacks)
        restartListening = null
        pauseVoskListening()
        audioRunning = false
    }

    private fun processPhrase(phrase: String) {
        if (processingCommand || speaking || isStopped) return
        val normalized = phrase.lowercase(Locale("es", "SV")).trim()
        val wakeNormalized = java.text.Normalizer.normalize(normalized, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (armed && (wakeNormalized.contains("terminar conversacion") || wakeNormalized.contains("termina conversacion") || wakeNormalized.contains("finalizar conversacion") || wakeNormalized.contains("cerrar conversacion"))) {
            endConversationAfterSpeech = true
            speak("Conversación terminada. Me quedaré en espera; di Jarvis cuando quieras hablar.")
            return
        }

        if (!armed) {
            // El servicio de voz puede variar ligeramente la pronunciación de «Jarvis».
            // Aceptamos variantes comunes solo al inicio para evitar activaciones accidentales.
            val wakeMatch = Regex("\\b(jarvis|yarvis|javis|jarvi|yarvi|jervis|harvis|jarbiz)\\b").find(wakeNormalized)
            android.util.Log.d("OpenJarvisASR", "Frase reconocida: $normalized; palabra de activacion: ${wakeMatch?.value ?: "no detectada"}")
            if (wakeMatch == null) {
                updateNotification("He oído: ${normalized.take(70)}. Di «Jarvis» para activar.")
                return
            }

            armed = true
            val command = wakeNormalized.substring(wakeMatch.range.last + 1).trim()
            if (command.isBlank()) {
                speak("Te escucho.")
                return
            }
            handleCommand(command)
            return
        }

        handler.removeCallbacks(disarmAfterSilence)
        android.util.Log.d("OpenJarvisASR", "Comando reconocido: $normalized")
        handleCommand(normalized)
    }

    private fun handleCommand(command: String) {
        if (processingCommand || isStopped) return
        processingCommand = true

        // Una excepción de una acción local no debe dejar bloqueada la escucha.
        val local = try {
            runLocalCommand(command)
        } catch (error: Exception) {
            android.util.Log.e("OpenJarvisCommand", "Falló una orden local", error)
            "No pude completar esa acción. " + (error.message ?: "Comprueba los permisos y vuelve a intentarlo.")
        }
        if (local != null) {
            saveVoiceExchange(command, local)
            speak(local)
            return
        }

        val context = conversationContext.takeLast(6).toList()
        try {
            executor.execute {
                try {
                    val answer = askBrain(command, context)
                    handler.post {
                        if (!isStopped) {
                            saveVoiceExchange(command, answer)
                            speak(answer)
                        } else {
                            processingCommand = false
                        }
                    }
                } catch (error: Exception) {
                    val message = if (error is java.net.SocketTimeoutException) {
                        "La respuesta está tardando demasiado. Comprueba tu conexión."
                    } else error.message ?: "No pude conectar con la IA en línea."
                    handler.post {
                        if (!isStopped) {
                            saveVoiceExchange(command, message)
                            speak(message)
                        } else {
                            processingCommand = false
                        }
                    }
                }
            }
        } catch (error: Exception) {
            android.util.Log.e("OpenJarvisCommand", "No se pudo iniciar el trabajo de IA", error)
            processingCommand = false
            speak("No pude iniciar la consulta. Inténtalo de nuevo.")
        }
    }
    private fun loadConversationContext() {
        runCatching {
            val raw = getSharedPreferences("openjarvis_chat", MODE_PRIVATE).getString("history", "[]") ?: "[]"
            val array = JSONArray(raw)
            var pendingUser: String? = null
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                when (item.optString("role")) {
                    "user" -> pendingUser = item.optString("content")
                    "assistant" -> {
                        val answer = item.optString("content")
                        val question = pendingUser
                        if (!question.isNullOrBlank() && answer.isNotBlank()) {
                            conversationContext.add(question to answer)
                        }
                        pendingUser = null
                    }
                }
            }
        }
    }

    private fun saveVoiceExchange(user: String, assistant: String) {
        val preferences = getSharedPreferences("openjarvis_chat", MODE_PRIVATE)
        val existing = runCatching { JSONArray(preferences.getString("history", "[]") ?: "[]") }
            .getOrDefault(JSONArray())
        existing.put(JSONObject().put("role", "user").put("content", user))
        existing.put(JSONObject().put("role", "assistant").put("content", assistant))
        val trimmed = JSONArray()
        val start = (existing.length() - 100).coerceAtLeast(0)
        for (index in start until existing.length()) trimmed.put(existing.getJSONObject(index))
        preferences.edit().putString("history", trimmed.toString()).apply()
        conversationContext.add(user to assistant)
        while (conversationContext.size > 6) conversationContext.removeAt(0)
    }

    private fun runLocalCommand(command: String): String? {
        val q = command.lowercase(Locale.ROOT)
        val memoryCommand = command.trim().trimEnd('.', '!', '?', '¿', '¡')
        val memoryQuery = memoryCommand.lowercase(Locale.ROOT)
        val rememberMatch = Regex("^recuerda(?:\\s+que)?\\s+(.+)$", RegexOption.IGNORE_CASE).find(memoryCommand)
        if (rememberMatch != null) return JarvisMemory.remember(this, rememberMatch.groupValues[1])
        val forgetMatch = Regex("^olvida(?:\\s+que)?\\s*(.*)$", RegexOption.IGNORE_CASE).find(memoryCommand)
        if (forgetMatch != null) return JarvisMemory.forget(this, forgetMatch.groupValues[1])
        if (memoryQuery.contains("que recuerdas") || memoryQuery.contains("qué recuerdas") ||
            memoryQuery.contains("que recuerdas de mi") || memoryQuery.contains("qué recuerdas de mí") ||
            memoryQuery == "mi memoria") {
            return JarvisMemory.summary(this)
        }
        if (q.contains("lee mis notificaciones") || q.contains("leer notificaciones") ||
            q.contains("qué notificaciones tengo") || q.contains("que notificaciones tengo") ||
            q.contains("resume mis notificaciones") || q.contains("resumen de notificaciones")) {
            return NotificationCaptureService.summary(this)
        }
        if (q.contains("borra notificaciones guardadas") || q.contains("olvida mis notificaciones")) {
            NotificationCaptureService.clear(this)
            return "He borrado el resumen local de notificaciones."
        }
        if (q.contains("activar lectura de notificaciones") || q.contains("configurar acceso a notificaciones")) {
            return try {
                startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Abriendo los permisos de acceso a notificaciones. Activa OpenJarvis y vuelve a hablarme."
            } catch (_: Exception) {
                "No pude abrir los permisos de notificaciones. Entra en Ajustes y busca Acceso a notificaciones."
            }
        }
        if (q in setOf("detener manos libres", "detener escucha", "apagar micrófono", "apagar microfono", "dejar de escuchar")) {
            stopAfterSpeech = true
            return "De acuerdo. Voy a detener el modo manos libres."
        }
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager

        // Controla la sesión multimedia activa del teléfono (si una app ya está reproduciendo).
        val mediaKey = when {
            q.contains("siguiente canción") || q.contains("siguiente pista") || q == "siguiente" -> KeyEvent.KEYCODE_MEDIA_NEXT
            q.contains("canción anterior") || q.contains("pista anterior") || q == "anterior" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            q.contains("pausa la música") || q == "pausa" || q == "pausar música" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            q.contains("reanuda la música") || q == "reanudar música" || q == "continúa la música" || q == "continuar música" -> KeyEvent.KEYCODE_MEDIA_PLAY
            q == "reproducir" || q == "reproduce música" || q == "reanuda" -> KeyEvent.KEYCODE_MEDIA_PLAY
            else -> null
        }
        if (mediaKey != null) {
            return try {
                val down = KeyEvent(KeyEvent.ACTION_DOWN, mediaKey)
                val up = KeyEvent(KeyEvent.ACTION_UP, mediaKey)
                audio.dispatchMediaKeyEvent(down)
                audio.dispatchMediaKeyEvent(up)
                when (mediaKey) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> "He solicitado la siguiente canción."
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "He solicitado la canción anterior."
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> "He enviado la orden de pausa."
                    else -> "He enviado la orden de reproducción."
                }
            } catch (_: Exception) {
                "No pude controlar la reproducción multimedia del teléfono."
            }
        }

        // WhatsApp abre un borrador dirigido al número; el usuario revisa y pulsa Enviar.
        val whatsappMessage = Regex(
            "^(?:envía|envia|manda|mandar)\\s+(?:(?:un\\s+)?mensaje\\s+)?(?:por\\s+)?whatsapp\\s+a\\s+([+0-9][0-9\\s().-]{7,20})\\s+(?:diciendo|que\\s+diga|con\\s+el\\s+mensaje|el\\s+mensaje)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(command.trim())
        if (whatsappMessage != null) {
            val digits = whatsappMessage.groupValues[1].filter { it.isDigit() }
            val messageText = whatsappMessage.groupValues[2].trim()
            if (digits.length !in 8..15 || messageText.isBlank()) {
                return "Indica el número completo con código de país y el texto. Ejemplo: envía un mensaje por WhatsApp a +503XXXXXXXX diciendo hola."
            }
            return try {
                val uri = android.net.Uri.parse("https://wa.me/$digits").buildUpon()
                    .appendQueryParameter("text", messageText).build()
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Abrí WhatsApp con el mensaje preparado. Revísalo y pulsa Enviar para mandarlo."
            } catch (_: Exception) {
                "No pude abrir WhatsApp para preparar el mensaje."
            }
        }

        // Recordatorios por voz: "recuérdame llamar en 20 minutos".
        val reminderMatch = Regex("(?:recuérdame|recordarme|avísame)\\s+(.+?)\\s+(?:dentro\\s+de|en)\\s+(\\d+)\\s*(segundos?|minutos?|horas?)").find(q)
        if (reminderMatch != null) {
            val reminderText = reminderMatch.groupValues[1].trim().replaceFirstChar { it.uppercase(Locale("es", "SV")) }
            val amount = reminderMatch.groupValues[2].toLongOrNull() ?: 0L
            val unit = reminderMatch.groupValues[3]
            val maxAmount = when { unit.startsWith("hora") -> 720L; unit.startsWith("minuto") -> 43200L; else -> 2592000L }
            if (reminderText.isNotBlank() && amount in 1..maxAmount) {
                val data = Data.Builder().putString(ReminderWorker.KEY_TITLE, reminderText).build()
                val delayUnit = when { unit.startsWith("hora") -> TimeUnit.HOURS; unit.startsWith("minuto") -> TimeUnit.MINUTES; else -> TimeUnit.SECONDS }
                val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                    .setInitialDelay(amount, delayUnit).setInputData(data).build()
                WorkManager.getInstance(this).enqueueUniqueWork(
                    "openjarvis-reminder-${UUID.randomUUID()}",
                    androidx.work.ExistingWorkPolicy.KEEP, request
                )
                val notificationsAllowed = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                return if (notificationsAllowed) "Listo. Te recordaré: $reminderText." else "El recordatorio quedó programado. Activa las notificaciones de OpenJarvis para recibir el aviso."
            }
            return "Dime qué debo recordarte y en cuánto tiempo. Por ejemplo: recuérdame llamar en 20 minutos."
        }

        // Envía la alarma directamente a la app Reloj, solicitando que no muestre la interfaz.
        if (q.contains("alarma") || q.contains("despiértame") || q.contains("despiertame")) {
            val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|de la mañana|de la tarde|de la noche)?").find(q)
            if (match != null) {
                var hour = match.groupValues[1].toIntOrNull() ?: -1
                val minute = match.groupValues[2].toIntOrNull() ?: 0
                val meridiem = match.groupValues[3]
                if ((meridiem.contains("pm") || meridiem.contains("tarde") || meridiem.contains("noche")) && hour in 1..11) hour += 12
                if ((meridiem.contains("am") || meridiem.contains("mañana")) && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    val alarm = Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenJarvis")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        startActivity(alarm)
                        return "He enviado la alarma al reloj del teléfono para programarla."
                    } catch (_: Exception) {
                        return "No pude abrir la aplicación de reloj para programar la alarma."
                    }
                }
            }
            return "Dime la hora, por ejemplo: pon una alarma a las 7:30 de la mañana."
        }

        if (q.contains("sube") && q.contains("volumen") || q == "subir volumen") {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return "He subido el volumen."
        }
        if (q.contains("baja") && q.contains("volumen") || q == "bajar volumen") {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return "He bajado el volumen."
        }
        val target = when {
            q.contains("youtube music") || q.contains("música de youtube") -> "youtube_music"
            q.contains("whatsapp") -> "whatsapp"
            q.contains("youtube") -> "youtube"
            q.contains("google chrome") || q.contains("chrome") -> "chrome"
            q.contains("cámara") || q.contains("camara") -> "camera"
            q.contains("ajustes") || q.contains("configuración") -> "settings"
            q.contains("teléfono") || q.contains("llamadas") -> "phone"
            else -> null
        }
        // Acepta pequeñas variaciones del reconocimiento de voz y signos de puntuación.
        val openVerb = Regex("\\b(abre|abrir|inicia|iniciar|lanza|ejecuta)\\b").containsMatchIn(q)
        if (target != null && openVerb) {
            val packages = when (target) {
                "youtube_music" -> listOf("com.google.android.apps.youtube.music")
                "whatsapp" -> listOf("com.whatsapp")
                "youtube" -> listOf("com.google.android.youtube")
                // Chrome estable y variantes oficiales, por si el paquete del navegador cambia.
                "chrome" -> listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev")
                "camera" -> listOf("com.android.camera", "com.android.camera2")
                "settings" -> listOf("com.android.settings")
                "phone" -> listOf("com.google.android.dialer")
                else -> emptyList()
            }
            for (packageName in packages) {
                val accessibility = PhoneControlService.instance
                if (accessibility?.launchApp(packageName) == true) return "Abriendo la aplicación."
                val launch = packageManager.getLaunchIntentForPackage(packageName) ?: continue
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    startActivity(launch)
                    return "Abriendo la aplicación."
                } catch (_: Exception) {
                    // Prueba el siguiente paquete compatible.
                }
            }
            if (target == "chrome") {
                return "No encuentro Google Chrome instalado o Android no permitió abrirlo. Comprueba que Chrome esté instalado."
            }
            return "No encuentro esa aplicación instalada o Android no permitió abrirla."
        }
        val service = PhoneControlService.instance
        val direction = when {
            q.contains("desliza hacia arriba") || q == "desliza arriba" || q == "desliza arriba la pantalla" -> "up"
            q.contains("desliza hacia abajo") || q == "desliza abajo" || q == "desliza abajo la pantalla" -> "down"
            q.contains("desliza a la izquierda") || q == "desliza izquierda" -> "left"
            q.contains("desliza a la derecha") || q == "desliza derecha" -> "right"
            else -> null
        }
        if (direction != null) {
            if (service == null) return "Activa el control de accesibilidad de OpenJarvis para realizar gestos."
            return if (service.swipe(direction)) "Gesto realizado." else "Android no permitió realizar el gesto."
        }
        val action = when {
            q == "atrás" || q == "regresar" || q.contains("volver atrás") -> "back"
            q == "inicio" || q.contains("ir al inicio") -> "home"
            q.contains("aplicaciones recientes") -> "recents"
            q.contains("notificaciones") -> "notifications"
            q.contains("ajustes rápidos") -> "quick_settings"
            else -> null
        }
        if (action != null) {
            if (service == null) return "Activa el control de accesibilidad de OpenJarvis para usar ese gesto."
            return if (service.runAction(action)) "Hecho." else "Android no permitió esa acción."
        }
        return null
    }

    private fun askBrain(message: String, context: List<Pair<String, String>>): String {
        require(BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank()) {
            "Falta configurar la clave publicable de Supabase en la compilación."
        }
        val payload = JSONObject()
            .put("message", message)
            .put("context", JSONArray().apply {
                JarvisMemory.contextTurns(this@HandsFreeService, context).takeLast(6).forEach { turn ->
                    put(JSONObject().put("user", turn.first.take(1000)).put("assistant", turn.second.take(1500)))
                }
            })
        var token = getSession()
        for (attempt in 0..1) {
            val request = Request.Builder()
                .url("https://gpcgaxjatyexfovpverj.supabase.co/functions/v1/jarvis-ai")
                .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (response.code == 401 && attempt == 0) {
                    cachedToken = null
                    token = getSession()
                } else {
                    if (!response.isSuccessful) {
                        throw IllegalStateException(json?.optString("error")?.takeIf { it.isNotBlank() }
                            ?: "Error HTTP ${response.code} al consultar JARVIS.")
                    }
                    return json?.optString("reply")?.takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("La IA en línea devolvió una respuesta vacía.")
                }
            }
        }
        throw IllegalStateException("No se pudo renovar la sesión de OpenJarvis.")
    }

    private fun getSession(): String {
        cachedToken?.let { return it }
        val request = Request.Builder()
            .url("https://gpcgaxjatyexfovpverj.supabase.co/auth/v1/signup")
            .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            .header("Content-Type", "application/json")
            .post(JSONObject().put("data", JSONObject()).toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("No se pudo iniciar sesión en Supabase (HTTP ${response.code}).")
            val token = JSONObject(body).optString("access_token")
            if (token.isBlank()) throw IllegalStateException("Supabase no devolvió una sesión anónima.")
            cachedToken = token
            return token
        }
    }

    private fun speak(message: String) {
        if (message.isBlank()) {
            processingCommand = false
            return
        }
        // Pausa el reconocimiento durante la respuesta para evitar eco.
        speaking = true
        processingCommand = true
        restartListening?.let(handler::removeCallbacks)
        pauseVoskListening()
        JarvisVoice.speak(
            applicationContext,
            message,
            onStarted = {
                speaking = true
                handler.post { updateNotification("JARVIS está respondiendo. Después seguirá escuchando.") }
            },
            onComplete = {
                handler.post {
                    speaking = false
                    processingCommand = false
                    if (stopAfterSpeech) {
                        handler.removeCallbacks(disarmAfterSilence)
                        stopSession()
                    } else if (audioRunning) {
                        if (endConversationAfterSpeech) {
                            endConversationAfterSpeech = false
                            armed = false
                            updateNotification("En espera. Di «Jarvis» para volver a conversar.")
                        } else {
                            updateNotification(if (armed) "Escuchando. Puedes seguir hablando sin repetir Jarvis." else "En espera. Di «Jarvis» para comenzar.")
                        }
                        handler.removeCallbacks(disarmAfterSilence)
                        scheduleListeningRestart(350L)
                    }
                }
            },
            onError = { detail ->
                android.util.Log.e("OpenJarvisVoice", "Falló la voz sin conexión: $detail")
                handler.post {
                    speaking = false
                    processingCommand = false
                    updateNotification("No se pudo reproducir la voz local: $detail")
                    if (stopAfterSpeech) stopSession()
                    else {
                        handler.removeCallbacks(disarmAfterSilence)
                        handler.postDelayed(disarmAfterSilence, 45_000L)
                        scheduleListeningRestart(350L)
                    }
                }
            }
        )
    }

    private fun updateNotification(status: String) {
        if (isStopped) return
        runCatching {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(status))
        }.onFailure {
            android.util.Log.e("OpenJarvisService", "No se pudo actualizar el estado", it)
        }
    }

    @Volatile private var isStopped = false

    private fun buildNotification(status: String = "Di «Jarvis» para activar la conversación. Toca Detener para apagar el micrófono."): Notification {
        val stopIntent = PendingIntent.getService(
            this, 2, Intent(this, HandsFreeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("OpenJarvis está escuchando")
            .setContentText(status)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Modo manos libres", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun stopSession() {
        isStopped = true
        handler.removeCallbacksAndMessages(null)
        stopAndroidListening()
        JarvisVoice.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isStopped = true
        handler.removeCallbacksAndMessages(null)
        stopAndroidListening()
        model?.close()
        model = null
        JarvisVoice.stop()
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.openjarvis.android.action.STOP_HANDS_FREE"
        private const val CHANNEL_ID = "openjarvis_hands_free"
        private const val NOTIFICATION_ID = 4102
    }
}

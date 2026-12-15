package com.openjarvis.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioManager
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
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
class HandsFreeService : Service(), TextToSpeech.OnInitListener {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(100, TimeUnit.SECONDS)
        .build()

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var cachedToken: String? = null
    private var ttsReady = false
    private var stopAfterSpeech = false
    private var pendingSpeech: String? = null
    private var listening = false
    @Volatile private var speaking = false
    private var armed = false
    private val conversationContext = mutableListOf<Pair<String, String>>()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        loadConversationContext()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speak("El reconocimiento de voz no está disponible en este teléfono.")
            handler.postDelayed({ stopSession() }, 2500)
            return START_NOT_STICKY
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(recognitionListener)
            }
        }
        listenAgain(500)
        return START_NOT_STICKY
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: android.os.Bundle?) {
            if (!speaking && !isStopped) listening = true
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { listening = false }
        override fun onError(error: Int) {
            listening = false
            if (isStopped || stopAfterSpeech || speaking) return
            // NoMatch y silencio son resultados normales al escuchar en modo manos libres.
            // Reutilizar el reconocedor evita destruir y volver a abrir el micrófono a cada rato.
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listenAgain(300)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> restartRecognizer(1400)
                SpeechRecognizer.ERROR_CLIENT -> restartRecognizer(900)
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> listenAgain(2200)
                else -> listenAgain(700)
            }
        }
        override fun onResults(results: android.os.Bundle?) {
            listening = false
            if (isStopped || speaking || stopAfterSpeech) return
            val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty().trim()
            if (phrase.isNotBlank()) processPhrase(phrase) else listenAgain(300)
        }
        override fun onPartialResults(partialResults: android.os.Bundle?) {}
        override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
    }

    private fun processPhrase(phrase: String) {
        val normalized = phrase.lowercase(Locale("es", "SV")).trim()
        if (!armed) {
            if (!Regex("^jarvis\\b").containsMatchIn(normalized)) {
                listenAgain(350)
                return
            }
            armed = true
            val command = normalized.replaceFirst(Regex("^jarvis[,.! ]*"), "").trim()
            if (command.isBlank()) {
                speak("Te escucho.")
                return
            }
            handleCommand(command)
            return
        }
        handleCommand(normalized)
    }

    private fun handleCommand(command: String) {
        val local = runLocalCommand(command)
        if (local != null) {
            saveVoiceExchange(command, local)
            speak(local)
            return
        }
        val context = conversationContext.takeLast(6).toList()
        executor.execute {
            try {
                val answer = askBrain(command, context)
                handler.post {
                    saveVoiceExchange(command, answer)
                    speak(answer)
                }
            } catch (e: Exception) {
                val message = if (e is java.net.SocketTimeoutException) {
                    "La respuesta está tardando demasiado. Comprueba tu conexión."
                } else e.message ?: "No pude conectar con el cerebro de JARVIS."
                handler.post {
                    saveVoiceExchange(command, message)
                    speak(message)
                }
            }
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
        if (q in setOf("detener manos libres", "detener escucha", "apagar micrófono", "apagar microfono", "dejar de escuchar")) {
            stopAfterSpeech = true
            return "De acuerdo. Voy a detener el modo manos libres."
        }
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager

        // Recordatorios por voz: "recuérdame llamar en 20 minutos".
        val reminderMatch = Regex("(?:recuérdame|recordarme|avísame)\\s+(.+?)\\s+en\\s+(\\d+)\\s*(segundos?|minutos?|horas?)").find(q)
        if (reminderMatch != null) {
            val reminderText = reminderMatch.groupValues[1].trim().replaceFirstChar { it.uppercase(Locale("es", "SV")) }
            val amount = reminderMatch.groupValues[2].toLongOrNull() ?: 0L
            val unit = reminderMatch.groupValues[3]
            val delayMinutes = when {
                unit.startsWith("hora") -> amount * 60
                unit.startsWith("minuto") -> amount
                else -> (amount + 59) / 60
            }
            if (reminderText.isNotBlank() && delayMinutes in 1..43200) {
                val data = Data.Builder().putString(ReminderWorker.KEY_TITLE, reminderText).build()
                val delay = if (unit.startsWith("segundo")) amount.coerceAtLeast(1) else delayMinutes
                val delayUnit = if (unit.startsWith("segundo")) TimeUnit.SECONDS else TimeUnit.MINUTES
                val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                    .setInitialDelay(delay, delayUnit).setInputData(data).build()
                WorkManager.getInstance(this).enqueueUniqueWork(
                    "openjarvis-reminder-${UUID.randomUUID()}",
                    androidx.work.ExistingWorkPolicy.KEEP, request
                )
                val notificationsAllowed = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                speak(if (notificationsAllowed) "Listo. Te recordaré: $reminderText." else "El recordatorio quedó programado. Activa las notificaciones de OpenJarvis para recibir el aviso.")
                return
            }
            speak("Dime qué debo recordarte y en cuánto tiempo. Por ejemplo: recuérdame llamar en 20 minutos.")
            return
        }

        // Alarmas nativas: Android muestra su pantalla para confirmar la programación.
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
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        startActivity(alarm)
                        speak("Abriendo el reloj para confirmar tu alarma.")
                    } catch (_: Exception) {
                        speak("No pude abrir la aplicación de reloj para programar la alarma.")
                    }
                    return
                }
            }
            speak("Dime la hora, por ejemplo: pon una alarma a las 7:30 de la mañana.")
            return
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
                context.takeLast(6).forEach { turn ->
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
                        ?: throw IllegalStateException("El cerebro devolvió una respuesta vacía.")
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
            listenAgain(300)
            return
        }
        if (!ttsReady || tts == null) {
            pendingSpeech = message
            return
        }
        // Pausa la captura mientras habla para evitar que el reconocedor escuche su propia voz.
        speaking = true
        listening = false
        handler.removeCallbacks(listenRunnable)
        try { recognizer?.cancel() } catch (_: Exception) { }
        val result = tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-handsfree")
        if (result == TextToSpeech.ERROR) {
            speaking = false
            listenAgain(900)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = (tts?.setLanguage(Locale("es", "SV")) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
            tts?.setSpeechRate(0.95f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking = true
                }
                override fun onDone(utteranceId: String?) {
                    handler.post {
                        speaking = false
                        if (stopAfterSpeech) stopSession() else listenAgain(250)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handler.post {
                        speaking = false
                        if (stopAfterSpeech) stopSession() else listenAgain(800)
                    }
                }
            })
            pendingSpeech?.let { message ->
                pendingSpeech = null
                speak(message)
            }
        }
    }

    private fun listenAgain(delay: Long) {
        if (isStopped || stopAfterSpeech || speaking) return
        handler.removeCallbacks(listenRunnable)
        handler.postDelayed(listenRunnable, delay)
    }

    private fun restartRecognizer(delay: Long) {
        if (isStopped || stopAfterSpeech || speaking) return
        handler.removeCallbacks(listenRunnable)
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) { }
        recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(recognitionListener)
            }
        } catch (_: Exception) {
            null
        }
        handler.postDelayed({
            if (recognizer == null && !isStopped) {
                restartRecognizer(2500)
            } else {
                listenRunnable.run()
            }
        }, delay)
    }

    private val listenRunnable = Runnable {
        if (listening || isStopped || stopAfterSpeech || speaking) return@Runnable
        if (recognizer == null) {
            restartRecognizer(1000)
            return@Runnable
        }
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-SV")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            restartRecognizer(1800)
        }
    }

    @Volatile private var isStopped = false

    private fun buildNotification(): Notification {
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
            .setContentText("Di «Jarvis» para activar la conversación. Toca Detener para apagar el micrófono.")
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
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        tts?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isStopped = true
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        tts?.stop()
        tts?.shutdown()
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

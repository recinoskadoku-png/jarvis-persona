package com.openjarvis.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings
import android.provider.CalendarContract
import android.provider.AlarmClock
import android.os.Bundle
import android.os.Build
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.net.SocketTimeoutException
import java.util.UUID
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

private data class ChatMessage(val role: String, val content: String)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(100, TimeUnit.SECONDS)
        .build()
    private val executor = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    @Volatile private var cachedToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("es", "SV")
                tts?.setSpeechRate(0.95f)
            }
        }
        setContent { OpenJarvisScreen() }
    }

    @Composable
    private fun OpenJarvisScreen() {
        var prompt by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("Conectando con el cerebro de JARVIS 3.0…") }
        var showClearHistoryDialog by remember { mutableStateOf(false) }
        val messages = remember { mutableStateListOf<ChatMessage>().apply { addAll(loadMessages()) } }

        val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank() && !busy) {
                prompt = spoken
                val localResult = executePhoneCommand(spoken)
                if (localResult != null) {
                    appendMessage(messages, "user", spoken)
                    appendMessage(messages, "assistant", localResult)
                    prompt = ""
                    tts?.speak(localResult, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-voice-action")
                } else {
                    appendMessage(messages, "user", spoken)
                    prompt = ""
                    busy = true
                    status = "Consultando el cerebro de JARVIS 3.0…"
                    val context = buildContext(messages.toList().dropLast(1))
                    sendMessage(spoken, context) { answer, error ->
                        busy = false
                        if (answer != null) {
                            appendMessage(messages, "assistant", answer)
                            status = "Conectado al cerebro de JARVIS 3.0."
                            tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-voice-reply")
                        } else status = error ?: "No se pudo conectar con JARVIS 3.0."
                    }
                }
            }
        }
        val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchSpeech(speechLauncher)
            else status = "Permite el micrófono para usar la voz."
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            status = if (granted) "Notificaciones permitidas. Ya puedo avisarte de tus recordatorios."
                else "Activa las notificaciones de OpenJarvis en los ajustes del teléfono para recibir recordatorios."
        }

        val handsFreeNotificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                status = if (startHandsFreeSession()) "Modo manos libres activado. Di «Jarvis» para comenzar." else "Android no permitió iniciar el micrófono. Abre OpenJarvis y vuelve a intentarlo."
            } else status = "Permite las notificaciones para mostrar el control visible del micrófono."
        }
        val handsFreeMicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    handsFreeNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    status = if (startHandsFreeSession()) "Modo manos libres activado. Di «Jarvis» para comenzar." else "Android no permitió iniciar el micrófono. Abre OpenJarvis y vuelve a intentarlo."
                }
            } else status = "Debes permitir el micrófono para iniciar el modo manos libres."
        }

        MaterialTheme(colorScheme = darkColorScheme()) {
            Scaffold { padding ->
                Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                    Text("OPENJARVIS", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                    Text("Conectado al cerebro de JARVIS 3.0", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    if (messages.isNotEmpty()) {
                        TextButton(
                            onClick = { showClearHistoryDialog = true },
                            modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                        ) { Text("Borrar conversación") }
                    }
                    if (showClearHistoryDialog) {
                        AlertDialog(
                            onDismissRequest = { showClearHistoryDialog = false },
                            title = { Text("Borrar conversación") },
                            text = { Text("Se eliminará el historial guardado en este teléfono. Esta acción no se puede deshacer.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    messages.clear()
                                    getSharedPreferences("openjarvis_chat", MODE_PRIVATE).edit().remove("history").apply()
                                    showClearHistoryDialog = false
                                    status = "Conversación borrada."
                                }) { Text("Borrar") }
                            },
                            dismissButton = {
                                TextButton(onClick = { showClearHistoryDialog = false }) { Text("Cancelar") }
                            }
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(messages) { message ->
                            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(if (message.role == "user") "TÚ" else "OPENJARVIS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(message.content)
                                }
                            }
                        }
                    }
                    OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Escribe tu mensaje") })
                    OutlinedButton(
                        onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Activar control del teléfono") }
                    Text("El modo manos libres mantiene el micrófono activo mientras esté encendido. Requiere permisos, puede usar internet y consume batería.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                        handsFreeNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        status = if (startHandsFreeSession()) "Modo manos libres activado. Di «Jarvis» para comenzar." else "Android no permitió iniciar el micrófono. Abre OpenJarvis y vuelve a intentarlo."
                                    }
                                } else handsFreeMicPermission.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Iniciar manos libres") }
                        OutlinedButton(
                            onClick = {
                                stopService(Intent(this@MainActivity, HandsFreeService::class.java))
                                status = "Modo manos libres detenido."
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Detener") }
                    }
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        OutlinedButton(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Permitir notificaciones y recordatorios")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchSpeech(speechLauncher)
                            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }, modifier = Modifier.weight(1f)) { Text("Hablar") }
                        Button(onClick = {
                            val text = prompt.trim()
                            if (text.isNotEmpty() && !busy) {
                                val localResult = executePhoneCommand(text)
                                if (localResult != null) {
                                    appendMessage(messages, "user", text)
                                    appendMessage(messages, "assistant", localResult)
                                    prompt = ""
                                    tts?.speak(localResult, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-device-action")
                                } else {
                                appendMessage(messages, "user", text); prompt = ""; busy = true
                                status = "Consultando el cerebro de JARVIS 3.0…"
                                val context = buildContext(messages.toList().dropLast(1))
                                sendMessage(text, context) { answer, error ->
                                    busy = false
                                    if (answer != null) {
                                        appendMessage(messages, "assistant", answer)
                                        status = "Conectado al cerebro de JARVIS 3.0."
                                        tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-reply")
                                    } else status = error ?: "No se pudo conectar con JARVIS 3.0."
                                }
                            }
                            }
                        }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (busy) "Pensando…" else "Enviar") }
                    }
                }
            }
        }
    }

    private fun startHandsFreeSession(): Boolean {
        return try {
            val intent = Intent(this, HandsFreeService::class.java)
            ContextCompat.startForegroundService(this, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun loadMessages(): List<ChatMessage> {
        return runCatching {
            val raw = getSharedPreferences("openjarvis_chat", MODE_PRIVATE)
                .getString("history", "[]") ?: "[]"
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val role = item.optString("role")
                val content = item.optString("content")
                if ((role == "user" || role == "assistant") && content.isNotBlank()) ChatMessage(role, content) else null
            }
        }.getOrDefault(emptyList())
    }

    private fun saveMessages(messages: List<ChatMessage>) {
        val array = JSONArray()
        messages.takeLast(100).forEach { message ->
            array.put(JSONObject().put("role", message.role).put("content", message.content))
        }
        getSharedPreferences("openjarvis_chat", MODE_PRIVATE).edit()
            .putString("history", array.toString()).apply()
    }

    private fun appendMessage(messages: MutableList<ChatMessage>, role: String, content: String) {
        messages.add(ChatMessage(role, content))
        saveMessages(messages)
    }

    private fun buildContext(messages: List<ChatMessage>): List<Pair<String, String>> {
        val turns = mutableListOf<Pair<String, String>>()
        var pendingUser: String? = null
        messages.forEach { message ->
            if (message.role == "user") {
                pendingUser = message.content
            } else if (message.role == "assistant" && pendingUser != null) {
                turns.add(pendingUser!! to message.content)
                pendingUser = null
            }
        }
        return turns.takeLast(6)
    }

    private fun executePhoneCommand(raw: String): String? {
        val q = raw.lowercase(Locale.ROOT).trim()
        val service = PhoneControlService.instance
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager

        val reminderMatch = Regex("recuérdame\\s+(.+?)\\s+en\\s+(\\d+)\\s*(segundos?|minutos?|horas?)").find(q)
        if (reminderMatch != null) {
            val reminderText = reminderMatch.groupValues[1].trim().replaceFirstChar { it.uppercase(Locale("es", "SV")) }
            val amount = reminderMatch.groupValues[2].toLongOrNull() ?: 0L
            val unit = reminderMatch.groupValues[3]
            val delayMinutes = when { unit.startsWith("hora") -> amount * 60; unit.startsWith("minuto") -> amount; else -> (amount + 59) / 60 }
            if (reminderText.isNotBlank() && delayMinutes in 1..43200) {
                val data = Data.Builder().putString(ReminderWorker.KEY_TITLE, reminderText).build()
                val delay = if (unit.startsWith("segundo")) amount else delayMinutes
                val delayUnit = if (unit.startsWith("segundo")) TimeUnit.SECONDS else TimeUnit.MINUTES
                val request = OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay, delayUnit).setInputData(data).build()
                WorkManager.getInstance(this).enqueueUniqueWork("openjarvis-reminder-${UUID.randomUUID()}", androidx.work.ExistingWorkPolicy.KEEP, request)
                return if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) "He programado el recordatorio, pero debes permitir las notificaciones de OpenJarvis para recibirlo." else "Listo. Te recordaré: $reminderText."
            }
            return "El recordatorio debe ser de hasta 30 días. Prueba: recuérdame tomar agua en 20 minutos."
        }

        // Acciones nativas: Android conserva la confirmación y el control del usuario.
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
                    return launchSystemIntent(alarm, "Abriendo el reloj para confirmar la alarma.")
                }
            }
            return "Dime la hora de la alarma, por ejemplo: pon una alarma a las 7:30 de la mañana."
        }
        if (q.contains("temporizador") || q.contains("timer")) {
            val match = Regex("(\\d+)\\s*(segundos|segundo|minutos|minuto|horas|hora)").find(q)
            if (match != null) {
                val value = match.groupValues[1].toIntOrNull() ?: 0
                val unit = match.groupValues[2]
                val seconds = when { unit.startsWith("hora") -> value * 3600; unit.startsWith("minuto") -> value * 60; else -> value }
                if (seconds in 1..86400) {
                    val timer = Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "OpenJarvis")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    return launchSystemIntent(timer, "Abriendo el reloj para iniciar el temporizador.")
                }
            }
            return "Dime cuánto debe durar, por ejemplo: temporizador de 5 minutos."
        }
        if (q.contains("calendario") || q.contains("agenda") || q.contains("mis eventos")) {
            return launchSystemIntent(Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI), "Abriendo tu calendario.")
        }
        if (q.contains("clima") || q.contains("tiempo") || q.contains("pronóstico") || q.contains("pronostico")) {
            return launchSystemIntent(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", "clima actual en El Salvador"), "Buscando el clima más reciente.")
        }
        if (q.contains("noticias")) {
            return launchSystemIntent(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", "noticias de hoy El Salvador"), "Buscando las noticias más recientes.")
        }
        if (q.startsWith("busca ") || q.startsWith("buscar ") || q.startsWith("qué es ") || q.startsWith("que es ")) {
            val query = q.removePrefix("busca ").removePrefix("buscar ").removePrefix("qué es ").removePrefix("que es ")
            return launchSystemIntent(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", query), "Buscando en internet.")
        }

        if (q.contains("sube") && q.contains("volumen") || q == "subir volumen") {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return "He subido el volumen."
        }
        if (q.contains("baja") && q.contains("volumen") || q == "bajar volumen") {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return "He bajado el volumen."
        }
        val app = when {
            q.contains("whatsapp") -> "com.whatsapp"
            q.contains("youtube music") -> "com.google.android.apps.youtube.music"
            q.contains("youtube") -> "com.google.android.youtube"
            q.contains("chrome") -> "com.android.chrome"
            q.contains("cámara") || q.contains("camara") -> "com.android.camera"
            q.contains("ajustes") || q.contains("configuración") -> "com.android.settings"
            q.contains("teléfono") || q.contains("llamadas") -> "com.google.android.dialer"
            else -> null
        }
        if (app != null && (q.startsWith("abre") || q.startsWith("abrir") || q.startsWith("abre la") || q.startsWith("abre el"))) {
            val launch = packageManager.getLaunchIntentForPackage(app)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                return "Abriendo la aplicación solicitada."
            }
            return "No encuentro esa aplicación instalada en este teléfono."
        }
        val action = when {
            q.contains("volver atrás") || q == "atrás" || q == "regresar" -> "back"
            q == "inicio" || q.contains("ir al inicio") -> "home"
            q.contains("aplicaciones recientes") || q.contains("ver recientes") -> "recents"
            q.contains("notificaciones") || q.contains("abre notificaciones") -> "notifications"
            q.contains("ajustes rápidos") || q.contains("panel rápido") -> "quick_settings"
            else -> null
        }
        if (action != null) {
            if (service == null) return "Para ejecutar esa acción, activa el servicio de accesibilidad de OpenJarvis en Ajustes > Accesibilidad."
            return if (service.runAction(action)) "Acción ejecutada." else "Android no permitió ejecutar esa acción."
        }
        val direction = when {
            q.contains("desliza hacia arriba") || q == "desliza arriba" -> "up"
            q.contains("desliza hacia abajo") || q == "desliza abajo" -> "down"
            q.contains("desliza a la izquierda") -> "left"
            q.contains("desliza a la derecha") -> "right"
            else -> null
        }
        if (direction != null) {
            if (service == null) return "Activa primero el servicio de accesibilidad de OpenJarvis en Ajustes."
            return if (service.swipe(direction)) "Gesto realizado." else "No pude realizar el gesto."
        }
        return null
    }

    private fun launchSystemIntent(intent: Intent, success: String): String {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            success
        } catch (_: Exception) {
            "No encontré una aplicación compatible para realizar esa acción."
        }
    }

    private fun launchSpeech(launcher: androidx.activity.result.ActivityResultLauncher<Intent>) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-SV")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla con OpenJarvis")
        }
        try { launcher.launch(intent) } catch (_: Exception) { }
    }

    private fun anonymousSession(): String {
        cachedToken?.let { return it }
        val request = Request.Builder()
            .url("${BuildConfig.SUPABASE_URL}/auth/v1/signup")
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

    private fun sendMessage(message: String, context: List<Pair<String, String>>, done: (String?, String?) -> Unit) {
        executor.execute {
            try {
                require(BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank()) {
                    "Falta la clave publicable de Supabase en la compilación. Configura el secreto SUPABASE_PUBLISHABLE_KEY en GitHub."
                }
                val payload = JSONObject()
                    .put("message", message)
                    .put("context", JSONArray().apply {
                        context.takeLast(6).forEach { turn ->
                            put(JSONObject().put("user", turn.first.take(1000)).put("assistant", turn.second.take(1500)))
                        }
                    })
                var token = anonymousSession()
                var attempt = 0
                while (true) {
                    val request = Request.Builder()
                        .url("${BuildConfig.SUPABASE_URL}/functions/v1/jarvis-ai")
                        .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
                        .header("Authorization", "Bearer $token")
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    var retryWithNewSession = false
                    http.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        if (response.code == 401 && attempt == 0) {
                            cachedToken = null
                            token = anonymousSession()
                            attempt++
                            retryWithNewSession = true
                        } else {
                            if (!response.isSuccessful) {
                                throw IllegalStateException(json?.optString("error")?.takeIf { it.isNotBlank() }
                                    ?: "Error HTTP ${response.code} al consultar JARVIS 3.0.")
                            }
                            val answer = json?.optString("reply").orEmpty()
                            if (answer.isBlank()) throw IllegalStateException("El cerebro de JARVIS 3.0 devolvió una respuesta vacía.")
                            runOnUiThread { done(answer, null) }
                        }
                    }
                    if (!retryWithNewSession) return@execute
                }
            } catch (e: Exception) {
                val messageForUser = if (e is SocketTimeoutException) {
                    "La respuesta de JARVIS está tardando demasiado. Comprueba tu conexión e inténtalo de nuevo."
                } else e.message ?: "Error de conexión."
                runOnUiThread { done(null, messageForUser) }
            }
        }
    }

    override fun onDestroy() {
        tts?.stop(); tts?.shutdown(); executor.shutdown()
        super.onDestroy()
    }
}

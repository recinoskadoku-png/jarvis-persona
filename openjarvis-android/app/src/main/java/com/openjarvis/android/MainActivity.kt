package com.openjarvis.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.view.KeyEvent
import android.provider.Settings
import android.provider.CalendarContract
import android.provider.AlarmClock
import android.os.Bundle
import android.os.Build
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
    @Volatile private var cachedToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisVoice.preload(applicationContext)
        setContent { OpenJarvisScreen() }
    }

    @Composable
    private fun OpenJarvisScreen() {
        var prompt by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("Preparando OpenJarvis…") }
        var showClearHistoryDialog by remember { mutableStateOf(false) }
        val messages = remember { mutableStateListOf<ChatMessage>().apply { addAll(loadMessages()) } }
        val pulseTransition = rememberInfiniteTransition(label = "jarvis-pulse")
        val pulse by pulseTransition.animateFloat(
            initialValue = 0.94f, targetValue = 1.06f,
            animationSpec = infiniteRepeatable(tween(1900), RepeatMode.Reverse),
            label = "orb-pulse"
        )
        val cyan = Color(0xFF4DEBFF)
        val violet = Color(0xFF9274FF)
        val panel = Color(0xFF111B2D)
        val muted = Color(0xFF9BAFC8)

        val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank() && !busy) {
                prompt = spoken
                val localResult = executePhoneCommand(spoken)
                if (localResult != null) {
                    appendMessage(messages, "user", spoken)
                    appendMessage(messages, "assistant", localResult)
                    prompt = ""
                    JarvisVoice.speak(applicationContext, localResult)
                } else {
                    appendMessage(messages, "user", spoken)
                    prompt = ""
                    busy = true
                    status = "Consultando la IA en línea…"
                    val context = buildContext(messages.toList().dropLast(1))
                    sendMessage(spoken, context) { answer, error ->
                        busy = false
                        if (answer != null) {
                            appendMessage(messages, "assistant", answer)
                            status = "IA en línea conectada."
                            JarvisVoice.speak(applicationContext, answer)
                        } else status = error ?: "No se pudo conectar con la IA en línea."
                    }
                }
            }
        }
        val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchSpeech(speechLauncher) else status = "Permite el micrófono para usar la voz."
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

        MaterialTheme(colorScheme = darkColorScheme(
            primary = cyan, secondary = violet, background = Color(0xFF070D18),
            surface = panel, onPrimary = Color(0xFF04111B),
            onBackground = Color(0xFFEAF6FF), onSurface = Color(0xFFEAF6FF)
        )) {
            Scaffold(containerColor = Color(0xFF070D18)) { padding ->
                Column(
                    Modifier.fillMaxSize()
                        .background(Brush.verticalGradient(listOf(Color(0xFF101D34), Color(0xFF070D18), Color(0xFF090F1D))))
                        .padding(padding).padding(horizontal = 18.dp, vertical = 12.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("OPENJARVIS", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 2.4.sp)
                            Text("ASISTENTE PERSONAL  •  VOZ LOCAL", color = cyan, fontSize = 9.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(Modifier.clip(CircleShape).background(Color(0xFF123344)).border(1.dp, cyan.copy(alpha = 0.55f), CircleShape).padding(horizontal = 11.dp, vertical = 7.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(if (busy) violet else Color(0xFF57F6B2)))
                                Text(if (busy) "THINKING" else "READY", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(status, color = muted, fontSize = 11.sp, maxLines = 2)
                    Card(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        shape = RoundedCornerShape(26.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xCC111F35)),
                        border = androidx.compose.foundation.BorderStroke(1.dp, cyan.copy(alpha = 0.20f))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Canvas(Modifier.size(142.dp)) {
                                val c = center
                                val r = size.minDimension * 0.43f
                                drawCircle(cyan.copy(alpha = 0.10f), radius = r * pulse)
                                drawCircle(cyan.copy(alpha = 0.30f), radius = r * pulse, style = Stroke(width = 1.5.dp.toPx()))
                                drawCircle(violet.copy(alpha = 0.28f), radius = r * 0.78f, style = Stroke(width = 2.dp.toPx()))
                                drawCircle(
                                    brush = Brush.radialGradient(listOf(Color(0xFFB8FCFF), Color(0xFF28BBD8), Color(0xFF263C8C), Color(0xFF111B39))),
                                    radius = r * 0.64f,
                                    center = c
                                )
                                drawCircle(Color.White.copy(alpha = 0.65f), radius = r * 0.10f, center = c.copy(x = c.x - r * 0.20f, y = c.y - r * 0.22f))
                            }
                            Text(if (busy) "PROCESANDO" else "A TU SERVICIO", color = cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.5.sp)
                            Text("Tu asistente inteligente", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text("La IA en la nube requiere conexión a internet", color = muted, fontSize = 10.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("CONVERSACIÓN", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
                        Spacer(Modifier.weight(1f))
                        if (messages.isNotEmpty()) {
                            TextButton(onClick = { showClearHistoryDialog = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                Text("BORRAR", color = muted, fontSize = 10.sp)
                            }
                        }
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
                            dismissButton = { TextButton(onClick = { showClearHistoryDialog = false }) { Text("Cancelar") } }
                        )
                    }
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        contentPadding = PaddingValues(vertical = 5.dp)
                    ) {
                        if (messages.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                                    Text("Inicia una conversación con Jarvis…", color = muted, fontSize = 12.sp)
                                }
                            }
                        }
                        items(messages) { message ->
                            val userMessage = message.role == "user"
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (userMessage) Arrangement.End else Arrangement.Start) {
                                Card(
                                    Modifier.fillMaxWidth(0.88f),
                                    shape = RoundedCornerShape(if (userMessage) 20.dp else 20.dp),
                                    colors = CardDefaults.cardColors(containerColor = if (userMessage) Color(0xFF173B58) else Color(0xFF151F33)),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (userMessage) cyan.copy(alpha = 0.24f) else violet.copy(alpha = 0.20f))
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(if (userMessage) "TÚ" else "JARVIS", color = if (userMessage) cyan else Color(0xFFB9A8FF), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                                        Spacer(Modifier.height(3.dp))
                                        Text(message.content, color = Color(0xFFEAF4FF), fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Escribe un mensaje para Jarvis…", color = muted) },
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = cyan, unfocusedBorderColor = Color(0xFF30435D),
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                            cursorColor = cyan, focusedContainerColor = Color(0xFF101B2D),
                            unfocusedContainerColor = Color(0xFF101B2D)
                        ),
                        maxLines = 3
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val text = prompt.trim()
                                if (text.isNotEmpty() && !busy) {
                                    val localResult = executePhoneCommand(text)
                                    if (localResult != null) {
                                        appendMessage(messages, "user", text)
                                        appendMessage(messages, "assistant", localResult)
                                        prompt = ""
                                        JarvisVoice.speak(applicationContext, localResult)
                                    } else {
                                        appendMessage(messages, "user", text); prompt = ""; busy = true
                                        status = "Consultando la IA en línea…"
                                        val context = buildContext(messages.toList().dropLast(1))
                                        sendMessage(text, context) { answer, error ->
                                            busy = false
                                            if (answer != null) {
                                                appendMessage(messages, "assistant", answer)
                                                status = "IA en línea conectada."
                                                JarvisVoice.speak(applicationContext, answer)
                                            } else status = error ?: "No se pudo conectar con la IA en línea."
                                        }
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f).height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF04111B))
                        ) { Text(if (busy) "PROCESANDO…" else "ENVIAR  ➤", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchSpeech(speechLauncher)
                                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, cyan.copy(alpha = 0.65f))
                        ) { Text("🎙", fontSize = 18.sp) }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        OutlinedButton(
                            onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(13.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                        ) { Text("CONTROL", fontSize = 9.sp, maxLines = 1) }
                        OutlinedButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) handsFreeNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    else status = if (startHandsFreeSession()) "Modo manos libres activado. Di «Jarvis» para comenzar." else "Android no permitió iniciar el micrófono."
                                } else handsFreeMicPermission.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.weight(1.25f),
                            shape = RoundedCornerShape(13.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, cyan.copy(alpha = 0.5f)),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                        ) { Text("▶ MANOS LIBRES", fontSize = 9.sp, maxLines = 1) }
                        OutlinedButton(
                            onClick = { stopService(Intent(this@MainActivity, HandsFreeService::class.java)); status = "Modo manos libres detenido." },
                            modifier = Modifier.weight(0.8f),
                            shape = RoundedCornerShape(13.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                        ) { Text("DETENER", fontSize = 9.sp, maxLines = 1) }
                    }
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this@MainActivity)) {
                                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                                status = "Concede el permiso de mostrar sobre otras aplicaciones y vuelve a pulsar BURBUJA."
                            } else {
                                try {
                                    startService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) handsFreeNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        else status = if (startHandsFreeSession()) "Burbuja activa. Di Jarvis para conversar; mantén pulsada la burbuja para detener." else "No se pudo iniciar el micrófono."
                                    } else handsFreeMicPermission.launch(Manifest.permission.RECORD_AUDIO)
                                } catch (_: Exception) { status = "No pude iniciar la burbuja. Comprueba los permisos." }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        shape = RoundedCornerShape(13.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, violet.copy(alpha = 0.6f))
                    ) { Text("◉ BURBUJA FLOTANTE", fontSize = 10.sp) }
                    OutlinedButton(
                        onClick = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            status = "En Acceso a notificaciones, activa OpenJarvis para que pueda leer y resumir avisos."
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                        shape = RoundedCornerShape(13.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, cyan.copy(alpha = 0.45f))
                    ) { Text("◉ ACTIVAR LECTURA DE NOTIFICACIONES", fontSize = 10.sp) }
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        TextButton(onClick = { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text("Permitir notificaciones y recordatorios", color = muted, fontSize = 10.sp)
                        }
                    }
                    Text("MICRÓFONO Y RECORDATORIOS REQUIEREN PERMISOS", Modifier.align(Alignment.CenterHorizontally).padding(top = 5.dp), color = Color(0xFF60738D), fontSize = 8.sp, letterSpacing = 0.8.sp)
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

        // Normaliza órdenes de memoria: acepta "Jarvis, recuerda que..." y signos de voz.
        val memoryCommand = raw.trim()
            .replace(Regex("(?i)^(?:jarvis|yarvis|javis|jarvi)[,\\s:.-]*"), "")
            .trim().trimEnd('.', '!', '?', '¿', '¡')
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
        if (q.contains("activar lectura de notificaciones") || q.contains("configurar acceso a notificaciones")) {
            return launchSystemIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), "Abriendo los permisos de acceso a notificaciones. Activa OpenJarvis y vuelve a la aplicación.")
        }
        if (q.contains("borra notificaciones guardadas") || q.contains("olvida mis notificaciones")) {
            NotificationCaptureService.clear(this)
            return "He borrado el resumen local de notificaciones."
        }

        // WhatsApp abre un borrador dirigido al número; el usuario revisa y pulsa Enviar.
        val whatsappMessage = Regex(
            "^(?:envía|envia|manda|mandar)\\s+(?:(?:un\\s+)?mensaje\\s+)?(?:por\\s+)?whatsapp\\s+a\\s+([+0-9][0-9\\s().-]{7,20})\\s+(?:diciendo|que\\s+diga|con\\s+el\\s+mensaje|el\\s+mensaje)\\s+(.+)$",
            RegexOption.IGNORE_CASE
        ).find(raw.trim())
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

        val reminderMatch = Regex("recuérdame\\s+(.+?)\\s+(?:dentro\\s+de|en)\\s+(\\d+)\\s*(segundos?|minutos?|horas?)").find(q)
        if (reminderMatch != null) {
            val reminderText = reminderMatch.groupValues[1].trim().replaceFirstChar { it.uppercase(Locale("es", "SV")) }
            val amount = reminderMatch.groupValues[2].toLongOrNull() ?: 0L
            val unit = reminderMatch.groupValues[3]
            val maxAmount = when { unit.startsWith("hora") -> 720L; unit.startsWith("minuto") -> 43200L; else -> 2592000L }
            if (reminderText.isNotBlank() && amount in 1..maxAmount) {
                val data = Data.Builder().putString(ReminderWorker.KEY_TITLE, reminderText).build()
                val delayUnit = when { unit.startsWith("hora") -> TimeUnit.HOURS; unit.startsWith("minuto") -> TimeUnit.MINUTES; else -> TimeUnit.SECONDS }
                val request = OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(amount, delayUnit).setInputData(data).build()
                WorkManager.getInstance(this).enqueueUniqueWork("openjarvis-reminder-${UUID.randomUUID()}", androidx.work.ExistingWorkPolicy.KEEP, request)
                return if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) "He programado el recordatorio, pero debes permitir las notificaciones de OpenJarvis para recibirlo." else "Listo. Te recordaré: $reminderText."
            }
            return "El recordatorio debe ser de hasta 30 días. Prueba: recuérdame tomar agua en 20 minutos."
        }

        // Alarmas nativas: se solicitan directamente a la aplicación Reloj, sin abrir su interfaz.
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
                    return launchSystemIntent(alarm, "He enviado la alarma al reloj del teléfono para programarla.")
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
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, mediaKey))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, mediaKey))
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
                        JarvisMemory.contextTurns(this@MainActivity, context).takeLast(6).forEach { turn ->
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
                                    ?: "Error HTTP ${response.code} al consultar la IA en línea.")
                            }
                            val answer = json?.optString("reply").orEmpty()
                            if (answer.isBlank()) throw IllegalStateException("La IA en línea devolvió una respuesta vacía.")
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
        executor.shutdown()
        super.onDestroy()
    }
}

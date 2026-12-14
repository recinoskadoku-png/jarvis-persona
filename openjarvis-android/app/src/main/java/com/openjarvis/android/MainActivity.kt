package com.openjarvis.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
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

private data class ChatMessage(val role: String, val content: String)

class MainActivity : ComponentActivity() {
    private val http = OkHttpClient()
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
        val messages = remember { mutableStateListOf<ChatMessage>() }

        val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) prompt = spoken
        }
        val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchSpeech(speechLauncher)
            else status = "Permite el micrófono para usar la voz."
        }

        MaterialTheme(colorScheme = darkColorScheme()) {
            Scaffold { padding ->
                Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
                    Text("OPENJARVIS", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                    Text("Conectado al cerebro de JARVIS 3.0", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(status, style = MaterialTheme.typography.bodySmall)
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
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchSpeech(speechLauncher)
                            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }, modifier = Modifier.weight(1f)) { Text("Hablar") }
                        Button(onClick = {
                            val text = prompt.trim()
                            if (text.isNotEmpty() && !busy) {
                                messages.add(ChatMessage("user", text)); prompt = ""; busy = true
                                status = "Consultando el cerebro de JARVIS 3.0…"
                                val context = messages.dropLast(1).takeLast(6)
                                    .filter { it.role == "user" }.mapNotNull { user ->
                                        val index = messages.indexOf(user)
                                        val reply = messages.getOrNull(index + 1)
                                        if (reply?.role == "assistant") user.content to reply.content else null
                                    }
                                sendMessage(text, context) { answer, error ->
                                    busy = false
                                    if (answer != null) {
                                        messages.add(ChatMessage("assistant", answer))
                                        status = "Conectado al cerebro de JARVIS 3.0."
                                        tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-reply")
                                    } else status = error ?: "No se pudo conectar con JARVIS 3.0."
                                }
                            }
                        }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (busy) "Pensando…" else "Enviar") }
                    }
                }
            }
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
                val token = anonymousSession()
                val payload = JSONObject()
                    .put("message", message)
                    .put("context", JSONArray().apply {
                        context.takeLast(6).forEach { turn ->
                            put(JSONObject().put("user", turn.first.take(1000)).put("assistant", turn.second.take(1500)))
                        }
                    })
                val request = Request.Builder()
                    .url("${BuildConfig.SUPABASE_URL}/functions/v1/jarvis-ai")
                    .header("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                http.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val json = runCatching { JSONObject(body) }.getOrNull()
                    if (!response.isSuccessful) {
                        throw IllegalStateException(json?.optString("error")?.takeIf { it.isNotBlank() }
                            ?: "Error HTTP ${response.code} al consultar JARVIS 3.0.")
                    }
                    val answer = json?.optString("reply").orEmpty()
                    if (answer.isBlank()) throw IllegalStateException("El cerebro de JARVIS 3.0 devolvió una respuesta vacía.")
                    runOnUiThread { done(answer, null) }
                }
            } catch (e: Exception) {
                runOnUiThread { done(null, e.message ?: "Error de conexión.") }
            }
        }
    }

    override fun onDestroy() {
        tts?.stop(); tts?.shutdown(); executor.shutdown()
        super.onDestroy()
    }
}

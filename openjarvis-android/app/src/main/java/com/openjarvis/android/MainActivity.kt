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
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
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

    private val prefs by lazy {
        val masterKey = MasterKey.Builder(this)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            this, "openjarvis_secure", masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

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
        var server by remember { mutableStateOf(prefs.getString("server", "") ?: "") }
        var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
        var model by remember { mutableStateOf(prefs.getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash") }
        var prompt by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("Configura la dirección HTTPS de tu servidor OpenJarvis.") }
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
                    Text("Asistente inteligente conectado a internet", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("URL HTTPS del servidor") }, placeholder = { Text("https://tu-servidor.com") }, singleLine = true)
                    OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("Clave API") }, singleLine = true)
                    OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Modelo") }, singleLine = true)
                    Button(onClick = {
                        prefs.edit().putString("server", server.trim().trimEnd('/'))
                            .putString("api_key", apiKey).putString("model", model.trim()).apply()
                        status = "Configuración guardada de forma cifrada en este teléfono."
                    }, modifier = Modifier.fillMaxWidth()) { Text("Guardar configuración") }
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
                                status = "OpenJarvis está respondiendo…"
                                sendMessage(server, apiKey, model, messages.toList()) { answer, error ->
                                    busy = false
                                    if (answer != null) {
                                        messages.add(ChatMessage("assistant", answer))
                                        status = "Conectado."
                                        tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "openjarvis-reply")
                                    } else status = error ?: "No se pudo conectar."
                                }
                            }
                        }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (busy) "Enviando…" else "Enviar") }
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

    private fun sendMessage(server: String, key: String, model: String, history: List<ChatMessage>, done: (String?, String?) -> Unit) {
        executor.execute {
            try {
                val base = server.trim().trimEnd('/')
                require(base.startsWith("https://")) { "La URL debe comenzar con https://." }
                require(key.isNotBlank()) { "Introduce la clave API de tu servidor." }
                val payload = JSONObject().put("model", model).put("messages", JSONArray().also { array ->
                    history.forEach { array.put(JSONObject().put("role", it.role).put("content", it.content)) }
                }).put("temperature", 0.7)
                val request = Request.Builder().url("$base/v1/chat/completions")
                    .header("Authorization", "Bearer $key")
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
                http.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IllegalStateException("Error HTTP ${response.code}: ${body.take(240)}")
                    val answer = JSONObject(body).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content")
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

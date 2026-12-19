package com.jarvis.personal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var speaker: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                speaker?.language = Locale("es", "SV")
                speaker?.setSpeechRate(0.92f)
            }
        }
        setContent {
            var heard by remember { mutableStateOf("Pulsa el botón y habla conmigo.") }
            var reply by remember { mutableStateOf("Hola. Soy JARVIS. ¿En qué puedo ayudarte?") }
            var listening by remember { mutableStateOf(false) }
            var busy by remember { mutableStateOf(false) }
            var apiKey by remember { mutableStateOf("") }
            var message by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()

            fun process(text: String) {
                heard = text
                val local = handleCommand(text)
                if (!local.startsWith("GEMINI:")) {
                    reply = local
                    speak(local)
                } else if (apiKey.isBlank()) {
                    reply = "Para activar Gemini, introduce tu clave de Google AI Studio. Puedes crearla gratis en aistudio.google.com."
                    speak(reply)
                } else {
                    busy = true
                    reply = "Estoy consultando a Gemini…"
                    scope.launch {
                        val answer = withContext(Dispatchers.IO) { askGemini(apiKey.trim(), text) }
                        reply = answer
                        busy = false
                        speak(answer)
                    }
                }
            }

            val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                listening = false
                val phrase = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (!phrase.isNullOrBlank()) process(phrase)
                else { reply = "No pude entenderte. Inténtalo otra vez."; speak(reply) }
            }
            val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) launchSpeech(speechLauncher)
                else { reply = "Necesito permiso del micrófono para escucharte."; speak(reply) }
            }

            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("J.A.R.V.I.S.", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                        Text("ASISTENTE PERSONAL · GEMINI", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(20.dp))
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp)) {
                                Text("TE ESCUCHÉ", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                Text(heard, style = MaterialTheme.typography.bodyLarge)
                                Spacer(Modifier.height(14.dp))
                                Text("JARVIS RESPONDE", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                Text(reply, style = MaterialTheme.typography.bodyLarge)
                                if (busy) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("Clave API de Gemini") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                        Text("La clave solo permanece en memoria mientras la app está abierta. No la compartas ni la publiques.", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), label = { Text("Escribe a JARVIS") })
                        Button(onClick = { val q = message.trim(); if (q.isNotEmpty() && !busy) { message = ""; process(q) } }, enabled = message.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text("ENVIAR A JARVIS") }
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = {
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                listening = true; launchSpeech(speechLauncher)
                            } else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }, modifier = Modifier.fillMaxWidth().height(54.dp), enabled = !listening && !busy) {
                            Text(if (listening) "ESCUCHANDO…" else "HABLAR CON JARVIS")
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = {
                            reply = "Puedo abrir WhatsApp, YouTube, cámara, navegador y ajustes. También digo la hora y fecha y respondo preguntas con Gemini."
                            speak(reply)
                        }, modifier = Modifier.fillMaxWidth()) { Text("¿QUÉ PUEDES HACER?") }
                        Spacer(Modifier.height(8.dp))
                        Text("Los comandos del teléfono funcionan localmente. Gemini necesita conexión a internet.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    private fun launchSpeech(launcher: androidx.activity.result.ActivityResultLauncher<Intent>) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-SV")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla con JARVIS")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try { launcher.launch(intent) } catch (_: Exception) { speak("No hay un servicio de reconocimiento de voz disponible.") }
    }

    private fun askGemini(key: String, prompt: String): String {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" + key)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 20000; readTimeout = 30000; doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            val instruction = "Eres JARVIS, un asistente personal amable, útil y conciso. Responde siempre en español. " + prompt
            val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", instruction))))).toString()
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) {
                val detail = try { JSONObject(response).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                "Gemini devolvió un error (" + code + "). " + (detail ?: "Revisa tu clave y conexión.")
            } else {
                JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                    ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text")?.takeIf { it.isNotBlank() }
                    ?: "Gemini no devolvió una respuesta. Inténtalo de nuevo."
            }
        } catch (_: Exception) {
            "No pude conectar con Gemini. Comprueba tu internet y que la clave API sea correcta."
        } finally { connection?.disconnect() }
    }

    private fun handleCommand(command: String): String {
        val value = command.lowercase(Locale.ROOT)
        return when {
            "whatsapp" in value -> openApp("com.whatsapp", "No encuentro WhatsApp.")
            "youtube" in value -> openApp("com.google.android.youtube", "No encuentro YouTube.")
            "cámara" in value || "camara" in value -> openCamera()
            "configuración" in value || "configuracion" in value || "ajustes" in value -> openSettings()
            "navegador" in value || "internet" in value || "google" in value || "chrome" in value -> openBrowser()
            "llama" in value || "marcar" in value || "teléfono" in value || "telefono" in value -> openDialer()
            "hora" in value -> "Son las " + SimpleDateFormat("h:mm a", Locale("es", "SV")).format(Date()) + "."
            "fecha" in value || "día es hoy" in value || "dia es hoy" in value -> "Hoy es " + SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", Locale("es", "SV")).format(Date()) + "."
            "cómo estás" in value || "como estas" in value -> "Funcionando correctamente. ¿Qué necesitas?"
            "hola" in value -> "Hola. Aquí estoy, listo para ayudarte."
            "gracias" in value -> "Siempre a tus órdenes."
            "ayuda" in value || "qué puedes hacer" in value || "que puedes hacer" in value -> "Puedo abrir WhatsApp, YouTube, cámara, navegador y ajustes. También digo la hora y fecha y respondo preguntas con Gemini."
            else -> "GEMINI: " + command
        }
    }

    private fun openApp(packageName: String, error: String): String {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        return if (intent == null) error else { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent); "Abriendo la aplicación." }
    }
    private fun openCamera(): String {
        val intent = Intent("android.media.action.IMAGE_CAPTURE")
        return if (intent.resolveActivity(packageManager) == null) "No encuentro una aplicación de cámara." else { startActivity(intent); "Abriendo la cámara." }
    }
    private fun openSettings(): String { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)); return "Abriendo configuración." }
    private fun openBrowser(): String {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        return if (intent.resolveActivity(packageManager) == null) "No encuentro un navegador." else { startActivity(intent); "Abriendo el navegador." }
    }
    private fun openDialer(): String { startActivity(Intent(Intent.ACTION_DIAL)); return "Abriendo el teléfono para que puedas marcar." }
    private fun speak(message: String) { speaker?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "jarvis") }
    override fun onDestroy() { speaker?.stop(); speaker?.shutdown(); speaker = null; super.onDestroy() }
}

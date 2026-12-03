package com.jarvis.personal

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var speaker: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) speaker?.language = Locale("es", "SV")
        }
        setContent {
            var heard by remember { mutableStateOf("Estoy listo para ayudarte.") }
            var reply by remember { mutableStateOf("Hola. Soy JARVIS, tu asistente personal.") }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) startListening { heard = it; reply = respond(it); speaker?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "jarvis") }
                else reply = "Necesito permiso del micrófono para escuchar tus comandos."
            }
            val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val phrase = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (!phrase.isNullOrBlank()) {
                    heard = phrase
                    reply = respond(phrase)
                    speaker?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "jarvis")
                }
            }
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text("J.A.R.V.I.S.", style = MaterialTheme.typography.headlineLarge)
                        Text("ASISTENTE PERSONAL", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(32.dp))
                        Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp)) {
                                Text("TE ESCUCHÉ", style = MaterialTheme.typography.labelSmall)
                                Text(heard, style = MaterialTheme.typography.bodyLarge)
                                Spacer(Modifier.height(16.dp))
                                Text("RESPUESTA", style = MaterialTheme.typography.labelSmall)
                                Text(reply, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        Spacer(Modifier.height(28.dp))
                        Button(onClick = {
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                startListening { heard = it; reply = respond(it); speaker?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "jarvis") }
                            } else permission.launch(Manifest.permission.RECORD_AUDIO)
                        }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("HABLAR CON JARVIS") }
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { reply = "Estoy funcionando en modo básico. Las funciones inteligentes en línea se añadirán en la siguiente etapa."; speaker?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "jarvis") }, modifier = Modifier.fillMaxWidth()) { Text("MODO BÁSICO") }
                    }
                }
            }
        }
    }

    private fun startListening(onResult: (String) -> Unit) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-SV")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla con JARVIS")
        }
        try { startActivityForResult(intent, 1001) } catch (_: Exception) { onResult("No se encontró un servicio de reconocimiento de voz.") }
    }

    @Deprecated("Deprecated by Android; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) speaker?.speak(respond(text), TextToSpeech.QUEUE_FLUSH, null, "jarvis")
        }
    }

    private fun respond(command: String): String {
        val value = command.lowercase(Locale.getDefault())
        return when {
            "hola" in value -> "Hola. Aquí estoy, listo para ayudarte."
            "hora" in value -> "Puedes consultar la hora actual en tu teléfono."
            "cómo estás" in value || "como estas" in value -> "Funcionando correctamente. ¿Qué necesitas?"
            "gracias" in value -> "Siempre a tus órdenes."
            else -> "Te escuché decir: $command. Por ahora estoy en modo básico y seguiré ampliando mis funciones."
        }
    }

    override fun onDestroy() {
        speaker?.stop(); speaker?.shutdown(); speaker = null
        super.onDestroy()
    }
}

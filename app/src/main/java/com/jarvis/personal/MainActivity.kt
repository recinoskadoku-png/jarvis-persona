package com.jarvis.personal

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var speaker: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                configureNaturalSpanishVoice(speaker)
            }
        }

        setContent {
            var heard by remember { mutableStateOf("Pulsa el botón y habla conmigo.") }
            var reply by remember { mutableStateOf("Hola. Soy JARVIS 3.0. ¿En qué puedo ayudarte?") }
            var chatDraft by remember { mutableStateOf("") }
            var chatBusy by remember { mutableStateOf(false) }
            var listening by remember { mutableStateOf(false) }
            var whatsappStep by remember { mutableIntStateOf(0) }
            var contactName by remember { mutableStateOf("") }
            var contactPhone by remember { mutableStateOf("") }
            var messageText by remember { mutableStateOf("") }
            var showAuthorizedApps by remember { mutableStateOf(false) }
            var showClearMemoryDialog by remember { mutableStateOf(false) }
            var showVoicePicker by remember { mutableStateOf(false) }
            var selectedVoice by remember {
                mutableStateOf(getSharedPreferences("jarvis_voice_settings", MODE_PRIVATE).getString("voice", "Charon") ?: "Charon")
            }
            var jarvisVoiceVolume by remember {
                mutableIntStateOf(CloudJarvisClient.voiceVolumePercent(this))
            }
            var localModelStatus by remember {
                mutableStateOf(
                    if (LocalModelManager.isModelReady(this@MainActivity)) "Modelo local verificado"
                    else "Modelo todavía no descargado"
                )
            }
            var localModelProgress by remember { mutableIntStateOf(0) }
            var localModelLoaded by remember { mutableStateOf(false) }
            val installedApps = remember { getLaunchableApps() }
            var authorizedPackages by remember {
                mutableStateOf(getSharedPreferences("jarvis_authorized_apps", MODE_PRIVATE)
                    .getStringSet("packages", emptySet()).orEmpty().toSet())
            }

            val sendChatMessage = {
                val message = chatDraft.trim()
                if (message.isNotEmpty() && !chatBusy) {
                    chatDraft = ""
                    heard = message
                    reply = "Estoy preparando el cerebro local para responder..."
                    chatBusy = true
                    Thread {
                        val answer = try {
                            if (!LocalModelManager.isModelReady(this@MainActivity)) {
                                "El modelo local todavía no está descargado y verificado. Descarga Qwen3 y verifica el archivo para conversar sin conexión."
                            } else {
                                val loadError = if (localModelLoaded || NativeLlamaBridge.isModelLoaded()) null else NativeLlamaBridge.loadModel(LocalModelManager.modelFile(this@MainActivity).absolutePath)
                                if (loadError != null) "No pude cargar el cerebro local: $loadError"
                                else NativeLlamaBridge.generate(ConversationMemory.buildLocalPrompt(this@MainActivity, message), 96)
                            }
                        } catch (error: Throwable) {
                            "No pude responder con el modelo local: " + (error.message ?: "error del motor")
                        }
                        runOnUiThread {
                            chatBusy = false
                            reply = answer
                            if (!answer.startsWith("ERROR:", true) && !answer.startsWith("No pude", true) && !answer.startsWith("El modelo local todavía", true) && answer.isNotBlank()) {
                                localModelLoaded = true
                                localModelStatus = "Cerebro local cargado y conversación lista."
                                ConversationMemory.rememberExchange(this@MainActivity, message, answer)
                                speakOffline(answer)
                            }
                        }
                    }.apply { name = "jarvis-local-chat" }.start()
                }
            }
            val startProtectedListening = {
                val serviceIntent = Intent(this@MainActivity, VoiceWakeService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this@MainActivity, serviceIntent)
                } else startService(serviceIntent)
                reply = "Escucha activada. Di «Jarvis»; los filtros de eco y ruido ayudan a limpiar el audio."
            }

            val protectedListeningPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) startProtectedListening()
                else reply = "Necesito permiso del micrófono para activar la escucha protegida."
            }


            val startHandsFreeService = {
                val serviceIntent = Intent(this@MainActivity, VoiceWakeService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this@MainActivity, serviceIntent)
                } else startService(serviceIntent)
                reply = "Activando modo manos libres. Verás un pequeño indicador flotante mientras JARVIS escucha."
                speak(reply)
            }

            val overlayPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                if (Settings.canDrawOverlays(this@MainActivity)) {
                    startHandsFreeService()
                } else {
                    reply = "Sin el permiso del indicador flotante no puedo intentar abrir WhatsApp desde segundo plano."
                    speak(reply)
                }
            }

            val ensureOverlayPermission = {
                if (Settings.canDrawOverlays(this@MainActivity)) {
                    startHandsFreeService()
                } else {
                    reply = "Activa «Permitir mostrar sobre otras aplicaciones» para que pueda abrir WhatsApp por voz."
                    speak(reply)
                    val settingsIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    overlayPermissionLauncher.launch(settingsIntent)
                }
            }

            val callPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (!granted) {
                    reply = "Sin permiso de llamadas no podré iniciar llamadas telefónicas por voz. El modo manos libres seguirá activo."
                    speak(reply)
                }
                ensureOverlayPermission()
            }

            val ensureCallPermission = {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                    ensureOverlayPermission()
                } else {
                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                }
            }

            val contactsHandsFreePermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    ensureCallPermission()
                } else {
                    reply = "Necesito permiso de contactos para buscar a quién enviar WhatsApp por voz."
                    speak(reply)
                }
            }

            val ensureContactsPermission = {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    ensureCallPermission()
                } else {
                    contactsHandsFreePermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                }
            }

            val handsFreePermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    ensureContactsPermission()
                } else {
                    reply = "Necesito permiso del micrófono para activar el modo manos libres."
                    speak(reply)
                }
            }

            val contactsPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                reply = if (granted) {
                    "Permiso concedido. Pulsa hablar y dime el nombre del contacto."
                } else {
                    whatsappStep = 0
                    "Sin permiso de contactos no puedo buscar a quién enviar el mensaje."
                }
                speak(reply)
            }

            val speechLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                listening = false
                val phrase = result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                if (!phrase.isNullOrBlank()) {
                    heard = phrase
                    if (whatsappStep == 0) {
                        if ("whatsapp" in phrase.lowercase(Locale.ROOT) &&
                            ("enviar" in phrase.lowercase(Locale.ROOT) || "mensaje" in phrase.lowercase(Locale.ROOT))) {
                            whatsappStep = 1
                            reply = "Claro. ¿A qué contacto quieres enviar el WhatsApp? Dime su nombre."
                        } else {
                            val command = phrase.lowercase(Locale.ROOT)
                            if ("responder" in command && ("mensaje" in command || "whatsapp" in command)) {
                                if (WhatsAppReplyBridge.hasReplyAction()) {
                                    whatsappStep = 4
                                    reply = "Claro. Dime en voz alta la respuesta para ${WhatsAppReplyBridge.sender}."
                                } else {
                                    reply = "No encuentro una opción de respuesta disponible en la última notificación de WhatsApp. Abre WhatsApp y vuelve a intentarlo con un mensaje nuevo."
                                }
                            } else {
                                reply = handleCommand(phrase)
                                if (reply.startsWith("Te escuché decir:")) {
                                    reply = "Déjame pensar un momento."
                                    if (LocalModelManager.isModelReady(this@MainActivity)) {
                                        Thread {
                                            val localReply = try {
                                                val loadError = if (localModelLoaded) null else NativeLlamaBridge.loadModel(
                                                    LocalModelManager.modelFile(this@MainActivity).absolutePath
                                                )
                                                if (loadError != null) {
                                                    "No pude cargar el cerebro local: $loadError"
                                                } else {
                                                    val prompt = ConversationMemory.buildLocalPrompt(this@MainActivity, phrase)
                                                    NativeLlamaBridge.generate(prompt, 96)
                                                }
                                            } catch (error: Throwable) {
                                                "No pude responder con el modelo local: ${error.message ?: "error del motor"}"
                                            }
                                            runOnUiThread {
                                                if (!localReply.startsWith("No pude", true) && !localReply.startsWith("ERROR:", true)) {
                                                    localModelLoaded = true
                                                    localModelStatus = "Cerebro local cargado y conversación lista."
                                                }
                                                reply = localReply
                                                if (!localReply.startsWith("No pude", true) && !localReply.startsWith("ERROR:", true)) {
                                                    ConversationMemory.rememberExchange(this@MainActivity, phrase, localReply)
                                                }
                                                speakOffline(localReply)
                                            }
                                        }.apply { name = "jarvis-local-voice" }.start()
                                    } else {
                                        CloudJarvisClient.ask(phrase) { cloudReply ->
                                            runOnUiThread {
                                                if (!cloudReply.isNullOrBlank()) {
                                                    reply = cloudReply
                                                    ConversationMemory.rememberExchange(this@MainActivity, phrase, cloudReply)
                                                    speak(cloudReply)
                                                } else {
                                                    reply = "No hay modelo local cargado y tampoco pude conectar con el servicio en línea."
                                                    speakOffline(reply)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        when (whatsappStep) {
                            1 -> {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                                    reply = "Necesito permiso para consultar tus contactos. Concédelo y después dime otra vez el nombre."
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                } else {
                                    val matches = findContacts(phrase)
                                    when {
                                        matches.isEmpty() -> reply = "No encontré ese contacto. Inténtalo con su nombre y apellido."
                                        matches.size > 1 -> reply = "Encontré varios contactos. Dime el nombre y apellido exactos."
                                        else -> {
                                            contactName = matches[0].first
                                            contactPhone = matches[0].second
                                            whatsappStep = 2
                                            reply = "Encontré a $contactName. ¿Qué mensaje quieres enviarle?"
                                        }
                                    }
                                }
                            }
                            2 -> {
                                messageText = phrase.trim()
                                whatsappStep = 3
                                reply = "El mensaje para $contactName dice: $messageText. ¿Confirmas que lo prepare en WhatsApp? Di sí o no."
                            }
                            3 -> {
                                val answer = phrase.lowercase(Locale.ROOT).trim()
                                when {
                                    answer == "sí" || answer == "si" || "confirmo" in answer || "envíalo" in answer || "envialo" in answer -> {
                                        reply = openWhatsAppMessage(contactPhone, messageText)
                                        whatsappStep = 0
                                        contactName = ""
                                        contactPhone = ""
                                        messageText = ""
                                    }
                                    answer == "no" || "cancelar" in answer -> {
                                        whatsappStep = 0
                                        contactName = ""
                                        contactPhone = ""
                                        messageText = ""
                                        reply = "De acuerdo. Cancelé el envío."
                                    }
                                    else -> reply = "Por favor, di sí para abrir WhatsApp o no para cancelar."
                                }
                            }
                            4 -> {
                                messageText = phrase.trim()
                                whatsappStep = 5
                                reply = "Quieres responder a ${WhatsAppReplyBridge.sender}: $messageText. ¿Confirmas que envíe la respuesta? Di sí o no."
                            }
                            5 -> {
                                val answer = phrase.lowercase(Locale.ROOT).trim()
                                when {
                                    answer == "sí" || answer == "si" || "confirmo" in answer || "envíala" in answer || "enviala" in answer || "envíalo" in answer || "envialo" in answer -> {
                                        val sent = WhatsAppReplyBridge.sendReply(this@MainActivity, messageText)
                                        reply = if (sent) "Respuesta enviada a ${WhatsAppReplyBridge.sender}." else "No pude enviar la respuesta. Abre WhatsApp y responde desde allí."
                                        whatsappStep = 0
                                        messageText = ""
                                    }
                                    answer == "no" || "cancelar" in answer -> {
                                        whatsappStep = 0
                                        messageText = ""
                                        reply = "De acuerdo. Cancelé la respuesta."
                                    }
                                    else -> reply = "Por favor, di sí para enviar la respuesta o no para cancelar."
                                }
                            }
                        }
                    }
                    speak(reply)
                } else {
                    reply = "No pude entenderte. Inténtalo otra vez."
                    speak(reply)
                }
            }

            val dialerRoleLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                reply = if (result.resultCode == Activity.RESULT_OK) {
                    "JARVIS quedó seleccionado como aplicación de teléfono. Ahora puede gestionar llamadas compatibles."
                } else {
                    "No se cambió la aplicación de teléfono predeterminada. Puedes activarlo cuando quieras."
                }
                speak(reply)
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) launchSpeech(speechLauncher)
                else {
                    reply = "Necesito permiso del micrófono para escucharte."
                    speak(reply)
                }
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF35D9FF),
                secondary = Color(0xFF1688C9),
                background = Color(0xFF030914),
                surface = Color(0xFF0B1B2B),
                onBackground = Color(0xFFE5F8FF),
                onSurface = Color(0xFFE5F8FF)
            )) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF030914)) {
                    Box(
                        modifier = Modifier.fillMaxSize().background(
                            Brush.verticalGradient(listOf(Color(0xFF071B30), Color(0xFF030914), Color(0xFF02060D)))
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (showClearMemoryDialog) {
                                AlertDialog(
                                    onDismissRequest = { showClearMemoryDialog = false },
                                    title = { Text("Borrar memoria de Jarvis") },
                                    text = { Text("Se eliminarán el historial y todos los recuerdos importantes guardados por ti en este teléfono. Esta acción no se puede deshacer.") },
                                    confirmButton = {
                                        TextButton(onClick = {
                                            ConversationMemory.clear(this@MainActivity)
                                            showClearMemoryDialog = false
                                            reply = "He borrado todo el historial y los recuerdos guardados en este teléfono."
                                        }) { Text("BORRAR MEMORIA") }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { showClearMemoryDialog = false }) { Text("CANCELAR") }
                                    }
                                )
                            }
                            if (showAuthorizedApps) {
                                AlertDialog(
                                    onDismissRequest = { showAuthorizedApps = false },
                                    title = { Text("Aplicaciones autorizadas") },
                                    text = {
                                        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                                            Text("Marca las aplicaciones que JARVIS podrá abrir por voz.")
                                            Spacer(Modifier.height(8.dp))
                                            installedApps.forEach { (appPackage, appLabel) ->
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                    Checkbox(
                                                        checked = appPackage in authorizedPackages,
                                                        onCheckedChange = { checked ->
                                                            authorizedPackages = if (checked) authorizedPackages + appPackage else authorizedPackages - appPackage
                                                        }
                                                    )
                                                    Text(appLabel, modifier = Modifier.weight(1f))
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(onClick = {
                                            getSharedPreferences("jarvis_authorized_apps", MODE_PRIVATE)
                                                .edit().putStringSet("packages", authorizedPackages).apply()
                                            showAuthorizedApps = false
                                            reply = "Guardé " + authorizedPackages.size + " aplicaciones autorizadas. Di: Oye, JARVIS, abre y el nombre de la aplicación."
                                            speak(reply)
                                        }) { Text("GUARDAR") }
                                    },
                                    dismissButton = { TextButton(onClick = { showAuthorizedApps = false }) { Text("CERRAR") } }
                                )
                            }
                            if (showVoicePicker) {
                                val voices = listOf(
                                    "Charon" to "Grave y clara · informativa",
                                    "Alnilam" to "Firme · estilo asistente",
                                    "Algenib" to "Grave y áspera",
                                    "Algieba" to "Suave y fluida",
                                    "Puck" to "Animada y expresiva",
                                    "Orus" to "Firme y segura"
                                )
                                AlertDialog(
                                    onDismissRequest = { showVoicePicker = false },
                                    title = { Text("Voces Gemini para JARVIS") },
                                    text = {
                                        Column {
                                            Text("Selecciona una voz masculina. La escucharás al probarla.")
                                            Spacer(Modifier.height(8.dp))
                                            voices.forEach { (voice, description) ->
                                                Row(
                                                    Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    RadioButton(
                                                        selected = selectedVoice == voice,
                                                        onClick = { selectedVoice = voice }
                                                    )
                                                    Column(Modifier.weight(1f)) {
                                                        Text(voice, fontWeight = FontWeight.Bold)
                                                        Text(description, style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(onClick = {
                                            getSharedPreferences("jarvis_voice_settings", MODE_PRIVATE)
                                                .edit().putString("voice", selectedVoice).apply()
                                            showVoicePicker = false
                                            speak("Voz $selectedVoice activada. ¿Qué te parece mi nueva voz?")
                                        }) { Text("GUARDAR Y PROBAR") }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { showVoicePicker = false }) { Text("CERRAR") }
                                    }
                                )
                            }
                            Text("STARK INDUSTRIES", color = Color(0xFF6A9DB8), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                            Spacer(Modifier.height(5.dp))
                            Text("J.A.R.V.I.S.", color = Color(0xFFE4F9FF), fontSize = 30.sp, fontWeight = FontWeight.Light, letterSpacing = 6.sp)
                            Text("PERSONAL AI SYSTEM  ·  V3.0", color = Color(0xFF35D9FF), fontSize = 10.sp, letterSpacing = 2.sp)
                            Spacer(Modifier.height(20.dp))
                            JarvisArcReactor(active = listening)
                            Spacer(Modifier.height(10.dp))
                            Text(if (listening) "ESCuchando".uppercase() else "SISTEMA EN LÍNEA", color = if (listening) Color(0xFF8FFFE0) else Color(0xFF35D9FF), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                            Spacer(Modifier.height(22.dp))
                            Card(
                                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0x5535D9FF), RoundedCornerShape(18.dp)),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xCC0A1A2A))
                            ) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("ENTRADA DE VOZ", color = Color(0xFF35D9FF), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(heard, color = Color(0xFFD9F4FF), style = MaterialTheme.typography.bodyLarge)
                                    Spacer(Modifier.height(16.dp))
                                    Text("RESPUESTA DE JARVIS", color = Color(0xFF35D9FF), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(reply, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Card(
                                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0x5535D9FF), RoundedCornerShape(16.dp)),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xCC0A1A2A))
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("CEREBRO LOCAL · SIN INTERNET", color = Color(0xFF35D9FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(localModelStatus, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                                    if (localModelProgress > 0) {
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(
                                            progress = { localModelProgress / 100f },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text("$localModelProgress%", color = Color(0xFFB5D4E3), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(
                                        onClick = {
                                            try {
                                                val id = LocalModelManager.enqueueDownload(this@MainActivity)
                                                if (id == -1L) {
                                                    localModelStatus = "El modelo ya está instalado y verificado."
                                                } else {
                                                    localModelProgress = 0
                                                    localModelStatus = "Descarga iniciada. Android mostrará el progreso en notificaciones."
                                                }
                                            } catch (error: Exception) {
                                                localModelStatus = error.message ?: "No pude iniciar la descarga."
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("DESCARGAR MODELO QWEN3 · 1.28 GB") }
                                    OutlinedButton(
                                        onClick = {
                                            val state = LocalModelManager.currentDownloadState(this@MainActivity)
                                            if (state == null) {
                                                localModelStatus = if (LocalModelManager.isModelReady(this@MainActivity))
                                                    "Modelo local verificado."
                                                else "No hay una descarga activa. Pulsa Descargar modelo."
                                            } else {
                                                localModelProgress = state.progressPercent
                                                when (state.status) {
                                                    android.app.DownloadManager.STATUS_SUCCESSFUL -> {
                                                        localModelStatus = "Descarga completa. Verificando integridad SHA-256..."
                                                        Thread {
                                                            val verified = try {
                                                                LocalModelManager.verifyCompletedDownload(this@MainActivity)
                                                            } catch (_: Exception) {
                                                                false
                                                            }
                                                            runOnUiThread {
                                                                localModelStatus = if (verified) {
                                                                    "Modelo descargado y verificado. Próximo paso: cargarlo en el motor local."
                                                                } else {
                                                                    "La verificación falló o la descarga no terminó correctamente. Vuelve a descargarlo."
                                                                }
                                                            }
                                                        }.start()
                                                    }
                                                    android.app.DownloadManager.STATUS_FAILED ->
                                                        localModelStatus = "La descarga falló (código ${state.reason}). Puedes intentarlo de nuevo."
                                                    android.app.DownloadManager.STATUS_PAUSED ->
                                                        localModelStatus = "Descarga pausada por Android (código ${state.reason})."
                                                    else ->
                                                        localModelStatus = "Descarga en curso: ${state.progressPercent}%."
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("ACTUALIZAR ESTADO Y VERIFICAR MODELO") }
                                    OutlinedButton(
                                        onClick = {
                                            if (!LocalModelManager.isModelReady(this@MainActivity)) {
                                                localModelStatus = "Primero descarga y verifica el modelo con SHA-256."
                                            } else if (localModelLoaded) {
                                                localModelStatus = "El modelo local ya está cargado y listo para conversar."
                                            } else {
                                                localModelStatus = "Cargando Qwen3 en memoria. Puede tardar un poco..."
                                                Thread {
                                                    val loadError = try {
                                                        NativeLlamaBridge.loadModel(
                                                            LocalModelManager.modelFile(this@MainActivity).absolutePath
                                                        )
                                                    } catch (error: Throwable) {
                                                        error.message ?: "Error al iniciar el motor nativo."
                                                    }
                                                    runOnUiThread {
                                                        if (loadError == null) {
                                                            localModelLoaded = true
                                                            localModelStatus = "Cerebro local cargado. Las respuestas del chat ya se generan en el teléfono."
                                                        } else {
                                                            localModelStatus = "No se pudo cargar el modelo: $loadError"
                                                        }
                                                    }
                                                }.start()
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !localModelLoaded
                                    ) { Text("CARGAR CEREBRO LOCAL EN MEMORIA") }
                                    OutlinedButton(
                                        onClick = { showClearMemoryDialog = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("BORRAR TODA LA MEMORIA") }
                                    Text(
                                        if (localModelLoaded) "Chat local activo: las respuestas se generan en este teléfono."
                                        else "La primera descarga necesita internet. Después de verificarlo, puedes cargarlo y conversar sin conexión.",
                                        color = Color(0xFFB5D4E3),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Card(
                                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0x8835D9FF), RoundedCornerShape(18.dp)),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xEE0A1A2A))
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("CHAT DE TEXTO CON JARVIS", color = Color(0xFF35D9FF), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Text("Escribe aquí y pulsa ENVIAR. Si el modelo está verificado, la respuesta se genera en este teléfono sin internet.", color = Color(0xFFB5D4E3), style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = chatDraft,
                                        onValueChange = { chatDraft = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !chatBusy,
                                        placeholder = { Text("Escribe tu mensaje para Jarvis...") },
                                        minLines = 2,
                                        maxLines = 4
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = sendChatMessage,
                                        modifier = Modifier.fillMaxWidth().height(52.dp),
                                        enabled = !chatBusy && chatDraft.isNotBlank(),
                                        shape = RoundedCornerShape(14.dp)
                                    ) { Text(if (chatBusy) "JARVIS ESTÁ PENSANDO..." else "ENVIAR MENSAJE") }
                                    if (chatBusy) {
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Spacer(Modifier.height(20.dp))
                            Button(
                                onClick = {
                                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                        startProtectedListening()
                                    } else protectedListeningPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                modifier = Modifier.fillMaxWidth().height(58.dp),
                                enabled = !listening,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF087FA8), disabledContainerColor = Color(0xFF16445A))
                            ) { Text("◉   HABLAR CON JARVIS · VOZ AUTORIZADA", color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 1.sp) }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ensureContactsPermission()
                                    else handsFreePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("ACTIVAR MODO MANOS LIBRES", letterSpacing = 1.sp) }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    reply = "Abriendo los ajustes de batería. Busca JARVIS y selecciona Sin restricciones para evitar que Android lo detenga en segundo plano."
                                    speak(reply)
                                    try {
                                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    } catch (_: Exception) {
                                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("PERMITIR FUNCIONAMIENTO EN SEGUNDO PLANO", letterSpacing = 0.7.sp) }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    reply = "Abriendo el acceso a notificaciones. Busca JARVIS - lectura de WhatsApp y permite el acceso para que pueda avisarte y leer los mensajes entrantes."
                                    speak(reply)
                                    try {
                                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                    } catch (_: Exception) {
                                        reply = "No pude abrir esos ajustes. Busca Acceso a notificaciones en los ajustes de Android."
                                        speak(reply)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("ACTIVAR NOTIFICACIONES DE WHATSAPP", letterSpacing = 0.7.sp) }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    val manager = getSystemService(RoleManager::class.java)
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                                        manager != null && manager.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                                        dialerRoleLauncher.launch(manager.createRequestRoleIntent(RoleManager.ROLE_DIALER))
                                    } else {
                                        reply = "Este Android no ofrece la selección de aplicación de teléfono mediante roles."
                                        speak(reply)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("HABILITAR LLAMADAS · TELÉFONO PREDETERMINADO", letterSpacing = 0.5.sp) }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = { showAuthorizedApps = true }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                                Text("APLICACIONES AUTORIZADAS", letterSpacing = 1.sp)
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { showVoicePicker = true },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("ELEGIR VOZ GEMINI · $selectedVoice") }
                            Spacer(Modifier.height(14.dp))
                            Card(
                                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0x5535D9FF), RoundedCornerShape(16.dp)),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xCC0A1A2A))
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("VOLUMEN PROPIO DE JARVIS", color = Color(0xFF35D9FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                        Spacer(Modifier.weight(1f))
                                        Text("$jarvisVoiceVolume%", color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                    Slider(
                                        value = jarvisVoiceVolume.toFloat(),
                                        onValueChange = { value ->
                                            jarvisVoiceVolume = value.toInt()
                                            CloudJarvisClient.setVoiceVolume(this@MainActivity, jarvisVoiceVolume)
                                        },
                                        valueRange = 0f..100f
                                    )
                                    Text("Solo cambia la voz de JARVIS; no modifica el volumen multimedia.", color = Color(0xFFB5D4E3), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    reply = "Puedo comenzar tu día diciéndote la fecha y la hora, activar el modo comunicación abriendo WhatsApp, preparar mensajes con tu confirmación, abrir YouTube, la cámara, el navegador y ajustes."
                                    speak(reply)
                                },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) { Text("¿QUÉ PUEDES HACER?") }
                            Spacer(Modifier.height(16.dp))
                            Text("JARVIS · SISTEMA DE ASISTENCIA PERSONAL", color = Color(0xFF537D91), fontSize = 9.sp, letterSpacing = 1.5.sp)
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }

    private fun getLaunchableApps(): List<Pair<String, String>> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .mapNotNull { info ->
                val appPackage = info.activityInfo?.packageName ?: return@mapNotNull null
                if (appPackage == packageName) return@mapNotNull null
                appPackage to info.loadLabel(packageManager).toString()
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase(Locale.ROOT) }
    }

    private fun findContacts(name: String): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(name))
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            contentResolver.query(uri, projection, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameIndex) ?: continue
                    val number = cursor.getString(numberIndex) ?: continue
                    if (results.none { it.second == number }) results.add(displayName to number)
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun openWhatsAppMessage(phone: String, message: String): String {
        val digits = phone.filter { it.isDigit() }
        val internationalNumber = when {
            digits.length == 8 -> "503$digits"
            digits.startsWith("503") -> digits
            else -> digits
        }
        if (internationalNumber.isBlank()) return "El contacto no tiene un número válido."
        return try {
            val uri = Uri.parse("https://wa.me/$internationalNumber?text=" + Uri.encode(message))
            val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp")
            if (intent.resolveActivity(packageManager) == null) {
                "No pude abrir WhatsApp. Comprueba que esté instalado."
            } else {
                startActivity(intent)
                "Abriendo WhatsApp con el mensaje preparado. Revisa el chat y pulsa Enviar."
            }
        } catch (_: Exception) {
            "No pude preparar el mensaje en WhatsApp."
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

    private fun handleCommand(command: String): String {
        // Normaliza acentos y signos para tolerar variaciones del reconocimiento de voz.
        val value = Normalizer.normalize(command.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("[^a-z0-9 ]".toRegex(), " ")
            .replace("\\s+".toRegex(), " ")
            .trim()
        return when {
            listOf(
                "comienza mi dia", "comienza el dia", "inicia mi dia", "inicia el dia",
                "comenzar mi dia", "iniciar mi dia", "empieza mi dia", "empiece mi dia",
                "quiero comenzar mi dia", "quiero iniciar mi dia", "buenos dias"
            ).any { it in value } -> {
                val time = SimpleDateFormat("h:mm a", Locale("es", "SV")).format(Date())
                val date = SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", Locale("es", "SV")).format(Date())
                "¡Buenos días! Hoy es $date. Son las $time. Que tengas un excelente día."
            }
            "modo comunicacion" in value || "abre whatsapp" in value ->
                openApp("com.whatsapp", "No encuentro WhatsApp.")
            "whatsapp" in value -> openApp("com.whatsapp", "No encuentro WhatsApp.")
            "youtube" in value -> openApp("com.google.android.youtube", "No encuentro YouTube.")
            "cámara" in value || "camara" in value -> openCamera()
            "configuración" in value || "configuracion" in value || "ajustes" in value -> openSettings()
            "navegador" in value || "internet" in value || "google" in value || "chrome" in value -> openBrowser()
            "llama" in value || "marcar" in value || "teléfono" in value || "telefono" in value -> openDialer()
            "hora" in value -> "Son las " + SimpleDateFormat("h:mm a", Locale("es", "SV")).format(Date()) + "."
            "fecha" in value || "día es hoy" in value || "dia es hoy" in value ->
                "Hoy es " + SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", Locale("es", "SV")).format(Date()) + "."
            "cómo estás" in value || "como estas" in value -> JarvisPersonality.offlineReply(command) ?: "Funcionando correctamente. ¿Qué necesitas?"
            "hola" in value -> JarvisPersonality.offlineReply(command) ?: "Hola. Aquí estoy, listo para ayudarte."
            "gracias" in value -> JarvisPersonality.offlineReply(command) ?: "Siempre a tus órdenes."
            "ayuda" in value || "qué puedes hacer" in value || "que puedes hacer" in value ->
                "Puedo comenzar tu día diciéndote la fecha y la hora, activar el modo comunicación abriendo WhatsApp, abrir YouTube, cámara, navegador y ajustes."
            else -> JarvisPersonality.offlineReply(command) ?: "Te escuché decir: $command. Todavía estoy ampliando mis funciones."
        }
    }

    private fun openApp(packageName: String, error: String): String {
        return try {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            val intent = launchIntent ?: if (packageName == "com.whatsapp") {
                Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send")).setPackage(packageName)
            } else {
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
            }
            if (intent.resolveActivity(packageManager) == null) error
            else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                "Abriendo la aplicación."
            }
        } catch (_: Exception) { error }
    }

    private fun openCamera(): String {
        val intent = Intent("android.media.action.IMAGE_CAPTURE")
        return if (intent.resolveActivity(packageManager) == null) "No encuentro una aplicación de cámara."
        else { startActivity(intent); "Abriendo la cámara." }
    }

    private fun openSettings(): String {
        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
        return "Abriendo configuración."
    }

    private fun openBrowser(): String {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        return if (intent.resolveActivity(packageManager) == null) "No encuentro un navegador."
        else { startActivity(intent); "Abriendo el navegador." }
    }

    private fun openDialer(): String {
        startActivity(Intent(Intent.ACTION_DIAL))
        return "Abriendo el teléfono para que puedas marcar."
    }

    private fun speak(message: String) {
        val voice = getSharedPreferences("jarvis_voice_settings", MODE_PRIVATE)
            .getString("voice", "Charon") ?: "Charon"
        CloudJarvisClient.speak(
            this,
            message,
            voice,
            fallback = {
                speaker?.speak(message, TextToSpeech.QUEUE_FLUSH, android.os.Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, CloudJarvisClient.voiceVolume(this@MainActivity))
            }, "jarvis_fallback")
            }
        )
    }

    /** Local-only speech path used for replies generated by the on-device model. */
    private fun speakOffline(message: String) {
        speaker?.speak(
            message,
            TextToSpeech.QUEUE_FLUSH,
            android.os.Bundle().apply {
                putFloat(
                    TextToSpeech.Engine.KEY_PARAM_VOLUME,
                    CloudJarvisClient.voiceVolume(this@MainActivity)
                )
            },
            "jarvis_offline"
        )
    }

    override fun onDestroy() {
        speaker?.stop()
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }
}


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
    tts.setSpeechRate(0.94f)
    tts.setPitch(0.96f)
}

@Composable
private fun JarvisArcReactor(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "jarvis-reactor")
    val rotation by transition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = if (active) 1800 else 6500, easing = LinearEasing)),
        label = "reactor-rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.88f, targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(durationMillis = if (active) 650 else 1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "reactor-pulse"
    )
    Box(Modifier.size(218.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = this.center
            val radius = size.minDimension * 0.43f
            drawCircle(Color(0x2235D9FF), radius = radius * pulse)
            drawCircle(Color(0xFF35D9FF).copy(alpha = 0.65f), radius = radius, style = Stroke(width = 2.dp.toPx()))
            drawCircle(Color(0xFF1688C9).copy(alpha = 0.8f), radius = radius * 0.82f, style = Stroke(width = 1.dp.toPx()))
            drawCircle(Color(0xFF7BEAFF).copy(alpha = 0.85f), radius = radius * 0.58f, style = Stroke(width = 3.dp.toPx()))
            for (i in 0 until 12) {
                val angle = Math.toRadians((i * 30.0) + rotation)
                val inner = radius * 0.88f
                val outer = radius * 0.98f
                val sx = center.x + kotlin.math.cos(angle).toFloat() * inner
                val sy = center.y + kotlin.math.sin(angle).toFloat() * inner
                val ex = center.x + kotlin.math.cos(angle).toFloat() * outer
                val ey = center.y + kotlin.math.sin(angle).toFloat() * outer
                drawLine(Color(0xFF8DEBFF), androidx.compose.ui.geometry.Offset(sx, sy), androidx.compose.ui.geometry.Offset(ex, ey), strokeWidth = 3.dp.toPx())
            }
            drawCircle(Color(0xFF35D9FF).copy(alpha = 0.18f), radius = radius * 0.43f)
            drawCircle(Color(0xFFB7F5FF), radius = radius * 0.22f)
            drawCircle(Color.White, radius = radius * 0.10f)
        }
        Text("J", color = Color(0xFF073047), fontSize = 34.sp, fontWeight = FontWeight.Black)
    }
}

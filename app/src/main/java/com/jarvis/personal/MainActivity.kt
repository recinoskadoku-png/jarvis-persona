package com.jarvis.personal

import android.Manifest
import android.app.Activity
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
                speaker?.language = Locale("es", "SV")
                speaker?.setSpeechRate(0.92f)
            }
        }

        setContent {
            var heard by remember { mutableStateOf("Pulsa el botón y habla conmigo.") }
            var reply by remember { mutableStateOf("Hola. Soy JARVIS 3.0. ¿En qué puedo ayudarte?") }
            var listening by remember { mutableStateOf(false) }
            var whatsappStep by remember { mutableIntStateOf(0) }
            var contactName by remember { mutableStateOf("") }
            var contactPhone by remember { mutableStateOf("") }
            var messageText by remember { mutableStateOf("") }
            var showAuthorizedApps by remember { mutableStateOf(false) }
            val installedApps = remember { getLaunchableApps() }
            var authorizedPackages by remember {
                mutableStateOf(getSharedPreferences("jarvis_authorized_apps", MODE_PRIVATE)
                    .getStringSet("packages", emptySet()).orEmpty().toSet())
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

            val contactsHandsFreePermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    ensureOverlayPermission()
                } else {
                    reply = "Necesito permiso de contactos para buscar a quién enviar WhatsApp por voz."
                    speak(reply)
                }
            }

            val ensureContactsPermission = {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    ensureOverlayPermission()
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

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) launchSpeech(speechLauncher)
                else {
                    reply = "Necesito permiso del micrófono para escucharte."
                    speak(reply)
                }
            }

            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top
                    ) {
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
                                dismissButton = {
                                    TextButton(onClick = { showAuthorizedApps = false }) { Text("CERRAR") }
                                }
                            )
                        }
                        Text("J.A.R.V.I.S.", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                        Text("ASISTENTE PERSONAL · VERSIÓN 3.0", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    ensureContactsPermission()
                                } else handsFreePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("ACTIVAR MODO MANOS LIBRES") }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { showAuthorizedApps = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("APLICACIONES AUTORIZADAS")
                        }
                        Spacer(Modifier.height(16.dp))
                        Spacer(Modifier.height(28.dp))
                        Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(20.dp)) {
                                Text("TE ESCUCHÉ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(heard, style = MaterialTheme.typography.bodyLarge)
                                Spacer(Modifier.height(18.dp))
                                Text("JARVIS RESPONDE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                Text(reply, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        Spacer(Modifier.height(26.dp))
                        Button(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    listening = true
                                    launchSpeech(speechLauncher)
                                } else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            enabled = !listening
                        ) { Text(if (listening) "ESCUCHANDO…" else "HABLAR CON JARVIS") }
                        Spacer(Modifier.height(10.dp))
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                reply = "Puedo comenzar tu día diciéndote la fecha y la hora, activar el modo comunicación abriendo WhatsApp, preparar mensajes con tu confirmación, abrir YouTube, la cámara, el navegador y ajustes."
                                speak(reply)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("¿QUÉ PUEDES HACER?") }
                        Spacer(Modifier.height(8.dp))
                        Text("Para enviar un WhatsApp di: enviar mensaje por WhatsApp.", style = MaterialTheme.typography.bodySmall)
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
            "cómo estás" in value || "como estas" in value -> "Funcionando correctamente. ¿Qué necesitas?"
            "hola" in value -> "Hola. Aquí estoy, listo para ayudarte."
            "gracias" in value -> "Siempre a tus órdenes."
            "ayuda" in value || "qué puedes hacer" in value || "que puedes hacer" in value ->
                "Puedo comenzar tu día diciéndote la fecha y la hora, activar el modo comunicación abriendo WhatsApp, abrir YouTube, cámara, navegador y ajustes."
            else -> "Te escuché decir: $command. Todavía estoy ampliando mis funciones."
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
        speaker?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "jarvis")
    }

    override fun onDestroy() {
        speaker?.stop()
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }
}

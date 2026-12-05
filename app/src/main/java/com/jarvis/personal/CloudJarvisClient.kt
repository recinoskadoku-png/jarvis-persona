package com.jarvis.personal

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object CloudJarvisClient {
    private const val VOICE_PREFS = "jarvis_voice_settings"
    private const val VOICE_VOLUME_KEY = "voice_volume_percent"
    @Volatile private var activeVoicePlayer: MediaPlayer? = null

    fun voiceVolumePercent(context: Context): Int =
        context.getSharedPreferences(VOICE_PREFS, Context.MODE_PRIVATE)
            .getInt(VOICE_VOLUME_KEY, 100).coerceIn(0, 100)

    fun voiceVolume(context: Context): Float = voiceVolumePercent(context) / 100f

    fun setVoiceVolume(context: Context, percent: Int): Int {
        val safe = percent.coerceIn(0, 100)
        context.getSharedPreferences(VOICE_PREFS, Context.MODE_PRIVATE)
            .edit().putInt(VOICE_VOLUME_KEY, safe).apply()
        val gain = safe / 100f
        try { activeVoicePlayer?.setVolume(gain, gain) } catch (_: Exception) { }
        return safe
    }

    fun changeVoiceVolume(context: Context, delta: Int): Int =
        setVoiceVolume(context, voiceVolumePercent(context) + delta)
    private val executor = Executors.newSingleThreadExecutor()
    private val chatExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var cachedToken: String? = null
    private const val BASE_URL = BuildConfig.SUPABASE_URL
    private const val API_KEY = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    fun ask(message: String, context: List<Pair<String, String>> = emptyList(), callback: (String?) -> Unit) {
        chatExecutor.execute {
            val answer = try {
                require(API_KEY.isNotBlank()) { "Falta configurar la clave publicable de Supabase." }
                val token = anonymousSession()
                val connection = (URL("$BASE_URL/functions/v1/jarvis-ai").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("apikey", API_KEY)
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                }
                try {
                    connection.outputStream.use {
                        val payload = JSONObject().put("message", message).put("context", JSONArray().apply {
                            context.takeLast(6).forEach { turn ->
                                put(JSONObject().put("user", turn.first.take(1000)).put("assistant", turn.second.take(1500)))
                            }
                        })
                        it.write(payload.toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val json = JSONObject(body)
                    if (code in 200..299) json.optString("reply").takeIf { it.isNotBlank() }
                    else throw IllegalStateException(json.optString("error", "Error del servicio de IA"))
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                null
            }
            callback(answer)
        }
    }

    fun speak(context: Context, text: String, voice: String, fallback: () -> Unit, onFinished: () -> Unit = {}) {
        executor.execute {
            try {
                require(API_KEY.isNotBlank()) { "Supabase key missing" }
                val token = anonymousSession()
                val connection = (URL("$BASE_URL/functions/v1/jarvis-ai").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 70000
                    doOutput = true
                    setRequestProperty("apikey", API_KEY)
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                }
                val json = try {
                    connection.outputStream.use {
                        it.write(JSONObject()
                            .put("action", "speak")
                            .put("text", text.take(1500))
                            .put("voice", voice)
                            .toString().toByteArray(Charsets.UTF_8))
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) throw IllegalStateException("Gemini TTS HTTP $code")
                    JSONObject(body)
                } finally {
                    connection.disconnect()
                }
                val encoded = json.optString("audioBase64")
                require(encoded.isNotBlank()) { "Gemini returned no audio" }
                val bytes = Base64.decode(encoded, Base64.DEFAULT)
                val fileToPlay = File(context.cacheDir, "jarvis_voice_${System.nanoTime()}.wav").apply {
                    writeBytes(bytes)
                }
                Handler(Looper.getMainLooper()).post {
                    try {
                        val next = MediaPlayer()
                        next.setDataSource(fileToPlay.absolutePath)
                        next.setOnPreparedListener { player ->
                            activeVoicePlayer = player
                            val gain = voiceVolume(context)
                            player.setVolume(gain, gain)
                            player.start()
                        }
                        next.setOnCompletionListener {
                            if (activeVoicePlayer === it) activeVoicePlayer = null
                            it.release()
                            fileToPlay.delete()
                            onFinished()
                        }
                        next.setOnErrorListener { mp, _, _ ->
                            if (activeVoicePlayer === mp) activeVoicePlayer = null
                            mp.release()
                            fileToPlay.delete()
                            fallback()
                            true
                        }
                        next.prepareAsync()
                    } catch (_: Exception) {
                        fileToPlay.delete()
                        fallback()
                    }
                }
            } catch (_: Exception) {
                Handler(Looper.getMainLooper()).post { fallback() }
            }
        }
    }

    private fun anonymousSession(): String {
        cachedToken?.let { return it }
        val connection = (URL("$BASE_URL/auth/v1/signup").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("apikey", API_KEY)
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use {
                it.write(JSONObject().put("data", JSONObject()).toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = JSONObject(body)
            val token = json.optString("access_token")
            if (code !in 200..299 || token.isBlank()) {
                throw IllegalStateException(json.optString("msg", json.optString("message", "No se pudo iniciar sesión anónima")))
            }
            cachedToken = token
            return token
        } finally {
            connection.disconnect()
        }
    }
}

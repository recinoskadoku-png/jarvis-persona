package com.openjarvis.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Uses Android's installed speech engine, as Jarvis 3.0 does.
 * Falls back across Spanish locales because es-SV is not installed on every device.
 */
object JarvisVoice {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicLong(0)
    @Volatile private var speaker: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var pending: PendingSpeech? = null

    private data class PendingSpeech(
        val text: String,
        val generation: Long,
        val onStarted: () -> Unit,
        val onComplete: () -> Unit,
        val onError: (String) -> Unit
    )

    fun preload(context: Context) {
        mainHandler.post { ensureSpeaker(context.applicationContext) }
    }

    fun speak(
        context: Context,
        text: String,
        onStarted: () -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (text.isBlank()) {
            onComplete()
            return
        }
        val request = PendingSpeech(text, generation.incrementAndGet(), onStarted, onComplete, onError)
        pending = request
        mainHandler.post {
            if (request.generation != generation.get()) return@post
            ensureSpeaker(context.applicationContext)
            if (ready) playPending(request)
        }
    }

    private fun ensureSpeaker(context: Context) {
        if (speaker != null) return
        speaker = TextToSpeech(context) { status ->
            mainHandler.post {
                val engine = speaker
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    ready = false
                    pending?.let {
                        if (it.generation == generation.get()) {
                            pending = null
                            it.onError("El servicio de voz de Android no pudo iniciarse.")
                        }
                    }
                    return@post
                }

                // Try the local Salvadoran locale first, then common Spanish packs.
                val spanishLocales = listOf(
                    Locale("es", "SV"),
                    Locale("es", "MX"),
                    Locale("es", "US"),
                    Locale("es", "ES"),
                    Locale("es")
                )
                ready = spanishLocales.any { locale ->
                    val result = engine.setLanguage(locale)
                    result != TextToSpeech.LANG_MISSING_DATA &&
                        result != TextToSpeech.LANG_NOT_SUPPORTED
                }
                engine.setSpeechRate(0.92f)

                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        val id = utteranceId?.toLongOrNull() ?: return
                        if (id == generation.get()) pending?.takeIf { it.generation == id }?.onStarted?.invoke()
                    }

                    override fun onDone(utteranceId: String?) {
                        val id = utteranceId?.toLongOrNull() ?: return
                        if (id == generation.get()) {
                            val completed = pending?.takeIf { it.generation == id }
                            if (completed != null) {
                                pending = null
                                completed.onComplete()
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        failUtterance(utteranceId, "Android no pudo reproducir la respuesta de voz.")
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        failUtterance(utteranceId, "Falló la reproducción de voz de Android ($errorCode).")
                    }
                })

                if (!ready) {
                    pending?.let {
                        if (it.generation == generation.get()) {
                            pending = null
                            it.onError("No hay una voz en español instalada en el teléfono. Instala una desde los ajustes de texto a voz.")
                        }
                    }
                } else {
                    pending?.let { playPending(it) }
                }
            }
        }
    }

    private fun playPending(request: PendingSpeech) {
        if (!ready || request.generation != generation.get()) return
        val engine = speaker ?: return
        pending = request
        val result = engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, null, request.generation.toString())
        if (result == TextToSpeech.ERROR) {
            pending = null
            request.onError("El motor de voz del teléfono rechazó la respuesta.")
        }
    }

    private fun failUtterance(utteranceId: String?, message: String) {
        val id = utteranceId?.toLongOrNull() ?: return
        if (id == generation.get()) {
            val failed = pending?.takeIf { it.generation == id }
            if (failed != null) {
                pending = null
                failed.onError(message)
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        pending = null
        mainHandler.post { speaker?.stop() }
    }
}

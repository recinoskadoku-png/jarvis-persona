package com.openjarvis.android

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Original offline JARVIS voice. The Spanish model is bundled in app assets by CI.
 * Speech generation and playback happen off the UI thread.
 */
object JarvisVoice {
    private const val MODEL_DIR = "vits-piper-es_MX-claude-high"
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var engine: OfflineTts? = null
    @Volatile private var currentTrack: AudioTrack? = null
    private val generation = AtomicLong(0)

    fun preload(context: Context) {
        worker.execute {
            try {
                if (engine == null) engine = createEngine(context.applicationContext)
            } catch (error: Exception) {
                android.util.Log.e("OpenJarvisVoice", "No se pudo precargar la voz local", error)
            }
        }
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
        val requestGeneration = generation.incrementAndGet()
        worker.execute {
            try {
                if (generation.get() != requestGeneration) return@execute
                val tts = engine ?: createEngine(context.applicationContext).also { engine = it }
                val phonemes = piperPhonemizeText(text, "es")
                    ?: throw IllegalStateException("No se pudo preparar la pronunciación en español.")
                val phonemeCodes = try {
                    Array(phonemes.numSentences) { index -> phonemes.getPhonemes(index) }
                } finally {
                    phonemes.close()
                }
                val audio = tts.generateWithConfig(
                    text = "",
                    config = GenerationConfig(
                        sid = 0,
                        speed = 0.88f,
                        phonemeCodepoints = phonemeCodes
                    )
                )
                if (generation.get() != requestGeneration) return@execute
                if (audio.samples.isEmpty()) {
                    onComplete()
                    return@execute
                }
                val minBufferResult = AudioTrack.getMinBufferSize(
                    audio.sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT
                )
                check(minBufferResult > 0) {
                    "Android no admite el formato de audio de la voz de JARVIS."
                }
                val minBuffer = minBufferResult.coerceAtLeast(4096)
                val player = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(audio.sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(minBuffer)
                    .build()
                check(player.state == AudioTrack.STATE_INITIALIZED) {
                    "Android no pudo inicializar la salida de audio de JARVIS."
                }
                currentTrack = player
                try {
                    runCatching { player.playbackRate = (audio.sampleRate * 0.93f).toInt() }
                    player.play()
                    check(player.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        "Android no pudo iniciar la reproducción de la voz de JARVIS."
                    }
                    onStarted()
                    var offset = 0
                    while (offset < audio.samples.size && generation.get() == requestGeneration) {
                        val written = player.write(
                            audio.samples,
                            offset,
                            audio.samples.size - offset,
                            AudioTrack.WRITE_BLOCKING
                        )
                        if (written < 0) throw IllegalStateException("Android rechazó el audio de JARVIS ($written).")
                        if (written == 0) throw IllegalStateException("La reproducción de JARVIS se quedó sin avance.")
                        offset += written
                    }
                    if (generation.get() == requestGeneration && offset < audio.samples.size) {
                        throw IllegalStateException("La reproducción de JARVIS terminó antes de tiempo.")
                    }
                } finally {
                    runCatching { if (player.playState == AudioTrack.PLAYSTATE_PLAYING) player.stop() }
                    player.release()
                    if (currentTrack === player) currentTrack = null
                }
                if (generation.get() == requestGeneration) onComplete()
            } catch (error: Exception) {
                currentTrack?.let { track ->
                    runCatching { track.pause() }
                    runCatching { track.flush() }
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
                currentTrack = null
                if (generation.get() == requestGeneration) onError(error.message ?: "No se pudo generar la voz de JARVIS.")
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        currentTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
    }

    private fun createEngine(context: Context): OfflineTts {
        piperPhonemizeInitialize(context)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = "$MODEL_DIR/es_MX-claude-high.onnx",
                    tokens = "$MODEL_DIR/tokens.txt"
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
        return OfflineTts(assetManager = context.assets, config = config)
    }
}

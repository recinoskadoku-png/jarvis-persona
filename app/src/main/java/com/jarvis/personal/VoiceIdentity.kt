package com.jarvis.personal

import android.content.Context
import org.json.JSONArray
import kotlin.math.sqrt

/**
 * Local speaker profile built from Vosk speaker embeddings.
 * The profile and enrollment samples never leave this device.
 */
object VoiceIdentity {
    private const val PREFS = "jarvis_voice_identity"
    private const val KEY_REQUESTED = "enrollment_requested"
    private const val KEY_SAMPLES = "enrollment_samples"
    private const val KEY_PROFILE = "speaker_profile"
    private const val REQUIRED_SAMPLES = 5

    fun requestEnrollment(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_REQUESTED, true)
            .putString(KEY_SAMPLES, "[]")
            .apply()
    }

    fun isEnrollmentRequested(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_REQUESTED, false)

    fun isProfileReady(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PROFILE, null)?.let { it.isNotBlank() } == true

    @Synchronized
    fun addEnrollmentSample(context: Context, vector: FloatArray): Int {
        if (vector.size < 64 || vector.any { !it.isFinite() }) return -1
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_REQUESTED, false)) return 0

        val samples = try {
            JSONArray(prefs.getString(KEY_SAMPLES, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val sample = JSONArray()
        vector.forEach { sample.put(it.toDouble()) }
        samples.put(sample)

        if (samples.length() >= REQUIRED_SAMPLES) {
            val dimensions = vector.size
            val average = FloatArray(dimensions)
            for (i in 0 until REQUIRED_SAMPLES) {
                val row = samples.optJSONArray(i) ?: return -1
                if (row.length() != dimensions) return -1
                for (j in 0 until dimensions) average[j] += row.optDouble(j).toFloat()
            }
            for (j in average.indices) average[j] /= REQUIRED_SAMPLES.toFloat()
            val normalized = normalize(average) ?: return -1
            val profile = JSONArray()
            normalized.forEach { profile.put(it.toDouble()) }
            prefs.edit()
                .putString(KEY_PROFILE, profile.toString())
                .putBoolean(KEY_REQUESTED, false)
                .remove(KEY_SAMPLES)
                .apply()
            return REQUIRED_SAMPLES
        }

        prefs.edit().putString(KEY_SAMPLES, samples.toString()).apply()
        return samples.length()
    }

    fun matches(context: Context, vector: FloatArray, threshold: Float = 0.82f): Boolean {
        if (vector.size < 64 || vector.any { !it.isFinite() }) return false
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PROFILE, null) ?: return false
        val profile = try {
            val json = JSONArray(raw)
            FloatArray(json.length()) { json.optDouble(it).toFloat() }
        } catch (_: Exception) {
            return false
        }
        if (profile.size != vector.size) return false
        val a = normalize(profile) ?: return false
        val b = normalize(vector) ?: return false
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot >= threshold
    }

    private fun normalize(values: FloatArray): FloatArray? {
        val norm = sqrt(values.sumOf { (it * it).toDouble() }).toFloat()
        if (norm <= 0f || !norm.isFinite()) return null
        return FloatArray(values.size) { values[it] / norm }
    }
}

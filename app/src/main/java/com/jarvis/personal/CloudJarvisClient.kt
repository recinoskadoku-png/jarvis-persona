package com.jarvis.personal

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object CloudJarvisClient {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var cachedToken: String? = null
    private const val BASE_URL = BuildConfig.SUPABASE_URL
    private const val API_KEY = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    fun ask(message: String, callback: (String?) -> Unit) {
        executor.execute {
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
                        it.write(JSONObject().put("message", message).toString().toByteArray(Charsets.UTF_8))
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

package com.jarvis.personal

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.security.MessageDigest

/**
 * Downloads and verifies the first offline JARVIS language model.
 *
 * The model is deliberately kept outside the APK. DownloadManager owns transfer
 * retries/resume; JARVIS only accepts the file after its SHA-256 is verified.
 */
object LocalModelManager {
    const val MODEL_NAME = "Qwen3-1.7B-Q4_K_M.gguf"
    const val MODEL_URL =
        "https://huggingface.co/ggml-org/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf"
    private const val MODEL_SHA256 =
        "d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5"
    private const val MIN_FREE_BYTES = 1_500_000_000L
    private const val PREFS = "jarvis_local_model"
    private const val KEY_DOWNLOAD_ID = "download_id"
    private const val KEY_VERIFIED_LENGTH = "verified_length"
    private const val KEY_VERIFIED_MODIFIED = "verified_modified"

    data class DownloadState(
        val status: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val reason: Int
    ) {
        val progressPercent: Int
            get() = if (totalBytes > 0L) {
                ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
            } else 0
    }

    fun modelFile(context: Context): File {
        val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: error("El almacenamiento externo privado no está disponible.")
        val directory = File(downloads, "jarvis-models")
        if (!directory.exists()) directory.mkdirs()
        return File(directory, MODEL_NAME)
    }

    fun isModelReady(context: Context): Boolean {
        val file = modelFile(context)
        if (!file.isFile || file.length() <= 0L) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_VERIFIED_LENGTH, -1L) == file.length() &&
            prefs.getLong(KEY_VERIFIED_MODIFIED, -1L) == file.lastModified()
    }

    /**
     * Enqueues the model transfer. The app requires enough free storage for the
     * model plus temporary download overhead; no model is bundled in the APK.
     */
    @Synchronized
    fun enqueueDownload(context: Context): Long {
        if (isModelReady(context)) return -1L
        val destination = modelFile(context)
        val parent = destination.parentFile ?: error("No se pudo preparar la carpeta del modelo.")
        if (!parent.exists() && !parent.mkdirs()) {
            error("No se pudo crear la carpeta privada para el modelo.")
        }
        val available = StatFs(parent.absolutePath).availableBytes
        require(available >= MIN_FREE_BYTES) {
            "Necesito al menos 1.5 GB libres para descargar el modelo."
        }

        val request = DownloadManager.Request(Uri.parse(MODEL_URL))
            .setTitle("JARVIS: descargando su inteligencia local")
            .setDescription("Qwen3 1.7B · descarga inicial; después funcionará sin internet")
            .setMimeType("application/octet-stream")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationUri(Uri.fromFile(destination))

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val id = manager.enqueue(request)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_DOWNLOAD_ID, id).apply()
        return id
    }

    fun currentDownloadState(context: Context): DownloadState? {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_DOWNLOAD_ID, -1L)
        if (id < 0L) return null
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(id)
        manager.query(query).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return DownloadState(
                status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                downloadedBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                totalBytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            )
        }
    }

    /**
     * Call after DownloadManager reports STATUS_SUCCESSFUL, on a worker thread.
     * A file is never considered ready until the published SHA-256 matches.
     */
    fun verifyCompletedDownload(context: Context): Boolean {
        val state = currentDownloadState(context) ?: return false
        if (state.status != DownloadManager.STATUS_SUCCESSFUL) return false
        val file = modelFile(context)
        if (!file.isFile || file.length() <= 0L) return false

        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (!actual.equals(MODEL_SHA256, ignoreCase = true)) {
            file.delete()
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_VERIFIED_LENGTH)
                .remove(KEY_VERIFIED_MODIFIED)
                .apply()
            return false
        }

        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_VERIFIED_LENGTH, file.length())
            .putLong(KEY_VERIFIED_MODIFIED, file.lastModified())
            .apply()
        return true
    }

    fun cancelDownload(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id >= 0L) {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.remove(id)
        }
        prefs.edit().remove(KEY_DOWNLOAD_ID).apply()
    }
}

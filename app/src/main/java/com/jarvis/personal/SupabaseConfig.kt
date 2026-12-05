package com.jarvis.personal

/**
 * Configuración pública de Supabase para JARVIS.
 * La clave publicable se inyecta durante la compilación desde un secreto de GitHub.
 * Nunca colocar aquí una clave service_role ni una clave sb_secret.
 */
object SupabaseConfig {
    const val PROJECT_URL: String = BuildConfig.SUPABASE_URL
    const val PUBLISHABLE_KEY: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    val isConfigured: Boolean
        get() = PROJECT_URL.startsWith("https://") && PUBLISHABLE_KEY.isNotBlank()
}

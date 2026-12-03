# JARVIS — Asistente personal para Android

Proyecto Android nativo en Kotlin y Jetpack Compose.

## Estado inicial
- Interfaz en español.
- Solicitud de permiso de micrófono.
- Reconocimiento de voz mediante el servicio disponible en Android.
- Respuestas básicas y voz de salida con Text-to-Speech.
- Compilación automática de APK de depuración mediante GitHub Actions.

## Compilar
En un entorno con JDK 17 y Gradle 8.9:

```bash
gradle assembleDebug
```

El APK se genera en `app/build/outputs/apk/debug/app-debug.apk`.

> Esta es una primera versión funcional de base. El modo de IA en línea, activación por palabra clave y funciones avanzadas todavía no están implementados.

# JARVIS 3.0 — plan de IA local para Android

## Objetivo

Permitir que las respuestas conversacionales de JARVIS se generen en el propio teléfono, sin Gemini, Render ni Supabase. La app debe conservar sus capacidades Android actuales (voz, alarmas, accesibilidad y acciones autorizadas) y seguir funcionando sin red una vez instalado el runtime y descargado el modelo.

## Hardware objetivo

- Dispositivo reportado: Redmi 12 4G, MediaTek Helio G88.
- RAM confirmada por el usuario: 8 GB.
- Objetivo inicial conservador: modelo GGUF de 1.7B parámetros, cuantización Q4_K_M.
- Archivo candidato: Qwen3-1.7B Q4_K_M, tamaño publicado aproximado 1.28 GB.
- Contexto inicial propuesto: 2,048 tokens; medir memoria y temperatura antes de aumentarlo.
- No asumir que 8 GB físicos están libres para el modelo: Android, Vosk, UI y servicios residentes comparten la RAM.

## Arquitectura propuesta

1. **Runtime nativo local:** integrar llama.cpp mediante Android NDK/JNI para ABI arm64-v8a. Cargar el modelo desde almacenamiento privado de la app y ejecutar inferencia en un dispatcher de fondo.
2. **Modelo:** descargar el GGUF sólo después de que el usuario elija instalarlo y verificar tamaño/hash; guardar en almacenamiento privado persistente. Nunca empaquetar el GGUF dentro del APK.
3. **Cliente local:** crear una interfaz de proveedor de IA que permita a MainActivity y VoiceWakeService usar el motor local sin bloquear el hilo principal.
4. **Memoria:** historial y recuerdos explícitos en Room/SQLite local, con límites, borrado y retención configurables. No enviar conversaciones a servicios remotos.
5. **Voz:** conservar Vosk para reconocimiento offline y Android TextToSpeech como voz de respaldo local. No depender de TTS Gemini.
6. **Herramientas Android:** mantener el intérprete local de comandos y los servicios existentes; el LLM propone/intenta clasificar acciones, pero la app valida permisos, confirmaciones y parámetros antes de ejecutarlas.
7. **Modo sin red:** después de descargar el modelo, la ruta de chat no debe llamar CloudJarvisClient ni abrir conexiones. La nube puede quedar como opción separada y desactivada por defecto, nunca como fallback silencioso.

## Estado del código inspeccionado

- `MainActivity.kt` llama actualmente a `CloudJarvisClient.ask()` para respuestas que no reconoce el intérprete local.
- `CloudJarvisClient.kt` realiza llamadas HTTP a la Edge Function Supabase para chat y TTS.
- `VoiceWakeService.kt` ya usa Vosk para reconocimiento de voz offline.
- `app/build.gradle.kts` actualmente no configura NDK/CMake ni incluye runtime LLM.
- `app/build.gradle.kts` declara minSdk 23 y compileSdk 35.
- La muestra oficial `examples/llama.android` de llama.cpp usa un módulo nativo JNI/CMake y en su estado actual declara minSdk 33 y compileSdk 36. No debe copiarse directamente sin adaptar versiones, APIs y compatibilidad.
- El workflow `.github/workflows/build-apk.yml` hoy sólo configura Java/Gradle; habrá que instalar/configurar Android NDK y CMake para compilar las bibliotecas nativas.

## Secuencia de implementación y criterios de aceptación

1. Añadir runtime llama.cpp JNI compatible con la configuración real del proyecto, fijado a un commit upstream concreto y con avisos/licencia conservados.
2. Implementar carga/descarga segura del GGUF, progreso, espacio libre, cancelación, verificación de integridad y recuperación de errores.
3. Implementar `LocalJarvisEngine` con generación en streaming, cancelación, límites de contexto y liberación de memoria.
4. Añadir memoria local SQLite/Room y contexto conversacional con tamaño acotado.
5. Cambiar el flujo de chat para preferir exclusivamente el motor local cuando esté instalado; mostrar un aviso claro si falta el modelo, sin invocar nube.
6. Configurar TTS local y conservar Vosk.
7. Actualizar CI para compilar arm64-v8a y generar APK.
8. Probar carga, respuesta en español, reinicio de app, modo avión, memoria, temperatura y presión de RAM en el Redmi 12 antes de declarar la función lista.

## Restricciones y honestidad de estado

- La primera descarga del runtime/modelo requiere conexión a Internet, salvo que el archivo ya esté en el teléfono. Después, inferencia y memoria deben funcionar sin conexión.
- El tamaño del GGUF no equivale al consumo total de RAM: pesos, caché KV, contexto, Vosk y Android añaden consumo.
- No se considera terminada la integración hasta tener un APK compilado y pruebas reales en el dispositivo.
- No cambiar ni fusionar `main`, ni activar servicios externos, ni borrar las ramas/PR existentes como parte de esta tarea.
- No subir claves, tokens ni datos personales al repositorio.

# OpenJarvis para Android

OpenJarvis es una aplicación Android independiente dentro del repositorio `jarvis-persona`. Mantiene su propio paquete Android (`com.openjarvis.android`) y comparte el mismo servicio de inteligencia en la nube que JARVIS 3.0.

## Conexión con el cerebro de JARVIS 3.0

La aplicación usa el mismo proyecto Supabase y la misma Edge Function `jarvis-ai` que JARVIS 3.0:

- Proyecto: `https://gpcgaxjatyexfovpverj.supabase.co`
- Chat: `POST /functions/v1/jarvis-ai`
- Autenticación: sesión anónima de Supabase y clave publicable.
- Contexto conversacional: se envían hasta seis turnos recientes.
- Voz: reconocimiento de voz del teléfono y Android Text-to-Speech.

No requiere desplegar un servidor OpenJarvis adicional ni configurar Gemini por separado. Las claves privadas del proveedor de IA permanecen en los secretos del backend de Supabase, no en la aplicación.

## Secreto de compilación

El workflow lee `SUPABASE_PUBLISHABLE_KEY` desde GitHub Actions Secrets. Debe existir con la misma clave publicable que utiliza JARVIS 3.0. No usar nunca una clave `service_role` ni una clave secreta de Supabase dentro del APK.

## Compilar APK

Desde esta carpeta, con JDK 17 y Gradle 8.9:

```bash
gradle assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Estado y límites

- La app es independiente de JARVIS 3.0, pero ambos consultan el mismo servicio de IA.
- La memoria conversacional que se envía desde OpenJarvis es el contexto reciente de la sesión. No se debe asumir que ambas aplicaciones comparten automáticamente el historial guardado.
- El micrófono se activa al pulsar **Hablar**; todavía no incluye escucha permanente con palabra de activación.
- La compilación debe completarse correctamente en GitHub Actions antes de instalar esta actualización.

# OpenJarvis para Android

Aplicación Android independiente dentro del repositorio `jarvis-persona`. No comparte el identificador de paquete ni el módulo Android de Jarvis 3.0.

## Incluye
- App nativa Kotlin + Jetpack Compose.
- Chat en español contra un servidor OpenJarvis compatible con la API OpenAI (`POST /v1/chat/completions`).
- Entrada por voz usando el reconocedor del teléfono y respuestas habladas con Android Text-to-Speech.
- Dirección del servidor, modelo y clave API configurables desde la app.
- Clave y configuración guardadas con Android EncryptedSharedPreferences.
- HTTPS obligatorio; no se permite HTTP sin cifrar.

## Configuración necesaria antes de chatear
La aplicación móvil es el cliente. Necesita un servidor OpenJarvis público con HTTPS y autenticación API habilitada. La app no incluye credenciales de proveedor ni un servidor dentro del APK.

1. Despliega OpenJarvis en un servicio de backend.
2. Habilita una clave de API en el servidor.
3. En la aplicación, introduce la URL base del servidor (sin `/v1/chat/completions`), la clave API y el modelo disponible.
4. Pulsa **Guardar configuración**.

Ejemplo de URL base: `https://openjarvis.example.com`.

Nunca subas claves reales al repositorio ni las escribas en el código fuente. El plan gratuito de algunos proveedores puede suspender el servicio por inactividad o tener límites de uso.

## Compilar APK
Desde esta carpeta, con JDK 17 y Gradle 8.9:

```bash
gradle assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Limitaciones de esta primera base
- No incluye todavía el despliegue automático del servidor OpenJarvis.
- No incluye activación permanente por palabra clave; el botón **Hablar** inicia el reconocimiento del teléfono.
- La memoria de chat se conserva durante la sesión actual; la memoria persistente del agente depende de configurar el backend OpenJarvis.
- La compilación debe validarse en GitHub Actions antes de considerar el APK listo para instalar.

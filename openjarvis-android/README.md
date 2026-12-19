# OpenJarvis para Android

OpenJarvis es una aplicación independiente (`com.openjarvis.android`) que comparte el servicio de inteligencia en la nube de JARVIS 3.0 mediante Supabase Edge Function `jarvis-ai`.

## Funciones disponibles en esta versión

- Chat en español conectado al mismo servicio de IA de JARVIS 3.0.
- Historial local de conversación, con opción de borrarlo desde la interfaz después de confirmar.
- Reconocimiento de voz al pulsar **Hablar**; la frase reconocida se envía automáticamente y la respuesta se reproduce con Android Text-to-Speech.
- Modo manos libres opcional en primer plano: se inicia desde la app, muestra una notificación persistente con opción para detenerlo y espera la palabra «Jarvis» mediante el reconocedor de voz de Android.
- Durante la sesión manos libres, conserva el contexto reciente y el historial de voz en el mismo almacenamiento local del chat; se puede detener desde la notificación o diciendo «detener manos libres».
- Apertura por voz de aplicaciones instaladas compatibles: WhatsApp, YouTube, YouTube Music, Chrome, cámara, teléfono y ajustes. Desde segundo plano, Android puede exigir el servicio de Accesibilidad y puede bloquear algunos lanzamientos.
- Control de volumen multimedia.
- Creación directa de alarmas mediante la aplicación Reloj de Android, sin abrir su pantalla de confirmación (si el reloj del fabricante admite esta opción).
- Temporizadores mediante la aplicación Reloj de Android.
- Apertura del calendario del dispositivo.
- Recordatorios programados en lenguaje natural, con notificaciones locales (por ejemplo: «recuérdame tomar agua en 20 minutos»).
- Búsquedas web de clima, noticias y consultas generales mediante el proveedor de búsqueda disponible en Android.
- Acciones de navegación y gestos mediante el servicio de Accesibilidad de Android, después de que el usuario lo active manualmente.

## Permisos y seguridad

Para controlar navegación y gestos, abre **Activar control del teléfono** y habilita OpenJarvis en Ajustes > Accesibilidad. Este permiso es potente: permite ejecutar acciones de navegación y gestos cuando tú lo ordenes. Actívalo solo si confías en la aplicación.
Android exige autorización del usuario para micrófono, accesibilidad, notificaciones y otras capacidades. OpenJarvis no elude el bloqueo, las protecciones del sistema ni confirmaciones sensibles. Las llamadas y el envío de mensajes no se realizan silenciosamente.

## Cerebro compartido

- Proyecto Supabase: `https://gpcgaxjatyexfovpverj.supabase.co`
- Función: `POST /functions/v1/jarvis-ai`
- Autenticación: sesión anónima y clave publicable.
- Contexto: hasta seis turnos recientes de la sesión.

La clave privada del proveedor de IA permanece en el backend. El secreto de GitHub Actions `SUPABASE_PUBLISHABLE_KEY` debe contener la clave publicable del proyecto; nunca uses una clave `service_role` dentro del APK.

## Límites de esta versión

Los recordatorios locales usan WorkManager y requieren permiso de notificaciones en Android 13 o posterior. Las alarmas se envían directamente a la aplicación Reloj instalada mediante la acción estándar de Android con la opción de omitir su interfaz. El resultado depende de que el reloj del fabricante admita esa opción; OpenJarvis no mantiene un motor propio de alarmas. El clima, las noticias y las consultas web requieren internet y una aplicación/proveedor de búsqueda compatible.

- El modo manos libres recrea el reconocedor cuando ciertos errores del proveedor dejan la escucha bloqueada. Aun así, el sistema puede suspender o interrumpir el reconocimiento; no garantiza micrófono continuo permanente.
- El modo manos libres es experimental: depende del servicio de reconocimiento de voz disponible en Android, puede requerir internet y consume batería. No es un detector de palabra de activación de bajo consumo ni garantiza escucha continua si Android o el proveedor de voz interrumpen el reconocimiento. Debe iniciarse desde la app visible con permisos de micrófono y notificaciones.
- El control de aplicaciones depende de que estén instaladas y de las restricciones de Android.
- La memoria persistente entre las dos apps no se comparte automáticamente; solo se envía contexto reciente de la conversación actual.
- Las llamadas, envío de mensajes y operaciones sensibles requieren flujos y confirmaciones explícitas; no se promete control irrestricto del teléfono.

## Compilar

Con JDK 17 y Gradle 8.9:

```bash
gradle assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## JARVIS 2.0: memoria y notificaciones

- Memoria personal persistente y local, editable mediante voz: «recuerda que ...», «¿qué recuerdas?», «olvida ...» y «olvida todo».
- El resumen de memoria puede adjuntarse como contexto breve a una consulta de IA; los datos permanecen en el almacenamiento privado de la app.
- Acceso opcional a notificaciones mediante un servicio Android de escucha, activado manualmente desde el botón **Activar lectura de notificaciones**.
- Comandos: «lee mis notificaciones», «resume mis notificaciones» y «borra notificaciones guardadas».
- El historial de notificaciones se limita a 40 entradas y se almacena localmente. No se adjunta automáticamente a las consultas de IA; solo se procesa localmente cuando se pide leerlo.

### Permisos adicionales
Para leer notificaciones, Android abre el panel **Acceso a notificaciones**. El usuario debe activar OpenJarvis manualmente. Puede revocar el acceso en cualquier momento desde los ajustes del sistema.

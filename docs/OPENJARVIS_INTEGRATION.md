# Integración de OpenJarvis en JARVIS Android

Este repositorio conserva la aplicación Android nativa en Kotlin y añade OpenJarvis como submódulo Git independiente.

## Fuente incorporada

- Proyecto: https://github.com/open-jarvis/OpenJarvis
- Ruta local: `integrations/OpenJarvis`
- Rama seguida: `main`
- Licencia del proyecto upstream: Apache License 2.0
- Revisión incorporada inicialmente: `cf295c3782ae457049309423a8310d9400820338`

## Descargar el código completo

Clona este repositorio incluyendo el submódulo:

```bash
git clone --recurse-submodules https://github.com/recinoskadoku-png/jarvis-persona.git
```

Si ya lo clonaste:

```bash
git submodule update --init --recursive
```

Para actualizar OpenJarvis posteriormente:

```bash
git submodule update --remote --merge integrations/OpenJarvis
```

## Arquitectura y compatibilidad

OpenJarvis es un motor Python para agentes y modelos de IA; JARVIS Android es una aplicación Kotlin. El submódulo preserva el código original completo sin copiar Python dentro del módulo Android ni sustituir archivos existentes.

La integración funcional debe realizarse mediante un servicio puente/API:
1. La aplicación Android envía solicitudes autenticadas al servicio.
2. El servicio ejecuta el agente y las herramientas compatibles de OpenJarvis.
3. El servicio devuelve respuestas y resultados estructurados a Android.
4. Las acciones locales del teléfono siguen ejecutándose en Android mediante permisos explícitos (por ejemplo, accesibilidad, notificaciones, micrófono y alarmas).

No se deben exponer claves de proveedor ni secretos de Supabase dentro de la APK. La configuración de modelos, credenciales y herramientas debe permanecer en el servidor o en almacenamiento seguro.

## Licencia y atribución

OpenJarvis se distribuye bajo Apache License 2.0. Consulta `integrations/OpenJarvis/LICENSE` para los términos completos y conserva los avisos de copyright y atribución al redistribuirlo.

## Estado

Esta integración incorpora el repositorio upstream como submódulo fijado a una revisión concreta. No afirma que el motor Python ya esté desplegado ni conectado a la aplicación Android; eso requiere configurar y probar el servicio puente.

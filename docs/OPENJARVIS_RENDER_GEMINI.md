# Despliegue de OpenJarvis con Gemini para JARVIS 3.0

Este despliegue es una prueba inicial. La app Android existente y la función Supabase `jarvis-ai` permanecen intactas.

## Arquitectura

- Android sigue siendo responsable de las acciones locales del teléfono.
- Supabase conserva autenticación, memoria persistente y el puente seguro.
- OpenJarvis expone una API FastAPI protegida por `OPENJARVIS_API_KEY`.
- Gemini se usa como proveedor de inferencia desde el servidor mediante `GOOGLE_API_KEY`.

## Despliegue

1. En Render, selecciona **New → Blueprint**.
2. Conecta este repositorio y selecciona la rama `deploy-openjarvis-gemini-render`.
3. Render detectará `render.yaml`.
4. Cuando lo solicite, introduce una clave de Google Gemini como secreto `GOOGLE_API_KEY`. No la guardes en GitHub ni en la app Android.
5. Deja que Render genere `OPENJARVIS_API_KEY`; guárdala como secreto.
6. Espera a que la comprobación `/health` esté correcta y copia la URL HTTPS del servicio.

## Verificación

- `GET /health` debe responder correctamente.
- `GET /v1/models` debe responder con `Authorization: Bearer <OPENJARVIS_API_KEY>`.
- Las peticiones de chat deben enviarse por HTTPS y con el mismo encabezado Bearer.

No publiques la clave de Google ni la clave de OpenJarvis en mensajes, capturas o código Android.

## Límites conocidos

- Render Free puede suspender el servicio cuando no recibe tráfico y su sistema de archivos es efímero. La primera petición después de una suspensión puede tardar.
- No se debe guardar la memoria principal de Jarvis en el disco de Render; debe permanecer en Supabase.
- La imagen sigue el flujo multi-stage del Dockerfile oficial de OpenJarvis: frontend, dependencias Python, extensión Rust y runtime sin privilegios. Se añade el extra `inference-google` para Gemini y se configura `gemini-2.5-flash`.
- El build descarga la rama upstream `main` de OpenJarvis. Antes de producción hay que fijar un commit upstream revisado y verificar el build de extremo a extremo.
- La construcción puede tardar y consumir recursos por Node.js y Rust; el plan gratuito de Render podría no ser suficiente para completar el build. Si falla por memoria o tiempo, habrá que usar un plan con más recursos o una imagen preconstruida.

## Seguridad y estado actual

Esta rama solo prepara la infraestructura de despliegue. No crea el servicio en Render, no copia secretos, no cambia la función Supabase activa y no conecta todavía el APK con OpenJarvis.

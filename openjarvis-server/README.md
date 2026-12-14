# OpenJarvis Cloud API

Este contenedor ejecuta el servidor oficial de OpenJarvis con el motor cloud de Google Gemini. La app Android se conecta a este servicio mediante HTTPS.

## Variables de entorno obligatorias

Configúralas en el panel privado del proveedor de hosting; nunca las guardes en Git:

- `GOOGLE_API_KEY`: clave de Google AI Studio.
- `OPENJARVIS_API_KEY`: clave privada que la app Android enviará como Bearer token.
- `PORT`: puerto asignado por el proveedor (normalmente automático).

Opcional:
- `OPENJARVIS_MODEL`: modelo Gemini; por defecto `gemini-2.5-flash`.

## Despliegue

Construir este directorio como Dockerfile. El servicio debe exponer el puerto indicado por `PORT` y ofrecer HTTPS público. Después de desplegar, verificar `/health`.

## Conectar la app

En OpenJarvis Android:
- URL HTTPS: dominio público del servicio, sin rutas adicionales.
- Clave API: el valor configurado como `OPENJARVIS_API_KEY`.
- Modelo: `gemini-2.5-flash`.

## Seguridad y costos

No incluyas claves en la imagen, en el repositorio, ni en el APK. Usa las variables secretas del proveedor. El uso de Gemini puede generar cargos o estar sujeto a cuotas según el plan de Google AI Studio; el hosting también puede tener costo. El nivel gratuito, si está disponible, puede tener límites o suspensiones.

## Componentes

El contenedor instala OpenJarvis desde el repositorio oficial y habilita los extras `server` e `inference-google`. El API es compatible con `POST /v1/chat/completions`.

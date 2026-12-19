# MercaCount remoto para Codex

Un Worker sirve las cinco [herramientas del MCP](../README.md#verificar-y-conectar-con-codex) en `/mcp` mediante Streamable HTTP. Cada persona puede crear su clave y vincular sus cuentas desde **Perfil → Integraciones → MCP** (configuración al final de esta guía). La utilidad de terminal gestiona claves independientes. El Worker no necesita el ordenador encendido. El MCP local por stdio puede seguir funcionando con sesiones distintas.

## Preparar el Worker

Desde `mercacount-backend/mcp`, con Node.js 24 LTS, ejecuta:

```bash
npm ci
npm test
npm run worker:build
```

Las pruebas usan Miniflare con proveedores simulados, dos usuarios y almacenamiento temporal. La compilación usa `wrangler deploy --dry-run` y no publica. Para probar manualmente, genera dos secretos de desarrollo distintos y arranca el servidor local.

```bash
(umask 077; set -C; printf 'ADMIN_KEY=%s\nENCRYPTION_KEY=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > worker/.dev.vars)
npm run worker:dev
```

En otra terminal, usa `export MCP_URL=http://127.0.0.1:8787` con el puerto que muestre Wrangler. El servidor de desarrollo hace llamadas reales si vinculas cuentas. Los datos locales de Wrangler quedan en `.wrangler/`.

## Publicar en Cloudflare

1. Revisa el nombre del Worker en [wrangler.jsonc](wrangler.jsonc). La migración crea el Durable Object `Account` con SQLite.
2. En la primera publicación genera **otros dos secretos** con 32 bytes aleatorios cada uno. Guarda una copia privada en tu gestor de secretos. No reutilices el archivo local de las tiendas.
3. Inicia sesión en la cuenta de destino, compruébala y publica con los secretos en la misma versión.

```bash
(umask 077; set -C; printf 'ADMIN_KEY=%s\nENCRYPTION_KEY=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > worker/.env.worker)
npx wrangler login
npx wrangler whoami
npm run worker:deploy -- --secrets-file .env.worker
```

El script de despliegue cambia al directorio `worker/`. Para las publicaciones posteriores basta con `npm run worker:deploy`. Mantén `ENCRYPTION_KEY` estable. Si se pierde o se reemplaza sin migrar, tendrás que volver a vincular todas las sesiones. `ADMIN_KEY` sirve únicamente para altas y revocaciones. Restringe su acceso al administrador. Los archivos de secretos se excluyen de Git.

Copia la URL HTTPS que devuelve Wrangler. Sustituye el dominio de ejemplo en los comandos siguientes.

## Dar de alta a una persona desde la terminal

```bash
export MCP_URL=https://mercacount-mcp.tu-subdominio.workers.dev
npm run cuenta -- alta
```

La utilidad pide `ADMIN_KEY` sin mostrarla. También puede leerla del entorno. Devuelve un ID de revocación y muestra la clave personal una sola vez. Conserva el ID asociado a la persona y entrégale solo la clave `mc_…` por un canal privado. Repite el alta para cada usuario. Una clave nueva crea un espacio vacío.

## Vincular las cuentas y conectar Codex

En la terminal de cada usuario, con Bash, define la URL y lee la clave sin escribirla en el historial.

```bash
export MCP_URL=https://mercacount-mcp.tu-subdominio.workers.dev
read -rsp 'Clave personal del MCP: ' MERCACOUNT_MCP_TOKEN
echo
export MERCACOUNT_MCP_TOKEN
npm run cuenta -- vincular mercacount
npm run cuenta -- vincular mercadona
npm run cuenta -- estado
```

- **MercaCount** pide el campo `refreshToken` de una sesión exclusiva para este Worker y valida el acceso leyendo las listas.
- **Mercadona** pide el campo `refresh_token` de otra sesión exclusiva y valida el acceso leyendo el carrito. Si el servicio lo requiere, define también `MERCADONA_DEVICE_ID`. El ID de cliente se obtiene de la respuesta o del token de acceso.
- La terminal oculta la entrada de ambos tokens. También admite las variables `MERCACOUNT_REFRESH_TOKEN` y `MERCADONA_REFRESH_TOKEN` para automatización. No pegues secretos en el chat ni los pases como argumentos. Consulta la [guía local de credenciales](../README.md#mercacount) para identificar cada campo.
- Cada vinculación consume el token inicial. No compartas la misma sesión entre el Worker, el MCP local y el navegador. Si un proveedor rechaza una renovación o falla el alta después de rotar el token, repite la vinculación con una sesión nueva. El estado indica qué sesiones están guardadas y no consulta a los proveedores.

Registra el servidor y abre Codex desde una terminal que tenga la clave personal en su entorno. No le proporciones los secretos del administrador ni las credenciales de las tiendas.

```bash
codex mcp add mercacount-cloud --url "$MCP_URL/mcp" --bearer-token-env-var MERCACOUNT_MCP_TOKEN
```

Para exigir una aprobación interactiva en Codex antes de llamar a la herramienta de escritura, añade esta sección a `~/.codex/config.toml`.

```toml
[mcp_servers.mercacount-cloud.tools.mercadona_confirmar_exportacion]
approval_mode = "prompt"
```

Prueba «Usa mercacount-cloud para consultar mis listas y preparar Familia. Muéstrame los cambios y las omisiones sin tocar el carrito». Comprueba que Mercadona acepta las conexiones desde Cloudflare antes de habilitar el uso habitual. La API de la tienda es privada y puede cambiar.

## Confirmación y revocación

La vista previa se guarda cifrada durante un máximo de cinco minutos de validez. Solo la misma clave puede usar su `previewId` y debe enviar `confirmar: true`. El servidor consume la propuesta antes del envío y vuelve a comprobar catálogo, lista y carrito. Un segundo intento requiere otra vista previa. El cliente debe recoger la aprobación humana, pues quien tenga la clave puede invocar las herramientas directamente. No se tramitan pedidos ni pagos.

Cada usuario puede retirar una o ambas sesiones. Desvincular elimina la copia del Worker e invalida la vista previa. Para cerrar la sesión en origen utiliza también los controles del proveedor.

```bash
npm run cuenta -- desvincular mercadona
npm run cuenta -- desvincular mercacount
unset MERCACOUNT_MCP_TOKEN
```

El administrador puede revocar una clave perdida con `npm run cuenta -- revocar ID_DE_REVOCACION`. Esto elimina también ambas sesiones y la propuesta pendiente. Para reemplazar una clave, revoca la anterior, crea otra y vuelve a vincular las cuentas.

## Aislamiento

- `POST /admin/users` y `DELETE /admin/users/{id}` requieren la clave de administración. La clave personal aleatoria tiene 256 bits y solo se usa su hash SHA-256 para seleccionar el Durable Object.
- `GET /account` y `PUT` y `DELETE /account/{mercacount|mercadona}` requieren una clave de la CLI. `POST /mcp` admite tanto esa clave como la de Perfil. El servidor no acepta un usuario de destino en los parámetros. Cada objeto serializa sus solicitudes, incluidas las rotaciones y las escrituras.
- Cada sesión y propuesta se cifra con AES-256-GCM, un IV aleatorio y el nombre del registro autenticado. HKDF deriva una clave distinta por objeto. Los tokens de los proveedores se usan únicamente para sus respectivas API.
- El perfil y la utilidad de terminal gestionan las vinculaciones fuera del protocolo MCP. Para producción, limita las solicitudes en Cloudflare y nunca registres cabeceras de autorización ni cuerpos de petición.

## Integración con Perfil → Integraciones → MCP

La interfaz usa el backend autenticado de MercaCount. Configura una clave aleatoria de 32 bytes en hexadecimal
(64 caracteres en minúsculas) en tu gestor de secretos. Usa el mismo valor en el secreto de Cloudflare
`PROFILE_KEY` y la variable de Spring `MCP_PROFILE_KEY`. Debe ser distinto de `ADMIN_KEY` y `ENCRYPTION_KEY`.
No lo incluyas en Angular ni compartas el valor entre entornos o bases de datos.
El Worker admite seguir usando la CLI sin ese secreto. Spring responde 503 si falta la configuración.

1. Desde `mcp/worker`, configura el secreto en Cloudflare con `npx wrangler secret put PROFILE_KEY`
   e introduce el valor por la entrada oculta. Publica el Worker con `npm run worker:deploy` desde `mcp`.
2. Configura Spring y despliega el backend. `MCP_WORKER_URL` es el origen HTTPS directo del Worker
   (por defecto `https://mercacount-mcp.mercacount.workers.dev`). No uses la web pública para gestionar perfiles.
3. Publica el frontend con la exclusión de `/mcp` en la configuración de navegación del service worker.
   La URL que usa Codex sigue siendo `https://www.mercacount.app/mcp`.

Spring obtiene el usuario del principal autenticado. La interfaz no admite elegir otro ID.
Todas las respuestas llevan `Cache-Control: no-store`. El estado indica sesiones guardadas y no verifica
la disponibilidad en tiempo real de los proveedores. No habilites registros de cuerpos o cabeceras de estas rutas.

### Contrato privado Spring → Worker

Las rutas `/profiles/{id}` requieren `PROFILE_KEY`. No aceptan claves MCP ni la clave de administración.
El Worker devuelve `active` para la clave y `mercacount` y `mercadona` para las sesiones, incluso sin clave activa.
`suffix` identifica la clave activa (se omite si no hay clave); solo el alta devuelve `apiKey`.

| Método | Ruta del Worker | Efecto |
| --- | --- | --- |
| GET | `/profiles/{id}` | Lee el estado de la clave y de cada sesión por separado |
| POST | `/profiles/{id}/key` | Emite una clave. Si falta la sesión de MercaCount, exige el objeto JSON de alta con `refreshToken` y valida la vinculación. Si ya hay sesión, envía el POST sin cuerpo para conservarla. |
| DELETE | `/profiles/{id}/key` | Revoca la clave e invalida la propuesta pendiente. Conserva ambas sesiones. |
| PUT | `/profiles/{id}/mercacount` | Valida y guarda una sesión dedicada con `refreshToken`, sin exigir una clave |
| PUT | `/profiles/{id}/mercadona` | Valida y guarda una sesión dedicada con `refreshToken` y `deviceId` opcional, sin exigir una clave |
| DELETE | `/profiles/{id}/mercacount` o `/profiles/{id}/mercadona` | Elimina solo la sesión elegida e invalida la propuesta, sin exigir ni revocar una clave |
| DELETE | `/profiles/{id}` | Desconecta todo: revoca la clave y elimina ambas sesiones y la propuesta pendiente |

El alta devuelve 409 si ya hay clave activa. Si no hay clave pero sí sesión de MercaCount, cualquier
objeto JSON (incluso `{}` o un `refreshToken` válido) devuelve 409: el cuerpo no está permitido en ese estado.
Los cuerpos con tipo distinto de `application/json`, JSON inválido o que no sea un objeto, o de más de 64 KiB,
devuelven 400. Sin sesión, la ausencia de JSON o un token inicial inválido también devuelve 400.
Los errores no incluyen el cuerpo ni el token; el rechazo de un cuerpo en un perfil vinculado no modifica
la sesión ni consulta al proveedor.

Se conservan el identificador de perfil y las sesiones cifradas existentes, sin migración. La clave de Perfil
solo permite usar `/mcp`; las claves antiguas de la CLI siguen en espacios separados y se revocan por ID.
Desvincular borra la copia del Worker. El cierre global en cada proveedor se gestiona por separado.

**Coordinar el despliegue:** este cambio solo incorpora el contrato privado del Worker. Spring aún no expone
la nueva acción de desconectar todo en `/api/me/mcp`, ni permite vincular sin clave desde Perfil. No activar
el nuevo comportamiento en producción mientras la interfaz antigua siga prometiendo que revocar la clave borra
las sesiones. Coordina la publicación del Worker con los cambios de Spring y de Perfil que distingan revocar,
desvincular y desconectar todo. El cliente Spring actual siempre envía el JSON de alta y recibiría 409 si ya
hay una sesión de MercaCount. Antes de publicar el Worker, T2 debe adaptar Spring para enviar el POST sin
cuerpo cuando ya hay sesión y generar y enviar el token inicial solo cuando falte. Las autorizaciones OAuth
no forman parte de este contrato todavía.

# MercaCount remoto por MCP

Un Worker sirve las [herramientas del MCP](../README.md#verificar-y-conectar-con-codex) en `/mcp` mediante Streamable HTTP. Cada persona puede crear su clave y vincular sus cuentas desde **Perfil → Integraciones → MCP** (configuración al final de esta guía). La utilidad de terminal gestiona claves independientes. El Worker no necesita el ordenador encendido. El MCP local por stdio puede seguir funcionando con sesiones distintas.

El descubrimiento de herramientas incluye los permisos OAuth en `_meta.securitySchemes` cuando OAuth está activo. La confirmación del carrito se anuncia solo si la escritura está activa y la cuenta dispone de un perfil web. El Worker comprueba los permisos también en las llamadas directas.

La herramienta de consulta `mercacount_comparar_precios` usa `lists:read`. Devuelve totales parciales en céntimos y un enlace de revisión a la aplicación. La copia y las sustituciones se confirman allí con la sesión web del miembro.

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

Las claves de terminal no tienen un perfil web que pueda aprobar propuestas. Permiten leer y preparar vistas previas. Para escribir utiliza OAuth o una clave generada en Perfil.

Prueba «Usa mercacount-cloud para consultar mis listas y preparar Familia. Muéstrame los cambios y las omisiones sin tocar el carrito». Comprueba que Mercadona acepta las conexiones desde Cloudflare antes de habilitar el uso habitual. La API de la tienda es privada y puede cambiar.

## Confirmación y revocación

La escritura remota exige una propuesta cifrada vigente y la aprobación del propietario en MercaCount. Comparte con el usuario la `reviewUrl` que devuelve la preparación. Solo se genera con escritura habilitada y permisos suficientes. La referencia caduca a los cinco minutos. La sesión web muestra los cambios y las omisiones. La herramienta `mercadona_confirmar_exportacion` requiere la misma clave de perfil o autorización OAuth y `confirmar: true`. El servidor consume la propuesta una sola vez, comprueba catálogo, lista y carrito y vuelve a verificar el permiso OAuth antes de escribir. Tras un fallo hay que preparar otra propuesta. No se tramitan pedidos ni pagos.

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
| PUT | `/profiles/{id}/renew-mercacount` | Actualiza una sesión corta existente al volver a autorizar. |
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

Las altas de sesión de MercaCount con `If-None-Match: *` rechazan con 409 la sustitución concurrente. La revocación de la clave conserva las propuestas de otras autorizaciones. Reemplazar o quitar una sesión invalida todas las propuestas de ese perfil.

| Método | Ruta privada del Worker | Efecto |
| --- | --- | --- |
| GET | `/profiles/{id}/proposals/{uuid}` | Devuelve la vista previa vigente con asistente y vencimiento |
| POST | `/profiles/{id}/proposals/{uuid}` | Recibe `{"approved":true}` para aprobar y `{"approved":false}` para cancelar |
| DELETE | `/profiles/{id}/grants/{grantId}` | Invalida la propuesta de esa autorización tras revocarla en Spring |
| DELETE | `/profiles/{id}` | Elimina la clave de perfil, las copias de ambas sesiones y las propuestas del perfil. Spring también usa esta ruta al borrar la cuenta |

## OAuth y publicación gradual

1. Mantén estables `ENCRYPTION_KEY` y `PROFILE_KEY`. Coordina Spring, el Worker y la web para que las versiones antiguas de Perfil no prometan borrar ambas sesiones al revocar la clave. En las nuevas versiones esa operación exige `DELETE /api/me/mcp/key?onlyKey=true`. Para desconectar todo usa `DELETE /api/me/mcp`.
2. Configura `MCP_INTROSPECTION_SECRET` con 32 bytes aleatorios en hexadecimal en Spring y mediante `npx wrangler secret put MCP_INTROSPECTION_SECRET` en el Worker. El cliente reservado es `mcp-worker`. Mantén este secreto separado de las claves anteriores. No registres cabeceras, cuerpos, referencias ni tokens.
3. Los interruptores del Worker son variables de texto y están apagados por defecto. Habilita primero `MCP_OAUTH_ENABLED=true` en Spring para clientes piloto y `OAUTH_ENABLED=true` en el Worker. Publica ambas rutas exactas de `vercel.json`. Comprueba en un entorno de prueba que `GET /.well-known/oauth-protected-resource/mcp` devuelve JSON y que el 401 de `/mcp` conserva `WWW-Authenticate`. La navegación de la PWA debe excluir ambas rutas. No publiques los endpoints privados. El transporte MCP admite clientes servidor a servidor y rechaza peticiones con `Origin`.
4. Cada petición OAuth se valida en `https://api.mercacount.app/oauth2/introspect`. El fallo del emisor devuelve 503 y las claves siguen funcionando. Las listas y artículos exigen `lists:read`, el carrito exige `cart:read` y la preparación requiere ambos permisos. La escritura añade `cart:write` y aprobación web. Habilita `MCP_CART_WRITE_ENABLED=true` en Spring y `CART_WRITE_ENABLED=true` en el Worker solo después de comprobar el flujo con tienda simulada y dos confirmaciones simultáneas.
5. Para desactivar, apaga primero `CART_WRITE_ENABLED` y después `OAUTH_ENABLED` en el Worker. Desactiva los equivalentes de Spring y retira las autorizaciones. El Worker deja de publicar metadatos sin eliminar sesiones ni claves. Conserva esta versión del contrato de perfil durante la recuperación.

### Permisos de la primera conexión

Los clientes públicos reciben un token de renovación que se sustituye en cada canje y caduca a los 90 días del último canje. El acceso dura diez minutos. Las conexiones anteriores sin token de renovación requieren volver a autorizar una vez. La sesión interna de MercaCount tiene su propio plazo renovable de 90 días. Mercadona gestiona sus propios vencimientos.

El recurso MCP anuncia en sus metadatos y en el primer 401 únicamente los permisos de listas. Con la edición activa pide `lists:read lists:write`. La web preselecciona ambos y permite desmarcar la edición. Spring usa ese mismo valor si el cliente omite `scope` y respeta las solicitudes explícitas de solo lectura. Las autorizaciones existentes conservan sus permisos hasta que se renueven con el consentimiento del usuario.

El emisor OAuth sigue publicando todos los permisos disponibles. Si se intenta usar Mercadona sin vincularla, el Worker indica dónde hacerlo. Con la tienda vinculada, la herramienta solicita los permisos de carrito que necesita junto con los ya concedidos. El usuario elige los permisos de carrito en la web. Cada cambio de lista o carrito sigue requiriendo la revisión de la propuesta.

## Prueba local de integración OAuth

Con Java 21, Maven, Node 24, Docker y los puertos locales 18952 y 18953 libres, ejecuta desde la raíz del backend los siguientes comandos.

```bash
mvn -DskipTests package
cd mcp
npm ci
npm run test:oauth
```

La prueba levanta PostgreSQL 15 temporal, aplica Flyway, inicia Spring con un usuario piloto y conecta el Worker mediante Miniflare. Descarga los documentos públicos de [ChatGPT](https://chatgpt.com/oauth/client.json) y [Claude](https://claude.ai/oauth/mcp-oauth-client-metadata). Simula ambos clientes, comprueba PKCE, la lectura sin clave, el rechazo del carrito, la revocación individual y la continuidad del otro acceso y de la clave personal. Todo el tráfico de usuario se queda en local. La prueba termina los servicios al salir.

Antes de publicar, comprueba el inicio de sesión desde ambos asistentes en un entorno de pruebas con el proxy público. Verifica los encabezados de descubrimiento y la actualización de la PWA. Mantén la escritura desactivada durante el piloto de lectura.

## Edición de listas y recetas

Publica Spring con la migración V7, la web y el Worker con la escritura desactivada. Para el piloto configura los usuarios en `MCP_OAUTH_PILOT_IDS`. Con OAuth activo, habilita `MCP_LIST_WRITE_ENABLED=true` en Spring y `LIST_WRITE_ENABLED=true` en el Worker. Conserva los valores existentes de OAuth y carrito al desplegar. La edición requiere un consentimiento explícito para `lists:read` y `lists:write`. El Worker usa el canal privado de perfil para comprobar el interruptor al aplicar. Las claves personales y el servidor local solo acceden a la lectura de listas.

1. Identifica la lista por ID. Busca los productos de la zona y consulta los artículos. Agrupa ingredientes compatibles, ajusta las raciones y pregunta por formatos desconocidos. El precio de referencia no garantiza el contenido neto.
2. Usa `mercacount_preparar_cambios` con `listId`, `operationId`, de 1 a 50 entradas en `changes` y las omisiones autorizadas en `skipped`. Usa `add` para sumar y `ensure` para cubrir un mínimo de envases por `productId`. En ambas operaciones el reparto incluye a todos los miembros de la lista. Usa `onlyMe: true` únicamente si el usuario pide el artículo para sí. Si cambia el reparto, se crea otra línea. Para `set` y `remove` indica el `itemId` exacto. Solo `remove` omite `quantity`. Para recetas muestra la cantidad original en `recipeAmount`. Una línea recurrente exige permiso para una compra puntual independiente con `separate: true`.
3. Reutiliza el identificador de operación solo en reintentos idénticos. Los lotes de `add`, `ensure` y `remove` se aplican en una transacción sin enlace. El estado es `applied` o `covered` si ya estaba todo cubierto. Si el lote incluye `set`, espera a que se apruebe completo. Comparte `reviewUrl` solo en estado `pending`. La revisión dura hasta cinco minutos. Consulta `mercacount_estado_cambios` con `proposalId`. Si hay conflicto vuelve a leer antes de preparar otra propuesta. La exportación al carrito requiere su propio proceso.

Para revertir, deshabilita primero la escritura de listas en Spring y después en el Worker. Antes de reactivar, espera cinco minutos para que caduquen todas las solicitudes pendientes. La limpieza elimina las propuestas un día después del vencimiento. Revocar la autorización las elimina de inmediato.

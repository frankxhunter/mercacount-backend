# De MercaCount al carrito de Mercadona

**Para Cloudflare Workers y Codex**, consulta la [guía del servidor multiusuario](worker/README.md). Cada persona vincula sus propias sesiones. La configuración que sigue es para el modo local.

Servidor MCP local por entrada y salida estándar para una cuenta de cada servicio. Lee las listas de `https://api.mercacount.app` y usa el carrito de la cuenta de `https://tienda.mercadona.es`. Puedes revisar y terminar la compra desde la tienda. El MCP no crea pedidos, no paga y no marca artículos como comprados.

## Configuración

Para instalar las herramientas de desarrollo y ejecutar las pruebas usa Node.js 24 LTS (mínimo 22.19). Desde la carpeta `mercacount-backend/mcp`, instala las dependencias y crea el archivo de configuración si aún no existe.

```bash
npm ci
test -e .env || install -m 600 .env.example .env
```

Edita **mcp/.env** en tu equipo. Es independiente del archivo de Spring. El proceso también acepta variables de entorno, que tienen prioridad. Los secretos se usan en el servidor local y quedan fuera de los argumentos de las herramientas. No los pegues en el chat ni compartas el archivo.

### MercaCount

- Deja `MERCACOUNT_ORIGIN=https://api.mercacount.app` para producción. Para desarrollo también se admite `http://localhost:8080` o `http://127.0.0.1:8080`.

Usa una sesión aparte de MercaCount para que el navegador y el MCP no intenten renovar el mismo token. En una ventana privada, abre las herramientas de desarrollo de Chrome con **F12** y selecciona **Red**. Inicia sesión en MercaCount. En la petición a `/api/auth/login` o `/api/auth/google`, abre **Respuesta** y copia los dos campos de esa misma respuesta en tu archivo local.

| Campo de MercaCount | Variable en `.env` |
| --- | --- |
| `token` | `MERCACOUNT_TOKEN` |
| `refreshToken` | `MERCACOUNT_REFRESH_TOKEN` |

Cierra la ventana privada sin pulsar «Cerrar sesión», que revocaría ese token. Puedes seguir usando la aplicación en tu navegador habitual con una sesión independiente.

Con `MERCACOUNT_REFRESH_TOKEN` configurado, el MCP comprueba la fecha de caducidad (`exp`) del JWT de acceso antes de cada consulta de listas o artículos. Si el token ha caducado, le quedan menos de 60 segundos o falta, el MCP llama a `POST /api/auth/refresh` antes de consultar. Las consultas simultáneas del mismo proceso comparten la renovación.

Si el MCP no puede leer un `exp` numérico, consulta directamente la API. Si una lectura devuelve un 401 o un 403 con el cuerpo vacío, el MCP renueva y repite la lectura una vez, salvo que ya haya renovado para esa consulta. Un 403 con mensaje se comunica como error de permisos sin reintentar.

Cada renovación invalida el token de renovación anterior. El MCP conserva el par nuevo en `mcp/.env.session` con permisos 600 y lo reutiliza al arrancar. Deja los valores iniciales en `.env`. Si la renovación caduca o se revoca, sustituye ambos por los de otra sesión y reinicia el MCP. Los archivos de sesión quedan excluidos de Git y de la imagen del backend. Si solo configuras el token de acceso, tendrás que actualizarlo manualmente al caducar.

### Cómo obtener el token de Mercadona

1. En Chrome, abre [la tienda de Mercadona](https://tienda.mercadona.es/) en el ordenador, inicia sesión con tu propia cuenta y comprueba la zona de entrega.
2. Pulsa **F12** o **Ctrl + Mayús + I** y elige **Red** (*Network*). Con el panel abierto, filtra por `auth` y fuerza un inicio de sesión (cierra sesión y vuelve a entrar) para ver la petición **POST** a `https://tienda.mercadona.es/api/auth/tokens/`.
3. En la **Respuesta** (*Response*) de esa petición busca `refresh_token` y cópialo en `MERCADONA_REFRESH_TOKEN`. Ese token dura meses y **se renueva solo**; con él el MCP pide un `access_token` nuevo cuando caduca, sin captcha.
4. Opcional: si también quieres fijar el `access_token` actual, abre el carrito, selecciona la **GET** a `https://tienda.mercadona.es/api/customers/<identificador>/cart/` y copia `Authorization: Bearer eyJ…` en `MERCADONA_TOKEN`. Puedes dejarlo vacío si has puesto el refresh token.
5. En `MERCADONA_CUSTOMER_ID` introduce el identificador de la URL situado entre `customers/` y `/cart/` (o el `customer_id` que devuelve `auth/tokens/`). Puedes dejarlo vacío si el JWT incluye `customer_uuid` o `customer_id`. Si ves la cabecera `X-Customer-Device-Id`, coloca su valor en `MERCADONA_DEVICE_ID`.

Cada renovación **rota** el `refresh_token`. El par nuevo se guarda en `mcp/.mercadona.session` con permisos 600 y se reutiliza al arrancar; el valor de `.env` solo se usa la primera vez. Si Mercadona rechaza la renovación (cambio de contraseña, cierre de sesión en todos los dispositivos o el token caducó), repite el paso 2 y actualiza `MERCADONA_REFRESH_TOKEN`. No compartas los tokens, capturas del panel, cookies ni el historial de red. Para consultar solo las listas de MercaCount puedes dejar vacías las variables de Mercadona. La [referencia de Red de Chrome](https://developer.chrome.com/docs/devtools/network/reference?hl=es-419) explica cómo ver las cabeceras de una solicitud.

## Exportar desde una terminal

Desde `mercacount-backend/mcp`, ejecuta `npm run exportar -- "Familia"` con el nombre de tu lista. El comando prepara la vista previa y muestra también las omisiones. Escribe `s` y pulsa Intro para actualizar y verificar el carrito. Si pulsas solo Intro, se cancela. Si hay varias listas con el mismo nombre, utiliza el MCP con el identificador de lista.

## Verificar y conectar con Codex

```bash
npm run check
codex mcp add mercacount -- node "$PWD/server.mjs"
```

La comprobación informa del número de listas y de referencias del carrito sin escribir en él. Comprueba los dos servicios por separado. Tras registrar el servidor, abre una sesión nueva de Codex. En otro cliente MCP de tipo stdio usa `node` como comando y la ruta absoluta de `server.mjs` como único argumento. El servidor localiza el archivo de configuración junto al script.

Prueba a pedir «Enséñame mis listas de MercaCount y prepara la de Casa en Mercadona. Muéstrame qué añadirías y qué quedaría fuera». Tras revisar la propuesta, puedes responder «Confirmo la exportación al carrito».

| Herramienta | Función |
| --- | --- |
| `mercacount_listas` | Devuelve identificadores y nombres. |
| `mercacount_articulos` | Con `listId`, extrae artículos activos. Con `includeScheduled: true`, incluye programados. El backend reactiva los recurrentes vencidos al leer. |
| `mercacount_comparar_precios` | Con `listId` y `policy` opcional (standard, exact o cheapest), compara las dos tiendas y la compra combinada. Indica los pendientes y abre `reviewUrl` para confirmar cambios en la app. |
| `mercacount_buscar_productos` | Busca por `q`. Indica `listId` para usar la zona de esa lista. Si se omite usa el perfil. Página desde cero, de 1 a 20 resultados. Usa `productId` para la lista y reserva `externalId` para la tienda. |
| `mercadona_carrito` | Muestra las referencias y cantidades actuales. |
| `mercadona_preparar_exportacion` | Con `listId`, devuelve cambios, omisiones, cantidades cubiertas y `previewId`. |
| `mercadona_confirmar_exportacion` | Requiere el último `previewId` y `confirmar: true` en la misma sesión. Actualiza el carrito y lo vuelve a leer. |

## Criterios de exportación

- Se agrupan las líneas activas por `externalId`, incluidas variantes como `23.2`. Si la lista pide tres unidades y el carrito tiene una, se añaden dos. Si ya hay cuatro, se conservan las cuatro. Se mantienen los demás productos.
- Se contrasta cada ficha con la tienda. Las referencias sin disponibilidad, con nombre o envase distinto, con formatos de peso ambiguos o por encima del límite aparecen en `skipped`. Revisa esas líneas en la tienda. Si no queda nada que añadir, `previewId` es nulo.
- La propuesta caduca en cinco minutos. Otra preparación o un intento de confirmación la invalidan. El servidor vuelve a comprobar los productos, la lista y el carrito antes de enviar. Si detecta diferencias o un pedido abierto, se detiene.
- La API de Mercadona es privada y puede cambiar. La actualización envía el carrito completo con su versión. Evita editarlo durante el envío. Si se pierde la respuesta o la lectura posterior difiere, comprueba el carrito en la tienda antes de preparar otra propuesta. No hay reintentos de escritura.

El contrato de MercaCount está en [API.md](../API.md). Para Mercadona se han usado las [notas de integración del carrito](https://github.com/ALArvi019/mercadona-cart-bridge/blob/main/docs/api-mercadona.md) y [ejemplos de respuestas de la tienda](https://github.com/lab86-work/lacomprago/blob/main/doc/mercadona-api.md). Ejecuta `npm test` para probar ambos servidores con llamadas simuladas y sin cuentas reales. Miniflare abre un puerto de bucle local.

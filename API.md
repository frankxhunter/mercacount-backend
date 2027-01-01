# MercaCount: referencia de la API (para el frontend)

> **Estado:** documentado leyendo el código del backend. El backend aún no se ha compilado ni ejecutado, así que
> cualquier comportamiento marcado con ⚠️ es una deducción del código y hay que confirmarlo con una petición real.
> Cuando lo pruebes, corrige este documento si algo no coincide.

Cubre las Fases 0 a 3 (autenticación, perfil, listas, miembros, invitaciones, catálogo, artículos, pedidos y saldos).
Las notificaciones push aún no existen.

## 1. Convenciones generales

- **URL base:** `http://localhost:8080` en local. Todas las rutas empiezan por `/api`.
- **Formato:** JSON (`Content-Type: application/json`) en peticiones y respuestas correctas.
- **Autenticación:** `Authorization: Bearer <token>` en todo `/api/**` salvo `/api/auth/**`.
- **IDs:** números enteros en JSON (`1`, `42`). Los códigos de invitación son texto.
- **Fechas:** ISO-8601 en UTC, p. ej. `"2026-11-29T00:08:43.219Z"` ⚠️.
- **Importes:** siempre en **céntimos enteros** (`945` = 9,45 €). Divide entre 100 solo para mostrarlos.
- **Paginación:** `page` empieza en 0; `size` por defecto 20 y máximo 50.
- **Límite de peticiones:** 100 por minuto por IP. Al superarlo responde `429` con `{"error": "Too many requests. Please try again later."}`
  (es la única respuesta de error que viene en JSON).
- **CORS:** permitidos `http://localhost`, `http://localhost:*` y `capacitor://localhost`, más lo que se configure en
  `CORS_ALLOWED_ORIGINS` (lista separada por comas). Métodos: GET, POST, PUT, PATCH, DELETE, OPTIONS.
  Cabeceras permitidas: `Authorization`, `Content-Type`, `Accept`, `Origin`.
  ⚠️ En Android, Capacitor 6 o superior sirve la app desde `https://localhost` por defecto: añádelo a
  `CORS_ALLOWED_ORIGINS` (o fija `androidScheme: 'http'` en Capacitor). Añade también el dominio donde publiques la web/PWA.

### Errores

Los errores **no son JSON**: el cuerpo es un texto con el mensaje. Léelo siempre como texto (`response.text()`),
no con `response.json()`, y no dependas del `Content-Type` ⚠️.

| Código | Cuándo |
|---|---|
| 400 | Validación o regla de negocio (el texto explica el motivo) |
| 401 | Solo en `POST /api/auth/refresh` con refresh token inválido, caducado o ya usado |
| 403 | Permiso denegado (texto con el motivo), credenciales incorrectas en login, o **token de acceso ausente, caducado o inválido** (en este último caso el cuerpo viene vacío) ⚠️ |
| 404 | Recurso inexistente **o que no es tuyo** (p. ej. una lista de la que no eres miembro) |
| 409 | Email ya registrado |
| 429 | Demasiadas peticiones |
| 503 | Catálogo no disponible (se está descargando, o Mercadona no responde) |
| 500 | Error inesperado; ver "Peculiaridades" |

Errores de validación de campos (400): texto con una línea por campo, p. ej.
`Field: name - The name is required;` (separadas por salto de línea).

## 2. Sesión: cómo gestionarla en el frontend

1. `POST /api/auth/login` devuelve `token` (acceso) y `refreshToken`. Guarda ambos.
2. Envía `Authorization: Bearer <token>` en cada petición.
3. Cuando una petición a `/api/**` devuelva **403 con cuerpo vacío**, el token de acceso ha caducado (vida corta: usa
   `expiresInMs` de la respuesta; el valor por defecto del backend es de 5 minutos y `.env.example` pone 15).
   Llama a `POST /api/auth/refresh` **una sola vez** y repite la petición original.
4. El refresh **rota**: la respuesta trae un `refreshToken` nuevo y el anterior deja de valer. Guarda siempre el nuevo.
   Si dos peticiones refrescan a la vez, la segunda fallará con 401: serializa el refresco (una única promesa en curso).
5. Si el refresh devuelve 401, la sesión terminó: borra los tokens y lleva al usuario al login.
6. Un 403 **con texto** es un permiso denegado real (p. ej. "Only the creator can delete the list"), no un token caducado.
7. Logout: `POST /api/auth/logout` con el refresh token y borra los tokens en el cliente. Siempre responde 200.

Vida del refresh token: 30 días por defecto. Los enlaces de verificación de email caducan a las 24 h.

## 3. Autenticación (`/api/auth`, sin token)

### Contraseña
8–20 caracteres, al menos una minúscula, una mayúscula, un dígito y un símbolo (carácter no alfanumérico; el guion bajo
no cuenta), sin espacios. Email: 8–40 caracteres. Valida esto en el formulario para ahorrar peticiones.

### `POST /api/auth/register`
```json
{ "email": "usuario@example.com", "password": "Password123!" }
```
- `201` texto: `User registered. Please check your email to confirm your account.`
- `409` si el email ya existe y está verificado.
- Si el email existe **sin verificar**, vuelve a responder `201`, **sustituye la contraseña** y reenvía el correo.
- `400` si falla la validación.

### Verificación de email
El correo contiene un enlace `FRONTEND_BASE_URL/confirm-email?token=<token>`. **El frontend debe tener esa ruta**, leer
el `token` y llamar a:

`GET /api/auth/confirm-email?token=<token>` → `200` `Email confirmed successfully`, o `400` si el token no existe, ya se
usó o caducó. **Sin verificar el email no se puede iniciar sesión.**

### `POST /api/auth/login`
Mismo cuerpo que el registro. `200`:
```json
{
  "token": "eyJ...",
  "refreshToken": "eyJ...",
  "tokenType": "Bearer",
  "expiresInMs": 300000,
  "refreshExpiresInMs": 2592000000,
  "email": "usuario@example.com"
}
```
(El token de acceso también llega en la cabecera `Authorization: Bearer ...`).
- Credenciales incorrectas: `403` con texto (p. ej. `Bad credentials`).
- Email sin verificar: ⚠️ por el código responde **`500`** con un texto que contiene `User is disabled`. Hasta que se
  corrija en el backend, el frontend puede detectar ese texto y mostrar "Confirma tu email".

### `POST /api/auth/google`
```json
{ "token": "<ID token de Google>" }
```
`200` con la misma respuesta que el login. Una cuenta vinculada se reconoce por el identificador de Google aunque cambie su correo en Google. Para un correo nuevo se admite el alta directa si Google acredita la titularidad, como Gmail o Google Workspace.

- `403 GOOGLE_LINK_REQUIRED` si ya existe una cuenta con contraseña, una cuenta pendiente de verificar o una vinculación distinta. Confirma el correo si está pendiente, entra con contraseña y conecta Google desde Perfil.
- `403 GOOGLE_EMAIL_CONFIRMATION_REQUIRED` si el correo es nuevo y Google no acredita su titularidad. Crea y verifica la cuenta por correo antes de vincular Google.
- `409 GOOGLE_RECOVERY_REQUIRED` si la cuenta antigua de Google no tiene contraseña ni vinculación. Se envía un código al correo existente. Repite la petición con `recoveryCode` y la credencial de la misma identidad Google. El código caduca en 15 minutos y solo se usa una vez.
- `403 GOOGLE_RECOVERY_INVALID` si el código no corresponde a esa identidad, ha caducado o ya se usó. `403 GOOGLE_RECOVERY_UNAVAILABLE` si falla el envío del correo.
- `403 Invalid Google token` si la credencial es inválida o el correo de Google está sin verificar.

### `POST /api/auth/refresh`
```json
{ "refreshToken": "eyJ..." }
```
`200` con la misma estructura que el login (token y refresh nuevos). `401` con texto si es inválido, caducado, revocado
o ya usado.

### `POST /api/auth/logout`
```json
{ "refreshToken": "eyJ..." }
```
`200` texto. Es idempotente: no falla aunque el token ya no valga.

### `GET /api/auth/login`
Comprobar sesión. Con token válido: `200` con el email como texto. Sin él: `403`.

## 4. Perfil (`/api/me`)

### `GET /api/me` → 200
```json
{ "id": 1, "email": "usuario@example.com", "displayName": null, "postalCode": null, "emailVerified": true, "googleLinked": false, "lidlStoreCode": null, "mercadonaStoreCode": null, "diaStoreCode": null, "carrefourStoreCode": null }
```

### `PATCH /api/me`
Campos opcionales; los omitidos o `null` no se modifican.
```json
{ "displayName": "Frank", "postalCode": "08201" }
```
- `diaStoreCode` y `carrefourStoreCode` admiten códigos de sus respectivos directorios y se borran con la cadena vacía en el perfil. En la zona de la lista se omiten o se envían a null para volver al modo automático. Los códigos desconocidos devuelven 400.
- `mercadonaStoreCode`: identificador del directorio de Mercadona. Se valida el código postal de la sucursal con la tienda online. Una sucursal desconocida o sin reparto devuelve 400. La cadena vacía recupera la zona del perfil. Es independiente de Lidl.
- `lidlStoreCode`: código del directorio de Lidl (por ejemplo `ES0243`). Si no existe se devuelve 400. La cadena vacía restablece el modo automático y el perfil devuelve `null`. La elección es personal y se conserva al cambiar de código postal.
- `displayName`: 1–50 caracteres.
- `postalCode`: 5 dígitos. Si cambia, el backend comprueba con Mercadona que reparte allí y **la primera vez que un
  almacén se usa lanza la descarga de su catálogo**.
- Errores 400: `Postal code must have 5 digits`, `Invalid postal code` (provincia fuera de 01–52),
  `This store does not deliver to that postal code`. `503` si Mercadona no responde.
- Devuelve el perfil actualizado (misma forma que `GET`).

### `POST /api/me/google` → 200

```json
{ "token": "<ID token de Google>", "password": "<contraseña actual de MercaCount>" }
```

Requiere sesión y confirma la contraseña de la cuenta actual. El correo verificado de la credencial de Google debe coincidir con el de esa cuenta. Devuelve el perfil actualizado con `googleLinked: true`. Responde `403` si no coincide el correo, falla la contraseña, la credencial es inválida o la identidad ya está vinculada a otra cuenta.

### `POST /api/me/device-token` → 204
```json
{ "token": "<token FCM del dispositivo>" }
```
Máximo 512 caracteres. Solo lo guarda; aún no se envían notificaciones.

### `DELETE /api/me` → 204

Requiere el token de acceso de la cuenta que se borra y se envía sin cuerpo. Borra el perfil, las sesiones, enlaces de verificación, invitaciones emitidas y autorizaciones de la cuenta. Cuando está configurado, Spring borra el perfil privado de MCP en el Worker. Si falla la limpieza del Worker, devuelve `503` y la base de datos conserva la cuenta para reintentar.

Aplica la misma regla de salida que `POST /api/lists/{id}/leave`. Las listas compartidas conservan los artículos, pedidos, importes y cobros. El identificador de un participante histórico puede aparecer aunque ya no figure en la lista de miembros. Al recibir `204`, borra los tokens locales y vuelve al acceso.

## 5. Listas (`/api/lists`)

`ListResponse`:
```json
{ "id": 1, "name": "Casa", "emoji": "🏠", "defaultStore": "mercadona", "createdBy": 1, "createdAt": "2026-11-29T00:08:43.219Z", "memberCount": 2, "zone": { "postalCode": "08204", "lidlStoreCode": null, "mercadonaStoreCode": null, "diaStoreCode": null, "carrefourStoreCode": null } }
```

| Petición | Detalle |
|---|---|
| `GET /api/lists` | Lista de `ListResponse` de las listas de las que eres miembro, la más reciente primero |
| `POST /api/lists` | Cuerpo `{ "name": "Casa", "defaultStore": "mercadona", "zone": { "postalCode": "08204" } }`. `name` obligatorio (≤60), `defaultStore` opcional (≤30, por defecto `mercadona`). `zone` opcional; si falta, se usa el código postal del perfil del creador. `201` con `ListResponse`. Acepta `emoji` opcional. Quien crea la lista es miembro y creador |
| `POST /api/lists/emoji-suggestion` | Cuerpo `{ "name": "Casa" }` con nombre obligatorio (≤60). Devuelve `200` con `{ "emoji": "🏠" }` o `{ "emoji": null }` si se agotaron los emojis. La consulta requiere sesión y no crea ni reserva nada |
| `GET /api/lists/{id}` | `200` con `ListResponse`; `404` si no existe o no eres miembro |
| `PATCH /api/lists/{id}` | Cuerpo con `name`, `defaultStore` y/o `emoji` (opcionales; 1–60 y 1–30; en blanco → `400`). Cualquier miembro puede. Devuelve `ListResponse` |
| `DELETE /api/lists/{id}` | `204`. Solo el creador; otro miembro recibe `403` `Only the creator can delete the list` |

Cada lista guarda su propia zona compartida. Por ejemplo, `{"zone":{"postalCode":"08204","lidlStoreCode":"ES0243","mercadonaStoreCode":null,"diaStoreCode":null,"carrefourStoreCode":null}}`. El código es una cadena de cinco cifras con provincia de 01 a 52. Los identificadores son opcionales y se validan en los directorios. La cobertura comercial se comprueba al consultar el catálogo.

En `POST /api/lists`, si se omite `zone`, se guarda el código postal del perfil del creador y las sucursales se eligen automáticamente; sin código postal en el perfil se devuelve `400`. En `PATCH /api/lists/{id}`, el objeto `zone` reemplaza la zona completa, las sucursales omitidas se eligen automáticamente con ese código y omitir `zone` o enviar null conserva el valor actual. El código postal no puede quedar vacío: `{"zone":{"postalCode":""}}` devuelve `400`. La migración V19 copia la zona del perfil del creador en las listas anteriores sin zona; las que siguen sin zona mantienen el perfil como respaldo hasta editarlas. El evento `appearance` avisa de cambios en la zona y las tiendas.

Si se omite `emoji` al crear la lista, el servidor elige un emoji libre entre los que mejor coinciden con el nombre. Si no queda ninguna coincidencia libre, elige otro de la selección, dando preferencia a 🛒, 🧺 y 📝. Se consideran las listas de las que la persona es miembro. Si ya usa todos los emojis, la API devuelve `"emoji": null`. Una elección manual puede repetir el emoji de otra lista. En `PATCH`, omitirlo o enviarlo como `null` conserva el valor actual. V15 asigna un emoji a las listas anteriores que carecen de uno cuando queda una opción libre para sus miembros. El selector acepta 🛒 🧺 🏠 👪 🪴 🎒 📝 ☕ 🍞 🥛 🍎 🥦 🥗 🍕 🍝 🍷 🔥 🎂 🎉 🎁 🎄 🏕️ ⛰️ 🏖️ 🧳 ✈️ 🐾 🍼 🧽 💊. Los valores fuera de esta selección reciben `400`.

`defaultStore` admite una o varias cadenas separadas por comas. El orden de respuesta es `mercadona,lidl,carrefour,dia`. El valor por defecto es `mercadona` y la pareja Mercadona y Lidl se sigue devolviendo como `both`. La API rechaza con `400` añadir un artículo de otra tienda o limitar una lista que contiene artículos incompatibles, también si están programados. Cada línea del historial conserva su `store`. La exportación a Mercadona solo incluye sus artículos activos.

## 6. Miembros

`MemberResponse`: `{ "userId": 2, "email": "otro@example.com", "displayName": null, "joinedAt": "..." }`.
Todos los miembros ven el email de los demás. Usa `displayName ?? email` para mostrar el nombre.

| Petición | Detalle |
|---|---|
| `GET /api/lists/{id}/members` | Lista de `MemberResponse`, de más antiguo a más nuevo |
| `DELETE /api/lists/{id}/members/{userId}` | `204`. Solo el creador (`403` `Only the creator can remove members`). `400` `Use leave to abandon the list` si es uno mismo; `404` `Member not found` |
| `POST /api/lists/{id}/leave` | `204`. Si el creador sale, la lista pasa al miembro más antiguo; si sale el último miembro, la lista se borra |

### Comparar productos de una lista

Todas las operaciones de `/api/lists/{id}/comparison` requieren sesión y membresía (404 si falta). Se utiliza la zona compartida de la lista; en listas antiguas sin zona se usa el perfil. Una copia conserva la zona propia de la lista de origen. Si falta un catálogo de origen o quedan menos de dos cadenas disponibles, se devuelve 503 con los nombres de las cadenas pendientes. En los demás casos, el informe indica las cadenas omitidas en `unavailableStores` y calcula los totales solo para las disponibles. Se comparan artículos activos, sin activar los programados ni cambiar la selección de tiendas de la lista.

| Método y sufijo | Cuerpo o parámetros | Resultado |
| --- | --- | --- |
| `GET` sin sufijo | `?policy=standard` opcional | Comparativa con preferencias personales |
| `POST /preview` | `{"policy":"standard","choices":{"42":81}}` | Comparativa con la alternativa 81 para la línea 42, sin guardar |
| `PUT /preference` | `{"itemId":42,"sourceId":12,"targetId":81}` | 204. Guarda la elección privada por producto y sucursal de destino. Cero excluye y null olvida |
| `POST /apply` | `{"options":{"policy":"standard","choices":{}},"revision":"<uuid>","action":"replace","selected":[42]}` | `{"listId":1,"count":1}` con la lista resultante y el número de líneas incluidas |

`standard` da prioridad al mismo nombre y admite marcas blancas y pares revisados. `exact` exige el mismo nombre normalizado para la selección automática. `cheapest` minimiza el precio de los envases completos entre equivalentes fiables. Las elecciones explícitas de `choices` prevalecen para esa comparación y el valor 0 descarta la línea. Para elegir por destino, envía `"storeChoices":{"42":{"dia":81,"lidl":93}}` en las opciones de vista previa y confirmación, sin incluir esa misma línea en `choices`. El valor 0 excluye solo ese destino. Se conserva la elección de las demás tiendas y se compara con la alternativa aceptada más barata. En `PUT /preference`, el campo opcional `destination` limita la elección, exclusión u olvido a esa cadena. Las preferencias personales prevalecen sobre los pares revisados salvo en el modo exacto, que solo respeta las exclusiones guardadas.

El parámetro opcional `stores` selecciona de dos a cuatro cadenas distintas, incluidas todas las que tengan artículos activos. En GET se admite `?stores=carrefour,dia`. En JSON se envía un array de identificadores en la vista previa y la preferencia, y dentro de `options` al confirmar. Por defecto se comparan las tiendas de la lista. Para una lista de una sola cadena se mantienen Mercadona y Lidl si pertenece a esa pareja, y se usan las cuatro si es de Carrefour o Dia.

El informe incluye `revision`, `name`, `memberCount`, `lidlStore` (null sin Lidl), `stores`, `compared`, `lines` y `totals`. Cada entrada de `totals` contiene `cents` sin envío y `count` de artículos cubiertos. Si una tienda cubre menos líneas que el total, o si `diaPartial` indica una consulta incompleta, evita declarar una cesta ganadora. `originalCents` y `optimizedCents` se calculan sobre las líneas con alternativa aceptada. La optimización conserva el original si la diferencia es inferior a `marginCents` (5 céntimos provisionales por línea, `withinMargin`). `optimizedStores` enumera las tiendas del subtotal optimizado. `rankedStores` ordena únicamente cestas locales completas y queda vacío sin veredicto. Entre las dos primeras se aplica también el margen para anunciar una ganadora.

`advisoryStores` identifica cadenas orientativas por motivo (`national`, `reference` o `paused`). Se mantienen en `totals`, `matches` y la copia explícita por tienda. Se excluyen del ahorro en ambos sentidos, incluso con elección manual. `otherZone` indica que la referencia original pertenece a otro almacén y no se ha podido localizar de forma segura. Los productos de búsqueda, lista y comparación añaden `warehouseCode`, `consultedAt` y `validUntil`. El código ES significa ámbito nacional en Carrefour o Dia y ES0573 en Lidl. La hora indica lectura, no confirmación en caja. Los campos históricos `mercadonaCents` y `lidlCents` se limitan a las líneas con precio en ambas.

Cada línea tiene `itemId`, `remembered`, `original` y `matches` por tienda de destino con `status`, `selected` y hasta cuatro `alternatives` por cadena. `match` reúne las alternativas y selecciona la más barata de las aceptadas para ahorro local, salvo elección explícita. Cada oferta contiene `product`, `size` (cantidad `amount` en `unit` kg, l o ud, o null), `quantity` en envases, `totalCents` y `perUnitCents`. Solo se suman `same`, `equivalent` y `confirmed`. En `review`, `excluded`, `missing`, `unknownSize` o `unavailable` falta una elección válida. La búsqueda manual usa `GET /api/catalog/search` restringida a las tiendas de destino. Con `comparisonItemId` y `listId`, la búsqueda devuelve `comparisonPrices` por producto de la página para la cantidad de la línea activa. Cada valor contiene `size`, `quantity` en envases completos, `totalCents` y `perUnitCents` redondeado. Un resultado sin entrada en el mapa no es comparable. Se omiten los favoritos cercanos en esta consulta. Las restricciones explícitas y las unidades incompatibles impiden la elección.

Para confirmar se repiten las opciones y la revisión mostradas. `replace` requiere los identificadores seleccionados, conserva las recurrencias y añade las tiendas necesarias sin eliminar las anteriores. Con `selected: []`, las acciones `mercadona`, `lidl`, `carrefour`, `dia` y `optimized` crean una lista con los mismos miembros. Una copia de una sola tienda omite lo que no se puede trasladar. La optimizada conserva los originales pendientes. Ninguna copia incluye artículos sin precio vigente en la zona. Un cambio en la revisión o una alternativa incompatible produce 400 y cancela la operación completa.

## 7. Invitaciones

`InvitationResponse`:
```json
{ "id": 7, "code": "K4XQ9ZB2MT", "link": "http://localhost:4200/join/K4XQ9ZB2MT", "expiresAt": "...", "revoked": false }
```

| Petición | Detalle |
|---|---|
| `POST /api/lists/{id}/invitations` | Cuerpo opcional `{ "validDays": 7 }` (1–30, por defecto 7). `201` con `InvitationResponse`. Cualquier miembro puede |
| `GET /api/lists/{id}/invitations` | Invitaciones activas (no revocadas ni caducadas) |
| `DELETE /api/lists/{id}/invitations/{invitationId}` | `204`. Revoca |
| `POST /api/invitations/{code}/accept` | `200` con la `ListResponse` de la lista. Si ya eres miembro no cambia nada y también da `200`. `404` si el código no existe; `400` `The invitation has expired or was revoked` |

- El código tiene 10 caracteres en mayúsculas (sin I, O, 0 ni 1); el backend ignora mayúsculas/minúsculas y espacios.
- Un mismo código sirve para varias personas hasta que caduque o se revoque.
- El `link` apunta a `FRONTEND_BASE_URL/join/<code>`. **El frontend debe tener la ruta `/join/:code`**: si el usuario no
  ha iniciado sesión, llévalo al login/registro y, al volver, llama a `POST /api/invitations/{code}/accept`.

## 8. Catálogo (`/api/catalog`)

La búsqueda admite las mismas combinaciones que `defaultStore`, por ejemplo `store=carrefour,dia`. En listas mixtas se puede filtrar por una tienda. Los resultados se ordenan y paginan en conjunto.

`GET /api/catalog/branches?store=mercadona` requiere sesión y también admite `lidl`, `carrefour` o `dia`. Devuelve `automatic` (código de referencia automática o null) y `branches` con `code`, `name`, `locality`, `address`, `postalCode` y `distanceKm` (aproximada, null sin coordenadas). Se ordenan por distancia al centro de `postalCode` o al del perfil si se omite. La referencia automática prioriza el mismo código postal y, si falta, la sucursal más cercana con coordenadas. Esta sugerencia no cambia la zona de reparto. La selección manual de cada cadena tiene prioridad.

En `/api/catalog/branches` el parámetro opcional `postalCode` permite previsualizar las tiendas de otra zona sin guardarla. En `/api/catalog/search` y `/api/catalog/products/{id}` pasa `listId` para usar la zona de la lista. Un usuario ajeno recibe 404. Sin ese parámetro se usa el perfil. Al añadir a una lista se verifica el almacén del producto en su zona. Los artículos previos y los pedidos conservan sus referencias.

En Mercadona se sugiere la primera sucursal del mismo código postal por distancia. Sin coincidencia se muestra la zona. Se usa el catálogo online de la zona de la lista o del perfil o, con selección manual, el del código postal de la sucursal. Consulta [Directorio](docs/BRANCHES.md).

`GET /api/catalog/lidl-stores` requiere sesión y devuelve el directorio de Lidl Plus como una lista de objetos con `code`, `name`, `locality`, `address` y `postalCode`. Si el directorio no está disponible y no hay copia en memoria, devuelve una lista vacía.

Lidl usa la sucursal elegida en la zona de compra. En modo automático elige entre las tiendas del mismo código postal. Solo si no hay coincidencias busca en el resto del directorio. En ambos casos ordena por distancia al centro postal y desempata por identificador. Solo sin coordenadas postales ni coincidencia se usa Cuenca (ES0573) como referencia. El resultado devuelve el nombre de la tienda en `lidlStore`. Es una referencia de precios y existencias de la última consulta. No garantiza disponibilidad en otra sucursal.

Carrefour usa el catálogo español de [ORDO](https://www.ordomarket.es/). Dia consulta el buscador online al pedir la primera página con entre 3 y 100 caracteres de texto y guarda los resultados durante 24 horas. En Carrefour la tienda elegida sirve de referencia geográfica y los precios son nacionales. Dia consulta el código postal de la sucursal o, en automático, el de la zona. Si Dia devuelve otro código, se descarta la respuesta. En una consulta exclusiva devuelve 400 y en una mixta se indica `diaWarning=NO_DELIVERY`. Dia consulta hasta cuatro páginas de 100 en seis segundos, incluidos packs como `dia-504P6`. Una consulta truncada o temporalmente fallida con resultados parciales devuelve `diaWarning=UNAVAILABLE`. La ampliación por cercanía sigue disponible para Mercadona y Lidl.

`GET /api/catalog/images?ids=1,2` requiere sesión y admite entre 1 y 20 identificadores positivos de productos. Devuelve un objeto indexado por ID con las miniaturas JPEG disponibles como URL de datos. Solo se consultan imágenes de Carrefour y Dia ya asociadas a productos.

El catálogo de Lidl se carga por tienda desde el buscador de Lidl Plus. Se consultan familias de productos y las marcas descubiertas, se fusionan por identificador y se comprueba la imagen oficial. Solo se importan fichas con precio positivo, imagen real y existencias disponibles o bajas. Se guarda el precio del envase y, cuando existe, el precio de referencia. El servicio limita cada consulta a 40 resultados. Para completar referencias que faltan, se consulta también el término solicitado en la primera página cuando no hay coincidencias de Lidl (3–100 caracteres). No se envían tu identidad, tus listas ni el código postal a ese buscador.

La primera búsqueda activa la descarga en segundo plano. Las descargas completas se publican en bloque tras validarlas. La actualización se programa con `CATALOG_SYNC_CRON` (por defecto, a las 04:00 del servidor). Al iniciar se recuperan sincronizaciones interrumpidas o de hace más de 24 horas. Los precios caducan como máximo a las 48 horas de la lectura, a las 24 en Dia. Lidl conserva el precio ordinario hasta el siguiente cambio de campaña Plus si llega antes. En Carrefour también se aplica el límite de 48 horas desde la generación de los precios de ORDO. Búsqueda y comparación excluyen los vencidos. En artículos existentes, `unitPriceCents=0` indica ausencia de precio vigente. Nunca debe interpretarse como gratuito. Las compras conservan los importes registrados.

Para consultas que incluyen Mercadona

1. Si una lista antigua no tiene zona y Mercadona no tiene sucursal ni código postal en el perfil, pide el código postal (`PATCH /api/me`).
2. Busca con `GET /api/catalog/search?listId=1&store=mercadona` o `store=both`.
3. Si responde `503` con `The catalog for your area is being downloaded...`, es la primera descarga de ese almacén: muestra
   "Preparando el catálogo de tu zona" y reintenta cada pocos segundos. Puede tardar varios minutos.

`ProductResponse`:
```json
{
  "id": 123, "store": "mercadona", "externalId": "4241", "name": "Aceite de oliva 0,4º Hacendado", "packaging": "Garrafa", "category": "Aceite",
  "unitPriceCents": 945, "referencePriceCents": 945, "referenceFormat": "L", "imageUrl": "https://..."
}
```
`packaging`, `category`, `referencePriceCents`, `referenceFormat` e `imageUrl` pueden ser `null`.
El `id` es el identificador propio de MercaCount (el que se usará al añadir artículos); `externalId` identifica el producto dentro de su tienda. Lidl usa el prefijo `lidl-`.

### `GET /api/catalog/search?q=leche&page=0&size=20`

Con `suggestions=true` y `q` vacío se devuelven solo productos disponibles comprados por el usuario en listas a las que aún pertenece. Se ordenan por número de pedidos distintos en los que participó en esa línea, de mayor a menor, y por nombre en caso de empate. Se mantienen los filtros de tienda y la paginación. Con texto se ignora el parámetro.

Sin `q` se conserva la navegación por catálogo. Se admiten hasta 255 caracteres normalizados. La búsqueda admite palabras en distinto orden, prefijos, errores simples y sinónimos. Ejemplos válidos son `entera leche`, `yogur grigo`, `leche 1 l`, `pollo menos de 5 euros` y `para hacer pizza`. La tienda escrita solo puede restringir las seleccionadas. El tamaño requiere una medida en el nombre o envase. El precio se filtra por artículo o paquete antes de paginar. «Más de» y «menos de» excluyen el importe exacto. «Desde», «hasta», «entre 2 y 4 €» y «de 2 a 4 euros» incluyen los extremos. Se admiten `>`, `<`, `>=`, `<=`, coma o punto decimal y varios límites simultáneos. Los productos sin precio quedan fuera de estos filtros. Para «barato» se usa la referencia si las coincidencias directas comparten unidad y en otro caso el precio del artículo.

Cada elemento incluye `favorite` y `related`. Los relacionados aparecen después de las coincidencias directas, cuentan en `total` y pueden incluir alternativas de otra tienda seleccionada. No acreditan equivalencia nutricional. Las restricciones «sin» requieren texto explícito en el nombre. Si falta el modelo local siguen operativas la búsqueda textual y las asociaciones por reglas y categoría.
```json
{ "items": [ /* ProductResponse */ ], "page": 0, "size": 20, "total": 134 }
```
`total` es el número total de resultados (no de páginas). Errores: `400` `Set your postal code first`; `503` mientras se descarga.

Con `listId`, la primera página incluye `nearbyFavorites`, hasta 20 ofertas cercanas vigentes del historial personal con el formato de `items` de la búsqueda cercana. Se incluyen artículos añadidos por el usuario y compras en las que participó mientras siga siendo miembro. Se admiten búsquedas vacías. Estas ofertas se muestran al principio y quedan fuera de `total` y de la paginación local.

### `GET /api/catalog/nearby?listId=1&store=both&q=arroz%20vaporizado`

Requiere los tres parámetros y pertenecer a la lista. Admite `lidl`, `mercadona` o `both` según la selección permitida. Una consulta admite hasta 255 caracteres normalizados. Se busca con una palabra significativa de 3 a 100 caracteres y se aplican los filtros del buscador. Se consultan hasta tres ubicaciones por cadena dentro de 10 km del centro postal, con hasta 40 resultados por ubicación. Se omiten relacionados y referencias vigentes de la tienda habitual. Para cada cadena y referencia se conserva el origen más cercano.

Devuelve `{ items: [{ product, nearbyCode, nearbyName, distanceKm }], pending, partial }`. El producto tiene el formato de un resultado de búsqueda. La distancia es aproximada. `pending` indica que se está preparando un catálogo y `partial` que alguna consulta falló o agotó el tiempo. En ambos casos se pueden mostrar los resultados recibidos y reintentar. Los precios son de referencia.

Para añadirlo se envían `productId` y `nearbyCode` junto a los campos habituales de `POST /api/lists/{id}/items`. El servidor valida el origen y devuelve 404 si no corresponde. Sin código sigue vigente la comprobación habitual de zona. Las respuestas de artículos incluyen `nearbyCode` y `nearbyName` opcionales, también tras recargar. El alta conserva la zona de la lista.

### `GET /api/catalog/products/{id}`
`200` con `ProductResponse`; `404` `Product not found` si no existe o no es del almacén del usuario. ⚠️ Puede devolver un
producto que Mercadona ya no vende (la API aún no expone ese estado).

En Mercadona, los productos con peso aproximado indican «aprox.» en el envase. El importe unitario es una estimación por pieza. El precio por kg es la referencia de medida. Consulta [Catálogo](docs/CATALOGO.md).

## 9. Artículos, pedidos y saldos (`/api/lists/{id}/...`)

Todos estos endpoints exigen ser miembro de la lista (si no, `404`). Los cambios se difunden en tiempo real por
WebSocket (ver más abajo).

### `GET /api/lists/{id}/items` → 200
Lista de artículos, primero los más recientes. Los recurrentes programados cuya fecha ya llegó se reactivan al leer.

```json
[{
  "id": 1,
  "product": { /* ProductResponse */ },
  "quantity": 2,
  "kind": "once",
  "recurrence": null,
  "nextAppearance": null,
  "state": "active",
  "addedBy": 3,
  "participantIds": [3, 4]
}]
```

`kind`: `once` o `recurring`. `state`: `active` (en la lista) o `scheduled` (recurrente que reaparecerá).
`recurrence`: `{ "every": 1, "unit": "day|week|month|year" }` o `null`.

### `POST /api/lists/{id}/items` → 201
```json
{ "productId": 1, "quantity": 2, "kind": "once", "recurrence": null, "participantIds": [3] }
```
Devuelve el `ItemResponse`. Errores: `400` participante que no es miembro o recurrencia inválida; `404` producto.

### `PATCH /api/lists/{id}/items/{itemId}` → 200
Mismos campos que el POST, todos opcionales. Al pasar a `once` se limpia la recurrencia.

### `POST /api/lists/{id}/items/{itemId}/activate` → 200
Pasa un recurrente programado a la lista ahora.

### `DELETE /api/lists/{id}/items/{itemId}` → 204

### `GET /api/lists/{id}/orders` → 200
```json
[{
  "id": 1, "createdAt": "2026-12-05T00:00:00Z", "paidBy": 3,
  "shippingCents": 250, "shippingParticipantIds": [3], "shippingShares": {"3":250}, "totalCents": 3500,
  "lines": [{ "productId": 1, "name": "Aceite", "quantity": 2, "unitPriceCents": 1625, "participantIds": [3,4], "shares": {"3":2000,"4":1250} }]
}]
```

`shippingParticipantIds` enumera las personas que comparten los gastos de envío, en orden de reparto. Para pedidos antiguos puede ser `null`, lo que indica que se usan los miembros actuales.

### `POST /api/lists/{id}/orders` → 201
```json
{ "paidBy": 3, "shippingCents": 250, "shippingShares": {"3":250},
  "lines": [{ "itemId": 1, "quantity": 2, "shares": {"3":2000,"4":1250} }] }
```
Cada mapa opcional de reparto usa el ID de miembro como clave y los céntimos a su cargo como valor. En el POST, `shares` debe sumar el importe completo de su línea y `shippingShares` el envío. El servidor rechaza con 400 los mapas vacíos, los miembros ajenos a la lista, los importes negativos y las sumas incorrectas. Las claves determinan los participantes del pedido sin alterar las recurrencias.

Si se omite un mapa, la línea usa los participantes vigentes del artículo (en su defecto, quien paga) y el envío usa todos los miembros. En las respuestas, un mapa vacío indica reparto a partes iguales entre los participantes guardados, con los céntimos sobrantes para los primeros. Si hay importes explícitos, prevalecen tanto en el historial como en los saldos.

El backend recalcula precios. En las cuatro cadenas se admite `unitPriceCents` positivo por unidad en cada línea, incluso si hay precio vigente. Las cuotas deben sumar el nuevo importe. Si se introduce un importe comparable, V24 acumula por semana y cadena el número de entradas, discrepancias y diferencias unitarias con signo y absolutas. En las cuatro cadenas es obligatorio si no hay precio vigente y solo se aplica al pedido. Las líneas puntuales se borran de la lista; las recurrentes se reprograman desde ahora.

### `GET /api/lists/{id}/balances` → 200
```json
[{ "userId": 3, "balanceCents": 1250 }, { "userId": 4, "balanceCents": -1250 }]
```
Positivo = le deben; negativo = debe. La suma siempre es 0.

### `POST /api/lists/{id}/balances/payments` → 200

Cuerpo de ejemplo `{"payerId":4,"amountCents":1250}`. El usuario autenticado confirma el cobro de otro miembro. El importe debe coincidir con el menor entre la deuda del pagador y el saldo a favor del receptor. Si el importe ya no corresponde, devuelve 400. Devuelve los saldos actualizados con el formato de GET y emite el evento de pedidos.

### `POST /api/lists/{id}/balances/payments/all` → 200

Recibe el array de saldos negativos de GET con userId y balanceCents. Solo el único acreedor puede confirmar todos los cobros. Se valida que coincidan las personas e importes pendientes y que sigan siendo miembros. Si hay discrepancias responde 400 sin registrar pagos. Devuelve todos los saldos actualizados y emite un evento de pedidos.

### WebSocket en tiempo real
- Endpoint STOMP sobre WebSocket nativo: `ws://<host>/ws`.
- Frame `CONNECT` con cabecera `Authorization: Bearer <accessToken>` (obligatoria).
- Suscríbete a `/topic/lists/{id}`; solo se permite si eres miembro.
- Mensajes `{"type":"items"}`, `{"type":"orders"}`, `{"type":"members"}` y `{"type":"appearance"}`. Con `members` se vuelve a cargar la lista y sus miembros. Con `appearance` se consulta el icono actualizado en `GET /api/lists/{id}`.

## 10. Tipos TypeScript

```ts
export interface AuthResponse {
  token: string; refreshToken: string; tokenType: 'Bearer';
  expiresInMs: number; refreshExpiresInMs: number; email: string;
}
export interface Me { id: number; email: string; displayName: string | null; postalCode: string | null; lidlStoreCode: string | null; mercadonaStoreCode: string | null; diaStoreCode: string | null; carrefourStoreCode: string | null; emailVerified: boolean; }
export interface ShoppingZone { postalCode: string; lidlStoreCode?: string | null; mercadonaStoreCode?: string | null; diaStoreCode?: string | null; carrefourStoreCode?: string | null; }
export interface ShoppingList { id: number; name: string; emoji: string | null; defaultStore: string; createdBy: number; createdAt: string; memberCount: number; zone: ShoppingZone | null; }
export interface Member { userId: number; email: string; displayName: string | null; joinedAt: string; }
export interface Invitation { id: number; code: string; link: string; expiresAt: string; revoked: boolean; }
export interface Product {
  id: number; store: 'mercadona' | 'lidl'; externalId: string; name: string; packaging: string | null; category: string | null;
  unitPriceCents: number; referencePriceCents: number | null; referenceFormat: string | null; imageUrl: string | null;
}
export interface ProductPage { items: Product[]; page: number; size: number; total: number; }
export interface Recurrence { every: number; unit: 'day' | 'week' | 'month' | 'year'; }
export interface ListItem {
  id: number; product: Product; quantity: number;
  kind: 'once' | 'recurring'; recurrence: Recurrence | null;
  nextAppearance: string | null; state: 'scheduled' | 'active';
  addedBy: number; participantIds: number[];
}
export interface OrderLine { shares: Record<number, number>; productId: number; name: string; quantity: number; unitPriceCents: number; participantIds: number[]; }
export interface Order { shippingShares: Record<number, number>; id: number; createdAt: string; paidBy: number; shippingCents: number; shippingParticipantIds: number[] | null; totalCents: number; lines: OrderLine[]; }
export interface Balance { userId: number; balanceCents: number; }
```

## 11. Peculiaridades conocidas del backend ⚠️

Son defectos o rarezas que el frontend debe tener en cuenta hasta que se corrijan (se pueden arreglar en el backend):

- Iniciar sesión sin email verificado da `500` (texto con `User is disabled`) en vez de un 403 claro.
- Un JSON mal formado, un parámetro obligatorio que falta o un método HTTP incorrecto dan `500` en vez de `400`/`405`.
- Un token de acceso caducado da `403` con cuerpo vacío, no `401`.
- Los errores son texto plano, no JSON con código de error: para distinguir casos hay que leer el mensaje.
- Faltan pruebas con una base de datos real: los nombres exactos de los mensajes pueden variar ligeramente.

# MercaCount (backend)

Backend de **MercaCount**, una app para gestionar la compra del hogar entre varias personas: lista compartida con artículos del catálogo de Mercadona, artículos recurrentes y cálculo de cuánto paga cada uno.

Para conectar Codex desde **Perfil → Integraciones → MCP**, configura el [Worker y el backend](mcp/worker/README.md). También está disponible el [servidor MCP local](mcp/README.md).

## Comparación entre tiendas

La comparación se calcula bajo demanda en el servidor con el catálogo de la zona y el índice semántico local si está disponible. [API.md](API.md) describe la selección de alternativas, las preferencias privadas y la confirmación. La instalación requiere la migración V14. Para verificarla con PostgreSQL usa `mvn -Dtest=PriceMatcherTest,ComparisonServiceTest test` configurando una base de pruebas.

## Stack

- Java 21
- Spring Boot
- PostgreSQL 15
- Docker y Docker Compose
- Nginx (solo en producción, como proxy inverso con HTTPS)

## Requisitos

- [Java 21](https://adoptium.net/) (JDK)
- [Docker](https://docs.docker.com/get-docker/) y Docker Compose
- Maven (o el wrapper `./mvnw` incluido en el proyecto)

## Variables de entorno

Crea un archivo `.env` en la raíz del proyecto (no lo subas al repositorio). Como mínimo:

```env
MY_USER=tu_usuario
MY_PASSWORD=tu_password
MY_DATABASE=mercacount
```

Estas variables las usa `docker-compose.yml` para crear la base de datos y la aplicación para conectarse a ella. Añade aquí también cualquier otra variable que necesite tu aplicación (claves, secretos, etc.).

## Formas de arrancar el proyecto

| Modo | Base de datos | Backend | Cuándo usarlo |
|------|---------------|---------|---------------|
| A. Consola | Docker | Local (Maven / jar) | Desarrollo desde terminal |
| B. IntelliJ IDEA | Docker | Local (IntelliJ) | Desarrollo con depuración |
| C. Todo en Docker | Docker | Docker | Probar el entorno completo |
| D. Producción | Docker | Docker + Nginx | Despliegue en servidor |

### A. Base de datos en Docker y backend por consola

1. **Levanta solo la base de datos:**

   ```bash
   docker compose up -d database
   ```

   Comprueba que el contenedor está en estado `healthy`:

   ```bash
   docker compose ps
   ```

2. **Carga las variables de entorno y arranca el backend** con el perfil `dev`.

   **Linux / macOS (bash/zsh):**

   ```bash
   set -a && source .env && set +a
   ./mvnw spring-boot:run -Dspring-boot.run.arguments="--spring.profiles.active=dev --application.test-mode=true --server.address=0.0.0.0"
   ```

   > Solo para local/test: `--server.address=0.0.0.0` expone el backend en la red local (necesario para probar desde el móvil). No usar en producción. Si solo usas el navegador del propio PC, puedes omitirlo.

   **Windows (PowerShell):**

   ```powershell
   Get-Content .env | ForEach-Object {
     if ($_ -match '^\s*([^#][^=]*)=(.*)$') {
       [Environment]::SetEnvironmentVariable($matches[1].Trim(), $matches[2].Trim())
     }
   }
   .\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--spring.profiles.active=dev --application.test-mode=true --server.address=0.0.0.0"
   ```

   **Alternativa: generar el jar y ejecutarlo** (con las variables ya cargadas como arriba):

   ```bash
   ./mvnw clean package -DskipTests
   java -jar target/*.jar --spring.profiles.active=dev --application.test-mode=true --server.address=0.0.0.0
   ```

3. La API queda disponible en `http://localhost:8080` (o en `http://<IP-DE-TU-PC>:8080` desde otro dispositivo de la red).

> **Conexión a la base de datos:** al ejecutar el backend fuera de Docker, la base de datos se encuentra en `localhost:5432` (puerto publicado por el contenedor). Si tu perfil `dev` no construye la URL a partir de las variables, define además:
>
> ```env
> SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/mercacount
> SPRING_DATASOURCE_USERNAME=tu_usuario
> SPRING_DATASOURCE_PASSWORD=tu_password
> ```

### B. Desde IntelliJ IDEA

1. Levanta la base de datos:

   ```bash
   docker compose up -d database
   ```

2. Ejecuta la configuración de ejecución **`mercacount`**, que ya incluye:
   - Clase principal: `com.mercacount.Application`
   - JDK 21
   - Variables de entorno desde `$PROJECT_DIR$/.env`
   - Parámetros: `--spring.profiles.active=dev --application.test-mode=true`

### C. Todo en Docker (build local)

Construye y levanta la base de datos y el backend desde el código fuente (comportamiento por defecto):

```bash
docker compose up -d --build
```

- API: `http://localhost:8080`
- Base de datos: `localhost:5432`

En este modo el backend se conecta a la base de datos mediante el host interno `database` (ya configurado en `docker-compose.yml`).

### D. Todo en Docker (imagen de Docker Hub)

El mismo `docker-compose.yml` puede descargar la imagen publicada en lugar de compilarla. Define en `.env`:

```env
BACKEND_IMAGE=TU_USUARIO/mercacount-backend:latest
BACKEND_PULL_POLICY=always
```

Y arranca:

```bash
docker compose pull backend
docker compose up -d --no-build
```

Para volver al modo local, elimina (o comenta) esas dos variables y usa `docker compose up -d --build`.

### E. Producción (con Nginx y HTTPS)

El servicio `nginx` solo se levanta con el perfil `prod`. Requiere:

- Configuración de Nginx en `./nginx/default.conf`
- Certificados de Let's Encrypt en `/etc/letsencrypt` del servidor

```bash
docker compose --profile prod up -d --build
```

Para producción usando la imagen de Docker Hub (sin compilar en el servidor), combina el perfil con la configuración del apartado D:

```bash
docker compose --profile prod pull
docker compose --profile prod up -d --no-build
```

Puertos expuestos: `80` (HTTP) y `443` (HTTPS).

## Publicar en Docker Hub y desplegar en otro servidor

En vez de construir la imagen en cada servidor, puedes compilarla una vez, subirla a Docker Hub y descargarla ya hecha donde la necesites. El `docker-compose.yml` del repositorio ya soporta ambos modos mediante variables.

### 1. Construir y etiquetar la imagen

El `dockerfile` del proyecto compila el backend y genera la imagen final. Etiquétala con tu usuario de Docker Hub y una versión:

```bash
docker build -f dockerfile -t TU_USUARIO/mercacount-backend:1.0 .
```

> Usa siempre una etiqueta de versión (`1.0`, `2026-06`, etc.). Evita depender solo de `latest`: con una versión concreta sabes qué hay desplegado y puedes volver atrás.

### 2. Iniciar sesión y subir la imagen

```bash
docker login
docker push TU_USUARIO/mercacount-backend:1.0
```

Opcionalmente publica también `latest`:

```bash
docker tag TU_USUARIO/mercacount-backend:1.0 TU_USUARIO/mercacount-backend:latest
docker push TU_USUARIO/mercacount-backend:latest
```

La imagen queda disponible en `https://hub.docker.com/r/TU_USUARIO/mercacount-backend`.

### 3. Preparar el otro servidor

El servidor solo necesita Docker y Docker Compose instalados. Crea una carpeta para el despliegue:

```bash
mkdir -p ~/mercacount && cd ~/mercacount
```

Copia estos archivos desde el repositorio (o clónalo): `docker-compose.yml`, `.env.example` y, si usarás HTTPS, la carpeta `nginx/`.

Copia `.env.example` como `.env` y rellena los valores de ese entorno. Como mínimo:

```env
MY_USER=mercacount
MY_PASSWORD=una_password_segura
MY_DATABASE=mercacount
JWT_SECRET=un_secreto_largo_y_aleatorio_de_32_o_mas_caracteres

# Usar la imagen publicada en Docker Hub (en vez de build local)
BACKEND_IMAGE=TU_USUARIO/mercacount-backend:1.0
BACKEND_PULL_POLICY=always
```

> En un servidor público, quita el bloque `ports` del servicio `database` en `docker-compose.yml` para no exponer PostgreSQL a internet: el backend ya lo alcanza por la red interna `mercacount-network`.

### 4. Descargar la imagen y arrancar

```bash
docker compose pull backend
docker compose up -d --no-build
docker compose ps
```

La API quedará en `http://<IP-DEL-SERVIDOR>:8080`. Para producción con Nginx y HTTPS, añade la carpeta `./nginx` y los certificados (ver apartado E) y arranca con `docker compose --profile prod pull && docker compose --profile prod up -d --no-build`.

### 5. Actualizar a una versión nueva

En tu máquina sube una etiqueta nueva:

```bash
docker build -f dockerfile -t TU_USUARIO/mercacount-backend:1.1 .
docker push TU_USUARIO/mercacount-backend:1.1
```

En el servidor, actualiza `BACKEND_IMAGE` en `.env` a la nueva etiqueta y recarga:

```bash
docker compose pull backend
docker compose up -d --no-build
```

> El volumen `postgres_data` conserva los datos entre despliegues. Si usas un repositorio privado de Docker Hub, ejecuta también `docker login` en el servidor antes de `docker compose pull`.

## Comandos útiles

```bash
# Ver logs
docker compose logs -f database
docker compose logs -f backend

# Parar los contenedores (conserva los datos)
docker compose down

# Parar y borrar también el volumen de la base de datos (¡borra los datos!)
docker compose down -v

# Entrar a la base de datos con psql
docker exec -it mercacount-db psql -U $MY_USER -d $MY_DATABASE
```

## Estructura de servicios (Docker Compose)

| Servicio | Contenedor | Puerto | Descripción |
|----------|------------|--------|-------------|
| `database` | `mercacount-db` | 5432 | PostgreSQL 15 con volumen persistente `postgres_data` |
| `backend` | `mercacount-backend` | 8080 | API Spring Boot (build local por defecto; imagen Docker Hub si defines `BACKEND_IMAGE`) |
| `nginx` | `mercacount-nginx` | 80, 443 | Proxy inverso con HTTPS (solo perfil `prod`) |

## Solución de problemas

- **`Connection refused` a la base de datos al arrancar por consola:** comprueba que el contenedor `mercacount-db` está `healthy` y que la URL apunta a `localhost`, no a `database`.
- **El puerto 5432 ya está en uso:** tienes otro PostgreSQL local corriendo. Páralo o cambia el puerto publicado en `docker-compose.yml` (por ejemplo `"5433:5432"`) y ajusta la URL JDBC.
- **Las variables de entorno no se leen en consola:** Spring Boot no carga `.env` por sí solo; expórtalas antes de arrancar (ver modo A).
- **Cambié las credenciales de la base de datos y no funcionan:** PostgreSQL solo aplica `POSTGRES_USER`/`POSTGRES_PASSWORD` al crear el volumen. Ejecuta `docker compose down -v` para recrearlo.

## OAuth del servidor MCP

El emisor es `https://api.mercacount.app` y el recurso exacto es `https://www.mercacount.app/mcp`. Aplica Flyway V5 antes de habilitar OAuth. Comprueba que el proxy conserva cabeceras, cookies y cuerpos de formulario. Evita registrar parámetros, cuerpos y cabeceras sensibles. Conserva los secretos de perfil y cifrado del [Worker](mcp/worker/README.md).

1. Configura `MCP_PROFILE_KEY` y `MCP_WORKER_URL` para el perfil. Genera por separado `MCP_OAUTH_KEY` para cifrar las autorizaciones y `MCP_INTROSPECTION_SECRET` para la introspección, cada uno con `openssl rand -hex 32`. Guarda ambos en el gestor de secretos. Comparte únicamente el segundo con el Worker, con el mismo nombre.
2. Define `MCP_OAUTH_CLIENTS` como una matriz JSON de objetos con `id`, `name` y `redirectUri` exactos. El ejemplo de `.env.example` usa el documento público de ChatGPT. Confirma la URL mostrada en tu cliente. Para clientes públicos con ID HTTPS se verifica el documento CIMD al arrancar. Si falla la verificación se interrumpe el arranque. Solo se admiten clientes configurados. Los públicos usan `none` y deben volver a autorizarse al vencer el acceso. Los confidenciales añaden `secret` aleatorio al objeto mediante el gestor de secretos, usan `client_secret_basic` y pueden pedir `offline_access` para renovación rotatoria.
3. Activa `MCP_OAUTH_ENABLED=true` en Spring y `OAUTH_ENABLED=true` en el Worker tras probar el flujo en un entorno separado. Mantén `MCP_CART_WRITE_ENABLED=false` y `CART_WRITE_ENABLED=false` hasta probar la aprobación humana y el consumo único. Para habilitar escritura activa ambos, solicita las dos lecturas junto a `cart:write` y autoriza de nuevo.
4. Si necesitas revertir, desactiva primero ambos interruptores del Worker y los de Spring. Reinicia los servicios y verifica que se retiran los dos documentos de descubrimiento. Desactivar detiene el acceso y conserva los registros. Para retirar definitivamente **todas** las autorizaciones OAuth antes de reactivar, ejecuta en una transacción `DELETE FROM mcp_consent` y `DELETE FROM mcp_grant` en la base afectada. Esto conserva las claves de perfil y las sesiones cifradas. Mantén una versión del Worker que separe revocación y desconexión.

Las pruebas OAuth de `mvn test` usan una base efímera y clientes simulados. La suite completa requiere configurar una base PostgreSQL de pruebas. Para validar también los documentos públicos de ChatGPT y Claude con sus URL de retorno, ejecuta `mvn test -Dtest=CimdTest -Dmcp.liveMetadata=true`. Esta comprobación no inicia sesión en los clientes. El código caduca en un minuto, el acceso en diez minutos y la renovación en treinta días. El parámetro `resource` es obligatorio al autorizar, intercambiar y renovar. La revocación desde Perfil está disponible para cualquier cliente. El endpoint de revocación requiere autenticación del cliente confidencial.

Para limitar el piloto, define `MCP_OAUTH_PILOT_IDS` con los identificadores numéricos de los usuarios separados por comas antes de activar OAuth. Si se omite o está vacío, cualquier usuario autenticado puede autorizar los clientes configurados. Al retirar un usuario de la lista y reiniciar Spring se bloquean también sus tokens existentes. Sus claves personales y sesiones siguen disponibles. Revoca sus autorizaciones antes de ampliar el piloto si el bloqueo debe ser permanente.

## Búsqueda semántica

MiniLM multilingüe cuantizado funciona localmente en CPU x86-64. El modelo y el tokenizador se descargan una vez y se comprueban con SHA-256. Para ejecutar junto a Spring en la misma máquina con Python 3.12:

```bash
python3 -m venv semantic/.venv
semantic/.venv/bin/pip install -r semantic/requirements.txt
sh semantic/download.sh
semantic/.venv/bin/python semantic/embed.py
```

Con Docker Compose se puede usar `docker compose -f docker-compose.yml -f compose.semantic.yml up -d --build backend semantic`. El servicio escucha en el bucle local del backend. La opción `CATALOG_EMBED_URL` apunta por defecto a `http://127.0.0.1:8765/embed`. Usa un valor vacío para deshabilitarlo. El índice se reconstruye al iniciar en memoria y se refresca cada minuto. El primer arranque puede tardar según el catálogo. Se puede montar un índice JSONL de pares [nombre normalizado, vector de 384 valores] del mismo modelo mediante CATALOG_VECTORS en el contenedor. Las consultas esperan hasta 350 ms al modelo. Si falla, se aplican las reglas de texto y categorías.

Con PostgreSQL de pruebas y el servicio local activos, ejecuta `TEST_EMBED_URL=http://127.0.0.1:8765/embed mvn test` para incluir la comprobación de similitud con el modelo real.

## Uso de las listas

Desde la raíz del backend, ejecuta `psql -X -v ON_ERROR_STOP=1 -f tools/shopping_metrics.sql` con una conexión local de lectura. [El informe](tools/shopping_metrics.sql) agrupa por lunes UTC de creación desde V25. Solo incluye listas conservadas. Es interno y no atribuye altas a la web pública.

- `created_lists` incluye copias y listas posteriores. `repeat_purchase_lists` cuenta las que conservan al menos dos pedidos, sin plazo fijo.
- `eligible_first_lists` cuenta primeras listas con siete días completos. Divide `shared` entre ese total para medir dos aportantes distintos durante esos siete días. `single_contributor` cuenta un único aportante, aunque haya más miembros. La suma de ambos mide listas iniciadas. Las invitaciones por sí solas no cuentan.
- La segunda aportación de una persona distinta inicia el seguimiento. Divide `returned_w2` entre `eligible_w2` y `returned_w4` entre `eligible_w4`. Cada denominador exige 14 o 28 días completos desde la activación. Los retornos son altas de artículos o cierres en los días 8–14 y 22–28, en bloques de 24 horas. Las reactivaciones automáticas modifican filas existentes y no cuentan. Sin denominador, deja la tasa sin calcular.

[V25](src/main/resources/db/migration/V25__shopping_metrics.sql) conserva indicadores en la cuenta, la pertenencia y la lista, y el instante de activación en la lista. Se eliminan con sus filas. Si el primer aportante sale antes de que participe otro, se pierde su marca de miembro. Los creadores que ya no conservaban listas al migrar pueden figurar como nuevos. Un cambio de propietario posterior conserva la clasificación original. Cada lista es una aproximación al hogar.

En una base **desechable vacía** ya migrada, ejecuta `psql -X -f tools/test_shopping_metrics.sql` desde la raíz para comprobar las ventanas, las compras y las recurrencias.

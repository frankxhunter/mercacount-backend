# Guía del backend MercaCount

Este repositorio contiene Spring Boot, PostgreSQL, el servidor MCP local y el Worker remoto. Si existe el espacio completo, consulta también `../AGENTS.md` y `../docs/STATUS.md`. Comprueba `git status -sb` antes de editar y conserva cambios locales.

## Orientación

- Consulta [README](README.md) para arrancar con Java 21 y PostgreSQL 15. Revisa [API.md](API.md) para rutas, autorizaciones y ejemplos.
- En [com.mercacount](src/main/java/com/mercacount) sigue controllers e impl, dto, services, repositories y models. Comprueba el usuario actual y el acceso a la lista antes de operar sobre sus datos. Prueba también con otro usuario sin acceso.
- Para cambiar el esquema añade la siguiente versión libre en [Flyway](src/main/resources/db/migration). Conserva migraciones ya aplicadas. Verifica una instalación limpia y la actualización desde la anterior.
- En catálogo consulta [CATALOGO.md](docs/CATALOGO.md). Al cambiar precios, vigencia o proveedores prueba búsqueda por zona, listas existentes y pedidos históricos.
- Para MCP distingue [servidor local](mcp/README.md) y [Worker](mcp/worker/README.md). Contrasta permisos y estados con oauth/ListProposals.java y ListPlan.java. Comprueba idempotencia, expiración y aislamiento de usuarios.

## Comprobaciones según el cambio

Desde la raíz ejecuta `mvn test` para Java. Para limitar el ciclo de desarrollo usa, por ejemplo, `mvn -Dtest=ListPlanTest test`.

Desde `mcp/` usa Node 24, `npm ci` al instalar dependencias, `npm test` para las herramientas y `npm run worker:build` para validar el Worker sin publicarlo. Para integración OAuth empaqueta primero desde la raíz con `mvn -DskipTests package` y ejecuta `npm run test:oauth` desde mcp con Docker disponible. Consulta los requisitos de red del README del Worker.

## Al cerrar

Actualiza API.md si cambia el contrato y revisa los clientes Angular y MCP afectados. Mantén esta guía y los README al día cuando cambien comandos o comportamientos. Si existe `../docs/` actualiza las guías compartidas afectadas y el estado verificable. No guardes secretos. Usa commits cortos de una línea y PR con título corto, descripción vacía y solo cambios solicitados. Separa los planes.

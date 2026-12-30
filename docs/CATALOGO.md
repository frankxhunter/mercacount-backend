# Catálogo de Mercadona: qué está verificado y qué no

La API de `tienda.mercadona.es/api` es **privada y no oficial**. El código está aislado en
`com.mercacount.catalog.mercadona` (cliente, mapper y adaptador) para poder arreglarlo sin tocar el resto.

## Cómo funciona

1. El usuario guarda su código postal (`PATCH /api/me`). Se traduce a almacén **una sola vez**
   (`POST /api/postal-codes/actions/change-pc/`, el almacén viene en la cabecera `x-customer-wh`) y se cachea
   en `postal_code_warehouses`.
2. La primera vez que se usa un almacén se descarga su catálogo en segundo plano (una petición por subcategoría,
   con pausa de 300 ms). Después se refresca cada noche (`catalog.sync-cron`).
3. `GET /api/catalog/search?q=` busca en la BD propia (sin acentos) en el almacén del usuario. Mientras el catálogo
   se descarga responde 503.
4. Los productos que desaparecen se **desactivan**, no se borran. Si una sincronización trae menos de la mitad de
   los productos anteriores, no se desactiva nada (posible cambio de la API).

## Sin verificar (comprobar con una respuesta real)

- Nombre del campo del cuerpo en `change-pc` (`new_postal_code` está puesto de memoria).
- Nombres de los campos JSON del mapper (`display_name`, `price_instructions.unit_price`, `thumbnail`...).
- Productos a granel/por peso: `unit_price` puede no ser el precio por kg. Hay que ver cómo se expresa en la respuesta
  real antes de repartir costes con ellos.
- Términos de uso de Mercadona para una app pública.

## Probar a mano

```bash
curl -i -X POST https://tienda.mercadona.es/api/postal-codes/actions/change-pc/ \
  -H 'Content-Type: application/json' -d '{"new_postal_code":"08001"}'   # mira la cabecera x-customer-wh
curl 'https://tienda.mercadona.es/api/categories/?lang=es&wh=bcn1' | head -c 1500
```
Guarda las respuestas reales en `src/test/resources/` y úsalas en `MercadonaProductMapperTest`.

Aviso: un código de almacén que no existe NO da error, devuelve el catálogo de Valencia. Por eso solo se usan
códigos devueltos por `change-pc`, nunca escritos por el usuario.

## Carrefour y Dia

Carrefour usa el catálogo de referencia de [ORDO](https://www.ordomarket.es/). La importación comprueba la versión de los precios y los recuentos antes de escribir en PostgreSQL. El [aviso legal de ORDO](https://www.ordomarket.es/aviso-legal) pide evitar la sobrecarga automatizada y atribuye los datos e imágenes a sus respectivos titulares. La licencia ODbL que menciona corresponde a Open Food Facts. No se encontró una licencia específica para reutilizar el catálogo de precios.

Para Dia hace falta `curl` en el PATH del backend, incluido en la imagen Temurin Jammy actual. Se prepara una sesión anónima temporal con el código postal de reparto y se envía el término por HTTPS. Si la tienda devuelve otra zona, se descartan sus precios. El comparador usa los nombres del catálogo sin enviar nombres de listas ni datos de los miembros. Se piden hasta 100 productos. Si el precio es exclusivo del Club Dia se usa el precio sin descuento. Las referencias caducan a las 24 horas y se pueden volver a consultar. En el cierre se exige un precio de tique positivo si ha vencido el precio.

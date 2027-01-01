# Catálogo de Mercadona: qué está verificado y qué no

La API de `tienda.mercadona.es/api` es **privada y no oficial**. El código está aislado en
`com.mercacount.catalog.mercadona` (cliente, mapper y adaptador) para poder arreglarlo sin tocar el resto.

## Cómo funciona

1. El usuario guarda su código postal (`PATCH /api/me`). Se traduce a almacén y se vuelve a consultar pasadas 24 horas
   (`POST /api/postal-codes/actions/change-pc/`, el almacén viene en la cabecera `x-customer-wh`) y se cachea
   en `postal_code_warehouses`.
2. La primera vez que se usa un almacén se descarga su catálogo en segundo plano (una petición por subcategoría,
   con pausa de 300 ms). Después se refresca cada noche (`catalog.sync-cron`).
3. `GET /api/catalog/search?q=` busca en la BD propia (sin acentos) en el almacén del usuario. Mientras el catálogo
   se descarga responde 503.
4. Los productos que desaparecen se **desactivan**, no se borran. Si una sincronización trae menos de la mitad de
   los productos anteriores, no se desactiva nada (posible cambio de la API).

## Comprobaciones del 1 de enero de 2027

`new_postal_code` devolvió los almacenes 3441 y 4111 para 08203 y 08205. En la categoría 27, el plátano de 0,154 kg a 2,45 €/kg tenía un `unit_price` estimado de 0,38 €. En productos de peso aproximado en kg se comprueba que el importe por pieza sea coherente con `unit_size` y `bulk_price` con un céntimo de tolerancia. Quedan pendientes el contraste en caja y las condiciones de reutilización.

## Probar a mano

```bash
curl -i -X POST https://tienda.mercadona.es/api/postal-codes/actions/change-pc/ \
  -H 'Content-Type: application/json' -d '{"new_postal_code":"08001"}'   # mira la cabecera x-customer-wh
curl 'https://tienda.mercadona.es/api/categories/?lang=es&wh=3441' | head -c 1500
```
Guarda las respuestas reales en `src/test/resources/` y úsalas en `MercadonaProductMapperTest`.

Aviso: un código de almacén que no existe NO da error, devuelve el catálogo de Valencia. Por eso solo se usan
códigos devueltos por `change-pc`, nunca escritos por el usuario.

## Carrefour y Dia

Carrefour usa el catálogo de referencia de [ORDO](https://www.ordomarket.es/). La importación comprueba la versión de los precios, la antigüedad de `gen` en `prices.json` (máximo 48 horas) y los recuentos antes de escribir en PostgreSQL. El [aviso legal de ORDO](https://www.ordomarket.es/aviso-legal) pide evitar la sobrecarga automatizada y atribuye los datos e imágenes a sus respectivos titulares. La licencia ODbL que menciona corresponde a Open Food Facts. No se encontró una licencia específica para reutilizar el catálogo de precios.

Para Dia hace falta `curl` en el PATH del backend, incluido en la imagen Temurin Jammy actual. Se prepara una sesión anónima temporal con el código postal de reparto y se envía el término por HTTPS. Si la tienda devuelve otra zona, se descartan sus precios. El comparador usa los nombres del catálogo sin enviar nombres de listas ni datos de los miembros. Se piden hasta cuatro páginas de 100 productos en seis segundos. Se validan la zona y la paginación en cada respuesta. Si el precio es exclusivo del Club Dia se usa el precio sin descuento. Las referencias caducan a las 24 horas y se pueden volver a consultar. En el cierre se exige un precio de tique positivo si ha vencido el precio.

## Control de calidad

Con la programación del catálogo activa, cada lunes a las 09:00 de Madrid se registra por cadena la proporción de referencias activas con importe vigente, su edad media y las diferencias unitarias en los precios escritos a mano durante la semana anterior. Los umbrales de aviso son provisionales. Se avisa por debajo del 90 % de vigencia o por encima del 10 % de diferencias con al menos 20 importes introducidos. Esta muestra está sesgada hacia las correcciones. No estima la tasa de error en caja.

Tras verificar una incidencia se puede pausar una cadena en el ahorro local con `INSERT INTO paused_price_sources(store) VALUES ('dia') ON CONFLICT DO NOTHING`. Para reactivarla tras validar la fuente, usar `DELETE FROM paused_price_sources WHERE store='dia'`. Son operaciones administrativas. La pausa mantiene las referencias visibles y anula las revisiones anteriores de esa cadena. La falta de precisión en caja requiere revisión humana.

### Piloto

Desde el backend, generar una hoja por muestra y fijar las referencias antes de comprobar los precios. Mantener los CSV fuera del repositorio. Registrar solo referencias de catálogo y zonas de ensayo, sin fotografías ni identificadores personales.

```sh
python3 tools/price_audit.py --template > /tmp/price-sample.csv
python3 tools/price_audit.py --template > /tmp/price-control.csv
python3 tools/price_audit.py /tmp/price-sample.csv /tmp/price-control.csv
python3 -B -m unittest discover -s tools -p test_price_audit.py
```

- Las 320 filas de cada hoja cubren dos zonas A y B, cuatro cadenas, veinte referencias y dos días. Repetir SKU, formato, sucursal o almacén, canal y cantidad. Usar ISO 8601 con huso en observed_at. Anotar condiciones y los importes totales de la misma cantidad en céntimos. La segunda hoja requiere referencias nuevas.
- Indicar usable, expired, missing o unverified en status. Para usable se exige app_cents. Rellenar source_cents y receipt_cents solo si hay contraste en el mismo intervalo y condiciones. Anotar el motivo en cause con una categoría sin datos personales.
- En match usar accepted o rejected solo tras revisar un par automático. En local_error indicar zone, expired o conditions si hubo recomendación indebida. En basket_result registrar una sola vez cada cesta recomendada, con saved, misleading (empate o pérdida) o unchecked. Para verificarla se necesitan importes simultáneos de todas las tiendas.
- El informe agrupa por cadena, zona y canal. La diferencia es aplicación menos referencia. Una media nula indica ausencia de comprobaciones. Se devuelve código 1 ante errores locales, cestas engañosas, pares rechazados, cobertura inferior al 90 %, falta de contraste de la fuente o diferencias con ella. Revisar también el número de casos sin verificar y los denominadores antes de calibrar.

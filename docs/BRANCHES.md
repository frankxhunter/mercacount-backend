# Directorio de sucursales

Lidl Plus ofrece sucursales y catálogos por tienda. Mercadona ofrece un catálogo online por zona de reparto. En Mercadona y Dia la sucursal elegida identifica la zona de reparto para la consulta online. En Carrefour solo sirve como referencia geográfica y los precios de ORDO siguen siendo nacionales. Varias tiendas pueden compartir catálogo y algunas zonas no tienen reparto.

## Datos locales

En `src/main/resources/branches` se generaron los TSV postales y de Mercadona el 27 de diciembre de 2026 y los de Dia y Carrefour con datos del 29 de diciembre de 2026. Los tres directorios derivados de OpenStreetMap se distribuyen bajo [ODbL](https://opendatacommons.org/licenses/odbl/1-0/), © [colaboradores de OpenStreetMap](https://www.openstreetmap.org/copyright). Los puntos postales proceden de [GeoNames](https://www.geonames.org/) bajo [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Para las zonas se emplean geometrías del CNIG procesadas por [Íñigo Flores](https://github.com/inigoflores/ds-codigos-postales). Los datos pueden estar incompletos. No se envía la ubicación de los usuarios a estos proveedores.

El 30 de diciembre de 2026 se corrigió la ficha de Dia de 08204 según el [directorio de Dia](https://www.dia.es/tiendas/buscador-tiendas/barcelona/sabadell/08204) y el [portal 51 de Fontanella en CartoCiudad del IGN](https://www.cartociudad.es/geocoder/api/geocoder/find?q=Calle%20Fontanella%2051%2C%20Sabadell). Se conserva la clave interna `n3149672982` para las zonas ya guardadas. Al regenerar, revisa si la tienda 8153 ya aparece en origen con la dirección correcta para evitar duplicados.

## Actualización

Prepara un directorio temporal con los archivos siguientes.

- [ES.zip de GeoNames](https://download.geonames.org/export/zip/ES.zip).
- [Geometrías postales](https://github.com/inigoflores/ds-codigos-postales/tree/master/data/codigos_postales) con nombres cp.shp, cp.shx y cp.dbf.
- Respuestas JSON de [Overpass](https://overpass-api.de/api/interpreter) en `shops` y `roads`, respectivamente.

```
[out:json][timeout:85];
area["ISO3166-1"="ES"][admin_level=2]->.es;
nwr["shop"="supermarket"]["name"~"Mercadona",i](area.es);
out center;
```

```
[out:json][timeout:90];
area["ISO3166-1"="ES"][admin_level=2]->.es;
nwr["shop"="supermarket"]["name"~"Mercadona",i](area.es)->.shops;
way(around.shops:80)["highway"]["name"];
out tags geom;
```

Con Python 3, shapely 2 y pyshp, ejecuta `python3 tools/branches.py DIRECTORIO` desde el backend. Revisa las diferencias, en particular las bajas de identificadores usados en perfiles, antes de publicar. Si cambia un identificador preserva su correspondencia mediante migración. Vuelve a ejecutar las pruebas de catálogo y actualiza la fecha de esta guía.

Para actualizar los directorios de Dia y Carrefour, usa los mismos dos archivos de Overpass sustituyendo el selector de Mercadona en ambas consultas por el siguiente selector.

```
nwr["shop"~"supermarket|convenience|hypermarket"]["name"~"^(Dia($| )|Supermercados Dia|Carrefour)",i](area.es)
```

Conserva el sufijo `;` o `->.shops;` de cada consulta. Ejecuta `python3 tools/branches.py DIRECTORIO dia` y `python3 tools/branches.py DIRECTORIO carrefour`. Estos comandos conservan el directorio de Mercadona y los puntos postales. Los datos del 29 de diciembre incluyen 1.847 referencias de Dia y 1.002 de Carrefour.

El proceso usa el código de la ficha o, si falta, el polígono que contiene el punto. Ante una calle desconocida muestra «Cerca de» y la vía próxima o las coordenadas del establecimiento. La distancia usa un punto representativo del código postal (mediana de las coordenadas disponibles) y es orientativa.

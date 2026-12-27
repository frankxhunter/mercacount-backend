# Directorio de sucursales

Lidl Plus ofrece sucursales y catálogos por tienda. Mercadona ofrece un catálogo online por zona de reparto. El nombre que mostramos para Mercadona es una referencia geográfica de MercaCount. Varias tiendas pueden compartir catálogo y algunas zonas no tienen reparto.

## Datos locales

Los TSV en `src/main/resources/branches` se generaron el 27 de diciembre de 2026. El directorio derivado de Mercadona se distribuye bajo [ODbL](https://opendatacommons.org/licenses/odbl/1-0/), © [colaboradores de OpenStreetMap](https://www.openstreetmap.org/copyright). Los puntos postales proceden de [GeoNames](https://www.geonames.org/) bajo [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Para las zonas se emplean geometrías del CNIG procesadas por [Íñigo Flores](https://github.com/inigoflores/ds-codigos-postales). Los datos pueden estar incompletos. No se envía la ubicación de los usuarios a estos proveedores.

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

El proceso usa el código de la ficha o, si falta, el polígono que contiene el punto. Ante una calle desconocida muestra «Cerca de» y la vía próxima o las coordenadas del establecimiento. La distancia usa un punto representativo del código postal (mediana de las coordenadas disponibles) y es orientativa.

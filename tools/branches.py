"""Rebuild branch data from local source files. See docs/BRANCHES.md."""
import json
import sys
import zipfile
from collections import defaultdict
from pathlib import Path
from statistics import median

import shapefile
from shapely import Point, LineString, STRtree
from shapely.geometry import shape

source = Path(sys.argv[1])
output = Path(__file__).resolve().parents[1] / 'src/main/resources/branches'
locations = defaultdict(list)
with zipfile.ZipFile(source / 'ES.zip') as archive:
    for row in archive.read('ES.txt').decode().splitlines():
        fields = row.split('\t')
        if fields[9] and fields[10]:
            locations[fields[1]].append((fields[2], float(fields[9]), float(fields[10])))

chain = sys.argv[2] if len(sys.argv) > 2 else 'mercadona'
if chain not in ('mercadona', 'dia', 'carrefour'):
    raise ValueError('Unknown chain')
if chain == 'mercadona':
    with (output / 'postal.tsv').open('w') as f:
        for cp, points in sorted(locations.items()):
            print(cp, median(p[1] for p in points), median(p[2] for p in points), sep='\t', file=f)

zones = shapefile.Reader(str(source / 'cp.shp'))
codes = [r[1] for r in zones.records()]
polygons = STRtree([shape(s.__geo_interface__) for s in zones.shapes()])
roads = json.loads((source / 'roads').read_text())['elements']
streets = STRtree([LineString([(p['lon'], p['lat']) for p in r['geometry']]) for r in roads])
rows = []
for item in json.loads((source / 'shops').read_text())['elements']:
    t = item['tags']
    if chain != 'mercadona' and (chain == 'carrefour') != t['name'].lower().startswith('carrefour'):
        continue
    pos = item.get('center', item)
    lat, lon = pos['lat'], pos['lon']
    point = Point(lon, lat)
    cp = t.get('addr:postcode', '')
    if cp not in locations:
        hits = polygons.query(point, predicate='intersects')
        if not len(hits):
            continue
        cp = codes[min(hits)]
    if not cp.isdigit() or len(cp) != 5:
        continue
    city = t.get('addr:city')
    if not city and locations[cp]:
        city = min(locations[cp], key=lambda p: (p[1]-lat)**2 + (p[2]-lon)**2)[0]
    address = t.get('addr:street')
    if address and t.get('addr:housenumber'):
        address += ', ' + t['addr:housenumber']
    if not address:
        i = streets.nearest(point)
        if streets.geometries[i].distance(point) < 0.0015:
            address = 'Cerca de ' + roads[i]['tags']['name']
    code = item['type'][0] + str(item['id'])
    # Keep the saved zone identifier for Dia 8153. See docs/BRANCHES.md.
    if chain == 'dia' and code == 'n3149672982' and cp == '08204':
        address, lat, lon = 'Carrer de Fontanella, 51', 41.5291097, 2.1143066
    rows.append((code, cp, city or cp, address or f'{lat:.4f}, {lon:.4f}', lat, lon))
if len(rows) < {'mercadona': 1400, 'dia': 1500, 'carrefour': 800}[chain]:
    raise ValueError('Incomplete directory')
with (output / f'{chain}.tsv').open('w') as f:
    for row in sorted(rows):
        print(*row, sep='\t', file=f)

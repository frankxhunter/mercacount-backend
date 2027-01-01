"""Generate or audit a two-day price sample. Only anonymous product data."""
import csv
import json
import sys
from collections import Counter, defaultdict
from datetime import datetime
from itertools import product

STORES = ('mercadona', 'lidl', 'dia', 'carrefour')
FIELDS = ('zone store slot day sku format branch channel observed_at conditions quantity status '
          'app_cents source_cents receipt_cents cause match local_error basket_result').split()


def template(out):
    writer = csv.writer(out)
    writer.writerow(FIELDS)
    for key in product(('A', 'B'), STORES, range(1, 21), (1, 2)):
        writer.writerow([*key, *[''] * (len(FIELDS) - 4)])


def positive(value):
    if not value.isdecimal() or int(value) <= 0:
        raise ValueError('Se requiere un entero positivo')
    return int(value)


def audit(stream):
    expected = set(product(('A', 'B'), STORES, map(str, range(1, 21)), ('1', '2')))
    dates, slots, unique = {}, {}, set()
    groups = defaultdict(Counter)
    causes = Counter()
    for n, row in enumerate(csv.DictReader(stream), 2):
        zone, store, slot, day = key = tuple(row[k] for k in FIELDS[:4])
        if key not in expected or not all(row[k] for k in FIELDS[4:12]):
            raise ValueError(f'Fila {n} incompleta o repetida')
        expected.remove(key)
        time = datetime.fromisoformat(row['observed_at'])
        identity = tuple(row[k] for k in ('sku', 'format', 'branch', 'channel', 'quantity'))
        if (time.tzinfo is None or dates.setdefault(day, time.date()) != time.date()
                or slots.setdefault(key[:3], identity) != identity or (zone, store, row['sku'], day) in unique):
            raise ValueError(f'Fila {n} fuera de la muestra fija')
        unique.add((zone, store, row['sku'], day))
        positive(row['quantity'])
        stats = groups['/'.join((store, zone, row['channel']))]
        stats['planned'] += 1
        status = row['status']
        if status not in ('usable', 'missing', 'expired', 'unverified'):
            raise ValueError(f'Estado inválido en fila {n}')
        stats[status] += 1
        if status == 'usable':
            amount = positive(row['app_cents'])
            for ref in ('source', 'receipt'):
                if not row[ref + '_cents']:
                    continue
                delta = amount - positive(row[ref + '_cents'])
                stats[ref + '_checked'] += 1
                stats[ref + '_equal'] += delta == 0
                stats[ref + '_absolute_cents'] += abs(delta)
                stats[ref + '_signed_cents'] += delta
                causes[row['cause'] or 'unknown'] += abs(delta)
        for field, labels in [('match', ('accepted', 'rejected')), ('basket_result', ('saved', 'misleading', 'unchecked')),
                              ('local_error', ('zone', 'expired', 'conditions'))]:
            if row[field]:
                if row[field] not in labels:
                    raise ValueError(f'{field} inválido en fila {n}')
                stats[field] += 1
                stats[row[field]] += 1
    if expected or len(set(dates.values())) != 2:
        raise ValueError('Se necesitan 320 observaciones en dos días distintos')
    alerts = []
    for group, stats in groups.items():
        for ref in ('source', 'receipt'):
            checked = stats[ref + '_checked']
            stats[ref + '_mae_cents'] = stats[ref + '_absolute_cents'] / checked if checked else None
        stats['verified_baskets'] = stats['saved'] + stats['misleading']
        if (stats['local_error'] or stats['misleading'] or stats['rejected']
                or stats['usable'] * 10 < stats['planned'] * 9
                or not stats['source_checked'] or stats['source_equal'] != stats['source_checked']):
            alerts.append(group)
    return {'groups': groups, 'absolute_cents_by_cause': causes, 'alerts': alerts}, set((z, s, sku) for z, s, sku, _ in unique)


if __name__ == '__main__':
    if sys.argv[1:] == ['--template']:
        template(sys.stdout)
    elif len(sys.argv) in (2, 3):
        previous = set()
        failed = False
        for path in sys.argv[1:]:
            with open(path, newline='', encoding='utf-8-sig') as source:
                report, selected = audit(source)
            if previous & selected:
                sys.exit('La segunda muestra debe incluir referencias nuevas')
            previous = selected
            print(json.dumps(report, indent=2, sort_keys=True))
            failed |= bool(report['alerts'])
        sys.exit(int(failed))
    else:
        sys.exit('price_audit.py --template | sample.csv [control.csv]')

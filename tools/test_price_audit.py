import csv
import io
import unittest

from price_audit import audit, template


def sample(mutate):
    raw = io.StringIO()
    template(raw)
    raw.seek(0)
    reader = csv.DictReader(raw)
    result = io.StringIO()
    writer = csv.DictWriter(result, reader.fieldnames)
    writer.writeheader()
    for i, row in enumerate(reader):
        row.update(sku=row['slot'], format='1 kg', branch='test', channel='online',
                   observed_at=f"2027-01-0{row['day']}T10:00:00+01:00", conditions='ordinary',
                   quantity='1', status='usable', app_cents='100', source_cents='100')
        mutate(i, row)
        writer.writerow(row)
    result.seek(0)
    return result


class AuditTest(unittest.TestCase):
    def test_coverage_and_no_receipt_inference(self):
        report, selected = audit(sample(lambda i, row: None))
        self.assertEqual(len(selected), 160)
        self.assertEqual(report['alerts'], [])
        self.assertEqual(len(report['groups']), 8)
        for group in report['groups'].values():
            self.assertEqual(group['source_equal'], 40)
            self.assertIsNone(group['receipt_mae_cents'])

    def test_flags_wrong_recommendation_and_measures_signed_error(self):
        def change(i, row):
            if i == 0:
                row.update(receipt_cents='105', local_error='zone', basket_result='misleading')
            if i == 1:
                row.update(status='expired', app_cents='')
        report, _ = audit(sample(change))
        self.assertEqual(report['alerts'], ['mercadona/A/online'])
        group = report['groups'][report['alerts'][0]]
        self.assertEqual(group['receipt_signed_cents'], -5)
        self.assertEqual(group['receipt_mae_cents'], 5)
        self.assertEqual(group['usable'], 39)
        self.assertEqual(group['verified_baskets'], 1)

    def test_different_sku_on_second_day_rejected(self):
        with self.assertRaises(ValueError):
            audit(sample(lambda i, row: row.update(sku='other') if i == 1 else None))

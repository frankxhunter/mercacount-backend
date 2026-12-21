ALTER TABLE orders ADD COLUMN purchase_date DATE;
UPDATE orders SET purchase_date = (created_at AT TIME ZONE 'Europe/Madrid')::date;
ALTER TABLE orders ALTER COLUMN purchase_date SET NOT NULL;

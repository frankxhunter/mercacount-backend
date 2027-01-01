-- Nunca renovar al migrar. Conservar cualquier límite anterior más estricto.
UPDATE products p
SET valid_until = LEAST(p.valid_until, p.last_synced_at +
    CASE WHEN w.store = 'dia' THEN interval '24 hours' ELSE interval '48 hours' END)
FROM warehouses w WHERE w.id = p.warehouse_id;

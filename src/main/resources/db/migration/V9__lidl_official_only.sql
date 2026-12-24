-- El surtido anterior incluía referencias sin precio. Conservar los vínculos a compras y listas.
UPDATE products SET active = FALSE
WHERE warehouse_id IN (SELECT id FROM warehouses WHERE store = 'lidl')
  AND (external_id LIKE 'lidl-ean-%' OR unit_price_cents <= 0 OR image_url IS NULL
       OR image_url NOT LIKE 'https://www.lidl.es/assets/gcp%' OR valid_until <= CURRENT_TIMESTAMP);

UPDATE warehouses w SET product_count = (
    SELECT COUNT(*) FROM products p WHERE p.warehouse_id = w.id AND p.active
) WHERE w.store = 'lidl';

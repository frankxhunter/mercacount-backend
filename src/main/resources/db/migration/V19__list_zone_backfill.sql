UPDATE shopping_lists l
SET postal_code = u.postal_code,
    lidl_store_code = u.lidl_store_code,
    mercadona_store_code = u.mercadona_store_code
FROM users u
WHERE l.created_by = u.id
  AND l.postal_code IS NULL
  AND u.postal_code IS NOT NULL
  AND u.postal_code ~ '^(0[1-9]|[1-4][0-9]|5[0-2])[0-9]{3}$';

ALTER TABLE shopping_lists
    ADD COLUMN postal_code varchar(5),
    ADD COLUMN lidl_store_code varchar(6),
    ADD COLUMN mercadona_store_code varchar(21),
    ADD CONSTRAINT shopping_list_zone CHECK (
        (postal_code IS NULL AND lidl_store_code IS NULL AND mercadona_store_code IS NULL)
        OR (postal_code IS NOT NULL AND postal_code ~ '^(0[1-9]|[1-4][0-9]|5[0-2])[0-9]{3}$')
    );

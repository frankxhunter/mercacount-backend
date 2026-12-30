ALTER TABLE users
    ADD COLUMN dia_store_code varchar(21),
    ADD COLUMN carrefour_store_code varchar(21);

ALTER TABLE shopping_lists
    ADD COLUMN dia_store_code varchar(21),
    ADD COLUMN carrefour_store_code varchar(21),
    ADD CONSTRAINT shopping_list_extra_branches CHECK (
        postal_code IS NOT NULL OR (dia_store_code IS NULL AND carrefour_store_code IS NULL)
    );

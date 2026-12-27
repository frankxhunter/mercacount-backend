ALTER TABLE users ADD COLUMN mercadona_store_code varchar(21) CHECK (mercadona_store_code ~ '^[nwr][0-9]{1,20}$');

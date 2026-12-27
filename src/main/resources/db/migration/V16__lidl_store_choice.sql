ALTER TABLE users ADD COLUMN lidl_store_code varchar(6) CHECK (lidl_store_code ~ '^ES[0-9]{4}$');

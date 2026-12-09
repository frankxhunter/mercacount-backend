-- Fase 2: catálogo por almacén. La tienda se guarda como texto ('mercadona').

CREATE TABLE warehouses (
    id                     BIGSERIAL PRIMARY KEY,
    store                  VARCHAR(30) NOT NULL,
    code                   VARCHAR(20) NOT NULL,
    last_sync_started_at   TIMESTAMPTZ,
    last_sync_finished_at  TIMESTAMPTZ,
    last_sync_status       VARCHAR(20),
    product_count          INTEGER     NOT NULL DEFAULT 0,
    CONSTRAINT uq_warehouse UNIQUE (store, code)
);

-- Caché de la traducción código postal -> almacén (se resuelve una vez contra la tienda).
CREATE TABLE postal_code_warehouses (
    id           BIGSERIAL PRIMARY KEY,
    store        VARCHAR(30) NOT NULL,
    postal_code  VARCHAR(5)  NOT NULL,
    warehouse_id BIGINT      NOT NULL REFERENCES warehouses (id) ON DELETE CASCADE,
    resolved_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_postal_code_store UNIQUE (store, postal_code)
);

CREATE TABLE products (
    id                    BIGSERIAL PRIMARY KEY,
    warehouse_id          BIGINT       NOT NULL REFERENCES warehouses (id) ON DELETE CASCADE,
    external_id           VARCHAR(30)  NOT NULL,
    name                  VARCHAR(255) NOT NULL,
    search_name           VARCHAR(255) NOT NULL,
    packaging             VARCHAR(255),
    category              VARCHAR(255),
    unit_price_cents      INTEGER      NOT NULL,
    reference_price_cents INTEGER,
    reference_format      VARCHAR(20),
    image_url             VARCHAR(512),
    active                BOOLEAN      NOT NULL DEFAULT TRUE,
    last_synced_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_product_warehouse UNIQUE (warehouse_id, external_id)
);
CREATE INDEX idx_products_search ON products (warehouse_id, active, search_name);

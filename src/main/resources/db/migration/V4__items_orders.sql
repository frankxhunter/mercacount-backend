-- Fase 3: artículos de la lista, recurrentes y cierre de compra con saldos.

CREATE TABLE items (
    id                BIGSERIAL PRIMARY KEY,
    list_id           BIGINT       NOT NULL REFERENCES shopping_lists (id) ON DELETE CASCADE,
    product_id        BIGINT       NOT NULL REFERENCES products (id),
    quantity          INTEGER      NOT NULL,
    kind              VARCHAR(10)  NOT NULL,
    recurrence_every  INTEGER,
    recurrence_unit   VARCHAR(10),
    next_appearance   TIMESTAMPTZ,
    state             VARCHAR(10)  NOT NULL,
    added_by          BIGINT       NOT NULL REFERENCES users (id),
    created_at        TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_items_list ON items (list_id);

CREATE TABLE item_participants (
    item_id BIGINT NOT NULL REFERENCES items (id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (item_id, user_id)
);

CREATE TABLE orders (
    id             BIGSERIAL PRIMARY KEY,
    list_id        BIGINT      NOT NULL REFERENCES shopping_lists (id) ON DELETE CASCADE,
    paid_by        BIGINT      NOT NULL REFERENCES users (id),
    shipping_cents INTEGER     NOT NULL DEFAULT 0,
    total_cents    INTEGER     NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_orders_list ON orders (list_id);

CREATE TABLE order_lines (
    id               BIGSERIAL PRIMARY KEY,
    order_id         BIGINT       NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id       BIGINT       REFERENCES products (id),
    name             VARCHAR(255) NOT NULL,
    quantity         INTEGER      NOT NULL,
    unit_price_cents INTEGER      NOT NULL
);
CREATE INDEX idx_order_lines_order ON order_lines (order_id);

CREATE TABLE order_line_participants (
    order_line_id BIGINT NOT NULL REFERENCES order_lines (id) ON DELETE CASCADE,
    user_id       BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (order_line_id, user_id)
);

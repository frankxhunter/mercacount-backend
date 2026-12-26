-- Private choices never become global by vote. Only reviewed pairs belong in the second table.
CREATE TABLE product_preferences (
    user_id bigint NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source_id bigint NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    target_warehouse_id bigint NOT NULL REFERENCES warehouses(id) ON DELETE CASCADE,
    target_id bigint REFERENCES products(id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, source_id, target_warehouse_id)
);
CREATE TABLE reviewed_equivalences (
    source_id bigint NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    target_warehouse_id bigint NOT NULL REFERENCES warehouses(id) ON DELETE CASCADE,
    target_id bigint NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    PRIMARY KEY (source_id, target_warehouse_id)
);

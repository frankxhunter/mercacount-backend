CREATE TABLE order_line_shares (
    order_line_id BIGINT NOT NULL REFERENCES order_lines(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL,
    cents INTEGER NOT NULL CHECK (cents >= 0),
    PRIMARY KEY (order_line_id, user_id)
);

CREATE TABLE order_shipping_shares (
    order_id BIGINT NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL,
    cents INTEGER NOT NULL CHECK (cents >= 0),
    PRIMARY KEY (order_id, user_id)
);

CREATE TABLE receipt_price_stats (
    week_start date NOT NULL,
    store varchar(30) NOT NULL,
    samples bigint NOT NULL,
    differences bigint NOT NULL,
    signed_cents bigint NOT NULL,
    absolute_cents bigint NOT NULL,
    PRIMARY KEY (week_start, store)
);

CREATE TABLE paused_price_sources (
    store varchar(30) PRIMARY KEY
);

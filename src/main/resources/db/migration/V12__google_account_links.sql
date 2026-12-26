ALTER TABLE users ADD COLUMN google_subject VARCHAR(255) UNIQUE;

CREATE TABLE google_account_recovery (
    user_id        BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    google_subject VARCHAR(255) NOT NULL,
    code_hash      VARCHAR(64) NOT NULL,
    expires_at     TIMESTAMPTZ NOT NULL
);

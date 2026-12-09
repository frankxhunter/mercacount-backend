-- Fase 1: perfil de usuario, listas permanentes, miembros e invitaciones.

ALTER TABLE users
    ADD COLUMN display_name VARCHAR(50),
    ADD COLUMN postal_code  VARCHAR(5),
    ADD COLUMN device_token VARCHAR(512);

CREATE TABLE shopping_lists (
    id            BIGSERIAL PRIMARY KEY,
    name          VARCHAR(60)  NOT NULL,
    default_store VARCHAR(30)  NOT NULL DEFAULT 'mercadona',
    created_by    BIGINT       NOT NULL REFERENCES users (id),
    created_at    TIMESTAMPTZ  NOT NULL
);

CREATE TABLE list_members (
    id        BIGSERIAL PRIMARY KEY,
    list_id   BIGINT      NOT NULL REFERENCES shopping_lists (id) ON DELETE CASCADE,
    user_id   BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_list_member UNIQUE (list_id, user_id)
);
CREATE INDEX idx_list_members_user ON list_members (user_id);

CREATE TABLE invitations (
    id         BIGSERIAL PRIMARY KEY,
    list_id    BIGINT      NOT NULL REFERENCES shopping_lists (id) ON DELETE CASCADE,
    code       VARCHAR(20) NOT NULL UNIQUE,
    created_by BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked    BOOLEAN     NOT NULL DEFAULT FALSE
);
CREATE INDEX idx_invitations_list ON invitations (list_id);

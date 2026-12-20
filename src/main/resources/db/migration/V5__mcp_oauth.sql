CREATE TABLE mcp_client (
    id VARCHAR(512) PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    redirect_uri VARCHAR(1024) NOT NULL
);
CREATE TABLE mcp_consent (
    ref VARCHAR(64) PRIMARY KEY,
    browser_hash VARCHAR(64) NOT NULL,
    owner_id BIGINT REFERENCES users(id) ON DELETE CASCADE,
    request_data TEXT NOT NULL,
    expires_at BIGINT NOT NULL
);
CREATE INDEX idx_mcp_consent_expiry ON mcp_consent(expires_at);

-- Cada autorización almacena un consentimiento independiente.
CREATE TABLE mcp_grant (
    id VARCHAR(64) PRIMARY KEY,
    owner_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_id VARCHAR(512) NOT NULL REFERENCES mcp_client(id),
    scopes VARCHAR(128) NOT NULL,
    expires_at BIGINT NOT NULL,
    code_hash VARCHAR(64) UNIQUE NOT NULL,
    access_hash VARCHAR(64) UNIQUE,
    refresh_hash VARCHAR(64) UNIQUE,
    payload TEXT NOT NULL
);
CREATE INDEX idx_mcp_owner ON mcp_grant(owner_id);
CREATE INDEX idx_mcp_expiry ON mcp_grant(expires_at);
CREATE TABLE mcp_used_refresh (
    digest VARCHAR(64) PRIMARY KEY,
    grant_id VARCHAR(64) NOT NULL REFERENCES mcp_grant(id) ON DELETE CASCADE
);
CREATE INDEX idx_mcp_refresh_grant ON mcp_used_refresh(grant_id);

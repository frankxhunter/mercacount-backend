CREATE TABLE mcp_list_proposal (
    id VARCHAR(36) PRIMARY KEY,
    owner_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    grant_id VARCHAR(64) NOT NULL REFERENCES mcp_grant(id) ON DELETE CASCADE,
    list_id BIGINT NOT NULL REFERENCES shopping_lists(id) ON DELETE CASCADE,
    operation_id VARCHAR(80) NOT NULL,
    request_data TEXT NOT NULL,
    preview TEXT NOT NULL,
    expires_at BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    UNIQUE(owner_id, grant_id, operation_id)
);
CREATE INDEX idx_list_proposal_expiry ON mcp_list_proposal(expires_at);
CREATE INDEX idx_list_proposal_list ON mcp_list_proposal(list_id);

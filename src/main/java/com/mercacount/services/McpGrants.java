package com.mercacount.services;

import java.util.List;

/** Operaciones del propietario sobre autorizaciones, sin exponer tokens. */
public interface McpGrants {
    record Grant(String id, String clientId, String clientName, List<String> scopes) {}
    boolean allowsOAuth(long userId);
    List<Grant> list(long userId);
    boolean revoke(long userId, String id);
    void cancelListProposals(long userId);
    void revokeAll(long userId);
}

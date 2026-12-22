package com.mercacount.oauth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.transaction.support.TransactionTemplate;

/** Solo identifica clientes públicos al renovar. El canje de códigos sigue exigiendo PKCE. */
record PublicRefreshClient(RegisteredClientRepository clients, McpAuthorizationStore store,
                           TransactionTemplate tx) implements AuthenticationConverter, AuthenticationProvider {

    private static final class Request extends OAuth2ClientAuthenticationToken {
        Request(String id, String token) {
            super(id, ClientAuthenticationMethod.NONE, token, null);
        }
    }

    @Override public Authentication convert(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod()) || !"/oauth2/token".equals(request.getRequestURI())
                || !"refresh_token".equals(request.getParameter("grant_type"))
                || request.getHeader("Authorization") != null || request.getParameter("client_secret") != null
                || request.getParameter("client_assertion") != null) return null;
        String id = request.getParameter("client_id");
        String token = request.getParameter("refresh_token");
        if (id == null || id.isBlank() || token == null || token.isBlank() || request.getQueryString() != null
                || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1))
            throw new OAuth2AuthenticationException("invalid_request");
        return new Request(id, token);
    }

    @Override public boolean supports(Class<?> type) { return type == Request.class; }

    @Override public Authentication authenticate(Authentication request) {
        var client = clients.findByClientId(request.getName());
        if (client == null || !client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE))
            throw new OAuth2AuthenticationException("invalid_client");
        // Confirmar también la revocación por reutilización. Spring vuelve a validar el token
        // bajo bloqueo en la transacción que lo sustituye, incluso ante dos canjes simultáneos.
        var grant = tx.execute(status -> store.findByToken((String) request.getCredentials(), OAuth2TokenType.REFRESH_TOKEN));
        if (grant == null || !client.getId().equals(grant.getRegisteredClientId()) || !grant.getRefreshToken().isActive())
            throw new OAuth2AuthenticationException("invalid_grant");
        return new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null);
    }
}

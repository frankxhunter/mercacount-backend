package com.mercacount.oauth;

import com.mercacount.exceptions.*;
import com.mercacount.services.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.MessageDigest;
import java.security.Principal;
import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
@RequiredArgsConstructor
public class ListProposalController {
    private static final String WEB = "/api/me/mcp/list-proposals/{id}";
    private static final String MCP = "/mcp/list-proposals";
    private final ListProposals proposals;
    private final CurrentUserService current;
    private final McpProfileService profiles;
    @Value("${MCP_INTROSPECTION_SECRET:}") private String secret;

    private String bearer(String auth, String worker) {
        if (secret.length()!=64 || !MessageDigest.isEqual(secret.getBytes(UTF_8), worker.getBytes(UTF_8))
                || !auth.matches("Bearer [\\w-]{32,1024}")) throw new ListProposals.Failure(401);
        return auth.substring(7);
    }

    @PostMapping(MCP)
    public ListProposals.Result prepare(@RequestHeader("Authorization") String auth, @RequestHeader("X-MCP-Worker") String worker,
                                        @Valid @RequestBody ListPlan.Request body) {
        return proposals.prepare(bearer(auth, worker), body);
    }

    @GetMapping(MCP + "/{id}")
    public ListProposals.Result status(@RequestHeader("Authorization") String auth, @RequestHeader("X-MCP-Worker") String worker,
                                       @PathVariable String id) {
        return proposals.status(bearer(auth, worker), id);
    }

    @GetMapping(WEB)
    public ListProposals.Result view(Principal principal, @PathVariable String id) {
        return proposals.review(current.get(principal), id, null);
    }

    record Decision(@NotNull Boolean approved) {}

    @PostMapping(WEB)
    public ListProposals.Result decide(Principal principal, @PathVariable String id, @Valid @RequestBody Decision body) {
        var user = current.get(principal);
        if (body.approved && !profiles.listWriteEnabled(user)) throw new ListProposals.Failure(403);
        return proposals.review(user, id, body.approved);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Void> failure(Exception error) {
        int status = switch (error) {
            case ListProposals.Failure f -> f.status;
            case McpProfileService.Failure f -> f.status;
            case ResourceNotFoundException e -> 404;
            case CatalogUnavailableException e -> 503;
            case org.springframework.dao.DataAccessException e -> 409;
            default -> 400;
        };
        return ResponseEntity.status(status).build();
    }
}

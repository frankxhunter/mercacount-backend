package com.mercacount.controllers;

import com.mercacount.services.CurrentUserService;
import com.mercacount.services.McpProfileService;
import com.mercacount.services.McpProfileService.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/me/mcp")
@RequiredArgsConstructor
public class McpProfileController {
    private final CurrentUserService users;
    private final McpProfileService profiles;

    public record ShopInput(String refreshToken, String deviceId) {
        @Override public String toString() { return "ShopInput [redacted]"; }
    }

    private ResponseEntity<Status> result(Status status) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status);
    }

    @GetMapping
    public ResponseEntity<Status> status(Principal principal) {
        return result(profiles.status(users.get(principal)));
    }

    @PostMapping("/key")
    public ResponseEntity<Status> create(Principal principal) {
        return result(profiles.linkMercaCount(users.get(principal), true));
    }

    @DeleteMapping("/key")
    public ResponseEntity<Status> revoke(Principal principal, @RequestParam(defaultValue = "false") boolean onlyKey) {
        // La interfaz anterior prometía borrar también las sesiones.
        if (!onlyKey) throw new McpProfileService.Failure(409);
        return result(profiles.revoke(users.get(principal)));
    }

    @DeleteMapping
    public ResponseEntity<Status> disconnect(Principal principal) {
        return result(profiles.disconnect(users.get(principal)));
    }

    @DeleteMapping("/applications/{id}")
    public ResponseEntity<Status> revokeApplication(Principal principal, @PathVariable String id) {
        return result(profiles.revokeApplication(users.get(principal), id));
    }

    @GetMapping("/proposals/{id}")
    public ResponseEntity<McpProfileService.Proposal> proposal(Principal principal, @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.proposal(users.get(principal), id));
    }

    @PostMapping("/proposals/{id}")
    public ResponseEntity<Void> decide(Principal principal, @PathVariable String id,
                                       @RequestBody com.fasterxml.jackson.databind.JsonNode decision) {
        if (!decision.path("approved").isBoolean()) throw new McpProfileService.Failure(400);
        profiles.decide(users.get(principal), id, decision.get("approved").booleanValue());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PutMapping("/mercacount")
    public ResponseEntity<Status> link(Principal principal) {
        return result(profiles.linkMercaCount(users.get(principal), false));
    }

    @PutMapping("/mercadona")
    @Transactional
    public ResponseEntity<Status> linkShop(Principal principal, @RequestBody ShopInput input) {
        var user = users.get(principal);
        users.lockForIntegration(user);
        return result(profiles.linkShop(user, input.refreshToken(), input.deviceId()));
    }

    @DeleteMapping("/{provider:mercacount|mercadona}")
    public ResponseEntity<Status> unlink(Principal principal, @PathVariable String provider) {
        return result(profiles.unlink(users.get(principal), provider.equals("mercadona")));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Void> error(Exception e) {
        int status = e instanceof McpProfileService.Failure failure ? failure.status :
                e instanceof HttpMessageNotReadableException ? 400 : 500;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).build();
    }
}

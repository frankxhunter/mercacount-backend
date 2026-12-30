package com.mercacount.controllers;

import com.mercacount.dto.MeDtos.DeviceTokenRequest;
import com.mercacount.dto.MeDtos.GoogleLinkRequest;
import com.mercacount.dto.MeDtos.MeResponse;
import com.mercacount.dto.MeDtos.UpdateMeRequest;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.AccountDeletionService;
import com.mercacount.services.GoogleAccounts;
import com.mercacount.services.McpProfileService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
public class MeController {

    private final CurrentUserService currentUser;
    private final AccountDeletionService accountDeletion;
    private final GoogleAccounts googleAccounts;

    @GetMapping
    public MeResponse me(Principal principal) {
        return MeResponse.from(currentUser.get(principal));
    }

    @DeleteMapping
    public ResponseEntity<Void> delete(Principal principal) {
        try {
            accountDeletion.delete(currentUser.get(principal));
            return ResponseEntity.noContent().build();
        } catch (McpProfileService.Failure e) {
            return ResponseEntity.status(503).build();
        }
    }

    @PatchMapping
    public MeResponse update(Principal principal, @RequestBody @Valid UpdateMeRequest body) {
        var user = currentUser.get(principal);
        return MeResponse.from(currentUser.updateProfile(user, body.displayName(), body.postalCode(), body.lidlStoreCode(), body.mercadonaStoreCode(),
                body.diaStoreCode(), body.carrefourStoreCode()));
    }

    @PostMapping("/google")
    public MeResponse linkGoogle(Principal principal, @RequestBody @Valid GoogleLinkRequest body) {
        return MeResponse.from(googleAccounts.link(currentUser.get(principal).getId(), body.token(), body.password()));
    }

    @PostMapping("/device-token")
    public ResponseEntity<Void> deviceToken(Principal principal, @RequestBody @Valid DeviceTokenRequest body) {
        currentUser.setDeviceToken(currentUser.get(principal), body.token());
        return ResponseEntity.noContent().build();
    }
}

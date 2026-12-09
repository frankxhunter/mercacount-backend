package com.mercacount.controllers;

import com.mercacount.dto.MeDtos.DeviceTokenRequest;
import com.mercacount.dto.MeDtos.MeResponse;
import com.mercacount.dto.MeDtos.UpdateMeRequest;
import com.mercacount.services.CurrentUserService;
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

    @GetMapping
    public MeResponse me(Principal principal) {
        return MeResponse.from(currentUser.get(principal));
    }

    @PatchMapping
    public MeResponse update(Principal principal, @RequestBody @Valid UpdateMeRequest body) {
        var user = currentUser.get(principal);
        return MeResponse.from(currentUser.updateProfile(user, body.displayName(), body.postalCode()));
    }

    @PostMapping("/device-token")
    public ResponseEntity<Void> deviceToken(Principal principal, @RequestBody @Valid DeviceTokenRequest body) {
        currentUser.setDeviceToken(currentUser.get(principal), body.token());
        return ResponseEntity.noContent().build();
    }
}

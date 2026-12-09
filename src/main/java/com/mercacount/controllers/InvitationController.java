package com.mercacount.controllers;

import com.mercacount.dto.InvitationDtos.CreateInvitationRequest;
import com.mercacount.dto.InvitationDtos.InvitationResponse;
import com.mercacount.dto.ListDtos.ListResponse;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.InvitationService;
import com.mercacount.services.ShoppingListService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api")
public class InvitationController {

    private final CurrentUserService currentUser;
    private final InvitationService invitations;
    private final ShoppingListService lists;
    private final String frontendBaseUrl;

    public InvitationController(CurrentUserService currentUser, InvitationService invitations,
                                ShoppingListService lists,
                                @Value("${application.frontend-base-url}") String frontendBaseUrl) {
        this.currentUser = currentUser;
        this.invitations = invitations;
        this.lists = lists;
        this.frontendBaseUrl = frontendBaseUrl;
    }

    @PostMapping("/lists/{id}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationResponse create(Principal principal, @PathVariable Long id,
                                     @RequestBody(required = false) @Valid CreateInvitationRequest body) {
        Integer days = body != null ? body.validDays() : null;
        return InvitationResponse.from(invitations.create(id, currentUser.get(principal), days), frontendBaseUrl);
    }

    @GetMapping("/lists/{id}/invitations")
    public List<InvitationResponse> active(Principal principal, @PathVariable Long id) {
        return invitations.active(id, currentUser.get(principal)).stream()
                .map(i -> InvitationResponse.from(i, frontendBaseUrl)).toList();
    }

    @DeleteMapping("/lists/{id}/invitations/{invitationId}")
    public ResponseEntity<Void> revoke(Principal principal, @PathVariable Long id, @PathVariable Long invitationId) {
        invitations.revoke(id, invitationId, currentUser.get(principal));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/invitations/{code}/accept")
    public ListResponse accept(Principal principal, @PathVariable String code) {
        var list = invitations.accept(code, currentUser.get(principal));
        return ListResponse.from(list, lists.memberCount(list.getId()));
    }
}

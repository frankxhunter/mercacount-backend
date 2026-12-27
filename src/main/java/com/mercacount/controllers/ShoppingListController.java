package com.mercacount.controllers;

import com.mercacount.dto.ListDtos.*;
import com.mercacount.models.ShoppingList;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.ListEvents;
import com.mercacount.services.ShoppingListService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/lists")
@RequiredArgsConstructor
public class ShoppingListController {

    private final CurrentUserService currentUser;
    private final ShoppingListService service;
    private final ListEvents events;

    @GetMapping
    public List<ListResponse> myLists(Principal principal) {
        return service.listsOf(currentUser.get(principal)).stream().map(this::toResponse).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ListResponse create(Principal principal, @RequestBody @Valid CreateListRequest body) {
        return toResponse(service.create(currentUser.get(principal), body.name(), body.defaultStore(), body.emoji(), body.zone()));
    }

    @PostMapping("/emoji-suggestion")
    public EmojiSuggestionResponse suggestEmoji(Principal principal, @RequestBody @Valid EmojiSuggestionRequest body) {
        return new EmojiSuggestionResponse(service.suggestEmoji(currentUser.get(principal), body.name()));
    }

    @GetMapping("/{id}")
    public ListResponse get(Principal principal, @PathVariable Long id) {
        return toResponse(service.requireMembership(id, currentUser.get(principal)));
    }

    @PatchMapping("/{id}")
    public ListResponse update(Principal principal, @PathVariable Long id, @RequestBody @Valid UpdateListRequest body) {
        ShoppingList list = service.update(id, currentUser.get(principal), body.name(), body.defaultStore(), body.emoji(), body.zone());
        if (body.emoji() != null || body.zone() != null || body.defaultStore() != null) {
            events.appearanceChanged(id);
        }
        return toResponse(list);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(Principal principal, @PathVariable Long id) {
        service.delete(id, currentUser.get(principal));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/members")
    public List<MemberResponse> members(Principal principal, @PathVariable Long id) {
        return service.members(id, currentUser.get(principal)).stream().map(MemberResponse::from).toList();
    }

    @DeleteMapping("/{id}/members/{userId}")
    public ResponseEntity<Void> removeMember(Principal principal, @PathVariable Long id, @PathVariable Long userId) {
        service.removeMember(id, currentUser.get(principal), userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/leave")
    public ResponseEntity<Void> leave(Principal principal, @PathVariable Long id) {
        service.leave(id, currentUser.get(principal));
        return ResponseEntity.noContent().build();
    }

    private ListResponse toResponse(ShoppingList list) {
        return ListResponse.from(list, service.memberCount(list.getId()));
    }
}

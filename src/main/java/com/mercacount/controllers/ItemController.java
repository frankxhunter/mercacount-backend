package com.mercacount.controllers;

import com.mercacount.dto.ItemDtos.CreateItemRequest;
import com.mercacount.dto.ItemDtos.ItemResponse;
import com.mercacount.dto.ItemDtos.UpdateItemRequest;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.ItemService;
import com.mercacount.services.ListEvents;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/lists/{listId}/items")
@RequiredArgsConstructor
public class ItemController {

    private final CurrentUserService currentUser;
    private final ItemService items;
    private final ListEvents events;

    @GetMapping
    public List<ItemResponse> list(Principal principal, @PathVariable Long listId) {
        ItemService.ItemList result = items.list(listId, currentUser.get(principal));
        if (result.changed()) {
            events.itemsChanged(listId);
        }
        return result.items();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ItemResponse create(Principal principal, @PathVariable Long listId,
                               @RequestBody @Valid CreateItemRequest body) {
        ItemResponse created = items.create(listId, currentUser.get(principal), body);
        events.itemsChanged(listId);
        return created;
    }

    @PatchMapping("/{itemId}")
    public ItemResponse update(Principal principal, @PathVariable Long listId, @PathVariable Long itemId,
                               @RequestBody @Valid UpdateItemRequest body) {
        ItemResponse updated = items.update(listId, currentUser.get(principal), itemId, body);
        events.itemsChanged(listId);
        return updated;
    }

    @PostMapping("/{itemId}/activate")
    public ItemResponse activate(Principal principal, @PathVariable Long listId, @PathVariable Long itemId) {
        ItemResponse activated = items.activateNow(listId, currentUser.get(principal), itemId);
        events.itemsChanged(listId);
        return activated;
    }

    @DeleteMapping("/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Principal principal, @PathVariable Long listId, @PathVariable Long itemId) {
        items.remove(listId, currentUser.get(principal), itemId);
        events.itemsChanged(listId);
    }
}

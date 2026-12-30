package com.mercacount.controllers;

import com.mercacount.catalog.PriceMatcher.Policy;
import com.mercacount.services.*;
import com.mercacount.services.ComparisonService.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

@RestController
@RequestMapping("/api/lists/{listId}/comparison")
@RequiredArgsConstructor
public class ComparisonController {
    private final ComparisonService comparisons;
    private final CurrentUserService currentUser;
    private final ListEvents events;

    @GetMapping
    public Report read(Principal principal, @PathVariable Long listId, @RequestParam(defaultValue = "standard") Policy policy,
                       @RequestParam(required = false) java.util.List<String> stores) {
        return preview(principal, listId, new Options(policy, Map.of(), stores));
    }

    @PostMapping("/preview")
    public Report preview(Principal principal, @PathVariable Long listId, @Valid @RequestBody Options body) {
        var user = currentUser.get(principal);
        return comparisons.preview(user, listId, body);
    }

    @PutMapping("/preference")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remember(Principal principal, @PathVariable Long listId, @Valid @RequestBody Preference body) {
        var user = currentUser.get(principal);
        comparisons.remember(user, listId, comparisons.warehouses(user, listId, body.stores()), body);
    }

    @PostMapping("/apply")
    public Result apply(Principal principal, @PathVariable Long listId, @Valid @RequestBody Apply body) {
        var user = currentUser.get(principal);
        var result = comparisons.apply(user, listId, comparisons.warehouses(user, listId, body.options().stores()), body);
        if (body.action() == Action.replace) {
            events.itemsChanged(listId);
            events.appearanceChanged(listId);
        }
        return result;
    }
}

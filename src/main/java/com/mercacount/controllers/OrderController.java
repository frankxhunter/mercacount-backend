package com.mercacount.controllers;

import com.mercacount.dto.OrderDtos.BalanceResponse;
import com.mercacount.dto.OrderDtos.CreateOrderRequest;
import com.mercacount.dto.OrderDtos.OrderResponse;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.ListEvents;
import com.mercacount.services.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/lists/{listId}")
@RequiredArgsConstructor
public class OrderController {

    private final CurrentUserService currentUser;
    private final OrderService orders;
    private final ListEvents events;

    @GetMapping("/orders")
    public List<OrderResponse> list(Principal principal, @PathVariable Long listId) {
        return orders.list(listId, currentUser.get(principal));
    }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse create(Principal principal, @PathVariable Long listId,
                                @RequestBody @Valid CreateOrderRequest body) {
        OrderResponse created = orders.create(listId, currentUser.get(principal), body);
        events.itemsChanged(listId);
        events.ordersChanged(listId);
        return created;
    }

    @GetMapping("/balances")
    public List<BalanceResponse> balances(Principal principal, @PathVariable Long listId) {
        return orders.balances(listId, currentUser.get(principal));
    }
}

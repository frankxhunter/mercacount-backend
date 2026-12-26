package com.mercacount.services;

import lombok.RequiredArgsConstructor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
@RequiredArgsConstructor
public class ListEvents {

    private final SimpMessagingTemplate messaging;

    public void itemsChanged(Long listId) {
        send(listId, new ListEvent("items"));
    }

    public void ordersChanged(Long listId) {
        send(listId, new ListEvent("orders"));
    }

    public void appearanceChanged(Long listId) {
        send(listId, new ListEvent("appearance"));
    }

    @TransactionalEventListener
    public void membershipChanged(AccountDeletionService.MembershipChanged event) {
        send(event.listId(), new ListEvent("members"));
    }

    private void send(Long listId, ListEvent event) {
        messaging.convertAndSend("/topic/lists/" + listId, event);
    }

    public record ListEvent(String type) {
    }
}

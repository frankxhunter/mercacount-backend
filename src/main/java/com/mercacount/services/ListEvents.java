package com.mercacount.services;

import lombok.RequiredArgsConstructor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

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

    private void send(Long listId, ListEvent event) {
        messaging.convertAndSend("/topic/lists/" + listId, event);
    }

    public record ListEvent(String type) {
    }
}

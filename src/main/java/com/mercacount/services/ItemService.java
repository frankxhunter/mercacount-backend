package com.mercacount.services;

import com.mercacount.dto.ItemDtos.CreateItemRequest;
import com.mercacount.dto.ItemDtos.ItemResponse;
import com.mercacount.dto.ItemDtos.RecurrenceRequest;
import com.mercacount.dto.ItemDtos.UpdateItemRequest;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.Item;
import com.mercacount.models.ListMember;
import com.mercacount.models.Product;
import com.mercacount.models.User;
import com.mercacount.repositories.ItemRepository;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ItemService {

    private final ItemRepository items;
    private final ProductRepository products;
    private final CatalogService catalog;
    private final NearbyCatalog nearby;
    private final ListMemberRepository members;
    private final ShoppingListService lists;

    public record ItemList(List<ItemResponse> items, boolean changed) {
    }

    @Transactional
    public ItemList list(Long listId, User user) {
        lists.requireMembership(listId, user);
        Instant now = Instant.now();
        List<Item> due = items.findAllByListIdAndStateAndNextAppearanceLessThanEqual(
                listId, Item.STATE_SCHEDULED, now);
        for (Item item : due) {
            item.setState(Item.STATE_ACTIVE);
            item.setNextAppearance(null);
        }
        if (!due.isEmpty()) {
            items.saveAll(due);
        }
        List<ItemResponse> responses = items.findAllByListIdOrderByCreatedAtDescIdDesc(listId).stream()
                .map(ItemResponse::from)
                .toList();
        return new ItemList(responses, !due.isEmpty());
    }

    @Transactional
    public ItemResponse create(Long listId, User user, CreateItemRequest request) {
        var list = lists.requireMembership(listId, user);
        Product product = request.nearbyCode() == null && list.getZone() != null
                ? catalog.get(list.getZone(), request.productId())
                : products.findById(request.productId())
                        .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        if (List.of("mercadona", "dia", "carrefour").contains(product.getWarehouse().getStore())
                && (!product.isActive() || product.getUnitPriceCents() <= 0))
            throw new BadRequestException("Product no longer available");
        if ("lidl".equals(product.getWarehouse().getStore()) && (!product.isActive()
                || product.getUnitPriceCents() <= 0 || product.getImageUrl() == null))
            throw new BadRequestException("Lidl product no longer available");
        if (!list.accepts(product.getWarehouse().getStore()))
            throw new BadRequestException("Product not allowed in this list");

        Item item = new Item();
        item.setListId(listId);
        item.setProduct(product);
        if (request.nearbyCode() != null) {
            item.setNearbyName(nearby.validate(com.mercacount.models.ShoppingZone.resolve(user, list), product, request.nearbyCode()));
            item.setNearbyCode(request.nearbyCode());
        }
        item.setQuantity(request.quantity());
        item.setKind(request.kind());
        item.setState(Item.STATE_ACTIVE);
        item.setAddedBy(user.getId());
        item.setCreatedAt(Instant.now());

        if (Item.KIND_RECURRING.equals(request.kind())) {
            applyRecurrence(item, request.recurrence());
        } else {
            clearRecurrence(item);
        }

        item.setParticipantIds(validateParticipants(listId, request.participantIds()));
        return ItemResponse.from(items.save(item));
    }

    @Transactional
    public ItemResponse update(Long listId, User user, Long itemId, UpdateItemRequest request) {
        lists.requireMembership(listId, user);
        Item item = items.findByIdAndListId(itemId, listId)
                .orElseThrow(() -> new ResourceNotFoundException("Item not found"));

        if (request.quantity() != null) {
            item.setQuantity(request.quantity());
        }

        String kind = request.kind() != null ? request.kind() : item.getKind();
        if (Item.KIND_RECURRING.equals(kind)) {
            if (request.recurrence() != null) {
                applyRecurrence(item, request.recurrence());
            } else if (item.getRecurrenceEvery() == null || item.getRecurrenceUnit() == null) {
                throw new BadRequestException("Recurrence is required for recurring items");
            }
            item.setKind(Item.KIND_RECURRING);
            if (Item.STATE_SCHEDULED.equals(item.getState())) {
                item.setNextAppearance(Recurrences.next(Instant.now(),
                        item.getRecurrenceEvery(), item.getRecurrenceUnit()));
            }
        } else {
            item.setKind(Item.KIND_ONCE);
            clearRecurrence(item);
            if (Item.STATE_SCHEDULED.equals(item.getState())) {
                item.setState(Item.STATE_ACTIVE);
            }
        }

        if (request.participantIds() != null) {
            item.setParticipantIds(validateParticipants(listId, request.participantIds()));
        }

        return ItemResponse.from(items.save(item));
    }

    @Transactional
    public ItemResponse activateNow(Long listId, User user, Long itemId) {
        lists.requireMembership(listId, user);
        Item item = items.findByIdAndListId(itemId, listId)
                .orElseThrow(() -> new ResourceNotFoundException("Item not found"));
        item.setState(Item.STATE_ACTIVE);
        item.setNextAppearance(null);
        return ItemResponse.from(items.save(item));
    }

    @Transactional
    public void remove(Long listId, User user, Long itemId) {
        lists.requireMembership(listId, user);
        Item item = items.findByIdAndListId(itemId, listId)
                .orElseThrow(() -> new ResourceNotFoundException("Item not found"));
        items.delete(item);
    }

    private void applyRecurrence(Item item, RecurrenceRequest recurrence) {
        if (recurrence == null) {
            throw new BadRequestException("Recurrence is required for recurring items");
        }
        item.setRecurrenceEvery(recurrence.every());
        item.setRecurrenceUnit(recurrence.unit());
    }

    private void clearRecurrence(Item item) {
        item.setRecurrenceEvery(null);
        item.setRecurrenceUnit(null);
        item.setNextAppearance(null);
    }

    private List<Long> validateParticipants(Long listId, List<Long> participantIds) {
        Set<Long> memberIds = new LinkedHashSet<>();
        for (ListMember member : members.findAllByList(listId)) {
            memberIds.add(member.getUser().getId());
        }
        List<Long> requested = participantIds == null ? List.of() : participantIds.stream()
                .filter(id -> id != null)
                .distinct()
                .toList();
        if (requested.isEmpty()) {
            throw new BadRequestException("At least one participant is required");
        }
        if (!memberIds.containsAll(requested)) {
            throw new BadRequestException("Participants must be members of the list");
        }
        return new ArrayList<>(requested);
    }
}

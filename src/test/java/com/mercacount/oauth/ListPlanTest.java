package com.mercacount.oauth;

import com.mercacount.models.*;
import com.mercacount.repositories.ItemRepository;
import com.mercacount.services.CatalogService;
import com.mercacount.services.ShoppingListService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ListPlanTest {
    private final ShoppingListService lists = mock(ShoppingListService.class);
    private final ItemRepository items = mock(ItemRepository.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final ListPlan planner = new ListPlan(lists, items, catalog);
    private final User user = new User();
    private final Item line = new Item();

    ListPlanTest() {
        user.setId(1);
        User other = new User();
        other.setId(2);
        other.setDisplayName("Ana");
        ListMember a = new ListMember(), b = new ListMember();
        a.setUser(user);
        b.setUser(other);
        when(lists.requireMembership(1L, user)).thenReturn(new ShoppingList());
        when(lists.members(1L, user)).thenReturn(List.of(a,b));
        Product product = new Product();
        product.setId(5L);
        product.setPackaging("Caja");
        product.setUnitPriceCents(120);
        when(catalog.get(user, 5L)).thenReturn(product);
        line.setProduct(product);
        line.setId(3L);
        line.setQuantity(2);
        line.setState(Item.STATE_ACTIVE);
        line.setKind(Item.KIND_ONCE);
        line.setParticipantIds(List.of(1L));
        when(items.findAllByListIdOrderByCreatedAtDescIdDesc(1L)).thenReturn(List.of(line));
    }

    private ListPlan.Preview plan(String op, boolean separate) {
        boolean exact = op.equals("set") || op.equals("remove");
        var change = new ListPlan.Change(op, exact ? null : 5L, exact ? 3L : null,
                op.equals("remove") ? null : 3, separate, null);
        return planner.calculate(user, new ListPlan.Request(1, "test", List.of(change), null));
    }

    @Test void addIncrementsButEnsureOnlyCoversTheDifference() {
        assertEquals(5, plan("add", false).changes().getFirst().quantity());
        assertEquals(120, plan("ensure", false).additionalCents());
        line.setQuantity(4);
        assertEquals(4, plan("ensure", false).covered().getFirst().quantity());
        assertEquals(4, line.getQuantity());
    }

    @Test void explicitSelectionPreservesSharedParticipants() {
        line.setParticipantIds(List.of(1L, 2L));
        assertEquals(422, assertThrows(ListProposals.Failure.class, () -> plan("add", false)).status);
        assertEquals(List.of("Tú", "Ana"), plan("set", false).changes().getFirst().participants());
        assertEquals(0, plan("remove", false).changes().getFirst().quantity());
    }

    @Test void scheduledItemsAreNeverUpdatedOrCountedAsOneTimePurchases() {
        line.setKind(Item.KIND_RECURRING);
        line.setState(Item.STATE_SCHEDULED);
        for (String op : List.of("add", "ensure", "set", "remove"))
            assertThrows(ListProposals.Failure.class, () -> plan(op, false));
        var independent = plan("ensure", true).changes().getFirst();
        assertNull(independent.itemId());
        assertEquals(0, independent.current());
        assertEquals(Item.STATE_SCHEDULED, line.getState());
    }
}

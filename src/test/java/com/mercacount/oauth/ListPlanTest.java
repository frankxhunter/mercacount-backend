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
        product.setWarehouse(new Warehouse("mercadona", "test"));
        product.setId(5L);
        product.setPackaging("Caja");
        product.setUnitPriceCents(120);
        when(catalog.get(ShoppingZone.profile(user), 5L)).thenReturn(product);
        line.setProduct(product);
        line.setId(3L);
        line.setQuantity(2);
        line.setState(Item.STATE_ACTIVE);
        line.setKind(Item.KIND_ONCE);
        line.setParticipantIds(List.of(1L, 2L));
        when(items.findAllByListIdOrderByCreatedAtDescIdDesc(1L)).thenReturn(List.of(line));
    }

    private ListPlan.Preview plan(String op, boolean separate) {
        return plan(op, separate, false);
    }

    private ListPlan.Preview plan(String op, boolean separate, boolean onlyMe) {
        boolean exact = op.equals("set") || op.equals("remove");
        var change = new ListPlan.Change(op, exact ? null : 5L, exact ? 3L : null,
                op.equals("remove") ? null : 3, separate, null, onlyMe);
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
        assertEquals(5, plan("add", false).changes().getFirst().quantity());
        assertEquals(List.of("Tú", "Ana"), plan("set", false).changes().getFirst().participants());
        assertEquals(0, plan("remove", false).changes().getFirst().quantity());
    }

    @Test void newLinesAreSharedUnlessExplicitlyPersonal() {
        when(items.findAllByListIdOrderByCreatedAtDescIdDesc(1L)).thenReturn(List.of());
        for (String op : List.of("add", "ensure")) {
            assertEquals(List.of(1L, 2L), plan(op, false).changes().getFirst().participantIds());
            assertEquals(List.of(1L), plan(op, false, true).changes().getFirst().participantIds());
        }
    }

    @Test void distinctSplitsStaySeparateAndParticipantOrderDoesNotMatter() {
        line.setParticipantIds(List.of(2L, 1L));
        assertEquals(5, plan("add", false).changes().getFirst().quantity());
        var personal = plan("ensure", false, true).changes().getFirst();
        assertNull(personal.itemId());
        assertEquals(List.of(1L), personal.participantIds());
        line.setParticipantIds(List.of(1L));
        var shared = plan("add", false).changes().getFirst();
        assertNull(shared.itemId());
        assertEquals(List.of(1L, 2L), shared.participantIds());
        assertEquals(5, plan("add", false, true).changes().getFirst().quantity());
        assertThrows(ListProposals.Failure.class, () -> plan("set", false, true));
    }

    @Test void scheduledItemsAreNeverUpdatedOrCountedAsOneTimePurchases() {
        line.setKind(Item.KIND_RECURRING);
        line.setState(Item.STATE_SCHEDULED);
        for (String op : List.of("add", "ensure", "set", "remove"))
            assertThrows(ListProposals.Failure.class, () -> plan(op, false));
        assertThrows(ListProposals.Failure.class, () -> plan("add", false, true));
        var independent = plan("ensure", true).changes().getFirst();
        assertNull(independent.itemId());
        assertEquals(0, independent.current());
        assertEquals(Item.STATE_SCHEDULED, line.getState());
    }
}

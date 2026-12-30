package com.mercacount.services;

import com.mercacount.dto.ItemDtos.CreateItemRequest;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.models.*;
import com.mercacount.repositories.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ListStoresTest {
    private final ShoppingListRepository lists = mock(ShoppingListRepository.class);
    private final ListMemberRepository members = mock(ListMemberRepository.class);
    private final ShoppingListService service = new ShoppingListService(lists, members, mock(UserRepository.class), mock(com.mercacount.catalog.BranchDirectory.class), mock(com.mercacount.catalog.LidlStores.class));
    private final ShoppingList list = new ShoppingList();
    private final User user = new User();

    ListStoresTest() {
        user.setId(1L);
        when(lists.findById(2L)).thenReturn(Optional.of(list));
        when(members.existsByListIdAndUserId(2L, 1L)).thenReturn(true);
    }

    @Test
    void existingListsCanExpandButCannotHideItems() {
        assertTrue(list.accepts("mercadona"));
        assertFalse(list.accepts("lidl"));
        service.update(2L, user, null, "both", null);
        assertTrue(list.accepts("lidl"));
        assertTrue(list.accepts("mercadona"));
        when(lists.incompatibleItems(2L, List.of("lidl"))).thenReturn(1L);
        assertThrows(BadRequestException.class, () -> service.update(2L, user, null, "lidl", null));
        assertThrows(BadRequestException.class, () -> service.update(2L, user, null, "unknown", null));
        assertEquals("both", list.getDefaultStore());
    }

    @Test
    void mixedSelectionsAreCanonicalAndBothKeepsItsOriginalMeaning() {
        service.update(2L, user, null, "dia,carrefour,lidl,mercadona", null);
        assertEquals("mercadona,lidl,carrefour,dia", list.getDefaultStore());
        assertTrue(list.accepts("dia"));
        assertTrue(list.accepts("carrefour"));
        service.update(2L, user, null, "lidl,mercadona", null);
        assertEquals("both", list.getDefaultStore());
        assertFalse(list.accepts("dia"));
        assertFalse(list.accepts("carrefour"));
        for (var invalid : List.of("dia,dia", "both,dia", "carrefour,", "dia,other"))
            assertThrows(BadRequestException.class, () -> ShoppingListService.validateStore(invalid));
    }

    @Test
    void cannotInsertMercadonaIntoLidlList() {
        service.update(2L, user, null, "lidl", null);
        var products = mock(ProductRepository.class);
        var items = mock(ItemRepository.class);
        var itemService = new ItemService(items, products, mock(CatalogService.class), mock(NearbyCatalog.class), members, service);
        when(products.findById(3L)).thenReturn(Optional.of(new Product(new Warehouse("mercadona", "test"), "23")));
        var request = new CreateItemRequest(3L, 1, "once", null, List.of(1L));
        assertThrows(BadRequestException.class, () -> itemService.create(2L, user, request));
        verifyNoInteractions(items);
    }
}

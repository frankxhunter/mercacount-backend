package com.mercacount.services;

import com.mercacount.dto.OrderDtos.CreateOrderRequest;
import com.mercacount.dto.OrderDtos.NewOrderLineRequest;
import com.mercacount.models.Item;
import com.mercacount.models.ListMember;
import com.mercacount.models.Product;
import com.mercacount.models.ShoppingOrder;
import com.mercacount.models.User;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.ItemRepository;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.ShoppingOrderRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class OrderServiceTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "2024-02-29")
    void usesSelectedPurchaseDateOrRegistrationDayForOlderClients(LocalDate date) {
        var orders = mock(ShoppingOrderRepository.class);
        var items = mock(ItemRepository.class);
        var members = mock(ListMemberRepository.class);
        var service = new OrderService(orders, items, members, mock(ShoppingListService.class));
        var user = new User();
        user.setId(1L);
        var member = new ListMember();
        member.setUser(user);
        when(members.findAllByList(2L)).thenReturn(List.of(member));
        var item = new Item();
        item.setState(Item.STATE_ACTIVE);
        item.setProduct(new Product(new Warehouse("lidl", "ES"), "lidl-23"));

        when(items.findByIdAndListId(3L, 2L)).thenReturn(Optional.of(item));
        when(orders.save(any(ShoppingOrder.class))).thenAnswer(call -> call.getArgument(0));

        var request = new CreateOrderRequest(date, 1L, 0, List.of(new NewOrderLineRequest(3L, 1)));
        org.junit.jupiter.api.Assertions.assertThrows(com.mercacount.exceptions.BadRequestException.class,
                () -> service.create(2L, user, request));
        var priced = new CreateOrderRequest(date, 1L, 0, List.of(new NewOrderLineRequest(3L, 2, 125)));
        var result = service.create(2L, user, priced);
        assertEquals(250, result.totalCents());
        assertEquals(0, item.getProduct().getUnitPriceCents());
        assertEquals("lidl", result.lines().getFirst().store());
        var expired = new Product(new Warehouse("mercadona", "3441"), "123");
        expired.setUnitPriceCents(250);
        item.setProduct(expired);
        assertEquals(250, service.create(2L, user, priced).totalCents());
        assertEquals(250, expired.getUnitPriceCents());
        verify(orders).recordReceiptPrice("mercadona", -125);
        expired.setValidUntil(java.time.Instant.EPOCH);
        assertEquals(250, service.create(2L, user, priced).totalCents());
        assertEquals(0, expired.getUnitPriceCents());

        var registrationDay = LocalDate.ofInstant(result.createdAt(), ZoneId.of("Europe/Madrid"));
        assertEquals(date == null ? registrationDay : date, result.purchaseDate());
    }
}

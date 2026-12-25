package com.mercacount.services;

import com.mercacount.exceptions.BadRequestException;
import com.mercacount.models.User;
import com.mercacount.repositories.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BalancePaymentTest {
    @Autowired JdbcTemplate db;
    @Autowired ShoppingOrderRepository orders;
    @Autowired ListMemberRepository members;

    @Test
    void paymentPersistsAndCannotBeRepeated() {
        var lists = mock(ShoppingListService.class);
        var service = new OrderService(orders, mock(ItemRepository.class), members, lists);
        db.update("insert into users(id,email,role) values (-1,'a@example.test','USER'),(-2,'b@example.test','USER')");
        db.update("insert into shopping_lists(id,name,created_by,created_at) values (-1,'Test',-1,now())");
        db.update("insert into list_members(list_id,user_id,joined_at) values (-1,-1,now()),(-1,-2,now())");
        db.update("insert into orders(list_id,paid_by,shipping_cents,total_cents,created_at,purchase_date) values (-1,-1,250,250,now(),current_date)");
        var recipient = new User();
        recipient.setId(-1L);
        var payer = new User();
        payer.setId(-2L);
        assertThrows(BadRequestException.class, () -> service.receivePayment(-1L, payer, -1L, 125));
        assertThrows(BadRequestException.class, () -> service.receivePayment(-1L, recipient, -2L, 126));
        var result = service.receivePayment(-1L, recipient, -2L, 125);
        assertTrue(result.stream().allMatch(b -> b.balanceCents() == 0));
        assertEquals(result, service.balances(-1L, payer));
        assertThrows(BadRequestException.class, () -> service.receivePayment(-1L, recipient, -2L, 125));
        db.update("insert into users(id,email,role) values (-3,'c@example.test','USER')");
        db.update("insert into list_members(list_id,user_id,joined_at) values (-1,-3,now())");
        db.update("insert into orders(list_id,paid_by,shipping_cents,total_cents,created_at,purchase_date) values (-1,-1,300,300,now(),current_date)");
        var debts = service.balances(-1L, recipient).stream().filter(b -> b.balanceCents() < 0).toList();
        assertEquals(2, debts.size());
        assertThrows(BadRequestException.class, () -> service.receiveAllPayments(-1L, recipient, debts.subList(0, 1)));
        assertThrows(BadRequestException.class, () -> service.receiveAllPayments(-1L, payer, debts));
        service.receiveAllPayments(-1L, recipient, debts);
        assertTrue(service.balances(-1L, payer).stream().allMatch(b -> b.balanceCents() == 0));
        assertThrows(BadRequestException.class, () -> service.receiveAllPayments(-1L, recipient, debts));

        var outsider = new User();
        doThrow(IllegalStateException.class).when(lists).requireMembership(-1L, outsider);
        assertThrows(IllegalStateException.class, () -> service.receivePayment(-1L, outsider, -2L, 125));
    }
}

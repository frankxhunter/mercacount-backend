package com.mercacount.services;

import com.mercacount.exceptions.ForbiddenException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.ListMember;
import com.mercacount.models.ShoppingList;
import com.mercacount.models.User;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.ShoppingListRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ShoppingListServiceTest {

    @Mock
    ShoppingListRepository lists;
    @Mock
    ListMemberRepository members;
    @InjectMocks
    ShoppingListService service;

    private User user(long id) {
        User u = new User();
        u.setId(id);
        u.setEmail("u" + id + "@test.com");
        return u;
    }

    private ShoppingList list(long id, User creator) {
        ShoppingList l = new ShoppingList();
        l.setId(id);
        l.setName("Casa");
        l.setCreatedBy(creator);
        return l;
    }

    private ListMember member(ShoppingList list, User user) {
        ListMember m = new ListMember();
        m.setList(list);
        m.setUser(user);
        return m;
    }

    @Test
    void nonMemberGetsNotFound() {
        User creator = user(10);
        when(lists.findById(1L)).thenReturn(Optional.of(list(1, creator)));
        when(members.existsByListIdAndUserId(1L, 99L)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class, () -> service.requireMembership(1L, user(99)));
    }

    @Test
    void onlyCreatorCanRemoveMembers() {
        User creator = user(10);
        User other = user(20);
        when(lists.findById(1L)).thenReturn(Optional.of(list(1, creator)));
        when(members.existsByListIdAndUserId(1L, 20L)).thenReturn(true);

        assertThrows(ForbiddenException.class, () -> service.removeMember(1L, other, 10L));
        verify(members, never()).delete(any());
    }

    @Test
    void lastMemberLeavingDeletesList() {
        User creator = user(10);
        ShoppingList l = list(1, creator);
        when(members.findByListIdAndUserId(1L, 10L)).thenReturn(Optional.of(member(l, creator)));
        when(members.findAllByList(1L)).thenReturn(List.of());

        service.leave(1L, creator);

        verify(lists).delete(l);
    }

    @Test
    void creatorLeavingTransfersOwnershipToOldestMember() {
        User creator = user(10);
        User other = user(20);
        ShoppingList l = list(1, creator);
        when(members.findByListIdAndUserId(1L, 10L)).thenReturn(Optional.of(member(l, creator)));
        when(members.findAllByList(1L)).thenReturn(List.of(member(l, other)));

        service.leave(1L, creator);

        assertEquals(20L, l.getCreatedBy().getId());
        verify(lists).save(l);
        verify(lists, never()).delete(any());
    }

    @Test
    void addMemberIsIdempotent() {
        User u = user(10);
        ShoppingList l = list(1, u);
        when(members.findByListIdAndUserId(1L, 10L)).thenReturn(Optional.of(member(l, u)));

        service.addMember(l, u);

        verify(members, never()).save(any());
    }
}

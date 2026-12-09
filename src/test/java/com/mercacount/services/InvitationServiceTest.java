package com.mercacount.services;

import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.Invitation;
import com.mercacount.models.ShoppingList;
import com.mercacount.models.User;
import com.mercacount.repositories.InvitationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InvitationServiceTest {

    @Mock
    InvitationRepository invitations;
    @Mock
    ShoppingListService listService;

    InvitationService service;
    User user;
    ShoppingList list;

    @BeforeEach
    void setUp() {
        service = new InvitationService(invitations, listService);
        user = new User();
        user.setId(10);
        list = new ShoppingList();
        list.setId(1L);
    }

    private Invitation invitation(Instant expiresAt, boolean revoked) {
        Invitation inv = new Invitation();
        inv.setList(list);
        inv.setCode("ABCDEFGHJK");
        inv.setExpiresAt(expiresAt);
        inv.setRevoked(revoked);
        return inv;
    }

    @Test
    void createGeneratesCodeWithDefaultExpiry() {
        when(listService.requireMembership(1L, user)).thenReturn(list);
        when(invitations.save(any(Invitation.class))).thenAnswer(i -> i.getArgument(0));

        Invitation inv = service.create(1L, user, null);

        assertEquals(10, inv.getCode().length());
        assertTrue(inv.getCode().matches("[A-HJ-NP-Z2-9]{10}"));
        Duration validity = Duration.between(inv.getCreatedAt(), inv.getExpiresAt());
        assertEquals(Duration.ofDays(7), validity);
    }

    @Test
    void acceptAddsMemberAndNormalizesCode() {
        Invitation inv = invitation(Instant.now().plus(Duration.ofDays(1)), false);
        when(invitations.findByCode("ABCDEFGHJK")).thenReturn(Optional.of(inv));

        ShoppingList result = service.accept("  abcdefghjk ", user);

        assertSame(list, result);
        verify(listService).addMember(list, user);
    }

    @Test
    void acceptRejectsExpiredInvitation() {
        Invitation inv = invitation(Instant.now().minus(Duration.ofMinutes(1)), false);
        when(invitations.findByCode("ABCDEFGHJK")).thenReturn(Optional.of(inv));

        assertThrows(BadRequestException.class, () -> service.accept("ABCDEFGHJK", user));
        verify(listService, never()).addMember(any(), any());
    }

    @Test
    void acceptRejectsRevokedInvitation() {
        Invitation inv = invitation(Instant.now().plus(Duration.ofDays(1)), true);
        when(invitations.findByCode("ABCDEFGHJK")).thenReturn(Optional.of(inv));

        assertThrows(BadRequestException.class, () -> service.accept("ABCDEFGHJK", user));
    }

    @Test
    void acceptUnknownCodeIsNotFound() {
        when(invitations.findByCode("ZZZZZZZZZZ")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.accept("zzzzzzzzzz", user));
    }
}
